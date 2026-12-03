import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import { applyWebApkSummaryRevalidation } from "./cache";
import { AppsSyncCoordinator } from "./sync";

function makeWebApk(pkg: string, startUrl?: string): LauncherApp {
  return {
    packageName: pkg,
    componentName: `${pkg}/.Main`,
    label: "WebApp",
    icon: null,
    isWebApk: true,
    ...(startUrl ? { webApk: { startUrl } } : {}),
  };
}

describe("AppsSyncCoordinator race-condition guards", () => {
  it("prevents stale WebAPK summary responses from overwriting newer manual refresh state", () => {
    const coordinator = new AppsSyncCoordinator();

    // 1. Initial boot fetch completes on generation 1
    const bootToken = coordinator.beginListFetch(false);
    expect(bootToken).not.toBeNull();
    expect(coordinator.finishListFetch(bootToken!).shouldRunQueuedForceRefresh).toBe(false);

    // 2. Startup WebAPK summary revalidation starts on generation 1
    const staleSummaryToken = coordinator.beginSummaryRevalidation(bootToken!.listGeneration);
    expect(staleSummaryToken).not.toBeNull();

    // 3. Before startup summary returns, user triggers manual refresh -> generation 2
    const manualToken = coordinator.beginListFetch(true);
    expect(manualToken).not.toBeNull();
    expect(coordinator.isCurrentSummaryRequest(staleSummaryToken!)).toBe(false);

    let apps: LauncherApp[] = [makeWebApk("org.chromium.webapk.a", "https://new.example.com/")];
    expect(coordinator.finishListFetch(manualToken!).shouldRunQueuedForceRefresh).toBe(false);

    // 4. Stale generation-1 summary response arrives late with old URL -> must be ignored
    if (coordinator.isCurrentSummaryRequest(staleSummaryToken!)) {
      apps = applyWebApkSummaryRevalidation(apps, {
        "org.chromium.webapk.a": {
          status: "ok",
          summary: { startUrl: "https://stale.example.com/" },
        },
      });
    }
    expect(apps[0].webApk?.startUrl).toBe("https://new.example.com/");

    // 5. Fresh generation-2 summary revalidation applies cleanly
    const freshSummaryToken = coordinator.beginSummaryRevalidation(manualToken!.listGeneration);
    expect(freshSummaryToken).not.toBeNull();
    expect(coordinator.isCurrentSummaryRequest(freshSummaryToken!)).toBe(true);
  });

  it("invalidates in-flight startup fetch and queues manual refresh when manual refresh arrives mid-flight", () => {
    const coordinator = new AppsSyncCoordinator();

    // Initial non-force fetch starts
    const bootToken = coordinator.beginListFetch(false);
    expect(bootToken).not.toBeNull();
    expect(coordinator.isCurrentListRequest(bootToken!)).toBe(true);

    // Duplicate non-force fetch is ignored without invalidating bootToken
    expect(coordinator.beginListFetch(false)).toBeNull();
    expect(coordinator.isCurrentListRequest(bootToken!)).toBe(true);

    // Manual force refresh arrives while bootToken is still in flight
    expect(coordinator.beginListFetch(true)).toBeNull();
    // bootToken is now stale so its response will be discarded
    expect(coordinator.isCurrentListRequest(bootToken!)).toBe(false);
    // Any summary scheduled for bootToken's generation is refused immediately
    expect(coordinator.beginSummaryRevalidation(bootToken!.listGeneration)).toBeNull();

    // When bootToken completes, coordinator signals that queued force refresh must run
    expect(coordinator.finishListFetch(bootToken!)).toEqual({
      shouldRunQueuedForceRefresh: true,
    });

    // Queued manual refresh starts and completes cleanly
    const queuedManualToken = coordinator.beginListFetch(true);
    expect(queuedManualToken).not.toBeNull();
    expect(coordinator.isCurrentListRequest(queuedManualToken!)).toBe(true);
    expect(coordinator.finishListFetch(queuedManualToken!)).toEqual({
      shouldRunQueuedForceRefresh: false,
    });
  });

  it("prevents stale per-package getAppMetadata responses from overwriting after manual refresh or newer retry", () => {
    const coordinator = new AppsSyncCoordinator();

    const bootToken = coordinator.beginListFetch(false)!;
    coordinator.finishListFetch(bootToken);

    const metaReq1 = coordinator.beginMetadataFetch("org.chromium.webapk.a");
    expect(coordinator.isCurrentMetadataRequest(metaReq1)).toBe(true);

    // Second metadata request for same package invalidates first
    const metaReq2 = coordinator.beginMetadataFetch("org.chromium.webapk.a");
    expect(coordinator.isCurrentMetadataRequest(metaReq1)).toBe(false);
    expect(coordinator.isCurrentMetadataRequest(metaReq2)).toBe(true);

    // Different package request does not disturb metaReq2
    const otherPkgReq = coordinator.beginMetadataFetch("com.android.settings");
    expect(coordinator.isCurrentMetadataRequest(metaReq2)).toBe(true);
    expect(coordinator.isCurrentMetadataRequest(otherPkgReq)).toBe(true);

    // Manual refresh invalidates all earlier metadata requests
    const manualToken = coordinator.beginListFetch(true)!;
    expect(coordinator.isCurrentMetadataRequest(metaReq2)).toBe(false);
    expect(coordinator.isCurrentMetadataRequest(otherPkgReq)).toBe(false);
    coordinator.finishListFetch(manualToken);
  });

  it("discards older overlapping WebAPK summary revalidation when a newer summary starts in same list generation", () => {
    const coordinator = new AppsSyncCoordinator();
    const listToken = coordinator.beginListFetch(false)!;
    coordinator.finishListFetch(listToken);

    const summary1 = coordinator.beginSummaryRevalidation(listToken.listGeneration)!;
    const summary2 = coordinator.beginSummaryRevalidation(listToken.listGeneration)!;

    expect(coordinator.isCurrentSummaryRequest(summary1)).toBe(false);
    expect(coordinator.isCurrentSummaryRequest(summary2)).toBe(true);
  });
});
