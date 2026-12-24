import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import { describe, expect, it } from "vite-plus/test";
import {
  ACCENT_COLOR_PRESETS,
  applyAppearanceToDocument,
  compositeRgbOver,
  contrastRatioRgb,
  DARK_ACCENT_SOFT_ALPHA,
  DARK_BG_RGB,
  DARK_ERROR_SURFACE_RGB,
  DARK_ON_ACCENT_HEX,
  DARK_SURFACE_HOVER_RGB,
  DARK_SURFACE_RGB,
  DARK_WARNING_SURFACE_RGB,
  DRAWER_ITEM_SIZE_TOKENS,
  formatAppearanceSummary,
  hexToRgb,
  HOME_ITEM_SIZE_TOKENS,
  ICON_SHAPE_RADIUS_TOKENS,
  isHexInputOverlong,
  LIGHT_ACCENT_SOFT_ALPHA,
  LIGHT_BG_RGB,
  LIGHT_ERROR_SURFACE_RGB,
  LIGHT_ON_ACCENT_HEX,
  LIGHT_SURFACE_HOVER_RGB,
  LIGHT_SURFACE_RGB,
  LIGHT_WARNING_SURFACE_RGB,
  MIN_ACCENT_CONTRAST_RATIO,
  MIN_NON_TEXT_CONTRAST_RATIO,
  parseAccentColorInput,
  resolveEffectiveDark,
  resolveThemeAccent,
  rgbToHex,
} from "./appearance";
import {
  createDefaultAppearanceSettings,
  DEFAULT_ACCENT_COLOR,
  parseAndMigrateSettings,
} from "./settings";

function extractIndexHtmlBootScript(): string {
  const html = readFileSync(resolve(process.cwd(), "index.html"), "utf8");
  const match = html.match(/<script>\s*([\s\S]*?)\s*<\/script>/);
  if (!match) {
    throw new Error("Failed to locate inline bootstrap script in index.html");
  }
  return match[1];
}

function runIndexHtmlBootScript(options: {
  mirrorRaw?: string | null;
  webRaw?: string | null;
  nativeBoot?: unknown;
}): {
  themeAttr: string | undefined;
  surfaceAttr: string | undefined;
  colorScheme: string;
  metaContent: string;
} {
  const script = extractIndexHtmlBootScript();
  const dataset: Record<string, string | undefined> = {};
  const style = { colorScheme: "" };
  let metaContent = "light dark";
  const storageMap = new Map<string, string>();
  if (options.mirrorRaw !== undefined && options.mirrorRaw !== null) {
    storageMap.set("vaunch.settings.mirror.v1", options.mirrorRaw);
  }
  if (options.webRaw !== undefined && options.webRaw !== null) {
    storageMap.set("vaunch.settings.v1", options.webRaw);
  }
  const fakeWindow = {
    __VAUNCH_NATIVE_BOOT_APPEARANCE__: options.nativeBoot,
    localStorage: {
      getItem(key: string) {
        return storageMap.has(key) ? (storageMap.get(key) ?? null) : null;
      },
    },
  };
  const fakeDocument = {
    documentElement: {
      dataset,
      style,
    },
    querySelector(selector: string) {
      if (selector === 'meta[name="color-scheme"]') {
        return {
          setAttribute(_attr: string, value: string) {
            metaContent = value;
          },
        };
      }
      return null;
    },
  };
  const runner = new Function("window", "document", script) as (
    win: typeof fakeWindow,
    doc: typeof fakeDocument,
  ) => void;
  runner(fakeWindow, fakeDocument);
  return {
    themeAttr: dataset.theme,
    surfaceAttr: dataset.surface,
    colorScheme: style.colorScheme,
    metaContent,
  };
}

describe("appearance theme resolution, size tokens, HEX validation, and WCAG AA accent contrast", () => {
  it("resolves effective dark mode from system/light/dark preferences", () => {
    expect(resolveEffectiveDark("system", false)).toBe(false);
    expect(resolveEffectiveDark("system", true)).toBe(true);
    expect(resolveEffectiveDark("light", false)).toBe(false);
    expect(resolveEffectiveDark("light", true)).toBe(false);
    expect(resolveEffectiveDark("dark", false)).toBe(true);
    expect(resolveEffectiveDark("dark", true)).toBe(true);
  });

  it("ensures all home and drawer size presets maintain >= 48px touch target and rem typography", () => {
    for (const preset of ["small", "medium", "large"] as const) {
      const home = HOME_ITEM_SIZE_TOKENS[preset];
      const drawer = DRAWER_ITEM_SIZE_TOKENS[preset];

      expect(home.labelSize.endsWith("rem")).toBe(true);
      expect(drawer.labelSize.endsWith("rem")).toBe(true);
      expect(Number.parseInt(home.rowMinHeight, 10)).toBeGreaterThanOrEqual(48);
      expect(Number.parseInt(drawer.rowMinHeight, 10)).toBeGreaterThanOrEqual(48);
    }

    expect(HOME_ITEM_SIZE_TOKENS.small).toEqual({
      labelSize: "1.125rem",
      iconSize: "20px",
      rowMinHeight: "48px",
    });
    expect(HOME_ITEM_SIZE_TOKENS.medium).toEqual({
      labelSize: "1.375rem",
      iconSize: "24px",
      rowMinHeight: "56px",
    });
    expect(HOME_ITEM_SIZE_TOKENS.large).toEqual({
      labelSize: "1.625rem",
      iconSize: "28px",
      rowMinHeight: "64px",
    });

    expect(DRAWER_ITEM_SIZE_TOKENS.small).toEqual({
      labelSize: "0.875rem",
      iconSize: "18px",
      rowMinHeight: "48px",
    });
    expect(DRAWER_ITEM_SIZE_TOKENS.medium).toEqual({
      labelSize: "1rem",
      iconSize: "22px",
      rowMinHeight: "52px",
    });
    expect(DRAWER_ITEM_SIZE_TOKENS.large).toEqual({
      labelSize: "1.125rem",
      iconSize: "26px",
      rowMinHeight: "60px",
    });
  });

  it("validates and normalizes HEX color inputs while rejecting 8-digit HEX and other invalid strings", () => {
    expect(parseAccentColorInput("#42b883")).toEqual({
      ok: true,
      normalizedHex: "#42B883",
      error: null,
    });
    expect(parseAccentColorInput("  3b82f6  ")).toEqual({
      ok: true,
      normalizedHex: "#3B82F6",
      error: null,
    });
    expect(parseAccentColorInput("  #3b82f6  ")).toEqual({
      ok: true,
      normalizedHex: "#3B82F6",
      error: null,
    });

    // 8-digit HEX must be rejected explicitly (never silently truncated)
    for (const eightDigit of ["#42B883FF", "42B883FF", "#12345678", "  #00ff0080  "]) {
      const result = parseAccentColorInput(eightDigit);
      expect(result.ok).toBe(false);
      expect(result.normalizedHex).toBeNull();
      expect(result.error).toContain("8 桁");
      expect(isHexInputOverlong(eightDigit)).toBe(true);
    }

    expect(isHexInputOverlong("#42B883")).toBe(false);
    expect(isHexInputOverlong("  #42B883  ")).toBe(false);
    expect(isHexInputOverlong("42B883")).toBe(false);
    expect(isHexInputOverlong("#42B")).toBe(false);
    expect(isHexInputOverlong("")).toBe(false);
    expect(isHexInputOverlong("#42B883F")).toBe(true);
    expect(isHexInputOverlong("42B8839")).toBe(true);

    for (const invalid of [
      "",
      "   ",
      "#123",
      "#1234",
      "#12345678",
      "#GGGGGG",
      "blue",
      "#42B88",
      "42B8839",
      "##42B883",
    ]) {
      const result = parseAccentColorInput(invalid);
      expect(result.ok).toBe(false);
      expect(result.normalizedHex).toBeNull();
      expect(result.error).toBeTruthy();
    }
  });

  it("ensures >= 4.5:1 on bg, surface, banners, pressed composites, and onAccent, plus >= 3:1 on non-text UI across presets, white, black, midtones, and high-saturation colors", () => {
    const testColors = [
      ...ACCENT_COLOR_PRESETS.map((p) => p.hex),
      // White & black
      "#FFFFFF",
      "#000000",
      // Midtones
      "#808080",
      "#777777",
      "#999999",
      "#6B7280",
      "#A1A1AA",
      // High-saturation primaries & accents
      "#FF0000",
      "#00FF00",
      "#0000FF",
      "#FFFF00",
      "#00FFFF",
      "#FF00FF",
      "#FF6B00",
      "#A3E635",
      "#EC4899",
      "#1E3A8A",
      "#FEF08A",
    ];

    const lightTextSurfaces = [
      LIGHT_BG_RGB,
      LIGHT_SURFACE_RGB,
      LIGHT_ERROR_SURFACE_RGB,
      LIGHT_WARNING_SURFACE_RGB,
    ];
    const darkTextSurfaces = [
      DARK_BG_RGB,
      DARK_SURFACE_RGB,
      DARK_ERROR_SURFACE_RGB,
      DARK_WARNING_SURFACE_RGB,
    ];

    for (const hex of testColors) {
      const light = resolveThemeAccent(hex, false);
      const lightRgb = hexToRgb(light.appliedHex)!;
      expect(rgbToHex(lightRgb)).toBe(light.appliedHex);
      expect(light.sourceHex).toBe(hex);
      expect(light.minTextContrast).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(light.minNonTextContrast).toBeGreaterThanOrEqual(MIN_NON_TEXT_CONTRAST_RATIO);
      expect(light.contrastWithBg).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(light.contrastWithSurface).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(light.contrastWithOnAccent).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      for (const surface of lightTextSurfaces) {
        expect(contrastRatioRgb(lightRgb, surface)).toBeGreaterThanOrEqual(
          MIN_ACCENT_CONTRAST_RATIO,
        );
        const pressed = compositeRgbOver(lightRgb, LIGHT_ACCENT_SOFT_ALPHA, surface);
        expect(contrastRatioRgb(lightRgb, pressed)).toBeGreaterThanOrEqual(
          MIN_ACCENT_CONTRAST_RATIO,
        );
      }
      expect(contrastRatioRgb(lightRgb, LIGHT_SURFACE_HOVER_RGB)).toBeGreaterThanOrEqual(
        MIN_NON_TEXT_CONTRAST_RATIO,
      );
      expect(light.onAccentHex).toBe(LIGHT_ON_ACCENT_HEX);
      expect(light.softRgba.startsWith("rgba(")).toBe(true);

      const dark = resolveThemeAccent(hex, true);
      const darkRgb = hexToRgb(dark.appliedHex)!;
      expect(rgbToHex(darkRgb)).toBe(dark.appliedHex);
      expect(dark.sourceHex).toBe(hex);
      expect(dark.minTextContrast).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(dark.minNonTextContrast).toBeGreaterThanOrEqual(MIN_NON_TEXT_CONTRAST_RATIO);
      expect(dark.contrastWithBg).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(dark.contrastWithSurface).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(dark.contrastWithOnAccent).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      for (const surface of darkTextSurfaces) {
        expect(contrastRatioRgb(darkRgb, surface)).toBeGreaterThanOrEqual(
          MIN_ACCENT_CONTRAST_RATIO,
        );
        const pressed = compositeRgbOver(darkRgb, DARK_ACCENT_SOFT_ALPHA, surface);
        expect(contrastRatioRgb(darkRgb, pressed)).toBeGreaterThanOrEqual(
          MIN_ACCENT_CONTRAST_RATIO,
        );
      }
      expect(contrastRatioRgb(darkRgb, DARK_SURFACE_HOVER_RGB)).toBeGreaterThanOrEqual(
        MIN_NON_TEXT_CONTRAST_RATIO,
      );
      expect(dark.onAccentHex).toBe(DARK_ON_ACCENT_HEX);
      expect(dark.softRgba.startsWith("rgba(")).toBe(true);
    }
  });

  it("matches exact golden adjusted colors shared with Android SystemUiCoreTest", () => {
    // Keep this golden table strictly identical to SystemUiCoreTest.resolveAccentPalette_matchesTypeScriptGoldenTable
    const golden: ReadonlyArray<{ source: string; light: string; dark: string }> = [
      { source: "#42B883", light: "#276D4E", dark: "#42B883" },
      { source: "#0D9488", light: "#0A6C64", dark: "#10B3A4" },
      { source: "#3B82F6", light: "#0A57D6", dark: "#6EA3F8" },
      { source: "#6366F1", light: "#4346EE", dark: "#999AF6" },
      { source: "#8B5CF6", light: "#6B2FF4", dark: "#B192F9" },
      { source: "#E11D48", light: "#BA183C", dark: "#EF839A" },
      { source: "#D97706", light: "#925004", dark: "#F58707" },
      { source: "#64748B", light: "#556276", dark: "#9AA5B6" },
      { source: "#FFFFFF", light: "#616161", dark: "#FFFFFF" },
      { source: "#000000", light: "#000000", dark: "#A4A4A4" },
      { source: "#808080", light: "#616161", dark: "#A4A4A4" },
      { source: "#FF0000", light: "#BF0000", dark: "#FF7A7A" },
      { source: "#00FF00", light: "#007000", dark: "#00FF00" },
      { source: "#0000FF", light: "#0000FF", dark: "#9999FF" },
      { source: "#FFFF00", light: "#646400", dark: "#FFFF00" },
    ];

    for (const row of golden) {
      expect(resolveThemeAccent(row.source, false).appliedHex).toBe(row.light);
      expect(resolveThemeAccent(row.source, true).appliedHex).toBe(row.dark);
    }
  });

  it("keeps colors unadjusted when they already meet all surface/pressed thresholds, and adjusts default #42B883 only in light mode", () => {
    const defaultLight = resolveThemeAccent(DEFAULT_ACCENT_COLOR, false);
    expect(defaultLight.adjusted).toBe(true);
    expect(defaultLight.appliedHex).toBe("#276D4E");
    expect(defaultLight.minTextContrast).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);

    const defaultDark = resolveThemeAccent(DEFAULT_ACCENT_COLOR, true);
    expect(defaultDark.adjusted).toBe(false);
    expect(defaultDark.appliedHex).toBe(DEFAULT_ACCENT_COLOR);

    // すでにライトで全サーフェス・押下合成 4.5:1 以上を満たす深緑は補正しない
    const alreadyDarkGreen = resolveThemeAccent("#276D4E", false);
    expect(alreadyDarkGreen.adjusted).toBe(false);
    expect(alreadyDarkGreen.appliedHex).toBe("#276D4E");

    // すでにダークで全サーフェス・押下合成 4.5:1 以上を満たす明るい青は補正しない
    const alreadyBrightBlue = resolveThemeAccent("#60A5FA", true);
    expect(alreadyBrightBlue.adjusted).toBe(false);
    expect(alreadyBrightBlue.appliedHex).toBe("#60A5FA");

    // 不正値フォールバック
    const invalidFallback = resolveThemeAccent("not-a-color", true);
    expect(invalidFallback.sourceHex).toBe(DEFAULT_ACCENT_COLOR);
    expect(invalidFallback.appliedHex).toBe(DEFAULT_ACCENT_COLOR);
  });

  it("executes index.html bootstrap script with strict schema parity and native boot override over missing/corrupt/stale mirror", () => {
    // 1. Native boot appearance overrides missing, corrupt, or conflicting localStorage mirror
    expect(
      runIndexHtmlBootScript({
        nativeBoot: { theme: "dark", accentColor: "#3B82F6", surface: "wallpaper" },
        mirrorRaw: null,
      }),
    ).toEqual({
      themeAttr: "dark",
      surfaceAttr: "wallpaper",
      colorScheme: "dark",
      metaContent: "dark",
    });

    expect(
      runIndexHtmlBootScript({
        nativeBoot: { theme: "light", accentColor: null, surface: "solid" },
        mirrorRaw: "{corrupt",
      }),
    ).toEqual({
      themeAttr: "light",
      surfaceAttr: undefined,
      colorScheme: "light",
      metaContent: "light",
    });

    expect(
      runIndexHtmlBootScript({
        nativeBoot: { theme: "system", accentColor: null },
        mirrorRaw: JSON.stringify({ schemaVersion: 3, appearance: { theme: "dark" } }),
      }),
    ).toEqual({
      themeAttr: undefined,
      surfaceAttr: undefined,
      colorScheme: "",
      metaContent: "light dark",
    });

    // 2. Without native boot object, schema rules match settings.ts exactly (v2 and v3 accepted, v1 & v4+ default)
    const schemaCases: Array<{ raw: string | null; expectedTheme: string | undefined }> = [
      { raw: null, expectedTheme: undefined },
      { raw: "   ", expectedTheme: undefined },
      { raw: "{broken", expectedTheme: undefined },
      { raw: "[]", expectedTheme: undefined },
      // v1 must ignore any bogus appearance field just like settings.ts and SystemUiCore.kt
      {
        raw: JSON.stringify({
          schemaVersion: 1,
          home: { favorites: [], favoritesAlign: "bottom" },
          appearance: { theme: "dark" },
        }),
        expectedTheme: undefined,
      },
      // v2 valid
      {
        raw: JSON.stringify({
          schemaVersion: 2,
          home: { favorites: [], favoritesAlign: "bottom" },
          appearance: { theme: "dark" },
        }),
        expectedTheme: "dark",
      },
      {
        raw: JSON.stringify({
          schemaVersion: 2,
          home: { favorites: [], favoritesAlign: "bottom" },
          appearance: { theme: "light" },
        }),
        expectedTheme: "light",
      },
      {
        raw: JSON.stringify({
          schemaVersion: 2,
          home: { favorites: [], favoritesAlign: "bottom" },
          appearance: { theme: "system" },
        }),
        expectedTheme: undefined,
      },
      // v3 valid
      {
        raw: JSON.stringify({
          schemaVersion: 3,
          home: { favorites: [], favoritesAlign: "bottom" },
          appearance: { theme: "dark" },
          background: { mode: "wallpaper" },
        }),
        expectedTheme: "dark",
      },
      // v2/v3 invalid casing / array appearance
      {
        raw: JSON.stringify({ schemaVersion: 2, appearance: { theme: "DARK" } }),
        expectedTheme: undefined,
      },
      {
        raw: JSON.stringify({ schemaVersion: 3, appearance: ["dark"] }),
        expectedTheme: undefined,
      },
      // v4 valid
      {
        raw: JSON.stringify({
          schemaVersion: 4,
          home: {
            favorites: [],
            favoritesAlign: "bottom",
            clockLaunchTarget: { mode: "auto" },
            dateLaunchTarget: { mode: "disabled" },
          },
          appearance: { theme: "dark" },
          background: { mode: "solid" },
        }),
        expectedTheme: "dark",
      },
      // Float schemaVersion or future v5 -> system default
      {
        raw: JSON.stringify({ schemaVersion: 2.5, appearance: { theme: "dark" } }),
        expectedTheme: undefined,
      },
      {
        raw: JSON.stringify({ schemaVersion: 5, appearance: { theme: "dark" } }),
        expectedTheme: undefined,
      },
    ];

    for (const c of schemaCases) {
      const bootResult = runIndexHtmlBootScript({ mirrorRaw: c.raw });
      const tsParsed = parseAndMigrateSettings(c.raw);
      const expectedFromTs =
        tsParsed.settings.appearance.theme === "system"
          ? undefined
          : tsParsed.settings.appearance.theme;
      expect(bootResult.themeAttr).toBe(c.expectedTheme);
      expect(bootResult.themeAttr).toBe(expectedFromTs);
      // LocalStorage fallback must never activate wallpaper surface on non-Android/legacy fallback
      expect(bootResult.surfaceAttr).toBeUndefined();
    }

    // 3. Empty mirror key does not fall through to web key; null mirror key falls through for Web mode
    expect(
      runIndexHtmlBootScript({
        mirrorRaw: "",
        webRaw: JSON.stringify({ schemaVersion: 3, appearance: { theme: "dark" } }),
      }).themeAttr,
    ).toBeUndefined();

    expect(
      runIndexHtmlBootScript({
        mirrorRaw: null,
        webRaw: JSON.stringify({ schemaVersion: 3, appearance: { theme: "dark" } }),
      }).themeAttr,
    ).toBe("dark");
  });

  it("applies CSS variables, theme dataset, icon shape radius, and color-scheme meta to document", () => {
    const props = new Map<string, string>();
    const dataset: Record<string, string | undefined> = {};
    const style = {
      colorScheme: "",
      setProperty(name: string, value: string) {
        props.set(name, value);
      },
    };
    let metaContent = "light dark";
    const fakeDoc = {
      documentElement: {
        dataset,
        style,
      },
      querySelector(selector: string) {
        if (selector === 'meta[name="color-scheme"]') {
          return {
            setAttribute(_attr: string, value: string) {
              metaContent = value;
            },
          };
        }
        return null;
      },
    } as unknown as Document;

    const custom = {
      theme: "dark" as const,
      homeItemSize: "large" as const,
      drawerItemSize: "small" as const,
      iconShape: "circle" as const,
      accentColor: "#3B82F6",
    };

    const applied = applyAppearanceToDocument(fakeDoc, custom, false);
    expect(applied.effectiveDark).toBe(true);
    expect(dataset.theme).toBe("dark");
    expect(style.colorScheme).toBe("dark");
    expect(metaContent).toBe("dark");
    expect(dataset.homeSize).toBe("large");
    expect(dataset.drawerSize).toBe("small");
    expect(dataset.iconShape).toBe("circle");
    expect(props.get("--home-label-size")).toBe("1.625rem");
    expect(props.get("--icon-size-home")).toBe("28px");
    expect(props.get("--home-row-min-height")).toBe("64px");
    expect(props.get("--drawer-label-size")).toBe("0.875rem");
    expect(props.get("--icon-size-drawer")).toBe("18px");
    expect(props.get("--drawer-row-min-height")).toBe("48px");
    expect(props.get("--icon-radius-sm")).toBe(ICON_SHAPE_RADIUS_TOKENS.circle.sm);
    expect(props.get("--accent")).toBe(applied.accent.appliedHex);
    expect(props.get("--accent-text")).toBe(DARK_ON_ACCENT_HEX);

    // システム連動へ戻すと data-theme を削除し color-scheme を light dark へ戻す
    const backToSystem = applyAppearanceToDocument(
      fakeDoc,
      createDefaultAppearanceSettings(),
      false,
    );
    expect(backToSystem.effectiveDark).toBe(false);
    expect(dataset.theme).toBeUndefined();
    expect(style.colorScheme).toBe("light dark");
    expect(metaContent).toBe("light dark");
    expect(props.get("--icon-radius-sm")).toBe(ICON_SHAPE_RADIUS_TOKENS.system.sm);
  });

  it("formats appearance summary text concisely", () => {
    expect(formatAppearanceSummary(createDefaultAppearanceSettings())).toBe(
      "システム連動・ホーム中 / 一覧中・端末標準",
    );
    expect(
      formatAppearanceSummary({
        theme: "dark",
        homeItemSize: "large",
        drawerItemSize: "small",
        iconShape: "circle",
        accentColor: "#3B82F6",
      }),
    ).toBe("ダーク・ホーム大 / 一覧小・円形");
  });
});
