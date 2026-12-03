import { describe, expect, it } from "vite-plus/test";
import {
  createHomeGestureController,
  createLongPressController,
  isInSystemEdgeZone,
} from "./gestures";

function createFakeTimers() {
  let nowMs = 1_000;
  let nextId = 1;
  const timers = new Map<number, { fn: () => void; at: number }>();

  return {
    now: () => nowMs,
    setTimer: (fn: () => void, ms: number) => {
      const id = nextId++;
      timers.set(id, { fn, at: nowMs + ms });
      return id as unknown as ReturnType<typeof setTimeout>;
    },
    clearTimer: (id: ReturnType<typeof setTimeout>) => {
      timers.delete(id as unknown as number);
    },
    advanceBy(ms: number) {
      nowMs += ms;
      for (const [id, entry] of Array.from(timers.entries())) {
        if (entry.at <= nowMs) {
          timers.delete(id);
          entry.fn();
        }
      }
    },
    pendingCount: () => timers.size,
  };
}

describe("isInSystemEdgeZone", () => {
  const viewport = { width: 390, height: 844 };

  it("excludes left, right, top, and bottom OS gesture zones", () => {
    expect(isInSystemEdgeZone(10, 400, viewport)).toBe(true);
    expect(isInSystemEdgeZone(380, 400, viewport)).toBe(true);
    expect(isInSystemEdgeZone(200, 20, viewport)).toBe(true);
    expect(isInSystemEdgeZone(200, 825, viewport)).toBe(true);
    expect(isInSystemEdgeZone(200, 400, viewport)).toBe(false);
  });
});

describe("createLongPressController", () => {
  it("triggers long press after delay, suppresses the immediate synthetic click, and does NOT suppress the next tap", () => {
    const timers = createFakeTimers();
    let longPressCount = 0;
    const ctrl = createLongPressController({
      delayMs: 500,
      onLongPress: () => {
        longPressCount += 1;
      },
      now: timers.now,
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    ctrl.onPointerDown({ pointerId: 1, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    timers.advanceBy(500);
    expect(longPressCount).toBe(1);

    ctrl.onPointerUp({ pointerId: 1, clientX: 100, clientY: 100 });
    // Immediate click after long-press release is suppressed once
    expect(ctrl.consumeClickSuppression()).toBe(true);
    // Subsequent check does not suppress
    expect(ctrl.consumeClickSuppression()).toBe(false);

    // Even if a synthetic click never fired after a long press, starting a new tap clears suppression
    ctrl.onPointerDown({ pointerId: 2, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    timers.advanceBy(500);
    expect(longPressCount).toBe(2);
    ctrl.onPointerUp({ pointerId: 2, clientX: 100, clientY: 100 });

    // Next normal tap begins 50ms later without any intervening click event
    timers.advanceBy(50);
    ctrl.onPointerDown({ pointerId: 3, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    timers.advanceBy(80);
    ctrl.onPointerUp({ pointerId: 3, clientX: 100, clientY: 100 });
    expect(ctrl.consumeClickSuppression()).toBe(false);
    expect(longPressCount).toBe(2);
  });

  it("cancels long press on scroll/movement beyond tolerance, short tap, cancel, multi-touch, or dispose", () => {
    const timers = createFakeTimers();
    let longPressCount = 0;
    const ctrl = createLongPressController({
      delayMs: 500,
      moveTolerancePx: 10,
      onLongPress: () => {
        longPressCount += 1;
      },
      now: timers.now,
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    // Movement > 10px cancels timer
    ctrl.onPointerDown({ pointerId: 1, clientX: 100, clientY: 100, button: 0 });
    ctrl.onPointerMove({ pointerId: 1, clientX: 100, clientY: 120 });
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);
    ctrl.onPointerUp({ pointerId: 1, clientX: 100, clientY: 120 });

    // Short tap does not trigger long press
    ctrl.onPointerDown({ pointerId: 2, clientX: 100, clientY: 100, button: 0 });
    timers.advanceBy(200);
    ctrl.onPointerUp({ pointerId: 2, clientX: 100, clientY: 100 });
    timers.advanceBy(400);
    expect(longPressCount).toBe(0);
    expect(ctrl.consumeClickSuppression()).toBe(false);

    // Multi-touch cancels pending long press
    ctrl.onPointerDown({ pointerId: 3, clientX: 100, clientY: 100, button: 0 });
    ctrl.onPointerDown({ pointerId: 4, clientX: 150, clientY: 100, button: 0 });
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);
    ctrl.onPointerCancel();

    // Dispose releases active timer
    ctrl.onPointerDown({ pointerId: 5, clientX: 100, clientY: 100, button: 0 });
    expect(timers.pendingCount()).toBe(1);
    ctrl.dispose();
    expect(timers.pendingCount()).toBe(0);
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);
  });
});

describe("createHomeGestureController", () => {
  it("opens drawer on upward swipe and ignores downward or horizontal swipes", () => {
    const timers = createFakeTimers();
    let swipeUps = 0;
    let blankLongPresses = 0;

    const ctrl = createHomeGestureController({
      getViewport: () => ({ width: 390, height: 844 }),
      onSwipeUp: () => {
        swipeUps += 1;
      },
      onBlankLongPress: () => {
        blankLongPresses += 1;
      },
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    // Upward swipe in center blank area -> opens drawer once and cancels long-press timer
    ctrl.onPointerDown(
      { pointerId: 1, clientX: 180, clientY: 500, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 1, clientX: 185, clientY: 430 });
    ctrl.onPointerUp({ pointerId: 1, clientX: 185, clientY: 420 });
    timers.advanceBy(600);
    expect(swipeUps).toBe(1);
    expect(blankLongPresses).toBe(0);

    // Downward swipe -> no-op (#13)
    ctrl.onPointerDown(
      { pointerId: 2, clientX: 180, clientY: 300, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 2, clientX: 180, clientY: 420 });
    ctrl.onPointerUp({ pointerId: 2, clientX: 180, clientY: 420 });
    expect(swipeUps).toBe(1);

    // Horizontal swipe -> no-op (#13)
    ctrl.onPointerDown(
      { pointerId: 3, clientX: 180, clientY: 500, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 3, clientX: 280, clientY: 460 });
    ctrl.onPointerUp({ pointerId: 3, clientX: 280, clientY: 460 });
    expect(swipeUps).toBe(1);
  });

  it("opens settings on blank area long press and ignores OS edge zones or non-blank areas", () => {
    const timers = createFakeTimers();
    let swipeUps = 0;
    let blankLongPresses = 0;

    const ctrl = createHomeGestureController({
      getViewport: () => ({ width: 390, height: 844 }),
      onSwipeUp: () => {
        swipeUps += 1;
      },
      onBlankLongPress: () => {
        blankLongPresses += 1;
      },
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    // Blank long press inside safe region -> opens settings
    ctrl.onPointerDown(
      { pointerId: 1, clientX: 180, clientY: 450, button: 0 },
      { isBlankArea: true },
    );
    timers.advanceBy(500);
    expect(blankLongPresses).toBe(1);
    ctrl.onPointerUp({ pointerId: 1, clientX: 180, clientY: 450 });

    // Non-blank area long press -> does not open settings
    ctrl.onPointerDown(
      { pointerId: 2, clientX: 180, clientY: 450, button: 0 },
      { isBlankArea: false },
    );
    timers.advanceBy(600);
    expect(blankLongPresses).toBe(1);
    ctrl.onPointerUp({ pointerId: 2, clientX: 180, clientY: 450 });

    // Bottom system gesture edge swipe-up -> ignored
    ctrl.onPointerDown(
      { pointerId: 3, clientX: 180, clientY: 830, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 3, clientX: 180, clientY: 700 });
    ctrl.onPointerUp({ pointerId: 3, clientX: 180, clientY: 700 });
    expect(swipeUps).toBe(0);
  });
});
