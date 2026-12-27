import { describe, expect, it } from "vite-plus/test";
import type { AppMetadataResult, LauncherApp } from "../plugins/launcher";
import { MetadataSessionController, updateObservedRemovedPackages } from "./metadataSession";
import { AppsSyncCoordinator } from "./sync";

function makeApp(pkg: string, isWebApk = false): LauncherApp {
  return {
    packageName: pkg,
    componentName: `${pkg}/.Main`,
    label: pkg,
    icon: null,
    isWebApk,
  };
}

function makeDetail(pkg: string): AppMetadataResult {
  return {
    schemaVersion: 2,
    packageName: pkg,
    metadataStatus: "empty",
    webApk: null,
  };
}

describe("MetadataSessionController lifecycle and race guarantees", () => {
  it("resets tab, search, type filter, and expanded keys on open/switch and releases all data on close", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const appA = makeApp("org.chromium.webapk.a", true);
    const appB = makeApp("com.example.b", false);

    session.open(appA);
    expect(session.getSnapshot().activeTab).toBe("basic");

    session.setActiveTab("webapk");
    session.setSearchQuery("theme");
    session.setSelectedType("string");
    session.toggleExpandedKey("k1");

    const tokenA = sync.beginMetadataFetch(appA.packageName);
    const handleA = session.beginLoad(tokenA)!;
    expect(session.completeLoad(handleA, makeDetail(appA.packageName), true)).toBe(true);
    expect(session.getSnapshot().detail?.packageName).toBe(appA.packageName);

    // Switching to another app resets tab to basic and clears previous detail & filters
    session.open(appB);
    const snapB = session.getSnapshot();
    expect(snapB.activeTab).toBe("basic");
    expect(snapB.searchQuery).toBe("");
    expect(snapB.selectedType).toBe("all");
    expect(snapB.expandedKeys.size).toBe(0);
    expect(snapB.detail).toBeNull();

    // Closing releases everything
    session.close();
    const closed = session.getSnapshot();
    expect(closed.status).toBe("closed");
    expect(closed.targetApp).toBeNull();
    expect(closed.detail).toBeNull();
    expect(closed.isLoading).toBe(false);
  });

  it("preserves tab, search, type filter, and expanded keys across manual/auto reload of the same app", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const webApp = makeApp("org.chromium.webapk.a", true);

    session.open(webApp);
    session.setActiveTab("metadata");
    session.setSearchQuery("startUrl");
    session.setSelectedType("string");
    session.toggleExpandedKey("org.chromium.webapk.shell_apk.startUrl");

    const token = sync.beginMetadataFetch(webApp.packageName);
    const handle = session.beginLoad(token)!;
    session.completeLoad(
      handle,
      makeDetail(webApp.packageName),
      sync.isCurrentMetadataRequest(token),
    );

    const snap = session.getSnapshot();
    expect(snap.activeTab).toBe("metadata");
    expect(snap.searchQuery).toBe("startUrl");
    expect(snap.selectedType).toBe("string");
    expect(snap.expandedKeys.has("org.chromium.webapk.shell_apk.startUrl")).toBe(true);
  });

  it("never gets stuck in loading when manual refresh fails or generation is invalidated without a replacement fetch", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const app = makeApp("com.example.a");

    session.open(app);
    const token1 = sync.beginMetadataFetch(app.packageName);
    const handle1 = session.beginLoad(token1)!;
    expect(session.getSnapshot().isLoading).toBe(true);

    // Scenario A: Manual refresh starts -> invalidates metadataGlobalGeneration -> manual refresh FAILS (no follow-up fetch)
    const manualToken = sync.beginListFetch(true)!;
    session.invalidateInFlight();
    expect(session.getSnapshot().isLoading).toBe(false);
    expect(sync.isCurrentMetadataRequest(token1)).toBe(false);
    sync.finishListFetch(manualToken);

    // Late resolution of token1 must be ignored AND keep isLoading=false
    expect(session.completeLoad(handle1, makeDetail(app.packageName), false)).toBe(false);
    session.settleLoad(handle1);
    expect(session.getSnapshot().isLoading).toBe(false);
    expect(session.getSnapshot().detail).toBeNull();

    // Scenario B: Generation invalidated directly (e.g. invalidateMetadataForPackages) without invalidateInFlight,
    // and no replacement fetch starts -> settleLoad in finally MUST clear isLoading
    const token2 = sync.beginMetadataFetch(app.packageName);
    const handle2 = session.beginLoad(token2)!;
    expect(session.getSnapshot().isLoading).toBe(true);

    sync.invalidateMetadataForPackages([app.packageName]);
    expect(sync.isCurrentMetadataRequest(token2)).toBe(false);

    expect(session.completeLoad(handle2, makeDetail(app.packageName), false)).toBe(false);
    session.settleLoad(handle2);
    expect(session.getSnapshot().isLoading).toBe(false);
    expect(session.getSnapshot().status).toBe("idle");
  });

  it("keeps loading active for a replacement fetch when an older fetch settles first", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const app = makeApp("com.example.a");

    session.open(app);
    const token1 = sync.beginMetadataFetch(app.packageName);
    const handle1 = session.beginLoad(token1)!;

    const token2 = sync.beginMetadataFetch(app.packageName);
    const handle2 = session.beginLoad(token2)!;

    // Older request settles first -> must NOT clear loading for handle2
    expect(session.completeLoad(handle1, makeDetail(app.packageName), false)).toBe(false);
    session.settleLoad(handle1);
    expect(session.getSnapshot().isLoading).toBe(true);

    // Newer request succeeds -> applies detail and clears loading
    expect(
      session.completeLoad(
        handle2,
        makeDetail(app.packageName),
        sync.isCurrentMetadataRequest(token2),
      ),
    ).toBe(true);
    expect(session.getSnapshot().isLoading).toBe(false);
    expect(session.getSnapshot().detail?.packageName).toBe(app.packageName);
  });

  it("clears old data on removed/disabled/activity_changed and blocks late responses, while ignoring check_failed", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const app = makeApp("com.example.a");

    const sid = session.open(app);
    const token1 = sync.beginMetadataFetch(app.packageName);
    const handle1 = session.beginLoad(token1)!;
    session.completeLoad(handle1, makeDetail(app.packageName), true);
    expect(session.getSnapshot().detail).not.toBeNull();

    // check_failed must NOT mark removed or clear data
    expect(session.markUnavailable(sid, "check_failed")).toBe(false);
    expect(session.getSnapshot().status).toBe("ready");
    expect(session.getSnapshot().detail).not.toBeNull();

    // Start another reload, then app becomes disabled
    const token2 = sync.beginMetadataFetch(app.packageName);
    const handle2 = session.beginLoad(token2)!;
    expect(session.markUnavailable(sid, "disabled")).toBe(true);

    const removedSnap = session.getSnapshot();
    expect(removedSnap.status).toBe("removed");
    expect(removedSnap.removalState).toBe("disabled");
    expect(removedSnap.detail).toBeNull();
    expect(removedSnap.isLoading).toBe(false);

    // Late response after removal MUST NOT overwrite removed state
    expect(session.completeLoad(handle2, makeDetail(app.packageName), true)).toBe(false);
    expect(session.getSnapshot().status).toBe("removed");
    expect(session.getSnapshot().detail).toBeNull();

    // New loads while removed are rejected
    expect(session.beginLoad(sync.beginMetadataFetch(app.packageName))).toBeNull();
  });

  it("prevents stale availability check results from overwriting a healthy screen after reinstall, re-enable, reload, or newer check", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const app = makeApp("com.example.race");

    const sid = session.open(app);
    const token1 = sync.beginMetadataFetch(app.packageName);
    const handle1 = session.beginLoad(token1)!;
    session.completeLoad(handle1, makeDetail(app.packageName), true);
    expect(session.getSnapshot().status).toBe("ready");

    // 1. Stale availability check invalidated by syncTargetApp (reinstall / re-enable)
    const staleCheck1 = session.beginAvailabilityCheck(sid)!;
    expect(session.isAvailabilityCheckCurrent(staleCheck1)).toBe(true);
    session.syncTargetApp({ ...app, label: "Reinstalled App" });
    expect(session.isAvailabilityCheckCurrent(staleCheck1)).toBe(false);
    expect(session.completeAvailabilityCheck(staleCheck1, "disabled", null)).toBe(false);
    expect(session.getSnapshot().status).toBe("ready");
    expect(session.getSnapshot().detail).not.toBeNull();

    // 2. Stale availability check invalidated by manual/auto reload (beginLoad / completeLoad)
    const staleCheck2 = session.beginAvailabilityCheck(sid)!;
    const token2 = sync.beginMetadataFetch(app.packageName);
    const handle2 = session.beginLoad(token2)!;
    expect(session.isAvailabilityCheckCurrent(staleCheck2)).toBe(false);
    session.completeLoad(handle2, makeDetail(app.packageName), true);
    expect(session.completeAvailabilityCheck(staleCheck2, "uninstalled", null)).toBe(false);
    expect(session.getSnapshot().status).toBe("ready");

    // 3. Stale availability check invalidated by a newer availability check
    const olderCheck = session.beginAvailabilityCheck(sid)!;
    const newerCheck = session.beginAvailabilityCheck(sid)!;
    expect(session.isAvailabilityCheckCurrent(olderCheck)).toBe(false);
    expect(session.isAvailabilityCheckCurrent(newerCheck)).toBe(true);
    expect(session.completeAvailabilityCheck(olderCheck, "uninstalled", null)).toBe(false);
    expect(session.getSnapshot().status).toBe("ready");

    // 4. Current check still transitions cleanly when target truly remains unavailable
    expect(session.completeAvailabilityCheck(newerCheck, "disabled", null)).toBe(true);
    expect(session.getSnapshot().status).toBe("removed");
    expect(session.getSnapshot().removalState).toBe("disabled");
  });

  it("discards stale availability check immediately when target reinstall/re-enable event arrives before new app list finishes, while ignoring unrelated apps", () => {
    const sync = new AppsSyncCoordinator();
    const session = new MetadataSessionController();
    const targetApp = makeApp("com.example.reinstalled");

    const sid = session.open(targetApp);
    const initialToken = sync.beginMetadataFetch(targetApp.packageName);
    const initialHandle = session.beginLoad(initialToken)!;
    session.completeLoad(initialHandle, makeDetail(targetApp.packageName), true);
    expect(session.getSnapshot().isLoading).toBe(false);
    expect(session.getSnapshot().status).toBe("ready");

    // 1. Target disappears from list -> async availability check starts (no metadata load in flight)
    const availabilityHandle = session.beginAvailabilityCheck(sid)!;
    expect(session.isAvailabilityCheckCurrent(availabilityHandle)).toBe(true);

    // Unrelated app change event must NOT invalidate the target's active availability check
    const unrelatedPackages = new Set(["com.example.unrelated"]);
    if (unrelatedPackages.has(session.getTargetApp()!.packageName)) {
      session.invalidateInFlight();
      session.invalidateAvailabilityChecks();
    }
    expect(session.isAvailabilityCheckCurrent(availabilityHandle)).toBe(true);

    // 2. Target reinstall / re-enable event arrives -> immediate invalidation BEFORE new getApps() finishes
    const affectedPackages = new Set([targetApp.packageName]);
    if (affectedPackages.has(session.getTargetApp()!.packageName)) {
      session.invalidateInFlight();
      session.invalidateAvailabilityChecks();
    }
    expect(session.isAvailabilityCheckCurrent(availabilityHandle)).toBe(false);

    // 3. Before new app list completes, stale availability check resolves as unavailable -> must be discarded
    expect(session.completeAvailabilityCheck(availabilityHandle, "disabled", null)).toBe(false);
    expect(session.completeAvailabilityCheck(availabilityHandle, "uninstalled", null)).toBe(false);
    expect(session.getSnapshot().status).toBe("ready");
    expect(session.getSnapshot().removalState).toBeNull();

    // 4. New app list completes with target restored -> sync & reload succeed without getting stuck in "removed"
    session.syncTargetApp({ ...targetApp, label: "Restored App" });
    const reloadToken = sync.beginMetadataFetch(targetApp.packageName);
    const reloadHandle = session.beginLoad(reloadToken)!;
    expect(reloadHandle).not.toBeNull();
    expect(
      session.completeLoad(
        reloadHandle,
        makeDetail(targetApp.packageName),
        sync.isCurrentMetadataRequest(reloadToken),
      ),
    ).toBe(true);
    expect(session.getSnapshot().status).toBe("ready");
    expect(session.getSnapshot().targetApp?.label).toBe("Restored App");
    expect(session.getSnapshot().removalState).toBeNull();
  });

  it("tracks per-package removals safely without marking updated/added packages in mixed batches as removed", () => {
    const removedSet = new Set<string>();

    // Native mixed batch with explicit removedPackages: only actually removed package is recorded
    updateObservedRemovedPackages(removedSet, {
      seq: 1,
      reasons: ["removed", "changed", "added"],
      packages: ["com.example.removed", "com.example.updated", "com.example.added"],
      removedPackages: ["com.example.removed"],
      packageCount: 3,
      eventCount: 3,
      webApkAffected: false,
      overflowed: false,
    });
    expect(removedSet.has("com.example.removed")).toBe(true);
    expect(removedSet.has("com.example.updated")).toBe(false);
    expect(removedSet.has("com.example.added")).toBe(false);

    // Same package removed then re-added in batch (removedPackages=[]) clears prior removal signal
    updateObservedRemovedPackages(removedSet, {
      seq: 2,
      reasons: ["removed", "added"],
      packages: ["com.example.removed"],
      removedPackages: [],
      packageCount: 1,
      eventCount: 2,
      webApkAffected: false,
      overflowed: false,
    });
    expect(removedSet.has("com.example.removed")).toBe(false);

    // Legacy event without removedPackages: mixed reasons or overflowed MUST NOT mark packages as removed
    updateObservedRemovedPackages(removedSet, {
      seq: 3,
      reasons: ["removed", "changed"],
      packages: ["com.example.a", "com.example.b"],
      packageCount: 2,
      eventCount: 2,
      webApkAffected: false,
      overflowed: false,
    });
    expect(removedSet.size).toBe(0);

    updateObservedRemovedPackages(removedSet, {
      seq: 4,
      reasons: ["removed"],
      packages: ["com.example.overflow"],
      packageCount: 1,
      eventCount: 100,
      webApkAffected: false,
      overflowed: true,
    });
    expect(removedSet.size).toBe(0);

    // Legacy pure single-reason removed without overflow still records the package
    updateObservedRemovedPackages(removedSet, {
      seq: 5,
      reasons: ["removed"],
      packages: ["com.example.pure_removed"],
      packageCount: 1,
      eventCount: 1,
      webApkAffected: false,
      overflowed: false,
    });
    expect(removedSet.has("com.example.pure_removed")).toBe(true);
  });
});
