import {
  DEFAULT_SYSTEM_EDGE_INSETS,
  type EdgeExclusionInsets,
  type ViewportRect,
} from "./gestures";

export const VAUNCH_INSETS_EVENT = "vaunch:insets";
export const DEFAULT_VISUAL_VIEWPORT_IME_DELTA_PX = 80;
export const MAX_VISUAL_VIEWPORT_SCALE_FOR_IME = 1.05;
export const MAX_EDGE_EXCLUSION_VIEWPORT_RATIO = 0.4;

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
  thresholdPx?: number;
  maxScaleForIme?: number;
}

export type VisualViewportImeSource =
  | "native_docked"
  | "native_floating_or_closed"
  | "visual_viewport_fallback"
  | "pinch_zoom_ignored"
  | "none";

export interface VisualViewportImeResult {
  overrideHeightPx: number | null;
  isVisualViewportFallbackActive: boolean;
  isImeDocked: boolean;
  source: VisualViewportImeSource;
}

function sanitizeNonNegativeNumber(value: unknown): number | null {
  if (typeof value !== "number" || !Number.isFinite(value)) {
    return null;
  }
  return value < 0 ? 0 : value;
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
 *    - IME 非表示 (nativeImeVisible=false) 時は visualViewport 反映遅れによる残留余白を防ぐため
 *      即座に overrideHeightPx=null へ戻す。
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
    };
  }

  const visualHeight = Math.round(input.visualViewportHeight);
  const delta = input.innerHeight - visualHeight;
  const hasVisualShrink = delta > thresholdPx;

  if (input.nativeInsetsActive) {
    if (!input.nativeImeVisible) {
      return {
        overrideHeightPx: null,
        isVisualViewportFallbackActive: false,
        isImeDocked: false,
        source: "native_floating_or_closed",
      };
    }

    if (input.nativeImeDocked) {
      if (hasVisualShrink) {
        return {
          overrideHeightPx: visualHeight,
          isVisualViewportFallbackActive: true,
          isImeDocked: true,
          source: "visual_viewport_fallback",
        };
      }
      return {
        overrideHeightPx: null,
        isVisualViewportFallbackActive: false,
        isImeDocked: true,
        source: "native_docked",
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
      };
    }
    return {
      overrideHeightPx: null,
      isVisualViewportFallbackActive: false,
      isImeDocked: false,
      source: "native_floating_or_closed",
    };
  }

  if (hasVisualShrink) {
    return {
      overrideHeightPx: visualHeight,
      isVisualViewportFallbackActive: true,
      isImeDocked: true,
      source: "visual_viewport_fallback",
    };
  }

  return {
    overrideHeightPx: null,
    isVisualViewportFallbackActive: false,
    isImeDocked: false,
    source: "none",
  };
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
