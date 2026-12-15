import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import {
  addFavorite,
  areSettingsEquivalent,
  createDefaultAppearanceSettings,
  createDefaultSettings,
  createFavoriteEntryFromApp,
  DEFAULT_ACCENT_COLOR,
  isDefaultAppearanceSettings,
  isFavoriteComponent,
  loadSettingsMirror,
  moveFavorite,
  moveFavoriteByComponent,
  normalizeStoredHexColor,
  parseAndMigrateSettings,
  removeFavorite,
  resetAppearanceSettings,
  resolveFavoriteItems,
  saveSettingsMirror,
  serializeSettings,
  setAccentColor,
  setDrawerItemSize,
  setFavoritesAlign,
  setHomeItemSize,
  setIconShape,
  setThemePreference,
  SETTINGS_MIRROR_STORAGE_KEY,
  SETTINGS_SCHEMA_VERSION,
} from "./settings";

function makeApp(overrides: Partial<LauncherApp> & { componentName: string }): LauncherApp {
  return {
    packageName: overrides.packageName ?? overrides.componentName.split("/")[0],
    componentName: overrides.componentName,
    label: overrides.label ?? "Sample App",
    icon: null,
    isWebApk: overrides.isWebApk ?? false,
  };
}

function createMemoryStorage(options?: {
  initial?: Record<string, string>;
  throwOnGet?: boolean;
  throwOnSet?: boolean;
}): Storage {
  const map = new Map<string, string>(Object.entries(options?.initial ?? {}));
  return {
    get length() {
      return map.size;
    },
    clear() {
      map.clear();
    },
    getItem(key: string) {
      if (options?.throwOnGet) {
        throw new Error("storage get failed");
      }
      return map.has(key) ? map.get(key)! : null;
    },
    key(index: number) {
      return Array.from(map.keys())[index] ?? null;
    },
    removeItem(key: string) {
      map.delete(key);
    },
    setItem(key: string, value: string) {
      if (options?.throwOnSet) {
        throw new Error("QuotaExceededError");
      }
      map.set(key, value);
    },
  };
}

describe("settings schema, migration, sanitization, and favorites/appearance operations", () => {
  it("returns default settings when raw input is null or empty", () => {
    const resNull = parseAndMigrateSettings(null);
    expect(resNull.status).toBe("empty");
    expect(resNull.settings).toEqual(createDefaultSettings());

    const resBlank = parseAndMigrateSettings("   ");
    expect(resBlank.status).toBe("empty");
    expect(resBlank.settings.home.favorites).toEqual([]);
    expect(resBlank.settings.home.favoritesAlign).toBe("bottom");
    expect(resBlank.settings.appearance).toEqual(createDefaultAppearanceSettings());
  });

  it("migrates valid v1 settings to v2 while preserving favorites/alignment and filling default appearance", () => {
    const raw = JSON.stringify({
      schemaVersion: 1,
      home: {
        favorites: [
          { componentName: "com.example.mail/.MainActivity", label: "Mail" },
          {
            componentName: "org.chromium.webapk.a1b2c3/.WebApkActivity",
            label: "Vaunch Docs",
            isWebApk: true,
          },
        ],
        favoritesAlign: "center",
      },
    });

    const res = parseAndMigrateSettings(raw);
    expect(res.status).toBe("ok");
    expect(res.detectedVersion).toBe(1);
    expect(res.sanitizedFields).toEqual([]);
    expect(res.settings.schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
    expect(res.settings.home.favoritesAlign).toBe("center");
    expect(res.settings.home.favorites).toEqual([
      { componentName: "com.example.mail/.MainActivity", label: "Mail" },
      {
        componentName: "org.chromium.webapk.a1b2c3/.WebApkActivity",
        label: "Vaunch Docs",
        isWebApk: true,
      },
    ]);
    expect(res.settings.appearance).toEqual(createDefaultAppearanceSettings());
  });

  it("parses valid v2 settings and normalizes lowercase HEX accent colors", () => {
    const raw = JSON.stringify({
      schemaVersion: 2,
      home: {
        favorites: [{ componentName: "com.a/.Main", label: "Alpha" }],
        favoritesAlign: "top",
      },
      appearance: {
        theme: "dark",
        homeItemSize: "large",
        drawerItemSize: "small",
        iconShape: "circle",
        accentColor: "#3b82f6",
      },
    });

    const res = parseAndMigrateSettings(raw);
    expect(res.status).toBe("ok");
    expect(res.detectedVersion).toBe(2);
    expect(res.sanitizedFields).toEqual([]);
    expect(res.settings.appearance).toEqual({
      theme: "dark",
      homeItemSize: "large",
      drawerItemSize: "small",
      iconShape: "circle",
      accentColor: "#3B82F6",
    });
  });

  it("recovers valid fields while sanitizing invalid v2 appearance fields and malformed favorites", () => {
    const raw = JSON.stringify({
      schemaVersion: 2,
      home: {
        favorites: [
          { componentName: "com.a/.Main", label: "App A" },
          { componentName: "com.a/.Main", label: "Duplicate A" },
          { componentName: "   " },
          "not-an-object",
          { componentName: "com.b/.Main", label: 123, isWebApk: "yes" },
        ],
        favoritesAlign: "diagonal",
      },
      appearance: {
        theme: "amoled",
        homeItemSize: "xlarge",
        drawerItemSize: "small",
        iconShape: "triangle",
        accentColor: "#123",
      },
    });

    const res = parseAndMigrateSettings(raw);
    expect(res.status).toBe("sanitized");
    expect(res.sanitizedFields).toContain("home.favoritesAlign");
    expect(res.sanitizedFields).toContain("home.favorites");
    expect(res.sanitizedFields).toContain("appearance.theme");
    expect(res.sanitizedFields).toContain("appearance.homeItemSize");
    expect(res.sanitizedFields).not.toContain("appearance.drawerItemSize");
    expect(res.sanitizedFields).toContain("appearance.iconShape");
    expect(res.sanitizedFields).toContain("appearance.accentColor");
    expect(res.settings.home.favoritesAlign).toBe("bottom");
    expect(res.settings.home.favorites).toEqual([
      { componentName: "com.a/.Main", label: "App A" },
      { componentName: "com.b/.Main" },
    ]);
    expect(res.settings.appearance).toEqual({
      theme: "system",
      homeItemSize: "medium",
      drawerItemSize: "small",
      iconShape: "system",
      accentColor: DEFAULT_ACCENT_COLOR,
    });
  });

  it("sanitizes missing appearance object on v2 while preserving valid home settings", () => {
    const raw = JSON.stringify({
      schemaVersion: 2,
      home: {
        favorites: [{ componentName: "com.a/.Main", label: "App A" }],
        favoritesAlign: "top",
      },
    });

    const res = parseAndMigrateSettings(raw);
    expect(res.status).toBe("sanitized");
    expect(res.sanitizedFields).toEqual(["appearance"]);
    expect(res.settings.home.favoritesAlign).toBe("top");
    expect(res.settings.appearance).toEqual(createDefaultAppearanceSettings());
  });

  it("falls back to defaults on corrupt JSON or invalid schemaVersion", () => {
    expect(parseAndMigrateSettings("{invalid").status).toBe("corrupt");
    expect(parseAndMigrateSettings("[]").status).toBe("corrupt");
    expect(parseAndMigrateSettings(JSON.stringify({ schemaVersion: 0 })).status).toBe("corrupt");
    expect(parseAndMigrateSettings(JSON.stringify({ schemaVersion: "1" })).status).toBe("corrupt");
  });

  it("detects unknown future schemaVersion without treating it as corrupt", () => {
    const res = parseAndMigrateSettings(
      JSON.stringify({
        schemaVersion: SETTINGS_SCHEMA_VERSION + 1,
        home: { favorites: [{ componentName: "com.future/.App" }], favoritesAlign: "top" },
      }),
    );
    expect(res.status).toBe("unsupported_version");
    expect(res.detectedVersion).toBe(SETTINGS_SCHEMA_VERSION + 1);
    expect(res.settings).toEqual(createDefaultSettings());
  });

  it("handles appearance mutations purely, rejects invalid HEX values, and resets appearance without touching home", () => {
    let settings = createDefaultSettings();
    settings = addFavorite(settings, { componentName: "com.fav/.Main", label: "Fav" });
    settings = setFavoritesAlign(settings, "top");

    expect(isDefaultAppearanceSettings(settings.appearance)).toBe(true);
    expect(normalizeStoredHexColor("#42b883")).toBe("#42B883");
    expect(normalizeStoredHexColor("42b883")).toBeNull();
    expect(normalizeStoredHexColor("#123")).toBeNull();

    settings = setThemePreference(settings, "dark");
    expect(settings.appearance.theme).toBe("dark");
    expect(setThemePreference(settings, "dark")).toBe(settings);

    settings = setHomeItemSize(settings, "large");
    settings = setDrawerItemSize(settings, "small");
    settings = setIconShape(settings, "rounded");
    expect(settings.appearance.homeItemSize).toBe("large");
    expect(settings.appearance.drawerItemSize).toBe("small");
    expect(settings.appearance.iconShape).toBe("rounded");

    // 不正 HEX は変更せず同一参照を返す
    expect(setAccentColor(settings, "")).toBe(settings);
    expect(setAccentColor(settings, "#GGG000")).toBe(settings);
    expect(setAccentColor(settings, "#123")).toBe(settings);
    expect(setAccentColor(settings, "3B82F6")).toBe(settings);

    settings = setAccentColor(settings, "#3b82f6");
    expect(settings.appearance.accentColor).toBe("#3B82F6");
    expect(setAccentColor(settings, "#3B82F6")).toBe(settings);
    expect(isDefaultAppearanceSettings(settings.appearance)).toBe(false);

    // 外観リセットはお気に入りと配置を保持したまま appearance のみ初期化する
    const reset = resetAppearanceSettings(settings);
    expect(reset.appearance).toEqual(createDefaultAppearanceSettings());
    expect(reset.home).toEqual(settings.home);
    expect(resetAppearanceSettings(reset)).toBe(reset);
  });

  it("handles add, duplicate guard, remove, move, and alignment changes purely", () => {
    let settings = createDefaultSettings();
    const appA = makeApp({ componentName: "com.a/.Main", label: "Alpha" });
    const appB = makeApp({
      componentName: "org.chromium.webapk.xyz/.Main",
      label: "Web App",
      isWebApk: true,
    });
    const appC = makeApp({ componentName: "com.c/.Main", label: "Gamma" });

    settings = addFavorite(settings, createFavoriteEntryFromApp(appA));
    settings = addFavorite(settings, createFavoriteEntryFromApp(appB));
    // 重複登録は無視され同一参照を返す
    const duplicateResult = addFavorite(settings, createFavoriteEntryFromApp(appA));
    expect(duplicateResult).toBe(settings);

    settings = addFavorite(settings, createFavoriteEntryFromApp(appC));
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.a/.Main",
      "org.chromium.webapk.xyz/.Main",
      "com.c/.Main",
    ]);
    expect(isFavoriteComponent(settings, "org.chromium.webapk.xyz/.Main")).toBe(true);

    // 境界での並べ替えは無操作
    expect(moveFavorite(settings, 0, "up")).toBe(settings);
    expect(moveFavorite(settings, 2, "down")).toBe(settings);

    settings = moveFavorite(settings, 2, "up");
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.a/.Main",
      "com.c/.Main",
      "org.chromium.webapk.xyz/.Main",
    ]);

    settings = moveFavorite(settings, 0, "down");
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.c/.Main",
      "com.a/.Main",
      "org.chromium.webapk.xyz/.Main",
    ]);

    settings = removeFavorite(settings, "com.a/.Main");
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.c/.Main",
      "org.chromium.webapk.xyz/.Main",
    ]);

    settings = setFavoritesAlign(settings, "top");
    expect(settings.home.favoritesAlign).toBe("top");
    expect(setFavoritesAlign(settings, "top")).toBe(settings);
  });

  it("moves favorites safely by componentName and treats missing targets or boundaries as no-op", () => {
    let settings = createDefaultSettings();
    settings = addFavorite(settings, { componentName: "com.a/.Main", label: "Alpha" });
    settings = addFavorite(settings, { componentName: "com.b/.Main", label: "Beta" });
    settings = addFavorite(settings, { componentName: "com.c/.Main", label: "Gamma" });

    // 存在しない componentName は無操作
    expect(moveFavoriteByComponent(settings, "com.missing/.Main", "up")).toBe(settings);
    // 境界の移動は無操作
    expect(moveFavoriteByComponent(settings, "com.a/.Main", "up")).toBe(settings);
    expect(moveFavoriteByComponent(settings, "com.c/.Main", "down")).toBe(settings);

    // 正常移動
    settings = moveFavoriteByComponent(settings, "com.c/.Main", "up");
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.a/.Main",
      "com.c/.Main",
      "com.b/.Main",
    ]);

    settings = moveFavoriteByComponent(settings, "com.a/.Main", "down");
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.c/.Main",
      "com.a/.Main",
      "com.b/.Main",
    ]);
  });

  it("resolves installed and unavailable favorites while preserving original order", () => {
    const installedApp = makeApp({ componentName: "com.a/.Main", label: "Alpha Live" });
    const byComponent = new Map<string, LauncherApp>([[installedApp.componentName, installedApp]]);

    const resolved = resolveFavoriteItems(
      [
        { componentName: "com.a/.Main", label: "Alpha Old" },
        {
          componentName: "org.chromium.webapk.deadbeef/.Main",
          label: "Missing WebApp",
          isWebApk: true,
        },
        { componentName: "com.missing.pkg/.Main" },
      ],
      byComponent,
    );

    expect(resolved).toHaveLength(3);
    expect(resolved[0]).toMatchObject({
      available: true,
      displayLabel: "Alpha Live",
      packageName: "com.a",
      isWebApk: false,
    });
    expect(resolved[1]).toMatchObject({
      available: false,
      displayLabel: "Missing WebApp",
      packageName: "org.chromium.webapk.deadbeef",
      isWebApk: true,
    });
    expect(resolved[2]).toMatchObject({
      available: false,
      displayLabel: "com.missing.pkg",
      packageName: "com.missing.pkg",
      isWebApk: false,
    });
  });

  it("loads and saves localStorage mirror safely and reports storage errors", () => {
    const storage = createMemoryStorage();
    const s = setAccentColor(
      setThemePreference(
        setFavoritesAlign(
          addFavorite(createDefaultSettings(), { componentName: "com.a/.Main", label: "Alpha" }),
          "top",
        ),
        "dark",
      ),
      "#3B82F6",
    );

    expect(saveSettingsMirror(storage, s).ok).toBe(true);
    const loaded = loadSettingsMirror(storage);
    expect(loaded.status).toBe("ok");
    expect(areSettingsEquivalent(loaded.settings, s)).toBe(true);

    const failingStorage = createMemoryStorage({ throwOnGet: true, throwOnSet: true });
    expect(loadSettingsMirror(failingStorage).status).toBe("storage_error");
    expect(saveSettingsMirror(failingStorage, s).ok).toBe(false);

    const mirrorWithRaw = createMemoryStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(s) },
    });
    expect(loadSettingsMirror(mirrorWithRaw).settings.home.favoritesAlign).toBe("top");
    expect(loadSettingsMirror(mirrorWithRaw).settings.appearance.theme).toBe("dark");
  });
});
