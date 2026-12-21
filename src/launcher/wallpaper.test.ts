import { describe, expect, it, vi } from "vite-plus/test";
import type { WallpaperStateSnapshot } from "../plugins/launcher";
import { createDefaultBackgroundSettings } from "./settings";
import {
  clampOverlayOpacity,
  computeWallpaperTextContrast,
  createInitialWallpaperState,
  createWallpaperDraft,
  didNativeFallbackToSolidWallpaper,
  DRAWER_CLOSE_SETTLE_TIMEOUT_MS,
  DRAWER_OPEN_SETTLE_TIMEOUT_MS,
  DrawerSurfaceTransitionController,
  formatBackgroundSummary,
  formatWallpaperDiagnosticStatus,
  formatWallpaperOverlaySummary,
  formatWallpaperPreviewFallbackMessage,
  isWallpaperDraftDirty,
  resolveAutoWallpaperOverlayOpacity,
  resolveEffectiveWallpaperTextColor,
  resolveNativeSurfacePlan,
  resolveWallpaperVisual,
  UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY,
  UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY,
  WallpaperPreviewSessionController,
  WallpaperStateGuard,
  type DrawerSurfacePhase,
  type NativeSurfacePlanInput,
} from "./wallpaper";

function makeSnapshot(overrides: Partial<WallpaperStateSnapshot> = {}): WallpaperStateSnapshot {
  return {
    supported: true,
    unavailableReason: null,
    wallpaperKind: "static",
    canOpenWallpaperPicker: true,
    setWallpaperAllowed: true,
    touchEventsControlSupported: true,
    colorSource: "hints",
    supportsDarkText: false,
    primaryLuminance: 0.2,
    luminanceSpread: 0.1,
    seq: 1,
    ...overrides,
  };
}

function makePlanInput(overrides: Partial<NativeSurfacePlanInput> = {}): NativeSurfacePlanInput {
  return {
    androidPlatform: true,
    activeLayer: "home",
    drawerOpen: false,
    drawerPhase: "closed",
    actionSheetOrigin: "home",
    effectiveDark: false,
    theme: "system",
    accentColor: "#42B883",
    background: {
      ...createDefaultBackgroundSettings(),
      mode: "wallpaper",
    },
    wallpaperState: makeSnapshot(),
    runtimeWallpaperFailed: false,
    previewDraft: null,
    previewDockCoversNavBar: true,
    ...overrides,
  };
}

describe("wallpaper visual resolution, auto overlay, and WCAG AA contrast", () => {
  it("resolves auto, white, and black text colors with safe fallback when color info is unavailable", () => {
    expect(resolveEffectiveWallpaperTextColor("auto", { supportsDarkText: true })).toEqual({
      effectiveTextColor: "black",
      autoFallbackUsed: false,
    });
    expect(resolveEffectiveWallpaperTextColor("auto", { supportsDarkText: false })).toEqual({
      effectiveTextColor: "white",
      autoFallbackUsed: false,
    });
    expect(resolveEffectiveWallpaperTextColor("auto", { supportsDarkText: null })).toEqual({
      effectiveTextColor: "white",
      autoFallbackUsed: true,
    });
    expect(resolveEffectiveWallpaperTextColor("white", { supportsDarkText: true })).toEqual({
      effectiveTextColor: "white",
      autoFallbackUsed: false,
    });
    expect(resolveEffectiveWallpaperTextColor("black", { supportsDarkText: false })).toEqual({
      effectiveTextColor: "black",
      autoFallbackUsed: false,
    });
  });

  it("matches exact golden auto overlay table shared with Android WallpaperCoreTest", () => {
    // Keep this table strictly identical to WallpaperCoreTest.resolveAutoOverlayOpacity_matchesTypeScriptGoldenTable
    const golden: ReadonlyArray<{
      effectiveTextColor: "white" | "black";
      colorSource: "hints" | "palette" | "unavailable";
      supportsDarkText: boolean | null;
      primaryLuminance: number | null;
      luminanceSpread: number | null;
      expected: number;
    }> = [
      // Unavailable color info fallback
      {
        effectiveTextColor: "white",
        colorSource: "unavailable",
        supportsDarkText: null,
        primaryLuminance: null,
        luminanceSpread: null,
        expected: 54,
      },
      {
        effectiveTextColor: "black",
        colorSource: "unavailable",
        supportsDarkText: null,
        primaryLuminance: null,
        luminanceSpread: null,
        expected: 56,
      },
      // White text across luminance bands
      {
        effectiveTextColor: "white",
        colorSource: "hints",
        supportsDarkText: false,
        primaryLuminance: 0.05,
        luminanceSpread: 0.05,
        expected: 16,
      },
      {
        effectiveTextColor: "white",
        colorSource: "hints",
        supportsDarkText: false,
        primaryLuminance: 0.25,
        luminanceSpread: 0.1,
        expected: 28,
      },
      {
        effectiveTextColor: "white",
        colorSource: "hints",
        supportsDarkText: false,
        primaryLuminance: 0.55,
        luminanceSpread: 0.1,
        expected: 46,
      },
      {
        effectiveTextColor: "white",
        colorSource: "hints",
        supportsDarkText: true,
        primaryLuminance: 0.85,
        luminanceSpread: 0.1,
        expected: 54,
      },
      // White text with high spread (>= 0.35) gets +8% capped at 56%
      {
        effectiveTextColor: "white",
        colorSource: "palette",
        supportsDarkText: false,
        primaryLuminance: 0.08,
        luminanceSpread: 0.4,
        expected: 24,
      },
      {
        effectiveTextColor: "white",
        colorSource: "palette",
        supportsDarkText: true,
        primaryLuminance: 0.85,
        luminanceSpread: 0.6,
        expected: 56,
      },
      // Black text across luminance bands
      {
        effectiveTextColor: "black",
        colorSource: "hints",
        supportsDarkText: true,
        primaryLuminance: 0.9,
        luminanceSpread: 0.05,
        expected: 18,
      },
      {
        effectiveTextColor: "black",
        colorSource: "hints",
        supportsDarkText: true,
        primaryLuminance: 0.6,
        luminanceSpread: 0.1,
        expected: 32,
      },
      {
        effectiveTextColor: "black",
        colorSource: "hints",
        supportsDarkText: false,
        primaryLuminance: 0.3,
        luminanceSpread: 0.1,
        expected: 52,
      },
      {
        effectiveTextColor: "black",
        colorSource: "hints",
        supportsDarkText: false,
        primaryLuminance: 0.05,
        luminanceSpread: 0.1,
        expected: 58,
      },
      // Black text with high spread (>= 0.35) gets +8% capped at 62%
      {
        effectiveTextColor: "black",
        colorSource: "palette",
        supportsDarkText: true,
        primaryLuminance: 0.85,
        luminanceSpread: 0.5,
        expected: 26,
      },
      {
        effectiveTextColor: "black",
        colorSource: "palette",
        supportsDarkText: false,
        primaryLuminance: 0.05,
        luminanceSpread: 0.5,
        expected: 62,
      },
    ];

    for (const row of golden) {
      expect(
        resolveAutoWallpaperOverlayOpacity(row.effectiveTextColor, {
          colorSource: row.colorSource,
          supportsDarkText: row.supportsDarkText,
          primaryLuminance: row.primaryLuminance,
          luminanceSpread: row.luminanceSpread,
        }),
      ).toBe(row.expected);
    }
  });

  it("ensures WCAG 2.1 AA (>= 4.5:1) contrast on worst-case white and black wallpapers when color info is unavailable", () => {
    const unavailableSnapshot = createInitialWallpaperState(true, true);

    const whiteAuto = resolveWallpaperVisual(
      {
        wallpaperTextColor: "auto",
        wallpaperOverlayMode: "auto",
        wallpaperOverlayOpacity: 30,
      },
      unavailableSnapshot,
    );
    expect(whiteAuto.effectiveTextColor).toBe("white");
    expect(whiteAuto.overlayColor).toBe("black");
    expect(whiteAuto.overlayOpacityPercent).toBe(UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY);
    expect(whiteAuto.useTextShadow).toBe(true);
    // Worst-case pure white (#FFFFFF) wallpaper under white text + black 54% overlay
    expect(
      computeWallpaperTextContrast(whiteAuto, { r: 255, g: 255, b: 255 }),
    ).toBeGreaterThanOrEqual(4.5);

    const blackManualTextAutoOverlay = resolveWallpaperVisual(
      {
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "auto",
        wallpaperOverlayOpacity: 30,
      },
      unavailableSnapshot,
    );
    expect(blackManualTextAutoOverlay.effectiveTextColor).toBe("black");
    expect(blackManualTextAutoOverlay.overlayColor).toBe("white");
    expect(blackManualTextAutoOverlay.overlayOpacityPercent).toBe(
      UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY,
    );
    // Worst-case pure black (#000000) wallpaper under black text + white 56% overlay
    expect(
      computeWallpaperTextContrast(blackManualTextAutoOverlay, { r: 0, g: 0, b: 0 }),
    ).toBeGreaterThanOrEqual(4.5);

    // Worst-case forced white text on bright wallpaper with auto overlay
    const brightSnapshot = makeSnapshot({
      colorSource: "hints",
      supportsDarkText: true,
      primaryLuminance: 0.98,
      luminanceSpread: 0.02,
    });
    const forcedWhiteOnBright = resolveWallpaperVisual(
      {
        wallpaperTextColor: "white",
        wallpaperOverlayMode: "auto",
        wallpaperOverlayOpacity: 0,
      },
      brightSnapshot,
    );
    expect(
      computeWallpaperTextContrast(forcedWhiteOnBright, { r: 255, g: 255, b: 255 }),
    ).toBeGreaterThanOrEqual(4.5);

    // Worst-case forced black text on dark wallpaper with auto overlay
    const darkSnapshot = makeSnapshot({
      colorSource: "hints",
      supportsDarkText: false,
      primaryLuminance: 0.02,
      luminanceSpread: 0.02,
    });
    const forcedBlackOnDark = resolveWallpaperVisual(
      {
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "auto",
        wallpaperOverlayOpacity: 0,
      },
      darkSnapshot,
    );
    expect(
      computeWallpaperTextContrast(forcedBlackOnDark, { r: 0, g: 0, b: 0 }),
    ).toBeGreaterThanOrEqual(4.5);
  });

  it("respects manual overlay opacity 0..100% strictly and disables text shadow at >= 85%", () => {
    const snap = makeSnapshot();

    const zero = resolveWallpaperVisual(
      { wallpaperTextColor: "white", wallpaperOverlayMode: "manual", wallpaperOverlayOpacity: 0 },
      snap,
    );
    expect(zero.overlayOpacityPercent).toBe(0);
    expect(zero.overlayCssColor).toBe("rgba(0, 0, 0, 0)");
    expect(zero.useTextShadow).toBe(true);

    const opaque = resolveWallpaperVisual(
      { wallpaperTextColor: "black", wallpaperOverlayMode: "manual", wallpaperOverlayOpacity: 100 },
      snap,
    );
    expect(opaque.overlayOpacityPercent).toBe(100);
    expect(opaque.overlayCssColor).toBe("rgba(255, 255, 255, 1)");
    expect(opaque.useTextShadow).toBe(false);

    expect(clampOverlayOpacity(-10)).toBe(0);
    expect(clampOverlayOpacity(120)).toBe(100);
    expect(clampOverlayOpacity(Number.NaN)).toBe(0);
  });
});

describe("resolveNativeSurfacePlan (screen matrix, API 24-33 privacy vs API 34+, theme independence)", () => {
  it("keeps Home wallpaper visible with wallpaper-matched system bars and leaves #9 theme/accent untouched", () => {
    const plan = resolveNativeSurfacePlan(
      makePlanInput({
        effectiveDark: false, // Light theme in #9
        theme: "light",
        accentColor: "#3B82F6",
        wallpaperState: makeSnapshot({ supportsDarkText: false, primaryLuminance: 0.1 }),
      }),
    );

    expect(plan.homeWallpaperVisible).toBe(true);
    expect(plan.documentSurface).toBe("wallpaper");
    expect(plan.target.theme).toBe("light");
    expect(plan.target.accentColor).toBe("#3B82F6");
    expect(plan.target.surfaceMode).toBe("wallpaper");
    expect(plan.target.showWallpaperFlag).toBe(true);
    expect(plan.target.windowFormatTranslucent).toBe(true);
    // Even in light theme, dark wallpaper needs white text -> light (white) status & nav icons
    expect(plan.target.lightStatusBarIcons).toBe(false);
    expect(plan.target.lightNavigationBarIcons).toBe(false);
    expect(plan.target.enforceNavigationBarContrast).toBe(true);
    expect(plan.target.bootBackground).toEqual({
      mode: "wallpaper",
      wallpaperTextColor: "auto",
      wallpaperOverlayMode: "auto",
      wallpaperOverlayOpacity: 30,
    });
  });

  it("separates persistedBackground from preview drafts, unconfirmed saves, and pending/load_failed states", () => {
    const persisted = {
      mode: "wallpaper" as const,
      wallpaperTextColor: "white" as const,
      wallpaperOverlayMode: "manual" as const,
      wallpaperOverlayOpacity: 40,
    };
    const unconfirmedEdit = {
      mode: "wallpaper" as const,
      wallpaperTextColor: "black" as const,
      wallpaperOverlayMode: "manual" as const,
      wallpaperOverlayOpacity: 85,
    };

    // Unconfirmed/failed save + active preview draft MUST NOT leak into target.bootBackground
    const previewPlan = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "wallpaper_preview",
        background: unconfirmedEdit,
        persistedBackground: persisted,
        previewDraft: {
          wallpaperTextColor: "black",
          wallpaperOverlayMode: "manual",
          wallpaperOverlayOpacity: 95,
        },
      }),
    );
    expect(previewPlan.target.bootBackground).toEqual(persisted);

    // Before hydration / on load_failed, persistedBackground is null so native preserves SharedPreferences
    const loadFailedPlan = resolveNativeSurfacePlan(
      makePlanInput({
        background: unconfirmedEdit,
        persistedBackground: null,
      }),
    );
    expect(loadFailedPlan.target.bootBackground).toBeNull();
  });

  it("clears FLAG_SHOW_WALLPAPER on opaque screens on API 24-33 for privacy while keeping it on API 34+", () => {
    const opaqueLayers: Array<Partial<NativeSurfacePlanInput>> = [
      { activeLayer: "drawer", drawerOpen: true, drawerPhase: "open_settled" },
      { activeLayer: "settings" },
      { activeLayer: "settings_subpage" },
      { activeLayer: "metadata" },
      {
        activeLayer: "sheet",
        actionSheetOrigin: "drawer",
        drawerOpen: true,
        drawerPhase: "open_settled",
      },
    ];

    for (const override of opaqueLayers) {
      // API 24-33 (touchEventsControlSupported = false): MUST clear showWallpaperFlag on opaque screens
      const legacy = resolveNativeSurfacePlan(
        makePlanInput({
          ...override,
          effectiveDark: true,
          wallpaperState: makeSnapshot({
            touchEventsControlSupported: false,
            supportsDarkText: true,
          }),
        }),
      );
      expect(legacy.documentSurface).toBe("solid");
      expect(legacy.target.surfaceMode).toBe("solid");
      expect(legacy.target.showWallpaperFlag).toBe(false);
      expect(legacy.target.windowFormatTranslucent).toBe(true);
      // System bars return to #9 dark theme (white icons = light* false)
      expect(legacy.target.lightStatusBarIcons).toBe(false);
      expect(legacy.target.lightNavigationBarIcons).toBe(false);
      expect(legacy.target.enforceNavigationBarContrast).toBe(false);

      // API 34+ (touchEventsControlSupported = true): keeps showWallpaperFlag across transitions
      // while surfaceMode is solid and native sets setWallpaperTouchEventsEnabled(false)
      const modern = resolveNativeSurfacePlan(
        makePlanInput({
          ...override,
          effectiveDark: false,
          wallpaperState: makeSnapshot({
            touchEventsControlSupported: true,
            supportsDarkText: false,
          }),
        }),
      );
      expect(modern.documentSurface).toBe("solid");
      expect(modern.target.surfaceMode).toBe("solid");
      expect(modern.target.showWallpaperFlag).toBe(true);
      expect(modern.target.windowFormatTranslucent).toBe(true);
      // System bars return to #9 light theme (dark icons = light* true)
      expect(modern.target.lightStatusBarIcons).toBe(true);
      expect(modern.target.lightNavigationBarIcons).toBe(true);
    }
  });

  it("keeps wallpaper behind Home-origin ActionSheet with opaque sheet bottom bar contrast", () => {
    // Light theme + bright wallpaper (black text) -> top scrim over bright wallpaper keeps dark icons, bottom opaque light sheet uses dark icons
    const lightBright = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "sheet",
        actionSheetOrigin: "home",
        effectiveDark: false,
        wallpaperState: makeSnapshot({ supportsDarkText: true, primaryLuminance: 0.9 }),
      }),
    );
    expect(lightBright.documentSurface).toBe("wallpaper");
    expect(lightBright.target.surfaceMode).toBe("wallpaper");
    expect(lightBright.target.lightStatusBarIcons).toBe(true);
    expect(lightBright.target.lightNavigationBarIcons).toBe(true);
    expect(lightBright.target.enforceNavigationBarContrast).toBe(false);

    // Light theme + dark wallpaper (white text) -> top scrim over dark wallpaper needs white icons, bottom opaque light sheet needs dark icons
    const lightDarkWp = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "sheet",
        actionSheetOrigin: "home",
        effectiveDark: false,
        wallpaperState: makeSnapshot({ supportsDarkText: false, primaryLuminance: 0.1 }),
      }),
    );
    expect(lightDarkWp.documentSurface).toBe("wallpaper");
    expect(lightDarkWp.target.lightStatusBarIcons).toBe(false);
    expect(lightDarkWp.target.lightNavigationBarIcons).toBe(true);

    // Dark theme + bright wallpaper -> 56% black scrim at top needs white status icons, dark opaque sheet needs white nav icons
    const darkBrightWp = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "sheet",
        actionSheetOrigin: "home",
        effectiveDark: true,
        wallpaperState: makeSnapshot({ supportsDarkText: true, primaryLuminance: 0.9 }),
      }),
    );
    expect(darkBrightWp.target.lightStatusBarIcons).toBe(false);
    expect(darkBrightWp.target.lightNavigationBarIcons).toBe(false);
  });

  it("enables real-wallpaper preview even when saved background mode is solid and adapts nav bar to portrait/landscape dock", () => {
    const portrait = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "wallpaper_preview",
        effectiveDark: true,
        background: { ...createDefaultBackgroundSettings(), mode: "solid" },
        previewDraft: {
          wallpaperTextColor: "black",
          wallpaperOverlayMode: "manual",
          wallpaperOverlayOpacity: 20,
        },
        previewDockCoversNavBar: true,
      }),
    );
    expect(portrait.homeWallpaperVisible).toBe(false);
    expect(portrait.previewWallpaperVisible).toBe(true);
    expect(portrait.documentSurface).toBe("wallpaper");
    expect(portrait.target.surfaceMode).toBe("wallpaper");
    expect(portrait.target.showWallpaperFlag).toBe(true);
    expect(portrait.target.lightStatusBarIcons).toBe(true); // draft black text
    expect(portrait.target.lightNavigationBarIcons).toBe(false); // dark theme opaque dock at bottom
    expect(portrait.target.enforceNavigationBarContrast).toBe(false);
    expect(portrait.target.bootBackground?.mode).toBe("solid");

    const landscape = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "wallpaper_preview",
        effectiveDark: true,
        background: { ...createDefaultBackgroundSettings(), mode: "solid" },
        previewDraft: {
          wallpaperTextColor: "black",
          wallpaperOverlayMode: "manual",
          wallpaperOverlayOpacity: 20,
        },
        previewDockCoversNavBar: false,
      }),
    );
    expect(landscape.target.lightNavigationBarIcons).toBe(true); // follows draft over transparent left column
    expect(landscape.target.enforceNavigationBarContrast).toBe(true);
  });

  it("falls back safely to opaque solid surface on Web, unsupported Android, runtime failure, or native sync failure/timeout without mutating saved settings", () => {
    const webPlan = resolveNativeSurfacePlan(makePlanInput({ androidPlatform: false }));
    expect(webPlan.wallpaperRuntimeAvailable).toBe(false);
    expect(webPlan.effectiveFailureReason).toBe("web_environment");
    expect(webPlan.documentSurface).toBe("solid");
    expect(webPlan.target.surfaceMode).toBe("solid");
    expect(webPlan.target.showWallpaperFlag).toBe(false);
    expect(webPlan.target.windowFormatTranslucent).toBe(false);

    const unsupportedPlan = resolveNativeSurfacePlan(
      makePlanInput({
        wallpaperState: makeSnapshot({ supported: false, unavailableReason: "not_supported" }),
      }),
    );
    expect(unsupportedPlan.documentSurface).toBe("solid");
    expect(unsupportedPlan.effectiveFailureReason).toBe("not_supported");
    expect(unsupportedPlan.target.showWallpaperFlag).toBe(false);

    const runtimeFailedPlan = resolveNativeSurfacePlan(
      makePlanInput({ runtimeWallpaperFailed: true }),
    );
    expect(runtimeFailedPlan.documentSurface).toBe("solid");
    expect(runtimeFailedPlan.effectiveFailureReason).toBe("window_error");
    expect(runtimeFailedPlan.target.showWallpaperFlag).toBe(false);
    expect(runtimeFailedPlan.target.bootBackground?.mode).toBe("wallpaper"); // persisted intent untouched

    // Preview during native sync failure / timeout MUST immediately fall back to opaque solid surface
    const previewSyncTimeout = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "wallpaper_preview",
        effectiveDark: false,
        nativeSyncFailedReason: "native_sync_timeout",
        previewDraft: {
          wallpaperTextColor: "white",
          wallpaperOverlayMode: "manual",
          wallpaperOverlayOpacity: 0,
        },
      }),
    );
    expect(previewSyncTimeout.wallpaperRuntimeAvailable).toBe(false);
    expect(previewSyncTimeout.previewWallpaperVisible).toBe(false);
    expect(previewSyncTimeout.effectiveFailureReason).toBe("native_sync_timeout");
    expect(previewSyncTimeout.documentSurface).toBe("solid");
    expect(previewSyncTimeout.target.surfaceMode).toBe("solid");
    expect(previewSyncTimeout.target.showWallpaperFlag).toBe(false);
    expect(previewSyncTimeout.target.windowFormatTranslucent).toBe(false);
    // Light theme fallback status/nav bars use dark icons (readable over opaque light bg)
    expect(previewSyncTimeout.target.lightStatusBarIcons).toBe(true);
    expect(previewSyncTimeout.target.lightNavigationBarIcons).toBe(true);
    expect(formatWallpaperPreviewFallbackMessage("native_sync_timeout", true)).toContain(
      "タイムアウト",
    );
    expect(formatWallpaperPreviewFallbackMessage("native_sync_failed", true)).toContain("同期");

    expect(
      didNativeFallbackToSolidWallpaper(resolveNativeSurfacePlan(makePlanInput()).target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: false,
        unavailableReason: "window_error",
      }),
    ).toBe(true);

    expect(
      didNativeFallbackToSolidWallpaper(
        resolveNativeSurfacePlan(
          makePlanInput({ background: { ...createDefaultBackgroundSettings(), mode: "solid" } }),
        ).target,
        {
          effectiveSurfaceMode: "solid",
          wallpaperSupported: true,
          unavailableReason: null,
        },
      ),
    ).toBe(false);
  });

  it("keeps wallpaper during drawer slide animation and settles to solid when open_settled", () => {
    const opening = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "drawer",
        drawerOpen: true,
        drawerPhase: "opening",
        effectiveDark: false,
        wallpaperState: makeSnapshot({
          supportsDarkText: false,
          touchEventsControlSupported: false,
        }),
      }),
    );
    expect(opening.documentSurface).toBe("wallpaper");
    expect(opening.target.showWallpaperFlag).toBe(true);
    expect(opening.target.lightStatusBarIcons).toBe(false); // wallpaper visible at top
    expect(opening.target.lightNavigationBarIcons).toBe(true); // light drawer rising from bottom

    const settled = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "drawer",
        drawerOpen: true,
        drawerPhase: "open_settled",
        effectiveDark: false,
        wallpaperState: makeSnapshot({
          supportsDarkText: false,
          touchEventsControlSupported: false,
        }),
      }),
    );
    expect(settled.documentSurface).toBe("solid");
    expect(settled.target.showWallpaperFlag).toBe(false);
    expect(settled.target.lightStatusBarIcons).toBe(true);
  });

  it("distinguishes real native wallpaper fallback from API 34+ opaque screens keeping showWallpaperFlag", () => {
    const api34SettingsPlan = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "settings_subpage",
        wallpaperState: makeSnapshot({ touchEventsControlSupported: true }),
      }),
    );
    expect(api34SettingsPlan.target.surfaceMode).toBe("solid");
    expect(api34SettingsPlan.target.showWallpaperFlag).toBe(true);

    // Expected native success on API 34+ opaque Settings screen MUST NOT trigger runtime fallback
    expect(
      didNativeFallbackToSolidWallpaper(api34SettingsPlan.target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: true,
        unavailableReason: null,
      }),
    ).toBe(false);

    // Real window error while keeping showWallpaperFlag MUST trigger runtime fallback
    expect(
      didNativeFallbackToSolidWallpaper(api34SettingsPlan.target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: false,
        unavailableReason: "window_error",
      }),
    ).toBe(true);

    // Requesting wallpaper surface but receiving solid surface MUST trigger runtime fallback
    const homePlan = resolveNativeSurfacePlan(makePlanInput());
    expect(
      didNativeFallbackToSolidWallpaper(homePlan.target, {
        effectiveSurfaceMode: "wallpaper",
        wallpaperSupported: true,
        unavailableReason: null,
      }),
    ).toBe(false);
    expect(
      didNativeFallbackToSolidWallpaper(homePlan.target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: true,
        unavailableReason: null,
      }),
    ).toBe(true);
    expect(
      didNativeFallbackToSolidWallpaper(homePlan.target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: false,
        unavailableReason: "window_error",
      }),
    ).toBe(true);

    // Pure solid mode request never triggers wallpaper fallback
    const solidPlan = resolveNativeSurfacePlan(
      makePlanInput({
        background: { ...createDefaultBackgroundSettings(), mode: "solid" },
      }),
    );
    expect(
      didNativeFallbackToSolidWallpaper(solidPlan.target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: false,
        unavailableReason: "not_supported",
      }),
    ).toBe(false);
  });
});

describe("DrawerSurfaceTransitionController, WallpaperStateGuard, and draft helpers", () => {
  it("settles reliably via transitionend, safety timer when transitionend never fires, reduced-motion, rapid toggles, and forceSettle", () => {
    vi.useFakeTimers();
    try {
      const phases: DrawerSurfacePhase[] = [];
      const ctrl = new DrawerSurfaceTransitionController({
        onPhaseChange: (p) => phases.push(p),
      });

      // 1. Missing transitionend on open -> safety timer settles to open_settled
      ctrl.onDrawerOpenChanged(true, false);
      expect(ctrl.getPhase()).toBe("opening");
      // Unrelated property transitionend must be ignored
      ctrl.onTransitionEnd("visibility");
      expect(ctrl.getPhase()).toBe("opening");
      vi.advanceTimersByTime(DRAWER_OPEN_SETTLE_TIMEOUT_MS);
      expect(ctrl.getPhase()).toBe("open_settled");

      // 2. Missing transitionend on close -> safety timer settles to closed
      ctrl.onDrawerOpenChanged(false, false);
      expect(ctrl.getPhase()).toBe("closing");
      vi.advanceTimersByTime(DRAWER_CLOSE_SETTLE_TIMEOUT_MS);
      expect(ctrl.getPhase()).toBe("closed");

      // 3. Normal transform transitionend settles immediately
      ctrl.onDrawerOpenChanged(true, false);
      ctrl.onTransitionEnd("transform");
      expect(ctrl.getPhase()).toBe("open_settled");

      // 4. Rapid close -> reopen cancels stale closing timer
      ctrl.onDrawerOpenChanged(false, false);
      expect(ctrl.getPhase()).toBe("closing");
      vi.advanceTimersByTime(100);
      ctrl.onDrawerOpenChanged(true, false);
      expect(ctrl.getPhase()).toBe("opening");
      vi.advanceTimersByTime(160);
      // Old closing timer (240ms) has elapsed; phase must still be opening, never closed
      expect(ctrl.getPhase()).toBe("opening");
      vi.advanceTimersByTime(120);
      expect(ctrl.getPhase()).toBe("open_settled");

      // 5. prefers-reduced-motion settles synchronously with no intermediate phase
      ctrl.onDrawerOpenChanged(false, true);
      expect(ctrl.getPhase()).toBe("closed");
      ctrl.onDrawerOpenChanged(true, true);
      expect(ctrl.getPhase()).toBe("open_settled");

      // 6. forceSettle resolves active opening/closing immediately (e.g. rotation / fold / IME / settings)
      ctrl.onDrawerOpenChanged(false, false);
      expect(ctrl.getPhase()).toBe("closing");
      ctrl.forceSettle();
      expect(ctrl.getPhase()).toBe("closed");

      ctrl.dispose();
    } finally {
      vi.useRealTimers();
    }
  });

  it("rejects out-of-order wallpaper snapshots via monotonic seq guard", () => {
    const guard = new WallpaperStateGuard();
    expect(guard.shouldAccept(makeSnapshot({ seq: 3 }))).toBe(true);
    expect(guard.shouldAccept(makeSnapshot({ seq: 2 }))).toBe(false);
    expect(guard.shouldAccept(makeSnapshot({ seq: 0 }))).toBe(false);
    expect(guard.shouldAccept(makeSnapshot({ seq: 3 }))).toBe(true);
    expect(guard.shouldAccept(makeSnapshot({ seq: 4 }))).toBe(true);
    expect(guard.getLastAcceptedSeq()).toBe(4);
  });

  it("tracks preview draft dirty state and formats UI summaries cleanly", () => {
    const bg = createDefaultBackgroundSettings();
    const draft = createWallpaperDraft(bg);
    expect(isWallpaperDraftDirty(draft, bg)).toBe(false);
    expect(isWallpaperDraftDirty({ ...draft, wallpaperOverlayOpacity: 50 }, bg)).toBe(true);

    const visual = resolveWallpaperVisual(bg, makeSnapshot({ primaryLuminance: 0.1 }));
    expect(formatWallpaperOverlaySummary(bg, visual)).toBe("自動（現在 16%）");
    expect(
      formatWallpaperOverlaySummary(
        { ...bg, wallpaperOverlayMode: "manual", wallpaperOverlayOpacity: 42 },
        resolveWallpaperVisual(
          { ...bg, wallpaperOverlayMode: "manual", wallpaperOverlayOpacity: 42 },
          makeSnapshot(),
        ),
      ),
    ).toBe("手動 42%");

    expect(formatBackgroundSummary(bg, makeSnapshot(), false, true)).toBe("単色");
    expect(formatBackgroundSummary({ ...bg, mode: "wallpaper" }, makeSnapshot(), false, true)).toBe(
      "Android壁紙・文字: 自動・オーバーレイ: 自動",
    );
    expect(formatBackgroundSummary({ ...bg, mode: "wallpaper" }, makeSnapshot(), true, true)).toBe(
      "Android壁紙（利用不可のため単色で表示中）",
    );

    expect(
      formatWallpaperDiagnosticStatus(makeSnapshot({ wallpaperKind: "unknown" }), false, true),
    ).toBe("対応（種別不明 / OS 色ヒント）");
    expect(formatWallpaperDiagnosticStatus(makeSnapshot(), false, false)).toBe("利用対象外 (Web)");
  });
});

describe("WallpaperPreviewSessionController (save concurrency, session isolation, draft vs applied)", () => {
  it("blocks draft edits and duplicate apply while submitting, and ignores stale apply/retry/revert completions after close & re-entry", () => {
    const baseBg = createDefaultBackgroundSettings();
    const ctrl = new WallpaperPreviewSessionController();

    // Session 1: edit draft & start Apply
    const s1 = ctrl.open(baseBg);
    expect(s1).toBe(1);
    expect(
      ctrl.updateDraft({
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 72,
      }),
    ).toBe(true);

    const token1 = ctrl.beginApply();
    expect(token1).not.toBeNull();
    expect(ctrl.isSubmitting()).toBe(true);

    // While submitting: draft edits and duplicate apply/retry/revert MUST be rejected
    expect(
      ctrl.updateDraft({
        wallpaperTextColor: "white",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 10,
      }),
    ).toBe(false);
    expect(ctrl.beginApply()).toBeNull();
    expect(ctrl.beginRetrySave()).toBeNull();
    expect(ctrl.beginRevert()).toBeNull();
    expect(ctrl.getSnapshot().draft?.wallpaperOverlayOpacity).toBe(72);

    // User closes preview via Back/HOME while save #1 is still in flight, then re-enters (Session 2)
    ctrl.close();
    expect(ctrl.isOpen()).toBe(false);

    const s2 = ctrl.open({
      ...baseBg,
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 72,
    });
    expect(s2).toBe(2);
    expect(
      ctrl.updateDraft({
        wallpaperTextColor: "white",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 18,
      }),
    ).toBe(true);

    // Late completion of Session 1's Apply MUST be treated as stale and MUST NOT close Session 2 or wipe its draft
    const staleOutcome = ctrl.finishApply(token1!, {
      saveError: null,
      currentBackground: {
        ...baseBg,
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 72,
      },
    });
    expect(staleOutcome).toEqual({ shouldClosePreview: false, stale: true });
    expect(ctrl.isOpen()).toBe(true);
    expect(ctrl.getSnapshot().sessionId).toBe(2);
    expect(ctrl.getSnapshot().draft).toEqual({
      wallpaperTextColor: "white",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 18,
    });
  });

  it("distinguishes applied failed saves from subsequent unapplied draft edits on Retry and Revert", () => {
    const persistedBg = createDefaultBackgroundSettings();
    const ctrl = new WallpaperPreviewSessionController();

    // Case A: Apply fails -> user immediately retries without editing draft -> closes Preview on success
    ctrl.open(persistedBg);
    ctrl.updateDraft({
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 60,
    });
    const applyToken = ctrl.beginApply()!;
    const failOutcome = ctrl.finishApply(applyToken, {
      saveError: "write failed",
      currentBackground: {
        ...persistedBg,
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 60,
      },
    });
    expect(failOutcome).toEqual({ shouldClosePreview: false, stale: false });
    expect(ctrl.getSnapshot().hasFailedAppliedDraft).toBe(true);
    expect(ctrl.isSubmitting()).toBe(false);

    const retryToken = ctrl.beginRetrySave()!;
    expect(ctrl.isSubmitting()).toBe(true);
    const retryOk = ctrl.finishRetrySave(retryToken, {
      saveError: null,
      currentBackground: {
        ...persistedBg,
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 60,
      },
    });
    expect(retryOk).toEqual({ shouldClosePreview: true, stale: false });
    expect(ctrl.isOpen()).toBe(false);

    // Case B: Apply fails -> user edits draft to a NEW unapplied value -> taps Retry for previous failed save
    // Preview MUST stay open and preserve the new unapplied draft!
    ctrl.open(persistedBg);
    ctrl.updateDraft({
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 55,
    });
    const applyFail2 = ctrl.beginApply()!;
    ctrl.finishApply(applyFail2, {
      saveError: "disk full",
      currentBackground: {
        ...persistedBg,
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 55,
      },
    });
    // Now user makes a NEW unapplied edit before tapping Retry in SettingsStatusBanner
    expect(
      ctrl.updateDraft({
        wallpaperTextColor: "white",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 25,
      }),
    ).toBe(true);
    const retryToken2 = ctrl.beginRetrySave()!;
    const retryAfterNewDraft = ctrl.finishRetrySave(retryToken2, {
      saveError: null,
      currentBackground: {
        ...persistedBg,
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 55,
      },
    });
    expect(retryAfterNewDraft).toEqual({ shouldClosePreview: false, stale: false });
    expect(ctrl.isOpen()).toBe(true);
    expect(ctrl.getSnapshot().draft).toEqual({
      wallpaperTextColor: "white",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 25,
    });

    // Case C: Pre-existing save error from another screen -> Retry / Revert inside Preview preserves unapplied draft
    ctrl.open(persistedBg);
    ctrl.updateDraft({
      wallpaperTextColor: "white",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 88,
    });
    const unrelatedRetry = ctrl.beginRetrySave()!;
    expect(
      ctrl.finishRetrySave(unrelatedRetry, { saveError: null, currentBackground: persistedBg }),
    ).toEqual({ shouldClosePreview: false, stale: false });
    expect(ctrl.getSnapshot().draft?.wallpaperOverlayOpacity).toBe(88);

    const unrelatedRevert = ctrl.beginRevert()!;
    expect(ctrl.finishRevert(unrelatedRevert, persistedBg)).toEqual({
      draftReset: false,
      stale: false,
    });
    expect(ctrl.getSnapshot().draft?.wallpaperOverlayOpacity).toBe(88);

    // Case D: Revert after Preview's own failed Apply resets draft back to persisted settings;
    // stale Revert completion after session change does NOT touch the new session!
    ctrl.open(persistedBg);
    ctrl.updateDraft({
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 77,
    });
    const applyFail3 = ctrl.beginApply()!;
    ctrl.finishApply(applyFail3, {
      saveError: "write failed",
      currentBackground: {
        ...persistedBg,
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 77,
      },
    });
    const revertToken = ctrl.beginRevert()!;
    expect(ctrl.finishRevert(revertToken, persistedBg)).toEqual({
      draftReset: true,
      stale: false,
    });
    expect(ctrl.getSnapshot().draft).toEqual({
      wallpaperTextColor: "auto",
      wallpaperOverlayMode: "auto",
      wallpaperOverlayOpacity: 30,
    });

    // Stale revert from closed session must not clobber a re-entered session
    const staleRevert = ctrl.beginRevert()!;
    ctrl.close();
    ctrl.open(persistedBg);
    ctrl.updateDraft({
      wallpaperTextColor: "white",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 12,
    });
    expect(ctrl.finishRevert(staleRevert, persistedBg)).toEqual({
      draftReset: false,
      stale: true,
    });
    expect(ctrl.getSnapshot().draft?.wallpaperOverlayOpacity).toBe(12);
  });

  it("keeps solid fallback under window_error even if supported wallpaperChanged arrives, and preserves saved settings & draft across explicit retry failure and recovery", () => {
    const persistedBg = {
      ...createDefaultBackgroundSettings(),
      mode: "wallpaper" as const,
      wallpaperTextColor: "auto" as const,
      wallpaperOverlayMode: "auto" as const,
      wallpaperOverlayOpacity: 45,
    };
    const previewDraft = {
      wallpaperTextColor: "black" as const,
      wallpaperOverlayMode: "manual" as const,
      wallpaperOverlayOpacity: 64,
    };

    // 1. Even if a normal wallpaperChanged arrives with supported=true, runtimeWallpaperFailed=true keeps Preview in solid fallback
    const stillFailed = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "wallpaper_preview",
        background: persistedBg,
        persistedBackground: persistedBg,
        previewDraft,
        wallpaperState: makeSnapshot({ supported: true, unavailableReason: null, seq: 10 }),
        runtimeWallpaperFailed: true,
      }),
    );
    expect(stillFailed.wallpaperRuntimeAvailable).toBe(false);
    expect(stillFailed.effectiveFailureReason).toBe("window_error");
    expect(stillFailed.previewWallpaperVisible).toBe(false);
    expect(stillFailed.documentSurface).toBe("solid");
    expect(stillFailed.target.surfaceMode).toBe("solid");
    expect(stillFailed.target.bootBackground).toEqual(persistedBg);

    // 2. Explicit retry clears runtimeWallpaperFailed -> plan re-requests wallpaper surface keeping persisted bootBackground and previewDraft visuals
    const retryPlan = resolveNativeSurfacePlan(
      makePlanInput({
        activeLayer: "wallpaper_preview",
        background: persistedBg,
        persistedBackground: persistedBg,
        previewDraft,
        wallpaperState: makeSnapshot({ supported: true, unavailableReason: null, seq: 11 }),
        runtimeWallpaperFailed: false,
      }),
    );
    expect(retryPlan.wallpaperRuntimeAvailable).toBe(true);
    expect(retryPlan.previewWallpaperVisible).toBe(true);
    expect(retryPlan.documentSurface).toBe("wallpaper");
    expect(retryPlan.target.surfaceMode).toBe("wallpaper");
    expect(retryPlan.target.bootBackground).toEqual(persistedBg);
    expect(retryPlan.previewVisual.effectiveTextColor).toBe("black");
    expect(retryPlan.previewVisual.overlayOpacityPercent).toBe(64);

    // 3. If native re-apply hits window_error again, didNativeFallbackToSolidWallpaper flags fallback immediately
    expect(
      didNativeFallbackToSolidWallpaper(retryPlan.target, {
        effectiveSurfaceMode: "solid",
        wallpaperSupported: false,
        unavailableReason: "window_error",
      }),
    ).toBe(true);

    // 4. If native re-apply succeeds, didNativeFallbackToSolidWallpaper returns false and wallpaper recovers
    expect(
      didNativeFallbackToSolidWallpaper(retryPlan.target, {
        effectiveSurfaceMode: "wallpaper",
        wallpaperSupported: true,
        unavailableReason: null,
      }),
    ).toBe(false);
  });
});
