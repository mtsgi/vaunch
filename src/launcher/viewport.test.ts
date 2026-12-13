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
  ViewportImeTracker,
  type VaunchInsetsDetail,
} from "./viewport";

function makeInsets(overrides: Partial<VaunchInsetsDetail> = {}): VaunchInsetsDetail {
  return {
    safe: { top: 42, right: 0, bottom: 48, left: 0 },
    gesture: { top: 42, right: 32, bottom: 48, left: 32 },
    imeVisible: false,
    imeDocked: false,
    imeBottom: 0,
    ...overrides,
  };
}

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
      shouldRecheckAfterMs: null,
    });
  });

  it("suppresses transient visualViewport lag immediately after Native reports IME closed", () => {
    const result = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 520, // transient lag frame after IME hide
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: false,
      nativeImeDocked: false,
      nowMs: 1050,
      lastNativeImeClosedAtMs: 1000,
      visualShrinkStartedAtMs: 1000,
    });
    expect(result).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_close_grace",
      shouldRecheckAfterMs: 250,
    });
  });

  it("activates visualViewport fallback when shrink persists under nativeImeVisible=false (Native IME detection failure)", () => {
    const pending = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 520,
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: false,
      nativeImeDocked: false,
      nowMs: 2040,
      lastNativeImeClosedAtMs: null,
      visualShrinkStartedAtMs: 2000,
    });
    expect(pending).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_fallback_pending",
      shouldRecheckAfterMs: 110,
    });

    const fallback = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 520,
      visualViewportScale: 1,
      nativeInsetsActive: true,
      nativeImeVisible: false,
      nativeImeDocked: false,
      nowMs: 2150,
      lastNativeImeClosedAtMs: null,
      visualShrinkStartedAtMs: 2000,
    });
    expect(fallback).toEqual({
      overrideHeightPx: 520,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
      shouldRecheckAfterMs: null,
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
      shouldRecheckAfterMs: null,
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
      shouldRecheckAfterMs: null,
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
      shouldRecheckAfterMs: null,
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
      shouldRecheckAfterMs: null,
    });

    const nativeZoomWhileClosed = evaluateVisualViewportImeState({
      innerHeight: 844,
      visualViewportHeight: 520,
      visualViewportScale: 1.5,
      nativeInsetsActive: true,
      nativeImeVisible: false,
      nativeImeDocked: false,
      nowMs: 5000,
      visualShrinkStartedAtMs: 1000,
    });
    expect(nativeZoomWhileClosed).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "pinch_zoom_ignored",
      shouldRecheckAfterMs: null,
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
      shouldRecheckAfterMs: null,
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
      shouldRecheckAfterMs: null,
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

describe("ViewportImeTracker", () => {
  it("distinguishes transient post-IME-close lag from subsequent Native IME detection failure", () => {
    const tracker = new ViewportImeTracker(makeInsets());

    // 1. Normal Native docked IME open
    tracker.onNativeInsets(makeInsets({ imeVisible: true, imeDocked: true, imeBottom: 320 }), 100);
    expect(
      tracker.evaluate({ innerHeight: 520, visualViewportHeight: 520, nowMs: 100 }),
    ).toMatchObject({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: true,
      source: "native_docked",
    });

    // 2. Native reports IME closed; visualViewport lags behind for 2 frames -> suppressed (no lingering margin)
    tracker.onNativeInsets(makeInsets({ imeVisible: false, imeDocked: false, imeBottom: 0 }), 1000);
    const lag1 = tracker.evaluate({ innerHeight: 844, visualViewportHeight: 520, nowMs: 1000 });
    expect(lag1).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_close_grace",
      shouldRecheckAfterMs: 300,
    });

    // 3. visualViewport catches up at +48ms -> cleanly settles with zero margin and clears close-grace
    const settled = tracker.evaluate({ innerHeight: 844, visualViewportHeight: 844, nowMs: 1048 });
    expect(settled).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
      shouldRecheckAfterMs: null,
    });

    // 4. User re-opens IME shortly after, but Native FAILS to detect it (imeVisible remains false)
    const shrinkStart = tracker.evaluate({
      innerHeight: 844,
      visualViewportHeight: 520,
      nowMs: 1200,
    });
    expect(shrinkStart).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_fallback_pending",
      shouldRecheckAfterMs: 150,
    });

    // 5. Shrink persists past 150ms -> fallback activates
    const fallbackActive = tracker.evaluate({
      innerHeight: 844,
      visualViewportHeight: 520,
      nowMs: 1350,
    });
    expect(fallbackActive).toEqual({
      overrideHeightPx: 520,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
      shouldRecheckAfterMs: null,
    });

    // 6. Keyboard height adjusts while fallback active -> tracks immediately
    const heightUpdated = tracker.evaluate({
      innerHeight: 844,
      visualViewportHeight: 480,
      nowMs: 1600,
    });
    expect(heightUpdated.overrideHeightPx).toBe(480);
    expect(heightUpdated.isVisualViewportFallbackActive).toBe(true);

    // 7. Keyboard closes -> immediately clears override with zero lingering margin
    const closed = tracker.evaluate({ innerHeight: 844, visualViewportHeight: 844, nowMs: 2000 });
    expect(closed).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
      shouldRecheckAfterMs: null,
    });
  });

  it("recovers with visualViewport fallback if Native falsely reports IME closed while keyboard stays open", () => {
    const tracker = new ViewportImeTracker(
      makeInsets({ imeVisible: true, imeDocked: true, imeBottom: 320 }),
    );
    tracker.onNativeInsets(makeInsets({ imeVisible: false, imeDocked: false, imeBottom: 0 }), 1000);

    // Suppressed during 300ms post-close grace window
    expect(
      tracker.evaluate({ innerHeight: 844, visualViewportHeight: 520, nowMs: 1000 }).source,
    ).toBe("native_close_grace");
    expect(
      tracker.evaluate({ innerHeight: 844, visualViewportHeight: 520, nowMs: 1299 }).source,
    ).toBe("native_close_grace");

    // Once grace window expires and shrink persists -> activates fallback
    const recovered = tracker.evaluate({
      innerHeight: 844,
      visualViewportHeight: 520,
      nowMs: 1300,
    });
    expect(recovered).toEqual({
      overrideHeightPx: 520,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
      shouldRecheckAfterMs: null,
    });
  });

  it("ignores brief 1-frame resize glitches and sustained pinch-zoom while keeping floating IME safe area", () => {
    const tracker = new ViewportImeTracker(makeInsets());

    // Brief 32ms orientation/fold resize mismatch -> never activates override
    expect(
      tracker.evaluate({ innerHeight: 844, visualViewportHeight: 600, nowMs: 100 }).source,
    ).toBe("native_fallback_pending");
    expect(tracker.evaluate({ innerHeight: 844, visualViewportHeight: 844, nowMs: 132 })).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
      shouldRecheckAfterMs: null,
    });

    // Sustained pinch-zoom for 2 seconds -> never triggers fallback and resets shrink timer
    expect(
      tracker.evaluate({
        innerHeight: 844,
        visualViewportHeight: 500,
        visualViewportScale: 1.6,
        nowMs: 500,
      }),
    ).toMatchObject({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "pinch_zoom_ignored",
    });
    expect(
      tracker.evaluate({
        innerHeight: 844,
        visualViewportHeight: 500,
        visualViewportScale: 1.6,
        nowMs: 2500,
      }).source,
    ).toBe("pinch_zoom_ignored");

    // Floating IME (imeVisible=true, imeDocked=false, no viewport shrink) -> bottom safe area preserved
    tracker.onNativeInsets(makeInsets({ imeVisible: true, imeDocked: false, imeBottom: 0 }), 3000);
    expect(tracker.evaluate({ innerHeight: 844, visualViewportHeight: 844, nowMs: 3000 })).toEqual({
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
      shouldRecheckAfterMs: null,
    });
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
