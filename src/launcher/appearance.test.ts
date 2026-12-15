import { describe, expect, it } from "vite-plus/test";
import {
  ACCENT_COLOR_PRESETS,
  applyAppearanceToDocument,
  contrastRatioRgb,
  DARK_BG_RGB,
  DARK_ON_ACCENT_HEX,
  DARK_SURFACE_RGB,
  DRAWER_ITEM_SIZE_TOKENS,
  formatAppearanceSummary,
  hexToRgb,
  HOME_ITEM_SIZE_TOKENS,
  ICON_SHAPE_RADIUS_TOKENS,
  LIGHT_BG_RGB,
  LIGHT_ON_ACCENT_HEX,
  LIGHT_SURFACE_RGB,
  MIN_ACCENT_CONTRAST_RATIO,
  parseAccentColorInput,
  resolveEffectiveDark,
  resolveThemeAccent,
  rgbToHex,
} from "./appearance";
import { createDefaultAppearanceSettings, DEFAULT_ACCENT_COLOR } from "./settings";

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

  it("validates and normalizes HEX color inputs while rejecting invalid strings", () => {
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

    for (const invalid of [
      "",
      "   ",
      "#123",
      "#12345678",
      "#GGGGGG",
      "blue",
      "#42B88",
      "42B8839",
    ]) {
      const result = parseAccentColorInput(invalid);
      expect(result.ok).toBe(false);
      expect(result.normalizedHex).toBeNull();
      expect(result.error).toBeTruthy();
    }
  });

  it("auto-adjusts all presets and extreme colors to satisfy WCAG AA (>= 4.5:1) in both light and dark themes", () => {
    const testColors = [
      ...ACCENT_COLOR_PRESETS.map((p) => p.hex),
      "#FFFFFF",
      "#000000",
      "#FFFF00",
      "#00FFFF",
      "#FF00FF",
      "#FF0000",
      "#00FF00",
      "#0000FF",
      "#808080",
      "#1E3A8A",
      "#FEF08A",
    ];

    for (const hex of testColors) {
      const light = resolveThemeAccent(hex, false);
      const lightRgb = hexToRgb(light.appliedHex)!;
      expect(rgbToHex(lightRgb)).toBe(light.appliedHex);
      expect(light.sourceHex).toBe(hex);
      expect(light.contrastWithBg).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(light.contrastWithSurface).toBeGreaterThanOrEqual(3.0);
      expect(light.contrastWithOnAccent).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(contrastRatioRgb(lightRgb, LIGHT_BG_RGB)).toBeGreaterThanOrEqual(
        MIN_ACCENT_CONTRAST_RATIO,
      );
      expect(contrastRatioRgb(lightRgb, LIGHT_SURFACE_RGB)).toBeGreaterThanOrEqual(3.0);
      expect(light.onAccentHex).toBe(LIGHT_ON_ACCENT_HEX);
      expect(light.softRgba.startsWith("rgba(")).toBe(true);

      const dark = resolveThemeAccent(hex, true);
      const darkRgb = hexToRgb(dark.appliedHex)!;
      expect(rgbToHex(darkRgb)).toBe(dark.appliedHex);
      expect(dark.sourceHex).toBe(hex);
      expect(dark.contrastWithBg).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(dark.contrastWithSurface).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(dark.contrastWithOnAccent).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);
      expect(contrastRatioRgb(darkRgb, DARK_BG_RGB)).toBeGreaterThanOrEqual(
        MIN_ACCENT_CONTRAST_RATIO,
      );
      expect(contrastRatioRgb(darkRgb, DARK_SURFACE_RGB)).toBeGreaterThanOrEqual(
        MIN_ACCENT_CONTRAST_RATIO,
      );
      expect(dark.onAccentHex).toBe(DARK_ON_ACCENT_HEX);
      expect(dark.softRgba.startsWith("rgba(")).toBe(true);
    }
  });

  it("keeps colors unadjusted when they already meet contrast thresholds, and adjusts default #42B883 only in light mode", () => {
    const defaultLight = resolveThemeAccent(DEFAULT_ACCENT_COLOR, false);
    expect(defaultLight.adjusted).toBe(true);
    expect(defaultLight.contrastWithBg).toBeGreaterThanOrEqual(MIN_ACCENT_CONTRAST_RATIO);

    const defaultDark = resolveThemeAccent(DEFAULT_ACCENT_COLOR, true);
    expect(defaultDark.adjusted).toBe(false);
    expect(defaultDark.appliedHex).toBe(DEFAULT_ACCENT_COLOR);

    // すでにライトで 4.5:1 以上を満たす深緑は補正しない
    const alreadyDarkGreen = resolveThemeAccent("#237F60", false);
    expect(alreadyDarkGreen.adjusted).toBe(false);
    expect(alreadyDarkGreen.appliedHex).toBe("#237F60");

    // すでにダークで 4.5:1 以上を満たす明るい青は補正しない
    const alreadyBrightBlue = resolveThemeAccent("#60A5FA", true);
    expect(alreadyBrightBlue.adjusted).toBe(false);
    expect(alreadyBrightBlue.appliedHex).toBe("#60A5FA");

    // 不正値フォールバック
    const invalidFallback = resolveThemeAccent("not-a-color", true);
    expect(invalidFallback.sourceHex).toBe(DEFAULT_ACCENT_COLOR);
    expect(invalidFallback.appliedHex).toBe(DEFAULT_ACCENT_COLOR);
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
