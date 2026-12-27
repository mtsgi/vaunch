import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import {
  applyAppMetadataDetailToApps,
  applyWebApkSummaryRevalidation,
  APPS_CACHE_MAX_AGE_MS,
  APPS_CACHE_STORAGE_KEY,
  APPS_CACHE_TOUCH_INTERVAL_MS,
  APPS_CACHE_VERSION,
  areAppListsEquivalent,
  carryOverCachedWebApkSummaries,
  extractWebApkSummaryMap,
  loadAppsCache,
  saveAppsCache,
  shouldPersistAppsCache,
  toCacheableApp,
} from "./cache";

class MemoryStorage implements Storage {
  private readonly store = new Map<string, string>();
  public throwOnGet = false;
  public throwOnSet = false;

  get length(): number {
    return this.store.size;
  }

  clear(): void {
    this.store.clear();
  }

  getItem(key: string): string | null {
    if (this.throwOnGet) {
      throw new Error("storage read failure");
    }
    return this.store.get(key) ?? null;
  }

  key(index: number): string | null {
    return Array.from(this.store.keys())[index] ?? null;
  }

  removeItem(key: string): void {
    this.store.delete(key);
  }

  setItem(key: string, value: string): void {
    if (this.throwOnSet) {
      throw new Error("quota exceeded");
    }
    this.store.set(key, value);
  }
}

function makeApp(overrides: Partial<LauncherApp>): LauncherApp {
  return {
    packageName: "com.example.app",
    componentName: "com.example.app/.MainActivity",
    label: "Example",
    icon: null,
    isWebApk: false,
    ...overrides,
  };
}

describe("apps local cache", () => {
  it("strips bulky metadata when converting to cacheable app", () => {
    const app = makeApp({
      packageName: "org.chromium.webapk.abc",
      componentName: "org.chromium.webapk.abc/.Main",
      label: "Offtone",
      isWebApk: true,
      isSystemApp: false,
      targetSdkVersion: 35,
      metadata: {
        "heavy.key": { type: "String", value: "x".repeat(500) },
      },
      webApk: {
        startUrl: "https://example.com/",
        scope: "https://example.com/",
        themeColor: "#0f1115",
        metadata: {
          "org.chromium.webapk.shell_apk.startUrl": {
            type: "String",
            value: "https://example.com/",
          },
        },
      },
    });

    const cached = toCacheableApp(app);
    expect(cached.metadata).toBeUndefined();
    expect(cached.webApk).toEqual({
      startUrl: "https://example.com/",
      scope: "https://example.com/",
      themeColor: "#0f1115",
    });
  });

  it("saves and reloads valid cached apps sorted consistently with savedAt", () => {
    const storage = new MemoryStorage();
    const now = 1_700_000_000_000;
    const apps = [
      makeApp({
        label: "設定",
        packageName: "com.android.settings",
        componentName: "com.android.settings/.Settings",
      }),
      makeApp({
        label: "Chrome",
        packageName: "com.android.chrome",
        componentName: "com.android.chrome/.Main",
        isSystemApp: true,
        targetSdkVersion: 36,
      }),
    ];

    expect(saveAppsCache(storage, apps, now)).toBe(true);
    const loaded = loadAppsCache(storage, now + 5_000);
    expect(loaded.status).toBe("hit");
    expect(loaded.ageMs).toBe(5_000);
    expect(loaded.savedAt).toBe(now);
    expect(loaded.apps.map((a) => a.label)).toEqual(["Chrome", "設定"]);
    expect(loaded.apps[0].targetSdkVersion).toBe(36);
  });

  it("returns miss when cache does not exist", () => {
    const storage = new MemoryStorage();
    expect(loadAppsCache(storage)).toEqual({
      status: "miss",
      apps: [],
      ageMs: null,
      savedAt: null,
    });
  });

  it("evicts and reports expired or future-skewed cache entries", () => {
    const storage = new MemoryStorage();
    const now = 1_700_000_000_000;
    saveAppsCache(storage, [makeApp({})], now);

    const expired = loadAppsCache(storage, now + APPS_CACHE_MAX_AGE_MS + 1);
    expect(expired.status).toBe("expired");
    expect(expired.apps).toEqual([]);
    expect(expired.savedAt).toBeNull();
    expect(storage.getItem(APPS_CACHE_STORAGE_KEY)).toBeNull();

    saveAppsCache(storage, [makeApp({})], now + 120_000);
    const skewed = loadAppsCache(storage, now);
    expect(skewed.status).toBe("expired");
    expect(storage.getItem(APPS_CACHE_STORAGE_KEY)).toBeNull();
  });

  it("decides when to touch cache timestamp to manage TTL cleanly", () => {
    const t0 = 1_700_000_000_000;
    expect(shouldPersistAppsCache({ changed: true, lastSavedAt: t0, nowMs: t0 + 100 })).toBe(true);
    expect(shouldPersistAppsCache({ changed: false, lastSavedAt: null, nowMs: t0 })).toBe(true);
    expect(
      shouldPersistAppsCache({
        changed: false,
        lastSavedAt: t0,
        nowMs: t0 + APPS_CACHE_TOUCH_INTERVAL_MS - 1,
      }),
    ).toBe(false);
    expect(
      shouldPersistAppsCache({
        changed: false,
        lastSavedAt: t0,
        nowMs: t0 + APPS_CACHE_TOUCH_INTERVAL_MS,
      }),
    ).toBe(true);
  });

  it("evicts and reports corrupt JSON or schema mismatch", () => {
    const storage = new MemoryStorage();
    storage.setItem(APPS_CACHE_STORAGE_KEY, "{not valid json");
    expect(loadAppsCache(storage).status).toBe("corrupt");
    expect(storage.getItem(APPS_CACHE_STORAGE_KEY)).toBeNull();

    storage.setItem(
      APPS_CACHE_STORAGE_KEY,
      JSON.stringify({ version: APPS_CACHE_VERSION + 1, savedAt: Date.now(), apps: [] }),
    );
    expect(loadAppsCache(storage).status).toBe("corrupt");

    storage.setItem(
      APPS_CACHE_STORAGE_KEY,
      JSON.stringify({
        version: APPS_CACHE_VERSION,
        savedAt: Date.now(),
        apps: [{ packageName: "", componentName: "x/.Y", label: "Bad", isWebApk: false }],
      }),
    );
    expect(loadAppsCache(storage).status).toBe("corrupt");
  });

  it("handles storage read/write exceptions gracefully", () => {
    const storage = new MemoryStorage();
    storage.throwOnGet = true;
    storage.throwOnSet = true;

    expect(loadAppsCache(storage)).toEqual({
      status: "storage_error",
      apps: [],
      ageMs: null,
      savedAt: null,
    });
    expect(saveAppsCache(storage, [makeApp({})])).toBe(false);
    expect(loadAppsCache(null).status).toBe("storage_error");
    expect(saveAppsCache(null, [makeApp({})])).toBe(false);
  });

  it("carries over cached WebAPK summaries only for still-installed apps", () => {
    const cachedApps = [
      makeApp({
        packageName: "org.chromium.webapk.keep",
        componentName: "org.chromium.webapk.keep/.Main",
        label: "Keep",
        isWebApk: true,
        webApk: { startUrl: "https://keep.example.com/" },
      }),
      makeApp({
        packageName: "org.chromium.webapk.removed",
        componentName: "org.chromium.webapk.removed/.Main",
        label: "Removed",
        isWebApk: true,
        webApk: { startUrl: "https://removed.example.com/" },
      }),
    ];
    const freshNative = [
      makeApp({
        packageName: "org.chromium.webapk.keep",
        componentName: "org.chromium.webapk.keep/.Main",
        label: "Keep",
        isWebApk: true,
      }),
    ];

    const carried = carryOverCachedWebApkSummaries(freshNative, cachedApps);
    expect(carried).toHaveLength(1);
    expect(carried[0].webApk?.startUrl).toBe("https://keep.example.com/");
    expect(extractWebApkSummaryMap(carried)).toEqual({
      "org.chromium.webapk.keep": { startUrl: "https://keep.example.com/" },
    });

    const carriedWithExclude = carryOverCachedWebApkSummaries(
      freshNative,
      cachedApps,
      new Set(["org.chromium.webapk.keep"]),
    );
    expect(carriedWithExclude[0].webApk).toBeUndefined();
  });

  it("revalidates WebAPK summaries: replaces updated fields, clears deleted fields/empty metadata, and preserves on transient error", () => {
    const apps = [
      makeApp({
        packageName: "org.chromium.webapk.updated",
        componentName: "org.chromium.webapk.updated/.Main",
        label: "Updated",
        isWebApk: true,
        webApk: {
          startUrl: "https://old.example.com/",
          scope: "https://old.example.com/",
          themeColor: "#111111",
        },
      }),
      makeApp({
        packageName: "org.chromium.webapk.cleared",
        componentName: "org.chromium.webapk.cleared/.Main",
        label: "Cleared",
        isWebApk: true,
        webApk: { startUrl: "https://cleared.example.com/" },
      }),
      makeApp({
        packageName: "org.chromium.webapk.missing",
        componentName: "org.chromium.webapk.missing/.Main",
        label: "Missing",
        isWebApk: true,
        webApk: { startUrl: "https://missing.example.com/" },
      }),
      makeApp({
        packageName: "org.chromium.webapk.transient",
        componentName: "org.chromium.webapk.transient/.Main",
        label: "Transient",
        isWebApk: true,
        webApk: { startUrl: "https://keep-on-error.example.com/" },
      }),
    ];

    const revalidated = applyWebApkSummaryRevalidation(apps, {
      // themeColor was deleted and startUrl updated
      "org.chromium.webapk.updated": {
        status: "ok",
        summary: {
          startUrl: "https://new.example.com/",
          scope: "https://new.example.com/",
        },
      },
      // Valid fetch succeeded, but all WebAPK metadata fields were removed
      "org.chromium.webapk.cleared": {
        status: "ok",
        summary: {},
      },
      // Package disappeared between getApps() and summary check
      "org.chromium.webapk.missing": {
        status: "not_found",
      },
      // Temporary lookup error should keep existing cached summary
      "org.chromium.webapk.transient": {
        status: "error",
      },
    });

    expect(areAppListsEquivalent(apps, revalidated)).toBe(false);
    expect(revalidated[0].webApk).toEqual({
      startUrl: "https://new.example.com/",
      scope: "https://new.example.com/",
    });
    expect(revalidated[0].webApk?.themeColor).toBeUndefined();
    expect(revalidated[1].webApk).toBeUndefined();
    expect(revalidated[2].webApk).toBeUndefined();
    expect(revalidated[3].webApk).toEqual({
      startUrl: "https://keep-on-error.example.com/",
    });
  });

  it("replaces or removes stale WebAPK fields when getAppMetadata returns authoritative detail", () => {
    const apps = [
      makeApp({
        packageName: "org.chromium.webapk.detail",
        componentName: "org.chromium.webapk.detail/.Main",
        label: "DetailApp",
        isWebApk: true,
        webApk: {
          startUrl: "https://old.example.com/",
          scope: "https://old.example.com/",
          themeColor: "#222222",
        },
      }),
    ];

    const partialRemoved = applyAppMetadataDetailToApps(apps, {
      packageName: "org.chromium.webapk.detail",
      metadata: {},
      webApk: {
        startUrl: "https://updated.example.com/",
      },
    });
    expect(partialRemoved[0].webApk).toEqual({ startUrl: "https://updated.example.com/" });
    expect(partialRemoved[0].webApk?.scope).toBeUndefined();
    expect(partialRemoved[0].webApk?.themeColor).toBeUndefined();

    const allRemoved = applyAppMetadataDetailToApps(partialRemoved, {
      packageName: "org.chromium.webapk.detail",
      metadata: {},
      webApk: { metadata: {} },
    });
    expect(allRemoved[0].webApk).toBeUndefined();
  });

  it("preserves existing WebAPK summary cache when detailed metadata is truncated, unavailable, or partial, while applying complete authoritative removals", () => {
    const existingWebApk = {
      startUrl: "https://keep.example.com/",
      scope: "https://keep.example.com/",
      themeColor: "#42B883",
    };
    const apps = [
      makeApp({
        packageName: "org.chromium.webapk.guard",
        componentName: "org.chromium.webapk.guard/.Main",
        label: "GuardApp",
        isWebApk: true,
        webApk: existingWebApk,
      }),
    ];
    const limits = {
      maxTopLevelEntries: 500,
      maxStringLength: 16384,
      maxCollectionItems: 100,
      maxByteArrayBytes: 256,
      maxNestedBundleEntries: 100,
      maxNestingDepth: 6,
      maxPayloadBytes: 262144,
    };

    // 1. Truncated / omitted metadataCollection must NOT overwrite existing cache
    const afterTruncated = applyAppMetadataDetailToApps(apps, {
      schemaVersion: 2,
      packageName: "org.chromium.webapk.guard",
      metadataStatus: "ok",
      metadataCollection: {
        status: "ok",
        totalCount: 10,
        returnedCount: 0,
        omittedCount: 10,
        truncated: true,
        truncationReasons: ["max_payload_budget"],
        limits,
        entries: [],
      },
      webApk: null,
    });
    expect(afterTruncated[0].webApk).toEqual(existingWebApk);

    // 2. Unavailable Bundle (metadataStatus="unavailable" or collection.status="unavailable") must NOT overwrite cache
    const afterUnavailable = applyAppMetadataDetailToApps(apps, {
      schemaVersion: 2,
      packageName: "org.chromium.webapk.guard",
      metadataStatus: "unavailable",
      metadataCollection: {
        status: "unavailable",
        unavailableReason: "unreadable",
        totalCount: 0,
        returnedCount: 0,
        omittedCount: 0,
        truncated: false,
        truncationReasons: [],
        limits,
        entries: [],
      },
      webApk: {},
    });
    expect(afterUnavailable[0].webApk).toEqual(existingWebApk);

    // 3. Partial acquisition (returnedCount < totalCount) or unreadable/truncated summary key must NOT overwrite cache
    const afterPartialKey = applyAppMetadataDetailToApps(apps, {
      schemaVersion: 2,
      packageName: "org.chromium.webapk.guard",
      metadataStatus: "ok",
      metadataCollection: {
        status: "ok",
        totalCount: 1,
        returnedCount: 1,
        omittedCount: 0,
        truncated: false,
        truncationReasons: [],
        limits,
        entries: [
          {
            key: "org.chromium.webapk.shell_apk.startUrl",
            value: {
              kind: "unavailable",
              androidType: "unknown",
              value: null,
              reason: "unreadable",
            },
          },
        ],
      },
      webApk: {},
    });
    expect(afterPartialKey[0].webApk).toEqual(existingWebApk);

    // 4. Complete authoritative acquisition confirming field removal MUST update/clear cache as before
    const afterCompletePartialRemoval = applyAppMetadataDetailToApps(apps, {
      schemaVersion: 2,
      packageName: "org.chromium.webapk.guard",
      metadataStatus: "ok",
      metadataCollection: {
        status: "ok",
        totalCount: 1,
        returnedCount: 1,
        omittedCount: 0,
        truncated: false,
        truncationReasons: [],
        limits,
        entries: [
          {
            key: "org.chromium.webapk.shell_apk.startUrl",
            value: { kind: "string", androidType: "String", value: "https://new.example.com/" },
          },
        ],
      },
      webApk: {
        startUrl: "https://new.example.com/",
      },
    });
    expect(afterCompletePartialRemoval[0].webApk).toEqual({
      startUrl: "https://new.example.com/",
    });

    const afterCompleteEmpty = applyAppMetadataDetailToApps(afterCompletePartialRemoval, {
      schemaVersion: 2,
      packageName: "org.chromium.webapk.guard",
      metadataStatus: "empty",
      metadataCollection: {
        status: "empty",
        totalCount: 0,
        returnedCount: 0,
        omittedCount: 0,
        truncated: false,
        truncationReasons: [],
        limits,
        entries: [],
      },
      webApk: {},
    });
    expect(afterCompleteEmpty[0].webApk).toBeUndefined();
  });
});
