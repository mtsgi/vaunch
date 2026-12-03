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
  onLongPress: () => void;
  now?: () => number;
  setTimer?: (fn: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

export interface LongPressController {
  onPointerDown(sample: PointerSample): void;
  onPointerMove(sample: PointerSample): void;
  onPointerUp(sample: PointerSample): void;
  onPointerCancel(pointerId?: number): void;
  /**
   * 長押し直後の 1 回限りの合成 click のみを抑止する。
   * 消費後・期限切れ・次回の新規 pointerdown で自動的に解除され、次の正常タップを抑止しない。
   */
  consumeClickSuppression(): boolean;
  cancel(): void;
  dispose(): void;
}

/**
 * アプリ行などでの長押し操作とタップ起動の競合を防ぐコントローラ。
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
        options.onLongPress();
      }, delayMs);
    },

    onPointerMove(sample) {
      if (activePointerId !== sample.pointerId || timerId === null) {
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
      resetActivePointer();
      if (didFire) {
        // pointerup の直後に発生する合成 click の 1 回分のみ抑止ウィンドウを更新する
        suppressNextClickUntilMs = now() + clickSuppressWindowMs;
      }
    },

    onPointerCancel(pointerId) {
      if (pointerId !== undefined) {
        activePointers.delete(pointerId);
      } else {
        activePointers.clear();
      }
      if (pointerId === undefined || activePointerId === pointerId) {
        resetActivePointer();
      }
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
  getViewport: () => ViewportRect;
  onSwipeUp: () => void;
  onBlankLongPress: () => void;
  setTimer?: (fn: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

export interface HomeGestureController {
  onPointerDown(sample: PointerSample, options?: { isBlankArea?: boolean }): void;
  onPointerMove(sample: PointerSample): void;
  onPointerUp(sample: PointerSample): void;
  onPointerCancel(pointerId?: number): void;
  cancel(): void;
  dispose(): void;
}

/**
 * ホーム画面の上スワイプ（ドロワー開放）と空白長押し（設定開放）を制御する。
 * OS 端ジェスチャー領域・マルチタッチ・未対応方向（下/左右スワイプ）を除外する。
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

      if (isInSystemEdgeZone(sample.clientX, sample.clientY, options.getViewport(), edgeInsets)) {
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
          options.onBlankLongPress();
        }, longPressDelayMs);
      }
    },

    onPointerMove(sample) {
      if (activePointerId !== sample.pointerId || handled) {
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

    onPointerCancel(pointerId) {
      if (pointerId !== undefined) {
        activePointers.delete(pointerId);
      } else {
        activePointers.clear();
      }
      if (pointerId === undefined || activePointerId === pointerId) {
        reset();
      }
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
