import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import {
  addFavorite,
  areSettingsEquivalent,
  cloneSettings,
  createDefaultAppearanceSettings,
  createDefaultBackgroundSettings,
  createDefaultHomeLaunchTarget,
  createDefaultSettings,
  createFavoriteEntryFromApp,
  createHomeLaunchTargetFromApp,
  DEFAULT_ACCENT_COLOR,
  DEFAULT_WALLPAPER_OVERLAY_OPACITY,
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
  setClockLaunchTarget,
  setDateLaunchTarget,
  setDrawerItemSize,
  setFavoritesAlign,
  setHomeBackgroundMode,
  setHomeItemSize,
  setIconShape,
  setThemePreference,
  setWallpaperDisplaySettings,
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

describe("settings schema, migration, sanitization, and favorites/appearance/background operations", () => {
  it("returns default settings when raw input is null or empty", () => {
    const resNull = parseAndMigrateSettings(null);
    expect(resNull.status).toBe("empty");
    expect(resNull.settings).toEqual(createDefaultSettings());

    const resBlank = parseAndMigrateSettings("   ");
    expect(resBlank.status).toBe("empty");
    expect(resBlank.settings.home.favorites).toEqual([]);
    expect(resBlank.settings.home.favoritesAlign).toBe("bottom");
    expect(resBlank.settings.appearance).toEqual(createDefaultAppearanceSettings());
    expect(resBlank.settings.background).toEqual(createDefaultBackgroundSettings());
  });

  it("migrates valid v1 settings to v3 while preserving favorites/alignment and filling default appearance and background", () => {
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
    expect(res.settings.background).toEqual(createDefaultBackgroundSettings());
  });

  it("migrates valid v2 settings to v3 while preserving appearance and filling default solid background", () => {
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
    expect(res.settings.schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
    expect(res.settings.home.clockLaunchTarget).toEqual(createDefaultHomeLaunchTarget());
    expect(res.settings.home.dateLaunchTarget).toEqual(createDefaultHomeLaunchTarget());
    expect(res.settings.appearance).toEqual({
      theme: "dark",
      homeItemSize: "large",
      drawerItemSize: "small",
      iconShape: "circle",
      accentColor: "#3B82F6",
    });
    expect(res.settings.background).toEqual(createDefaultBackgroundSettings());
  });

  it("parses valid v3 settings and sanitizes invalid v3 background fields field-by-field", () => {
    const validRaw = JSON.stringify({
      schemaVersion: 3,
      home: {
        favorites: [{ componentName: "com.a/.Main", label: "Alpha" }],
        favoritesAlign: "center",
      },
      appearance: {
        theme: "light",
        homeItemSize: "medium",
        drawerItemSize: "large",
        iconShape: "rounded",
        accentColor: "#0d9488",
      },
      background: {
        mode: "wallpaper",
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 65,
      },
    });

    const validRes = parseAndMigrateSettings(validRaw);
    expect(validRes.status).toBe("ok");
    expect(validRes.detectedVersion).toBe(3);
    expect(validRes.sanitizedFields).toEqual([]);
    expect(validRes.settings.background).toEqual({
      mode: "wallpaper",
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 65,
    });

    const invalidBgRaw = JSON.stringify({
      schemaVersion: 3,
      home: { favorites: [], favoritesAlign: "top" },
      appearance: {
        theme: "dark",
        homeItemSize: "medium",
        drawerItemSize: "medium",
        iconShape: "system",
        accentColor: "#42B883",
      },
      background: {
        mode: "gradient",
        wallpaperTextColor: "gray",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 150,
      },
    });
    const partialRes = parseAndMigrateSettings(invalidBgRaw);
    expect(partialRes.status).toBe("sanitized");
    expect(partialRes.sanitizedFields).toEqual([
      "background.mode",
      "background.wallpaperTextColor",
      "background.wallpaperOverlayOpacity",
    ]);
    expect(partialRes.settings.appearance.theme).toBe("dark");
    expect(partialRes.settings.background).toEqual({
      mode: "solid",
      wallpaperTextColor: "auto",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: DEFAULT_WALLPAPER_OVERLAY_OPACITY,
    });

    // Missing background object on v3
    const missingBgRaw = JSON.stringify({
      schemaVersion: 3,
      home: { favorites: [], favoritesAlign: "bottom" },
      appearance: createDefaultAppearanceSettings(),
    });
    const missingBgRes = parseAndMigrateSettings(missingBgRaw);
    expect(missingBgRes.status).toBe("sanitized");
    expect(missingBgRes.sanitizedFields).toEqual(["background"]);
    expect(missingBgRes.settings.background).toEqual(createDefaultBackgroundSettings());

    // Float / negative opacity rejected
    const floatOpacityRes = parseAndMigrateSettings(
      JSON.stringify({
        schemaVersion: 3,
        home: { favorites: [], favoritesAlign: "bottom" },
        appearance: createDefaultAppearanceSettings(),
        background: {
          mode: "wallpaper",
          wallpaperTextColor: "white",
          wallpaperOverlayMode: "manual",
          wallpaperOverlayOpacity: 42.5,
        },
      }),
    );
    expect(floatOpacityRes.status).toBe("sanitized");
    expect(floatOpacityRes.sanitizedFields).toEqual(["background.wallpaperOverlayOpacity"]);
    expect(floatOpacityRes.settings.background.wallpaperOverlayOpacity).toBe(
      DEFAULT_WALLPAPER_OVERLAY_OPACITY,
    );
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
    expect(res.settings.background).toEqual(createDefaultBackgroundSettings());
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
    expect(res.settings.background).toEqual(createDefaultBackgroundSettings());
  });

  it("falls back to defaults on corrupt JSON or invalid schemaVersion", () => {
    expect(parseAndMigrateSettings("{invalid").status).toBe("corrupt");
    expect(parseAndMigrateSettings("[]").status).toBe("corrupt");
    expect(parseAndMigrateSettings(JSON.stringify({ schemaVersion: 0 })).status).toBe("corrupt");
    expect(parseAndMigrateSettings(JSON.stringify({ schemaVersion: "1" })).status).toBe("corrupt");
  });

  it("detects unknown future schemaVersion (v4+) without treating it as corrupt", () => {
    const res = parseAndMigrateSettings(
      JSON.stringify({
        schemaVersion: SETTINGS_SCHEMA_VERSION + 1,
        home: { favorites: [{ componentName: "com.future/.App" }], favoritesAlign: "top" },
        background: { mode: "wallpaper" },
      }),
    );
    expect(res.status).toBe("unsupported_version");
    expect(res.detectedVersion).toBe(SETTINGS_SCHEMA_VERSION + 1);
    expect(res.settings).toEqual(createDefaultSettings());
  });

  it("handles appearance and background mutations independently, preserves background on resetAppearance, and deep-clones/compares background fields", () => {
    let settings = createDefaultSettings();
    settings = addFavorite(settings, { componentName: "com.fav/.Main", label: "Fav" });
    settings = setFavoritesAlign(settings, "top");

    expect(isDefaultAppearanceSettings(settings.appearance)).toBe(true);
    expect(normalizeStoredHexColor("#42b883")).toBe("#42B883");
    expect(normalizeStoredHexColor("42b883")).toBeNull();
    expect(normalizeStoredHexColor("#123")).toBeNull();

    settings = setThemePreference(settings, "dark");
    settings = setHomeItemSize(settings, "large");
    settings = setDrawerItemSize(settings, "small");
    settings = setIconShape(settings, "rounded");
    settings = setAccentColor(settings, "#3b82f6");

    // Wallpaper display edits do NOT alter background.mode or appearance
    const withDisplay = setWallpaperDisplaySettings(settings, {
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 48,
    });
    expect(withDisplay.background).toEqual({
      mode: "solid",
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 48,
    });
    expect(withDisplay.appearance).toEqual(settings.appearance);
    expect(areSettingsEquivalent(settings, withDisplay)).toBe(false);

    // Switching mode to wallpaper and back to solid preserves wallpaper text/overlay settings
    const asWallpaper = setHomeBackgroundMode(withDisplay, "wallpaper");
    expect(asWallpaper.background.mode).toBe("wallpaper");
    expect(areSettingsEquivalent(withDisplay, asWallpaper)).toBe(false);
    expect(setHomeBackgroundMode(asWallpaper, "wallpaper")).toBe(asWallpaper);

    const backToSolid = setHomeBackgroundMode(asWallpaper, "solid");
    expect(backToSolid.background).toEqual({
      mode: "solid",
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 48,
    });

    // cloneSettings deep-clones background
    const cloned = cloneSettings(asWallpaper);
    expect(areSettingsEquivalent(cloned, asWallpaper)).toBe(true);
    cloned.background.wallpaperOverlayOpacity = 99;
    expect(asWallpaper.background.wallpaperOverlayOpacity).toBe(48);
    expect(areSettingsEquivalent(cloned, asWallpaper)).toBe(false);

    // Every existing mutation preserves background
    const afterFav = addFavorite(asWallpaper, { componentName: "com.other/.Main", label: "Other" });
    expect(afterFav.background).toEqual(asWallpaper.background);
    const afterAlign = setFavoritesAlign(afterFav, "center");
    expect(afterAlign.background).toEqual(asWallpaper.background);
    const afterTheme = setThemePreference(afterAlign, "light");
    expect(afterTheme.background).toEqual(asWallpaper.background);

    // resetAppearanceSettings preserves BOTH home and background
    const reset = resetAppearanceSettings(asWallpaper);
    expect(reset.appearance).toEqual(createDefaultAppearanceSettings());
    expect(reset.home).toEqual(asWallpaper.home);
    expect(reset.background).toEqual(asWallpaper.background);
    expect(resetAppearanceSettings(reset)).toBe(reset);

    // Invalid HEX still rejected
    expect(setAccentColor(settings, "")).toBe(settings);
    expect(setAccentColor(settings, "#GGG000")).toBe(settings);
    expect(setAccentColor(settings, "#123")).toBe(settings);
    expect(setAccentColor(settings, "3B82F6")).toBe(settings);

    // serializeSettings round-trips background cleanly
    const reparsed = parseAndMigrateSettings(serializeSettings(asWallpaper));
    expect(reparsed.status).toBe("ok");
    expect(areSettingsEquivalent(reparsed.settings, asWallpaper)).toBe(true);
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
    const duplicateResult = addFavorite(settings, createFavoriteEntryFromApp(appA));
    expect(duplicateResult).toBe(settings);

    settings = addFavorite(settings, createFavoriteEntryFromApp(appC));
    expect(settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.a/.Main",
      "org.chromium.webapk.xyz/.Main",
      "com.c/.Main",
    ]);
    expect(isFavoriteComponent(settings, "org.chromium.webapk.xyz/.Main")).toBe(true);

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

    expect(moveFavoriteByComponent(settings, "com.missing/.Main", "up")).toBe(settings);
    expect(moveFavoriteByComponent(settings, "com.a/.Main", "up")).toBe(settings);
    expect(moveFavoriteByComponent(settings, "com.c/.Main", "down")).toBe(settings);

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

  it("loads and saves localStorage mirror safely including v3 background settings and reports storage errors", () => {
    const storage = createMemoryStorage();
    const s = setWallpaperDisplaySettings(
      setHomeBackgroundMode(
        setAccentColor(
          setThemePreference(
            setFavoritesAlign(
              addFavorite(createDefaultSettings(), {
                componentName: "com.a/.Main",
                label: "Alpha",
              }),
              "top",
            ),
            "dark",
          ),
          "#3B82F6",
        ),
        "wallpaper",
      ),
      { wallpaperTextColor: "white", wallpaperOverlayMode: "manual", wallpaperOverlayOpacity: 55 },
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
    expect(loadSettingsMirror(mirrorWithRaw).settings.background).toEqual(s.background);
  });

  it("migrates v3 -> v4, parses/sanitizes v4 clock & date launch targets field-by-field, and preserves them across other mutations", () => {
    // 1. v3 -> v4 fills auto targets without marking sanitized
    const v3Raw = JSON.stringify({
      schemaVersion: 3,
      home: {
        favorites: [{ componentName: "com.a/.Main", label: "Alpha" }],
        favoritesAlign: "center",
      },
      appearance: createDefaultAppearanceSettings(),
      background: createDefaultBackgroundSettings(),
    });
    const v3Res = parseAndMigrateSettings(v3Raw);
    expect(v3Res.status).toBe("ok");
    expect(v3Res.detectedVersion).toBe(3);
    expect(v3Res.settings.schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
    expect(v3Res.settings.home.clockLaunchTarget).toEqual({ mode: "auto" });
    expect(v3Res.settings.home.dateLaunchTarget).toEqual({ mode: "auto" });

    // 2. Valid v4 app (including WebAPK) and disabled targets
    const v4ValidRaw = JSON.stringify({
      schemaVersion: 4,
      home: {
        favorites: [],
        favoritesAlign: "bottom",
        clockLaunchTarget: {
          mode: "app",
          componentName: "com.example.clock/.MainActivity",
          label: "Clock",
        },
        dateLaunchTarget: {
          mode: "app",
          componentName: "org.chromium.webapk.cal/.WebApkActivity",
          label: "Web Calendar",
          isWebApk: true,
        },
      },
      appearance: createDefaultAppearanceSettings(),
      background: createDefaultBackgroundSettings(),
    });
    const v4ValidRes = parseAndMigrateSettings(v4ValidRaw);
    expect(v4ValidRes.status).toBe("ok");
    expect(v4ValidRes.sanitizedFields).toEqual([]);
    expect(v4ValidRes.settings.home.clockLaunchTarget).toEqual({
      mode: "app",
      componentName: "com.example.clock/.MainActivity",
      label: "Clock",
    });
    expect(v4ValidRes.settings.home.dateLaunchTarget).toEqual({
      mode: "app",
      componentName: "org.chromium.webapk.cal/.WebApkActivity",
      label: "Web Calendar",
      isWebApk: true,
    });

    // 3. Field-level sanitization on invalid v4 clockLaunchTarget / dateLaunchTarget
    const v4InvalidRaw = JSON.stringify({
      schemaVersion: 4,
      home: {
        favorites: [{ componentName: "com.a/.Main", label: "Alpha" }],
        favoritesAlign: "top",
        clockLaunchTarget: { mode: "app", componentName: "   " },
        dateLaunchTarget: {
          mode: "app",
          componentName: "com.example.cal/.Main",
          label: 123,
          isWebApk: "yes",
        },
      },
      appearance: createDefaultAppearanceSettings(),
      background: createDefaultBackgroundSettings(),
    });
    const v4InvalidRes = parseAndMigrateSettings(v4InvalidRaw);
    expect(v4InvalidRes.status).toBe("sanitized");
    expect(v4InvalidRes.sanitizedFields).toEqual([
      "home.clockLaunchTarget",
      "home.dateLaunchTarget",
    ]);
    expect(v4InvalidRes.settings.home.favoritesAlign).toBe("top");
    expect(v4InvalidRes.settings.home.clockLaunchTarget).toEqual({ mode: "auto" });
    expect(v4InvalidRes.settings.home.dateLaunchTarget).toEqual({
      mode: "app",
      componentName: "com.example.cal/.Main",
    });

    // 4. Pure mutations, cloning, equivalence, and resetAppearance preservation
    const webApkCal = makeApp({
      componentName: "org.chromium.webapk.cal/.WebApkActivity",
      label: "Web Calendar",
      isWebApk: true,
    });
    const base = createDefaultSettings();
    const withClock = setClockLaunchTarget(base, { mode: "disabled" });
    expect(withClock.home.clockLaunchTarget).toEqual({ mode: "disabled" });
    expect(setClockLaunchTarget(withClock, { mode: "disabled" })).toBe(withClock);
    expect(areSettingsEquivalent(base, withClock)).toBe(false);

    const withDate = setDateLaunchTarget(withClock, createHomeLaunchTargetFromApp(webApkCal));
    expect(withDate.home.dateLaunchTarget).toEqual({
      mode: "app",
      componentName: "org.chromium.webapk.cal/.WebApkActivity",
      label: "Web Calendar",
      isWebApk: true,
    });

    // Cloning isolates nested target objects
    const cloned = cloneSettings(withDate);
    expect(areSettingsEquivalent(cloned, withDate)).toBe(true);
    cloned.home.clockLaunchTarget = { mode: "auto" };
    expect(withDate.home.clockLaunchTarget).toEqual({ mode: "disabled" });
    expect(areSettingsEquivalent(cloned, withDate)).toBe(false);

    // Other mutations preserve clock/date targets
    const afterTheme = setThemePreference(withDate, "dark");
    const afterReset = resetAppearanceSettings(afterTheme);
    expect(afterReset.home.clockLaunchTarget).toEqual({ mode: "disabled" });
    expect(afterReset.home.dateLaunchTarget).toEqual(withDate.home.dateLaunchTarget);

    // Mirror round-trip preserves v4 clock/date targets
    const storage = createMemoryStorage();
    expect(saveSettingsMirror(storage, withDate).ok).toBe(true);
    const loaded = loadSettingsMirror(storage);
    expect(loaded.status).toBe("ok");
    expect(areSettingsEquivalent(loaded.settings, withDate)).toBe(true);
  });
});
