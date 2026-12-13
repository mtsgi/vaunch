import { describe, expect, it } from "vite-plus/test";
import {
  createInitialNavigationState,
  getActiveLayer,
  openDrawerState,
  setSearchQueryState,
} from "./navigation";
import {
  evaluateVisualViewportImeState,
  parseCssPxValue,
  parseVaunchInsetsDetail,
  resolveDynamicEdgeExclusionInsets,
} from "./viewport";

describe("evaluateVisualViewportImeState", () => {
  it("prioritizes Native IME resize and avoids double-shrinking when innerHeight already matches visualViewport", () => {
    const result = evaluateVisualViewportImeState({
      innerHeight: 520,
      visualViewportHeight: 520,
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: true,
      nativeImeDocked: true,
    });
    expect(result).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: true,
      source: "native_docked",
    });
  });

  it("leaves zero lingering margin immediately after Native reports IME closed even if visualViewport lags behind", () => {
    const result = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 520, // transient lag frame after IME hide
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: false,
      nativeImeDocked: false,
    });
    expect(result).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
    });
  });

  it("preserves bottom navigation safe area for floating IME (imeVisible=true, imeDocked=false)", () => {
    const result = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 844,
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: true,
      nativeImeDocked: false,
    });
    expect(result).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
    });
  });

  it("activates defensive visualViewport fallback when an OEM WebView still shrinks visualViewport under Native IME", () => {
    const result = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 520,
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: true,
      nativeImeDocked: true,
    });
    expect(result).toEqual({
      overrideHeightPx: 520,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
    });
  });

  it("never misclassifies pinch-zoom (scale > 1.05) as an open IME", () => {
    const webZoom = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 540,
      visualViewportScale: 1.56,
      nativeInsetsActive: false,
      nativeImeVisible: false,
      nativeImeDocked: false,
    });
    expect(webZoom).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "pinch_zoom_ignored",
    });

    const nativeZoomWhileDocked = evaluateVisualViewportImeState({
      innerHeight: 520,
      visualViewportHeight: 330,
      visualViewportScale: 1.5,
      nativeInsetsActive: true,
      nativeImeVisible: true,
      nativeImeDocked: true,
    });
    expect(nativeZoomWhileDocked).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: true,
      source: "pinch_zoom_ignored",
    });
  });

  it("handles Web browser visualViewport IME open and close cleanly without lingering override", () => {
    const opened = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 510,
      visualViewportScale: 1,
      nativeInsetsActive: false,
      nativeImeVisible: false,
      nativeImeDocked: false,
    });
    expect(opened).toEqual({
      overrideHeightPx: 510,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
    });

    const closed = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 844,
      visualViewportScale: 1,
      nativeInsetsActive: false,
      nativeImeVisible: false,
      nativeImeDocked: false,
    });
    expect(closed).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "none",
    });
  });

  it("keeps drawer active and search query intact across IME open, floating switch, fold resize, and close", () => {
    let state = openDrawerState(createInitialNavigationState());
    state = setSearchQueryState(state, "vaunch");

    // Simulate viewport transitions (docked -> floating -> fold resize -> closed)
    const steps = [
      evaluateVisualViewportImeState({
        innerHeight: 500,
        visualViewportHeight: 500,
        visualViewportScale: 1,
        nativeInsetsActive: true,
        nativeImeVisible: true,
        nativeImeDocked: true,
      }),
      evaluateVisualViewportImeState({
        innerHeight: 840,
        visualViewportHeight: 840,
        visualViewportScale: 1,
        nativeInsetsActive: true,
        nativeImeVisible: true,
        nativeImeDocked: false,
      }),
      evaluateVisualViewportImeState({
        innerHeight: 780,
        visualViewportHeight: 780,
        visualViewportScale: 1,
        nativeInsetsActive: true,
        nativeImeVisible: false,
        nativeImeDocked: false,
      }),
    ];

    expect(steps[0].isImeDocked).toBe(true);
    expect(steps[1].isImeDocked).toBe(false);
    expect(steps[2].overrideHeightPx).toBeNull();
    // Active drawer layer & search query remain uninterrupted (no forced blur or reset)
    expect(getActiveLayer(state)).toBe("drawer");
    expect(state.query).toBe("vaunch");
  });
});

describe("parseCssPxValue & parseVaunchInsetsDetail", () => {
  it("parses valid CSS px strings and rejects malformed values", () => {
    expect(parseCssPxValue("42.67px")).toBe(42.67);
    expect(parseCssPxValue("0px")).toBe(0);
    expect(parseCssPxValue("-12px")).toBe(0);
    expect(parseCssPxValue("  24 ")).toBe(24);
    expect(parseCssPxValue("")).toBeNull();
    expect(parseCssPxValue("auto")).toBeNull();
    expect(parseCssPxValue("NaNpx")).toBeNull();
    expect(parseCssPxValue(undefined)).toBeNull();
  });

  it("validates and parses native vaunch:insets payloads", () => {
    const parsed = parseVaunchInsetsDetail({
      safe: { top: 42.67, right: 0, bottom: 48, left: 0 },
      gesture: { top: 42.67, right: 32, bottom: 48, left: 32 },
      imeVisible: true,
      imeDocked: true,
      imeBottom: 320,
    });
    expect(parsed).toEqual({
      safe: { top: 42.67, right: 0, bottom: 48, left: 0 },
      gesture: { top: 42.67, right: 32, bottom: 48, left: 32 },
      imeVisible: true,
      imeDocked: true,
      imeBottom: 320,
    });

    expect(parseVaunchInsetsDetail(null)).toBeNull();
    expect(parseVaunchInsetsDetail({ safe: { top: 10 } })).toBeNull();
  });
});

describe("resolveDynamicEdgeExclusionInsets", () => {
  it("merges OS gesture/3-button/cutout insets with safe minimums and clamps extreme values", () => {
    // Landscape with left cutout (52px) + right 3-button nav (48px)
    const landscape = resolveDynamicEdgeExclusionInsets(
      { left: 52, right: 48, top: 24, bottom: 0 },
      { width: 844, height: 390 },
    );
    expect(landscape).toEqual({
      left: 52,
      right: 48,
      top: 36, // minimum preserved
      bottom: 36, // minimum preserved
    });

    // High back-gesture sensitivity on narrow portrait phone
    const portraitHighSensitivity = resolveDynamicEdgeExclusionInsets(
      { left: 40, right: 40, top: 48, bottom: 32 },
      { width: 390, height: 844 },
    );
    expect(portraitHighSensitivity).toEqual({
      left: 40,
      right: 40,
      top: 48,
      bottom: 36,
    });

    // Anomalous huge / negative / NaN insets are safely clamped to <= 40% of viewport
    const clamped = resolveDynamicEdgeExclusionInsets(
      { left: 999, right: -20, top: Number.NaN, bottom: 500 },
      { width: 300, height: 400 },
    );
    expect(clamped).toEqual({
      left: 120, // 300 * 0.4
      right: 24,
      top: 36,
      bottom: 160, // 400 * 0.4
    });
  });
});
