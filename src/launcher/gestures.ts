export interface EdgeExclusionInsets {
  left: number;
  right: number;
  top: number;
  bottom: number;
}

export const DEFAULT_SYSTEM_EDGE_INSETS: EdgeExclusionInsets = {
  left: 24,
  right: 24,
  top: 36,
  bottom: 36,
};

export const DEFAULT_LONG_PRESS_MS = 500;
export const DEFAULT_MOVE_TOLERANCE_PX = 10;
export const DEFAULT_SWIPE_UP_MIN_DISTANCE_PX = 48;
export const DEFAULT_SWIPE_UP_VERTICAL_RATIO = 1.4;
export const DEFAULT_CLICK_SUPPRESS_WINDOW_MS = 450;

export interface PointerSample {
  pointerId: number;
  clientX: number;
  clientY: number;
  button?: number;
  isPrimary?: boolean;
  /** ポインター現在位置が操作対象領域内か（false の場合は長押しを即座にキャンセルする） */
  isInsideTarget?: boolean;
}

export interface ViewportRect {
  width: number;
  height: number;
}

/**
 * Android のシステム端ジェスチャー（左右の戻るエッジ・下端のホームジェスチャー・上端の通知バー）
 * の開始領域かどうかを判定する。
 */
export function isInSystemEdgeZone(
  clientX: number,
  clientY: number,
  viewport: ViewportRect,
  insets: EdgeExclusionInsets = DEFAULT_SYSTEM_EDGE_INSETS,
): boolean {
  if (viewport.width <= 0 || viewport.height <= 0) {
    return false;
  }
  return (
    clientX < insets.left ||
    clientX > viewport.width - insets.right ||
    clientY < insets.top ||
    clientY > viewport.height - insets.bottom
  );
}

export interface LongPressControllerOptions {
  delayMs?: number;
  moveTolerancePx?: number;
  clickSuppressWindowMs?: number;
  onLongPress: (pointerId: number) => void;
  onOutsideRelease?: (pointerId: number) => void;
  now?: () => number;
  setTimer?: (fn: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

export interface LongPressController {
  onPointerDown(sample: PointerSample): void;
  onPointerMove(sample: PointerSample): void;
  onPointerUp(sample: PointerSample): void;
  onPointerLeave(pointerId?: number): void;
  onLostPointerCapture(pointerId?: number): void;
  onPointerCancel(pointerId?: number): void;
  /**
   * 長押し直後の 1 回限りの合成 click のみを抑止する。
   * 消費後・期限切れ・次回の新規 pointerdown で自動的に解除され、次の正常タップを抑止しない。
   */
  consumeClickSuppression(): boolean;
  hasPendingTimer(): boolean;
  isTracking(): boolean;
  cancel(): void;
  dispose(): void;
}

/**
 * アプリ行などでの長押し操作とタップ起動の競合を防ぐコントローラ。
 * 領域外移動・pointerleave・lostpointercapture・pointercancel・マルチタッチ時に
 * 確実にタイマーとポインター状態を解放する。
 */
export function createLongPressController(
  options: LongPressControllerOptions,
): LongPressController {
  const delayMs = options.delayMs ?? DEFAULT_LONG_PRESS_MS;
  const moveTolerancePx = options.moveTolerancePx ?? DEFAULT_MOVE_TOLERANCE_PX;
  const clickSuppressWindowMs = options.clickSuppressWindowMs ?? DEFAULT_CLICK_SUPPRESS_WINDOW_MS;
  const now = options.now ?? (() => Date.now());
  const setTimer = options.setTimer ?? ((fn, ms) => globalThis.setTimeout(fn, ms));
  const clearTimer = options.clearTimer ?? ((id) => globalThis.clearTimeout(id));

  let activePointerId: number | null = null;
  const activePointers = new Set<number>();
  let startX = 0;
  let startY = 0;
  let timerId: ReturnType<typeof setTimeout> | null = null;
  let longPressFiredForActivePointer = false;
  let leftTargetForActivePointer = false;
  let suppressNextClickUntilMs: number | null = null;

  function clearPendingTimer(): void {
    if (timerId !== null) {
      clearTimer(timerId);
      timerId = null;
    }
  }

  function resetActivePointer(): void {
    clearPendingTimer();
    activePointerId = null;
    longPressFiredForActivePointer = false;
    leftTargetForActivePointer = false;
  }

  function handlePointerAbort(pointerId?: number): void {
    if (pointerId !== undefined) {
      activePointers.delete(pointerId);
    } else {
      activePointers.clear();
    }
    if (pointerId === undefined || activePointerId === pointerId) {
      resetActivePointer();
    }
  }

  return {
    onPointerDown(sample) {
      // 新しい操作が始まったら過去のワンショット抑止は即座にクリアし、次の正常タップを妨げない
      suppressNextClickUntilMs = null;

      if (sample.button !== undefined && sample.button !== 0) {
        return;
      }

      activePointers.add(sample.pointerId);
      // マルチタッチ検出時は進行中の長押しをキャンセル
      if (activePointers.size > 1 || sample.isPrimary === false) {
        resetActivePointer();
        return;
      }

      resetActivePointer();
      activePointerId = sample.pointerId;
      startX = sample.clientX;
      startY = sample.clientY;
      timerId = setTimer(() => {
        timerId = null;
        if (activePointerId !== sample.pointerId) {
          return;
        }
        longPressFiredForActivePointer = true;
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
        options.onLongPress(sample.pointerId);
      }, delayMs);
    },

    onPointerMove(sample) {
      if (activePointerId !== sample.pointerId) {
        return;
      }
      if (sample.isInsideTarget === false) {
        leftTargetForActivePointer = true;
        clearPendingTimer();
        return;
      }
      if (timerId === null) {
        return;
      }
      const dx = sample.clientX - startX;
      const dy = sample.clientY - startY;
      if (Math.hypot(dx, dy) > moveTolerancePx) {
        clearPendingTimer();
      }
    },

    onPointerUp(sample) {
      activePointers.delete(sample.pointerId);
      if (activePointerId !== sample.pointerId) {
        return;
      }
      const didFire = longPressFiredForActivePointer;
      const releasedOutside = sample.isInsideTarget === false || leftTargetForActivePointer;
      resetActivePointer();
      if (didFire || releasedOutside) {
        // 長押し成立後または領域外リリース直後にブラウザが送る合成 click の 1 回分のみ抑止する
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
      }
      if (!didFire && releasedOutside) {
        options.onOutsideRelease?.(sample.pointerId);
      }
    },

    onPointerLeave(pointerId) {
      // 領域外へ移動したら進行中の長押しタイマーを即座にキャンセルし、対象外での誤発火を防ぐ
      if (pointerId === undefined || activePointerId === pointerId) {
        leftTargetForActivePointer = true;
        clearPendingTimer();
      }
    },

    onLostPointerCapture(pointerId) {
      handlePointerAbort(pointerId);
    },

    onPointerCancel(pointerId) {
      handlePointerAbort(pointerId);
    },

    consumeClickSuppression() {
      if (suppressNextClickUntilMs === null) {
        return false;
      }
      const current = now();
      const shouldSuppress = current <= suppressNextClickUntilMs;
      // 1 回チェックしたら必ず消費して次の正常タップには残さない
      suppressNextClickUntilMs = null;
      return shouldSuppress;
    },

    hasPendingTimer() {
      return timerId !== null;
    },

    isTracking() {
      return activePointerId !== null || activePointers.size > 0;
    },

    cancel() {
      activePointers.clear();
      resetActivePointer();
    },

    dispose() {
      activePointers.clear();
      resetActivePointer();
      suppressNextClickUntilMs = null;
    },
  };
}

export interface HomeGestureControllerOptions {
  longPressDelayMs?: number;
  moveTolerancePx?: number;
  swipeUpMinDistancePx?: number;
  swipeUpVerticalRatio?: number;
  edgeInsets?: EdgeExclusionInsets;
  getEdgeInsets?: () => EdgeExclusionInsets;
  getViewport: () => ViewportRect;
  onSwipeUp: () => void;
  onBlankLongPress: (pointerId: number) => void;
  setTimer?: (fn: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

export interface HomeGestureController {
  onPointerDown(sample: PointerSample, options?: { isBlankArea?: boolean }): void;
  onExternalPointerDown(pointerId: number): void;
  onPointerMove(sample: PointerSample): void;
  onPointerUp(sample: PointerSample): void;
  onPointerLeave(pointerId?: number): void;
  onLostPointerCapture(pointerId?: number): void;
  onPointerCancel(pointerId?: number): void;
  hasPendingTimer(): boolean;
  isTracking(): boolean;
  cancel(): void;
  dispose(): void;
}

/**
 * ホーム画面の上スワイプ（ドロワー開放）と空白長押し（設定開放）を制御する。
 * OS 端ジェスチャー領域・マルチタッチ・領域外離脱・未対応方向（下/左右スワイプ）を除外する。
 */
export function createHomeGestureController(
  options: HomeGestureControllerOptions,
): HomeGestureController {
  const longPressDelayMs = options.longPressDelayMs ?? DEFAULT_LONG_PRESS_MS;
  const moveTolerancePx = options.moveTolerancePx ?? DEFAULT_MOVE_TOLERANCE_PX;
  const swipeUpMinDistancePx = options.swipeUpMinDistancePx ?? DEFAULT_SWIPE_UP_MIN_DISTANCE_PX;
  const swipeUpVerticalRatio = options.swipeUpVerticalRatio ?? DEFAULT_SWIPE_UP_VERTICAL_RATIO;
  const edgeInsets = options.edgeInsets ?? DEFAULT_SYSTEM_EDGE_INSETS;
  const setTimer = options.setTimer ?? ((fn, ms) => globalThis.setTimeout(fn, ms));
  const clearTimer = options.clearTimer ?? ((id) => globalThis.clearTimeout(id));

  let activePointerId: number | null = null;
  const activePointers = new Set<number>();
  let startX = 0;
  let startY = 0;
  let longPressTimer: ReturnType<typeof setTimeout> | null = null;
  let handled = false;

  function clearLongPressTimer(): void {
    if (longPressTimer !== null) {
      clearTimer(longPressTimer);
      longPressTimer = null;
    }
  }

  function reset(): void {
    clearLongPressTimer();
    activePointerId = null;
    handled = false;
  }

  function handleAbort(pointerId?: number): void {
    if (pointerId !== undefined) {
      activePointers.delete(pointerId);
    } else {
      activePointers.clear();
    }
    if (pointerId === undefined || activePointerId === pointerId) {
      reset();
    }
  }

  return {
    onPointerDown(sample, downOptions) {
      if (sample.button !== undefined && sample.button !== 0) {
        return;
      }
      activePointers.add(sample.pointerId);
      if (activePointers.size > 1 || sample.isPrimary === false) {
        reset();
        return;
      }

      const activeEdgeInsets = options.getEdgeInsets ? options.getEdgeInsets() : edgeInsets;
      if (
        isInSystemEdgeZone(sample.clientX, sample.clientY, options.getViewport(), activeEdgeInsets)
      ) {
        reset();
        return;
      }

      reset();
      activePointerId = sample.pointerId;
      startX = sample.clientX;
      startY = sample.clientY;

      if (downOptions?.isBlankArea) {
        longPressTimer = setTimer(() => {
          longPressTimer = null;
          if (activePointerId !== sample.pointerId || handled) {
            return;
          }
          handled = true;
          options.onBlankLongPress(sample.pointerId);
        }, longPressDelayMs);
      }
    },

    onExternalPointerDown(pointerId) {
      if (activePointerId !== null && pointerId !== activePointerId) {
        activePointers.clear();
        reset();
      }
    },

    onPointerMove(sample) {
      if (activePointerId !== sample.pointerId || handled) {
        return;
      }
      if (sample.isInsideTarget === false) {
        clearLongPressTimer();
        return;
      }
      const dx = sample.clientX - startX;
      const dy = sample.clientY - startY;
      if (Math.hypot(dx, dy) > moveTolerancePx) {
        clearLongPressTimer();
      }
      // 上方向への明確なスワイプのみドロワーを開く（下・左右スワイプは無動作）
      const upwardDistance = -dy;
      if (
        upwardDistance >= swipeUpMinDistancePx &&
        upwardDistance >= Math.abs(dx) * swipeUpVerticalRatio
      ) {
        handled = true;
        clearLongPressTimer();
        options.onSwipeUp();
      }
    },

    onPointerUp(sample) {
      activePointers.delete(sample.pointerId);
      if (activePointerId !== sample.pointerId) {
        return;
      }
      if (!handled) {
        const dx = sample.clientX - startX;
        const dy = sample.clientY - startY;
        const upwardDistance = -dy;
        if (
          upwardDistance >= swipeUpMinDistancePx &&
          upwardDistance >= Math.abs(dx) * swipeUpVerticalRatio
        ) {
          handled = true;
          options.onSwipeUp();
        }
      }
      reset();
    },

    onPointerLeave(pointerId) {
      if (pointerId === undefined || activePointerId === pointerId) {
        clearLongPressTimer();
      }
    },

    onLostPointerCapture(pointerId) {
      handleAbort(pointerId);
    },

    onPointerCancel(pointerId) {
      handleAbort(pointerId);
    },

    hasPendingTimer() {
      return longPressTimer !== null;
    },

    isTracking() {
      return activePointerId !== null || activePointers.size > 0;
    },

    cancel() {
      activePointers.clear();
      reset();
    },

    dispose() {
      activePointers.clear();
      reset();
    },
  };
}

export interface GhostClickGuardOptions {
  suppressWindowMs?: number;
  now?: () => number;
}

export interface GhostClickGuard {
  /** 長押し成立直後（指がまだ画面に触れている状態）から、指離し直後の合成 click 1 回を抑止予約する */
  armWhilePointerDown(pointerId: number): void;
  /** 領域外リリース直後（pointerup 済み）の合成 click 1 回を抑止予約する */
  armAfterPointerUp(): void;
  /** 新しいユーザー操作（pointerdown / keydown）開始時に残存抑止を即座に解除する */
  onNewInteraction(): void;
  onPointerUp(pointerId: number): void;
  onPointerCancel(pointerId: number): void;
  shouldPreventTouchEnd(): boolean;
  /** 合成 click を抑止すべきなら true を返して即座に消費する（detail === 0 のキーボード/A11y click は抑止しない） */
  consumeClickSuppression(detail?: number): boolean;
  isArmed(): boolean;
  reset(): void;
}

/**
 * タッチ長押しで操作シートや設定画面がオーバーレイ表示された直後に指を離した際、
 * ブラウザが新しく前面に出た要素（シート背景・アクションボタン等）へ送る
 * 互換 click（ゴースト click）を 1 回限り抑止するための純粋状態機械。
 */
export function createGhostClickGuard(options: GhostClickGuardOptions = {}): GhostClickGuard {
  const suppressWindowMs = options.suppressWindowMs ?? DEFAULT_CLICK_SUPPRESS_WINDOW_MS;
  const now = options.now ?? (() => Date.now());

  let awaitingPointerId: number | null = null;
  let suppressUntilMs: number | null = null;

  return {
    armWhilePointerDown(pointerId) {
      awaitingPointerId = pointerId;
      suppressUntilMs = null;
    },

    armAfterPointerUp() {
      awaitingPointerId = null;
      suppressUntilMs = now() + suppressWindowMs;
    },

    onNewInteraction() {
      awaitingPointerId = null;
      suppressUntilMs = null;
    },

    onPointerUp(pointerId) {
      if (awaitingPointerId !== null && awaitingPointerId === pointerId) {
        awaitingPointerId = null;
        suppressUntilMs = now() + suppressWindowMs;
      }
    },

    onPointerCancel(pointerId) {
      if (awaitingPointerId !== null && awaitingPointerId === pointerId) {
        awaitingPointerId = null;
        suppressUntilMs = null;
      }
    },

    shouldPreventTouchEnd() {
      if (awaitingPointerId !== null) {
        return true;
      }
      if (suppressUntilMs !== null) {
        if (now() <= suppressUntilMs) {
          return true;
        }
        suppressUntilMs = null;
      }
      return false;
    },

    consumeClickSuppression(detail = 1) {
      // キーボード Enter/Space や TalkBack 等の非ポインター click は抑止しない
      if (detail === 0) {
        return false;
      }
      if (awaitingPointerId !== null) {
        awaitingPointerId = null;
        suppressUntilMs = null;
        return true;
      }
      if (suppressUntilMs === null) {
        return false;
      }
      const shouldSuppress = now() <= suppressUntilMs;
      suppressUntilMs = null;
      return shouldSuppress;
    },

    isArmed() {
      if (awaitingPointerId !== null) {
        return true;
      }
      if (suppressUntilMs !== null) {
        if (now() <= suppressUntilMs) {
          return true;
        }
        suppressUntilMs = null;
      }
      return false;
    },

    reset() {
      awaitingPointerId = null;
      suppressUntilMs = null;
    },
  };
}

const globalGhostClickGuard = createGhostClickGuard();
let globalGhostListenersAttached = false;
let globalGhostExpiryTimer: ReturnType<typeof setTimeout> | null = null;

function clearGlobalGhostExpiryTimer(): void {
  if (globalGhostExpiryTimer !== null) {
    globalThis.clearTimeout(globalGhostExpiryTimer);
    globalGhostExpiryTimer = null;
  }
}

function detachGlobalGhostListeners(): void {
  clearGlobalGhostExpiryTimer();
  if (!globalGhostListenersAttached || typeof window === "undefined") {
    return;
  }
  globalGhostListenersAttached = false;
  window.removeEventListener("pointerdown", handleGlobalGhostPointerDown, true);
  window.removeEventListener("keydown", handleGlobalGhostKeyDown, true);
  window.removeEventListener("pointerup", handleGlobalGhostPointerUp, true);
  window.removeEventListener("pointercancel", handleGlobalGhostPointerCancel, true);
  window.removeEventListener("touchend", handleGlobalGhostTouchEnd, true);
  window.removeEventListener("click", handleGlobalGhostClick, true);
  window.removeEventListener("blur", handleGlobalGhostBlur);
}

function syncGlobalGhostListeners(): void {
  if (!globalGhostClickGuard.isArmed()) {
    detachGlobalGhostListeners();
  }
}

function scheduleGlobalGhostExpiry(): void {
  clearGlobalGhostExpiryTimer();
  globalGhostExpiryTimer = globalThis.setTimeout(() => {
    globalGhostExpiryTimer = null;
    globalGhostClickGuard.reset();
    detachGlobalGhostListeners();
  }, DEFAULT_CLICK_SUPPRESS_WINDOW_MS + 20);
}

function handleGlobalGhostPointerDown(): void {
  globalGhostClickGuard.onNewInteraction();
  detachGlobalGhostListeners();
}

function handleGlobalGhostKeyDown(): void {
  globalGhostClickGuard.onNewInteraction();
  detachGlobalGhostListeners();
}

function handleGlobalGhostPointerUp(event: PointerEvent): void {
  globalGhostClickGuard.onPointerUp(event.pointerId);
  if (globalGhostClickGuard.isArmed()) {
    scheduleGlobalGhostExpiry();
  } else {
    detachGlobalGhostListeners();
  }
}

function handleGlobalGhostPointerCancel(event: PointerEvent): void {
  globalGhostClickGuard.onPointerCancel(event.pointerId);
  syncGlobalGhostListeners();
}

function handleGlobalGhostTouchEnd(event: TouchEvent): void {
  if (globalGhostClickGuard.shouldPreventTouchEnd() && event.cancelable) {
    // 長押し直後の指離しによる互換 mousedown / mouseup / click の生成自体を防ぐ
    event.preventDefault();
  }
}

function handleGlobalGhostClick(event: MouseEvent): void {
  if (globalGhostClickGuard.consumeClickSuppression(event.detail)) {
    event.preventDefault();
    event.stopImmediatePropagation();
    detachGlobalGhostListeners();
    return;
  }
  syncGlobalGhostListeners();
}

function handleGlobalGhostBlur(): void {
  globalGhostClickGuard.reset();
  detachGlobalGhostListeners();
}

function attachGlobalGhostListeners(): void {
  if (globalGhostListenersAttached || typeof window === "undefined") {
    return;
  }
  globalGhostListenersAttached = true;
  window.addEventListener("pointerdown", handleGlobalGhostPointerDown, true);
  window.addEventListener("keydown", handleGlobalGhostKeyDown, true);
  window.addEventListener("pointerup", handleGlobalGhostPointerUp, true);
  window.addEventListener("pointercancel", handleGlobalGhostPointerCancel, true);
  window.addEventListener("touchend", handleGlobalGhostTouchEnd, { capture: true, passive: false });
  window.addEventListener("click", handleGlobalGhostClick, true);
  window.addEventListener("blur", handleGlobalGhostBlur);
}

/**
 * 長押し成立後または領域外リリース直後の 1 回限りのゴースト click を抑止する。
 * 抑止が必要な短時間のみ window キャプチャリスナーを張り、消費または次回操作開始で即座に解放する。
 */
export function armGlobalPostGestureClickGuard(
  mode: "awaiting_up" | "after_up",
  pointerId?: number,
): void {
  if (typeof window === "undefined") {
    return;
  }
  if (mode === "awaiting_up" && pointerId !== undefined) {
    clearGlobalGhostExpiryTimer();
    globalGhostClickGuard.armWhilePointerDown(pointerId);
    attachGlobalGhostListeners();
    return;
  }
  globalGhostClickGuard.armAfterPointerUp();
  attachGlobalGhostListeners();
  scheduleGlobalGhostExpiry();
}

export function resetGlobalPostGestureClickGuard(): void {
  globalGhostClickGuard.reset();
  detachGlobalGhostListeners();
}

export interface SafeTapControllerOptions {
  longPressCancelMs?: number;
  moveTolerancePx?: number;
  swipeUpMinDistancePx?: number;
  swipeUpVerticalRatio?: number;
  clickSuppressWindowMs?: number;
  edgeInsets?: EdgeExclusionInsets;
  getEdgeInsets?: () => EdgeExclusionInsets;
  getViewport?: () => ViewportRect;
  onPressedChange?: (pressed: boolean) => void;
  onSwipeUp?: (pointerId: number, phase: "move" | "up") => void;
  onLongPressCancel?: (pointerId: number) => void;
  onOutsideRelease?: (pointerId: number) => void;
  now?: () => number;
  setTimer?: (fn: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

export interface SafeTapController {
  onPointerDown(sample: PointerSample): void;
  onExternalPointerDown(pointerId: number): void;
  onPointerMove(sample: PointerSample): void;
  onPointerUp(sample: PointerSample): void;
  onPointerLeave(pointerId?: number): void;
  onLostPointerCapture(pointerId?: number): void;
  onPointerCancel(pointerId?: number): void;
  consumeClickSuppression(detail?: number): boolean;
  isPressed(): boolean;
  hasPendingTimer(): boolean;
  isTracking(): boolean;
  cancel(): void;
  dispose(): void;
}

/**
 * 時計・日付などの「短タップのみ有効・長押し機能なし・上スワイプ共存」操作向けコントローラ。
 * - 長押し (>= 500ms)・移動 (> 10px)・領域外離脱・マルチタッチ（別要素／空白領域またぎ含む）・
 *   pointercancel・lostpointercapture で押下演出と起動を確実に抑止する。
 * - OS 端除外領域外からの上スワイプはドロワー開放へ連携しつつ、合成 click を抑止する。
 * - キーボード (Enter/Space) や TalkBack 由来の非ポインター click (detail === 0) は抑止しない。
 */
export function createSafeTapController(options: SafeTapControllerOptions = {}): SafeTapController {
  const longPressCancelMs = options.longPressCancelMs ?? DEFAULT_LONG_PRESS_MS;
  const moveTolerancePx = options.moveTolerancePx ?? DEFAULT_MOVE_TOLERANCE_PX;
  const swipeUpMinDistancePx = options.swipeUpMinDistancePx ?? DEFAULT_SWIPE_UP_MIN_DISTANCE_PX;
  const swipeUpVerticalRatio = options.swipeUpVerticalRatio ?? DEFAULT_SWIPE_UP_VERTICAL_RATIO;
  const clickSuppressWindowMs = options.clickSuppressWindowMs ?? DEFAULT_CLICK_SUPPRESS_WINDOW_MS;
  const edgeInsets = options.edgeInsets ?? DEFAULT_SYSTEM_EDGE_INSETS;
  const now = options.now ?? (() => Date.now());
  const setTimer = options.setTimer ?? ((fn, ms) => globalThis.setTimeout(fn, ms));
  const clearTimer = options.clearTimer ?? ((id) => globalThis.clearTimeout(id));

  let activePointerId: number | null = null;
  const activePointers = new Set<number>();
  let startX = 0;
  let startY = 0;
  let startedInEdgeZone = false;
  let pressed = false;
  let timerId: ReturnType<typeof setTimeout> | null = null;
  let longPressed = false;
  let movedBeyondTolerance = false;
  let leftTarget = false;
  let multiTouchAborted = false;
  let swipeHandled = false;
  let suppressNextClickUntilMs: number | null = null;

  function setPressed(next: boolean): void {
    if (pressed === next) {
      return;
    }
    pressed = next;
    options.onPressedChange?.(next);
  }

  function clearPendingTimer(): void {
    if (timerId !== null) {
      clearTimer(timerId);
      timerId = null;
    }
  }

  function resetActivePointer(): void {
    clearPendingTimer();
    setPressed(false);
    activePointerId = null;
    startedInEdgeZone = false;
    longPressed = false;
    movedBeyondTolerance = false;
    leftTarget = false;
    multiTouchAborted = false;
    swipeHandled = false;
  }

  function handleAbort(pointerId?: number): void {
    if (pointerId !== undefined) {
      activePointers.delete(pointerId);
    } else {
      activePointers.clear();
    }
    if (pointerId === undefined || activePointerId === pointerId) {
      if (activePointerId !== null) {
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
      }
      resetActivePointer();
    }
  }

  function isUpwardSwipe(dx: number, dy: number): boolean {
    const upwardDistance = -dy;
    return (
      upwardDistance >= swipeUpMinDistancePx &&
      upwardDistance >= Math.abs(dx) * swipeUpVerticalRatio
    );
  }

  return {
    onPointerDown(sample) {
      if (sample.button !== undefined && sample.button !== 0) {
        return;
      }

      const hadActiveBefore = activePointerId !== null || activePointers.size > 0;
      activePointers.add(sample.pointerId);

      if (hadActiveBefore || activePointers.size > 1 || sample.isPrimary === false) {
        multiTouchAborted = true;
        clearPendingTimer();
        setPressed(false);
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
        return;
      }

      // 新しい単一タッチ開始時に前回のワンショット抑止を確実にクリアして正常タップへ復帰する
      suppressNextClickUntilMs = null;
      resetActivePointer();
      activePointerId = sample.pointerId;
      startX = sample.clientX;
      startY = sample.clientY;

      if (options.getViewport) {
        const activeEdgeInsets = options.getEdgeInsets ? options.getEdgeInsets() : edgeInsets;
        startedInEdgeZone = isInSystemEdgeZone(
          sample.clientX,
          sample.clientY,
          options.getViewport(),
          activeEdgeInsets,
        );
      } else {
        startedInEdgeZone = false;
      }

      setPressed(true);
      timerId = setTimer(() => {
        timerId = null;
        if (activePointerId !== sample.pointerId) {
          return;
        }
        longPressed = true;
        setPressed(false);
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
        options.onLongPressCancel?.(sample.pointerId);
      }, longPressCancelMs);
    },

    onExternalPointerDown(pointerId) {
      if (activePointerId !== null && pointerId !== activePointerId) {
        multiTouchAborted = true;
        clearPendingTimer();
        setPressed(false);
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
      }
    },

    onPointerMove(sample) {
      if (activePointerId !== sample.pointerId || swipeHandled) {
        return;
      }
      if (sample.isInsideTarget === false) {
        leftTarget = true;
        clearPendingTimer();
        setPressed(false);
      }
      const dx = sample.clientX - startX;
      const dy = sample.clientY - startY;
      if (Math.hypot(dx, dy) > moveTolerancePx) {
        movedBeyondTolerance = true;
        clearPendingTimer();
        setPressed(false);
      }
      if (!multiTouchAborted && !startedInEdgeZone && options.onSwipeUp && isUpwardSwipe(dx, dy)) {
        swipeHandled = true;
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
        resetActivePointer();
        options.onSwipeUp(sample.pointerId, "move");
      }
    },

    onPointerUp(sample) {
      activePointers.delete(sample.pointerId);
      if (activePointerId !== sample.pointerId) {
        return;
      }

      const dx = sample.clientX - startX;
      const dy = sample.clientY - startY;
      if (
        !swipeHandled &&
        !multiTouchAborted &&
        !longPressed &&
        !startedInEdgeZone &&
        options.onSwipeUp &&
        isUpwardSwipe(dx, dy)
      ) {
        swipeHandled = true;
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
        resetActivePointer();
        options.onSwipeUp(sample.pointerId, "up");
        return;
      }

      const didLongPress = longPressed;
      const didSwipe = swipeHandled;
      const didMultiTouch = multiTouchAborted;
      const didMove = movedBeyondTolerance;
      const releasedOutside = sample.isInsideTarget === false || leftTarget;
      resetActivePointer();

      if (didLongPress || didSwipe || didMultiTouch || didMove || releasedOutside) {
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
      }
      if (!didLongPress && !didSwipe && !didMultiTouch && releasedOutside) {
        options.onOutsideRelease?.(sample.pointerId);
      }
    },

    onPointerLeave(pointerId) {
      if (pointerId === undefined || activePointerId === pointerId) {
        leftTarget = true;
        clearPendingTimer();
        setPressed(false);
      }
    },

    onLostPointerCapture(pointerId) {
      handleAbort(pointerId);
    },

    onPointerCancel(pointerId) {
      handleAbort(pointerId);
    },

    consumeClickSuppression(detail = 1) {
      // キーボード Enter/Space や TalkBack 等の非ポインター click は抑止しない
      if (detail === 0) {
        return false;
      }
      if (suppressNextClickUntilMs === null) {
        return false;
      }
      const shouldSuppress = now() <= suppressNextClickUntilMs;
      suppressNextClickUntilMs = null;
      return shouldSuppress;
    },

    isPressed() {
      return pressed;
    },

    hasPendingTimer() {
      return timerId !== null;
    },

    isTracking() {
      return activePointerId !== null || activePointers.size > 0;
    },

    cancel() {
      activePointers.clear();
      resetActivePointer();
    },

    dispose() {
      activePointers.clear();
      resetActivePointer();
      suppressNextClickUntilMs = null;
    },
  };
}

export interface HitBoundsRect {
  left: number;
  right: number;
  top: number;
  bottom: number;
}

export interface PseudoBoxOffsets {
  top?: number;
  right?: number;
  bottom?: number;
  left?: number;
}

/**
 * position: absolute な擬似要素 (::after 等) で透過タップ領域を拡張した要素について、
 * 要素本体の矩形と擬似要素の拡張領域を統合した実効ヒット判定矩形を計算する。
 * CSS の top/right/bottom/left の符号規約（負値で外側へ拡張）に従う。
 */
export function computeExpandedHitRect(
  baseRect: HitBoundsRect,
  pseudoOffsets?: PseudoBoxOffsets | null,
): HitBoundsRect {
  if (!pseudoOffsets) {
    return baseRect;
  }
  const topOffset = Number.isFinite(pseudoOffsets.top) ? (pseudoOffsets.top as number) : 0;
  const rightOffset = Number.isFinite(pseudoOffsets.right) ? (pseudoOffsets.right as number) : 0;
  const bottomOffset = Number.isFinite(pseudoOffsets.bottom) ? (pseudoOffsets.bottom as number) : 0;
  const leftOffset = Number.isFinite(pseudoOffsets.left) ? (pseudoOffsets.left as number) : 0;

  return {
    left: Math.min(baseRect.left, baseRect.left + leftOffset),
    right: Math.max(baseRect.right, baseRect.right - rightOffset),
    top: Math.min(baseRect.top, baseRect.top + topOffset),
    bottom: Math.max(baseRect.bottom, baseRect.bottom - bottomOffset),
  };
}
