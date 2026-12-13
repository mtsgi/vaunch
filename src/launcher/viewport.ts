import {
  DEFAULT_SYSTEM_EDGE_INSETS,
  type EdgeExclusionInsets,
  type ViewportRect,
} from "./gestures";

export const VAUNCH_INSETS_EVENT = "vaunch:insets";
export const DEFAULT_VISUAL_VIEWPORT_IME_DELTA_PX = 80;
export const MAX_VISUAL_VIEWPORT_SCALE_FOR_IME = 1.05;
export const MAX_EDGE_EXCLUSION_VIEWPORT_RATIO = 0.4;
export const POST_NATIVE_IME_CLOSE_GRACE_MS = 300;
export const NATIVE_IME_FALLBACK_PERSIST_MS = 150;

export interface VaunchInsetsDetail {
  safe: EdgeExclusionInsets;
  gesture: EdgeExclusionInsets;
  imeVisible: boolean;
  imeDocked: boolean;
  imeBottom: number;
}

export interface VisualViewportImeInput {
  innerHeight: number;
  visualViewportHeight: number | null;
  visualViewportScale?: number | null;
  nativeInsetsActive: boolean;
  nativeImeVisible: boolean;
  nativeImeDocked: boolean;
  nowMs?: number | null;
  lastNativeImeClosedAtMs?: number | null;
  visualShrinkStartedAtMs?: number | null;
  postCloseGraceMs?: number;
  fallbackPersistMs?: number;
  thresholdPx?: number;
  maxScaleForIme?: number;
}

export type VisualViewportImeSource =
  | "native_docked"
  | "native_floating_or_closed"
  | "native_close_grace"
  | "native_fallback_pending"
  | "visual_viewport_fallback"
  | "pinch_zoom_ignored"
  | "none";

export interface VisualViewportImeResult {
  overrideHeightPx: number | null;
  isVisualViewportFallbackActive: boolean;
  isImeDocked: boolean;
  source: VisualViewportImeSource;
  shouldRecheckAfterMs: number | null;
}

function sanitizeNonNegativeNumber(value: unknown): number | null {
  if (typeof value !== "number" || !Number.isFinite(value)) {
    return null;
  }
  return value < 0 ? 0 : value;
}

function sanitizeTimestamp(value: number | null | undefined): number | null {
  if (typeof value !== "number" || !Number.isFinite(value)) {
    return null;
  }
  return value;
}

function sanitizeDuration(value: number | undefined, fallback: number): number {
  if (typeof value !== "number" || !Number.isFinite(value) || value < 0) {
    return fallback;
  }
  return value;
}

export function parseCssPxValue(raw: string | null | undefined): number | null {
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return null;
  }
  const normalized = trimmed.endsWith("px") ? trimmed.slice(0, -2).trim() : trimmed;
  if (normalized.length === 0) {
    return null;
  }
  const parsed = Number(normalized);
  if (!Number.isFinite(parsed)) {
    return null;
  }
  return parsed < 0 ? 0 : parsed;
}

function parseInsetsObject(raw: unknown): EdgeExclusionInsets | null {
  if (typeof raw !== "object" || raw === null) {
    return null;
  }
  const obj = raw as Record<string, unknown>;
  const top = sanitizeNonNegativeNumber(obj.top);
  const right = sanitizeNonNegativeNumber(obj.right);
  const bottom = sanitizeNonNegativeNumber(obj.bottom);
  const left = sanitizeNonNegativeNumber(obj.left);
  if (top === null || right === null || bottom === null || left === null) {
    return null;
  }
  return { top, right, bottom, left };
}

export function parseVaunchInsetsDetail(raw: unknown): VaunchInsetsDetail | null {
  if (typeof raw !== "object" || raw === null) {
    return null;
  }
  const obj = raw as Record<string, unknown>;
  const safe = parseInsetsObject(obj.safe);
  const gesture = parseInsetsObject(obj.gesture);
  if (!safe || !gesture) {
    return null;
  }
  const imeVisible = obj.imeVisible === true;
  const imeDocked = obj.imeDocked === true;
  const imeBottom = sanitizeNonNegativeNumber(obj.imeBottom) ?? 0;
  return {
    safe,
    gesture,
    imeVisible,
    imeDocked,
    imeBottom,
  };
}

export function readInitialVaunchInsets(): VaunchInsetsDetail | null {
  if (typeof window === "undefined") {
    return null;
  }
  const windowObj = window as Window & { __VAUNCH_INSETS__?: unknown };
  const fromGlobal = parseVaunchInsetsDetail(windowObj.__VAUNCH_INSETS__);
  if (fromGlobal) {
    return fromGlobal;
  }
  if (typeof document === "undefined" || !document.documentElement) {
    return null;
  }
  const root = document.documentElement;
  if (root.dataset?.vaunchNativeInsets !== "true") {
    return null;
  }
  const style = root.style;
  const safe: EdgeExclusionInsets = {
    top: parseCssPxValue(style.getPropertyValue("--vaunch-safe-top")) ?? 0,
    right: parseCssPxValue(style.getPropertyValue("--vaunch-safe-right")) ?? 0,
    bottom: parseCssPxValue(style.getPropertyValue("--vaunch-safe-bottom")) ?? 0,
    left: parseCssPxValue(style.getPropertyValue("--vaunch-safe-left")) ?? 0,
  };
  const gesture: EdgeExclusionInsets = {
    top: parseCssPxValue(style.getPropertyValue("--vaunch-gesture-top")) ?? safe.top,
    right: parseCssPxValue(style.getPropertyValue("--vaunch-gesture-right")) ?? safe.right,
    bottom: parseCssPxValue(style.getPropertyValue("--vaunch-gesture-bottom")) ?? safe.bottom,
    left: parseCssPxValue(style.getPropertyValue("--vaunch-gesture-left")) ?? safe.left,
  };
  const imeBottom = parseCssPxValue(style.getPropertyValue("--vaunch-ime-bottom")) ?? 0;
  const imeDocked = root.dataset.vaunchImeDocked === "true";
  return {
    safe,
    gesture,
    imeVisible: imeDocked || imeBottom > 0,
    imeDocked,
    imeBottom,
  };
}

/**
 * Native IME 制御と Web visualViewport フォールバックの優先順位を明確化して評価する。
 *
 * 優先順位:
 * 1. ピンチズーム中 (scale > 1.05) は visualViewport 縮小を IME と誤判定しない。
 * 2. Native SystemUiController が有効な場合:
 *    - IME 非表示 (nativeImeVisible=false) 時:
 *      - visualViewport 縮小がなければ即座に overrideHeightPx=null へ戻す。
 *      - Native IME 閉鎖直後（postCloseGraceMs 内）は反映遅れによる残留余白を防ぐため抑制し再確認を予約する。
 *      - 猶予期間後も、または Native 側が IME 検出に失敗して継続的に visualViewport が縮小し続ける場合
 *        （fallbackPersistMs 以上継続）は visualViewport フォールバックを有効化する。
 *    - 浮動 IME (nativeImeVisible=true, nativeImeDocked=false) 時は通常 override せずナビバー安全領域を維持する。
 *    - ドック IME (nativeImeDocked=true) 時は Native リサイズ済みを正とし、OEM WebView が追加で
 *      visualViewport を縮小した例外ケースのみフォールバックする。
 * 3. 非 Android / Web ブラウザでは visualViewport 差分のみでフォールバック判定する。
 */
export function evaluateVisualViewportImeState(
  input: VisualViewportImeInput,
): VisualViewportImeResult {
  const thresholdPx = input.thresholdPx ?? DEFAULT_VISUAL_VIEWPORT_IME_DELTA_PX;
  const maxScaleForIme = input.maxScaleForIme ?? MAX_VISUAL_VIEWPORT_SCALE_FOR_IME;

  const scale = input.visualViewportScale ?? 1;
  if (typeof scale === "number" && Number.isFinite(scale) && scale > maxScaleForIme) {
    return {
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: input.nativeInsetsActive ? input.nativeImeDocked : false,
      source: "pinch_zoom_ignored",
      shouldRecheckAfterMs: null,
    };
  }

  if (
    input.visualViewportHeight === null ||
    !Number.isFinite(input.visualViewportHeight) ||
    input.visualViewportHeight <= 0 ||
    !Number.isFinite(input.innerHeight) ||
    input.innerHeight <= 0
  ) {
    return {
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: input.nativeInsetsActive ? input.nativeImeDocked : false,
      source: input.nativeInsetsActive
        ? input.nativeImeDocked
          ? "native_docked"
          : "native_floating_or_closed"
        : "none",
      shouldRecheckAfterMs: null,
    };
  }

  const visualHeight = Math.round(input.visualViewportHeight);
  const delta = input.innerHeight - visualHeight;
  const hasVisualShrink = delta > thresholdPx;

  if (input.nativeInsetsActive) {
    if (!input.nativeImeVisible) {
      if (!hasVisualShrink) {
        return {
          overrideHeightPx: null,
          isVisualViewportFallbackActive: false,
          isImeDocked: false,
          source: "native_floating_or_closed",
          shouldRecheckAfterMs: null,
        };
      }

      const nowMs = sanitizeTimestamp(input.nowMs);
      const closedAtMs = sanitizeTimestamp(input.lastNativeImeClosedAtMs);
      const shrinkStartedAtMs = sanitizeTimestamp(input.visualShrinkStartedAtMs);
      const postCloseGraceMs = sanitizeDuration(
        input.postCloseGraceMs,
        POST_NATIVE_IME_CLOSE_GRACE_MS,
      );
      const fallbackPersistMs = sanitizeDuration(
        input.fallbackPersistMs,
        NATIVE_IME_FALLBACK_PERSIST_MS,
      );

      if (closedAtMs !== null) {
        if (nowMs === null) {
          return {
            overrideHeightPx: null,
            isVisualViewportFallbackActive: false,
            isImeDocked: false,
            source: "native_close_grace",
            shouldRecheckAfterMs: postCloseGraceMs > 0 ? postCloseGraceMs : null,
          };
        }
        const sinceCloseMs = Math.max(0, nowMs - closedAtMs);
        if (sinceCloseMs < postCloseGraceMs) {
          return {
            overrideHeightPx: null,
            isVisualViewportFallbackActive: false,
            isImeDocked: false,
            source: "native_close_grace",
            shouldRecheckAfterMs: Math.max(1, Math.ceil(postCloseGraceMs - sinceCloseMs)),
          };
        }
      }

      if (fallbackPersistMs > 0) {
        if (nowMs === null || shrinkStartedAtMs === null) {
          return {
            overrideHeightPx: null,
            isVisualViewportFallbackActive: false,
            isImeDocked: false,
            source: "native_fallback_pending",
            shouldRecheckAfterMs: fallbackPersistMs,
          };
        }
        const sinceShrinkMs = Math.max(0, nowMs - shrinkStartedAtMs);
        if (sinceShrinkMs < fallbackPersistMs) {
          return {
            overrideHeightPx: null,
            isVisualViewportFallbackActive: false,
            isImeDocked: false,
            source: "native_fallback_pending",
            shouldRecheckAfterMs: Math.max(1, Math.ceil(fallbackPersistMs - sinceShrinkMs)),
          };
        }
      }

      return {
        overrideHeightPx: visualHeight,
        isVisualViewportFallbackActive: true,
        isImeDocked: true,
        source: "visual_viewport_fallback",
        shouldRecheckAfterMs: null,
      };
    }

    if (input.nativeImeDocked) {
      if (hasVisualShrink) {
        return {
          overrideHeightPx: visualHeight,
          isVisualViewportFallbackActive: true,
          isImeDocked: true,
          source: "visual_viewport_fallback",
          shouldRecheckAfterMs: null,
        };
      }
      return {
        overrideHeightPx: null,
        isVisualViewportFallbackActive: false,
        isImeDocked: true,
        source: "native_docked",
        shouldRecheckAfterMs: null,
      };
    }

    // 浮動 IME（imeVisible=true, imeDocked=false）: 通常はナビバー余白を維持。
    // OEM 差異で WindowInsets が imeBottom=0 のまま visualViewport のみ大きく縮んだ場合のみ安全フォールバック。
    if (hasVisualShrink) {
      return {
        overrideHeightPx: visualHeight,
        isVisualViewportFallbackActive: true,
        isImeDocked: true,
        source: "visual_viewport_fallback",
        shouldRecheckAfterMs: null,
      };
    }
    return {
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
      shouldRecheckAfterMs: null,
    };
  }

  if (hasVisualShrink) {
    return {
      overrideHeightPx: visualHeight,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
      shouldRecheckAfterMs: null,
    };
  }

  return {
    overrideHeightPx: null,
    isVisualViewportFallbackActive: false,
    isImeDocked: false,
    source: "none",
    shouldRecheckAfterMs: null,
  };
}

export interface ViewportImeTrackerOptions {
  postCloseGraceMs?: number;
  fallbackPersistMs?: number;
  thresholdPx?: number;
  maxScaleForIme?: number;
}

export interface ViewportImeEvaluationSample {
  innerHeight: number;
  visualViewportHeight: number | null;
  visualViewportScale?: number | null;
  nowMs: number;
}

/**
 * Native `vaunch:insets` と `visualViewport` の時系列状態を管理し、
 * IME 閉鎖直後の一時的な反映遅延と Native 側 IME 検出失敗による継続的な縮小を区別する。
 */
export class ViewportImeTracker {
  private nativeInsetsActive: boolean;
  private nativeImeVisible: boolean;
  private nativeImeDocked: boolean;
  private lastNativeImeClosedAtMs: number | null = null;
  private visualShrinkStartedAtMs: number | null = null;
  private hadVisualShrink = false;
  private readonly postCloseGraceMs: number;
  private readonly fallbackPersistMs: number;
  private readonly thresholdPx: number;
  private readonly maxScaleForIme: number;

  constructor(
    initialInsets: VaunchInsetsDetail | null = null,
    options: ViewportImeTrackerOptions = {},
  ) {
    this.nativeInsetsActive = initialInsets !== null;
    this.nativeImeVisible = initialInsets?.imeVisible ?? false;
    this.nativeImeDocked = initialInsets?.imeDocked ?? false;
    this.postCloseGraceMs = sanitizeDuration(
      options.postCloseGraceMs,
      POST_NATIVE_IME_CLOSE_GRACE_MS,
    );
    this.fallbackPersistMs = sanitizeDuration(
      options.fallbackPersistMs,
      NATIVE_IME_FALLBACK_PERSIST_MS,
    );
    this.thresholdPx = options.thresholdPx ?? DEFAULT_VISUAL_VIEWPORT_IME_DELTA_PX;
    this.maxScaleForIme = options.maxScaleForIme ?? MAX_VISUAL_VIEWPORT_SCALE_FOR_IME;
  }

  onNativeInsets(detail: VaunchInsetsDetail, nowMs: number): void {
    const wasVisible = this.nativeInsetsActive && this.nativeImeVisible;
    this.nativeInsetsActive = true;
    this.nativeImeVisible = detail.imeVisible;
    this.nativeImeDocked = detail.imeDocked;

    if (detail.imeVisible) {
      this.lastNativeImeClosedAtMs = null;
    } else if (wasVisible) {
      this.lastNativeImeClosedAtMs = sanitizeTimestamp(nowMs);
    }
  }

  evaluate(sample: ViewportImeEvaluationSample): VisualViewportImeResult {
    const nowMs = sanitizeTimestamp(sample.nowMs);
    const scale = sample.visualViewportScale ?? 1;
    const isPinchZoom =
      typeof scale === "number" && Number.isFinite(scale) && scale > this.maxScaleForIme;

    const hasValidHeights =
      sample.visualViewportHeight !== null &&
      Number.isFinite(sample.visualViewportHeight) &&
      sample.visualViewportHeight > 0 &&
      Number.isFinite(sample.innerHeight) &&
      sample.innerHeight > 0;

    const hasVisualShrink =
      !isPinchZoom &&
      hasValidHeights &&
      sample.innerHeight - Math.round(sample.visualViewportHeight!) > this.thresholdPx;

    if (hasVisualShrink) {
      if (this.visualShrinkStartedAtMs === null) {
        this.visualShrinkStartedAtMs = nowMs;
      }
      this.hadVisualShrink = true;
    } else {
      if (this.hadVisualShrink) {
        // 閉鎖直後に遅延していた visualViewport が正常復帰したら猶予記録を解除する
        this.lastNativeImeClosedAtMs = null;
      }
      this.hadVisualShrink = false;
      this.visualShrinkStartedAtMs = null;
    }

    if (
      this.lastNativeImeClosedAtMs !== null &&
      nowMs !== null &&
      nowMs - this.lastNativeImeClosedAtMs >= this.postCloseGraceMs
    ) {
      this.lastNativeImeClosedAtMs = null;
    }

    return evaluateVisualViewportImeState({
      innerHeight: sample.innerHeight,
      visualViewportHeight: sample.visualViewportHeight,
      visualViewportScale: sample.visualViewportScale,
      nativeInsetsActive: this.nativeInsetsActive,
      nativeImeVisible: this.nativeImeVisible,
      nativeImeDocked: this.nativeImeDocked,
      nowMs,
      lastNativeImeClosedAtMs: this.lastNativeImeClosedAtMs,
      visualShrinkStartedAtMs: this.visualShrinkStartedAtMs,
      postCloseGraceMs: this.postCloseGraceMs,
      fallbackPersistMs: this.fallbackPersistMs,
      thresholdPx: this.thresholdPx,
      maxScaleForIme: this.maxScaleForIme,
    });
  }
}

function clampEdge(value: number, viewportDim: number): number {
  const safe = Number.isFinite(value) && value > 0 ? value : 0;
  if (!Number.isFinite(viewportDim) || viewportDim <= 0) {
    return safe;
  }
  const maxAllowed = viewportDim * MAX_EDGE_EXCLUSION_VIEWPORT_RATIO;
  return Math.min(safe, maxAllowed);
}

/**
 * OS から通知された動的ジェスチャー端領域（systemGestures / systemBars / displayCutout）と
 * 既定の最小除外幅を合成し、画面全体が操作不能にならないよう安全クランプする。
 */
export function resolveDynamicEdgeExclusionInsets(
  nativeInsets: Partial<EdgeExclusionInsets> | null | undefined,
  viewport: ViewportRect,
  minimumInsets: EdgeExclusionInsets = DEFAULT_SYSTEM_EDGE_INSETS,
): EdgeExclusionInsets {
  const rawLeft = sanitizeNonNegativeNumber(nativeInsets?.left) ?? 0;
  const rawRight = sanitizeNonNegativeNumber(nativeInsets?.right) ?? 0;
  const rawTop = sanitizeNonNegativeNumber(nativeInsets?.top) ?? 0;
  const rawBottom = sanitizeNonNegativeNumber(nativeInsets?.bottom) ?? 0;

  return {
    left: clampEdge(Math.max(minimumInsets.left, rawLeft), viewport.width),
    right: clampEdge(Math.max(minimumInsets.right, rawRight), viewport.width),
    top: clampEdge(Math.max(minimumInsets.top, rawTop), viewport.height),
    bottom: clampEdge(Math.max(minimumInsets.bottom, rawBottom), viewport.height),
  };
}
