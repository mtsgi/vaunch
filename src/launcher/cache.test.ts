import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import {
  APPS_CACHE_MAX_AGE_MS,
  APPS_CACHE_STORAGE_KEY,
  APPS_CACHE_VERSION,
  areAppListsEquivalent,
  extractWebApkSummaryMap,
  loadAppsCache,
  mergeWebApkSummariesIntoApps,
  saveAppsCache,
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

  it("saves and reloads valid cached apps sorted consistently", () => {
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
    expect(loaded.apps.map((a) => a.label)).toEqual(["Chrome", "設定"]);
    expect(loaded.apps[0].targetSdkVersion).toBe(36);
  });

  it("returns miss when cache does not exist", () => {
    const storage = new MemoryStorage();
    expect(loadAppsCache(storage)).toEqual({ status: "miss", apps: [], ageMs: null });
  });

  it("evicts and reports expired cache entries", () => {
    const storage = new MemoryStorage();
    const now = 1_700_000_000_000;
    saveAppsCache(storage, [makeApp({})], now);

    const loaded = loadAppsCache(storage, now + APPS_CACHE_MAX_AGE_MS + 1);
    expect(loaded.status).toBe("expired");
    expect(loaded.apps).toEqual([]);
    expect(storage.getItem(APPS_CACHE_STORAGE_KEY)).toBeNull();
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

    expect(loadAppsCache(storage)).toEqual({ status: "storage_error", apps: [], ageMs: null });
    expect(saveAppsCache(storage, [makeApp({})])).toBe(false);
    expect(loadAppsCache(null).status).toBe("storage_error");
    expect(saveAppsCache(null, [makeApp({})])).toBe(false);
  });

  it("merges WebAPK summaries and checks equivalence accurately", () => {
    const base = [
      makeApp({
        packageName: "org.chromium.webapk.a",
        componentName: "org.chromium.webapk.a/.Main",
        label: "WebApp",
        isWebApk: true,
      }),
      makeApp({
        packageName: "com.android.settings",
        componentName: "com.android.settings/.Settings",
        label: "設定",
      }),
    ];

    const merged = mergeWebApkSummariesIntoApps(base, {
      "org.chromium.webapk.a": { startUrl: "https://app.example.com/" },
    });

    expect(areAppListsEquivalent(base, merged)).toBe(false);
    expect(areAppListsEquivalent(merged, [...merged])).toBe(true);
    expect(extractWebApkSummaryMap(merged)).toEqual({
      "org.chromium.webapk.a": { startUrl: "https://app.example.com/" },
    });
  });
});
