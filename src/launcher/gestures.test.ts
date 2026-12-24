import { describe, expect, it } from "vite-plus/test";
import {
  computeExpandedHitRect,
  createGhostClickGuard,
  createHomeGestureController,
  createLongPressController,
  createSafeTapController,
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
    expect(ctrl.hasPendingTimer()).toBe(true);
    ctrl.dispose();
    expect(timers.pendingCount()).toBe(0);
    expect(ctrl.hasPendingTimer()).toBe(false);
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);
  });

  it("cancels long press on pointermove outside target bounds, pointerleave, lostpointercapture, and outside release without breaking next tap", () => {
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

    // 1. Small movement (< 10px) crossing outside target element bounds -> cancels immediately
    //    and suppresses stray synthetic click once without affecting next normal tap
    ctrl.onPointerDown({ pointerId: 10, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    expect(ctrl.hasPendingTimer()).toBe(true);
    ctrl.onPointerMove({ pointerId: 10, clientX: 103, clientY: 100, isInsideTarget: false });
    expect(ctrl.hasPendingTimer()).toBe(false);
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);
    ctrl.onPointerUp({ pointerId: 10, clientX: 103, clientY: 100, isInsideTarget: false });
    expect(ctrl.isTracking()).toBe(false);
    expect(ctrl.consumeClickSuppression()).toBe(true);
    expect(ctrl.consumeClickSuppression()).toBe(false);

    // 2. Pointer leaves element (e.g. mouse drag out) and releases outside -> no stray timer or activePointer leak
    ctrl.onPointerDown({ pointerId: 11, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    ctrl.onPointerLeave(11);
    expect(ctrl.hasPendingTimer()).toBe(false);
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);
    // Window-level pointerup cleans up pointer tracking
    ctrl.onPointerUp({ pointerId: 11, clientX: 140, clientY: 100, isInsideTarget: false });
    expect(ctrl.isTracking()).toBe(false);
    // Even if browser does not fire click after mouse leave, next normal tap clears suppression immediately
    ctrl.onPointerDown({ pointerId: 110, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    timers.advanceBy(60);
    ctrl.onPointerUp({ pointerId: 110, clientX: 100, clientY: 100, isInsideTarget: true });
    expect(ctrl.consumeClickSuppression()).toBe(false);

    // 3. lostpointercapture cancels pending timer and cleans tracking
    ctrl.onPointerDown({ pointerId: 12, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    expect(ctrl.hasPendingTimer()).toBe(true);
    ctrl.onLostPointerCapture(12);
    expect(ctrl.hasPendingTimer()).toBe(false);
    expect(ctrl.isTracking()).toBe(false);
    timers.advanceBy(600);
    expect(longPressCount).toBe(0);

    // 4. Subsequent normal long-press + click suppression still works cleanly
    ctrl.onPointerDown({ pointerId: 13, clientX: 100, clientY: 100, button: 0, isPrimary: true });
    timers.advanceBy(500);
    expect(longPressCount).toBe(1);
    // Leaving after long press already fired keeps one-shot click suppression intact
    ctrl.onPointerLeave(13);
    ctrl.onPointerUp({ pointerId: 13, clientX: 100, clientY: 100 });
    expect(ctrl.consumeClickSuppression()).toBe(true);
    expect(ctrl.consumeClickSuppression()).toBe(false);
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

  it("cancels home blank long press on pointerleave, out-of-bounds move, and lostpointercapture", () => {
    const timers = createFakeTimers();
    let blankLongPresses = 0;

    const ctrl = createHomeGestureController({
      getViewport: () => ({ width: 390, height: 844 }),
      onSwipeUp: () => {},
      onBlankLongPress: () => {
        blankLongPresses += 1;
      },
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    ctrl.onPointerDown(
      { pointerId: 1, clientX: 180, clientY: 450, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerLeave(1);
    expect(ctrl.hasPendingTimer()).toBe(false);
    timers.advanceBy(600);
    expect(blankLongPresses).toBe(0);
    ctrl.onPointerUp({ pointerId: 1, clientX: 180, clientY: 450 });

    ctrl.onPointerDown(
      { pointerId: 2, clientX: 180, clientY: 450, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 2, clientX: 182, clientY: 450, isInsideTarget: false });
    expect(ctrl.hasPendingTimer()).toBe(false);
    timers.advanceBy(600);
    expect(blankLongPresses).toBe(0);
    ctrl.onLostPointerCapture(2);
    expect(ctrl.isTracking()).toBe(false);
  });

  it("adapts edge exclusion zone dynamically when getEdgeInsets changes (rotation, 3-button nav, back sensitivity)", () => {
    const timers = createFakeTimers();
    let swipeUps = 0;
    let currentEdgeInsets = { left: 24, right: 24, top: 36, bottom: 36 };
    let currentViewport = { width: 390, height: 844 };

    const ctrl = createHomeGestureController({
      getViewport: () => currentViewport,
      getEdgeInsets: () => currentEdgeInsets,
      onSwipeUp: () => {
        swipeUps += 1;
      },
      onBlankLongPress: () => {},
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    // At x=350 (40px from right edge) with 24px right inset -> allowed
    ctrl.onPointerDown(
      { pointerId: 1, clientX: 350, clientY: 500, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 1, clientX: 350, clientY: 420 });
    ctrl.onPointerUp({ pointerId: 1, clientX: 350, clientY: 420 });
    expect(swipeUps).toBe(1);

    // Switch to landscape with 48px 3-button nav on right edge + 52px cutout on left edge
    currentViewport = { width: 844, height: 390 };
    currentEdgeInsets = { left: 52, right: 48, top: 36, bottom: 36 };

    // Inside right 3-button nav zone (x=805 -> 39px from right < 48px) -> ignored
    ctrl.onPointerDown(
      { pointerId: 2, clientX: 805, clientY: 240, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 2, clientX: 805, clientY: 160 });
    ctrl.onPointerUp({ pointerId: 2, clientX: 805, clientY: 160 });
    expect(swipeUps).toBe(1);

    // Inside left cutout zone (x=45 < 52px) -> ignored
    ctrl.onPointerDown(
      { pointerId: 3, clientX: 45, clientY: 240, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 3, clientX: 45, clientY: 160 });
    ctrl.onPointerUp({ pointerId: 3, clientX: 45, clientY: 160 });
    expect(swipeUps).toBe(1);

    // Inside safe interior (x=420, y=240) -> allowed
    ctrl.onPointerDown(
      { pointerId: 4, clientX: 420, clientY: 240, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 4, clientX: 420, clientY: 160 });
    ctrl.onPointerUp({ pointerId: 4, clientX: 420, clientY: 160 });
    expect(swipeUps).toBe(2);
  });
});

describe("createGhostClickGuard", () => {
  it("stays armed across long holds after long-press fires, suppresses the release touchend/click once, and never blocks detail=0 or next interaction", () => {
    let nowMs = 1_000;
    const guard = createGhostClickGuard({
      suppressWindowMs: 450,
      now: () => nowMs,
    });

    // Long press fires while finger (pointerId=7) is still held down
    guard.armWhilePointerDown(7);
    expect(guard.isArmed()).toBe(true);
    expect(guard.shouldPreventTouchEnd()).toBe(true);

    // User holds finger down for 2 more seconds after sheet opened -> still armed!
    nowMs += 2_000;
    expect(guard.isArmed()).toBe(true);
    expect(guard.shouldPreventTouchEnd()).toBe(true);

    // Keyboard / TalkBack click (detail === 0) is never suppressed
    expect(guard.consumeClickSuppression(0)).toBe(false);
    expect(guard.isArmed()).toBe(true);

    // User finally lifts finger -> transitions to short post-up suppression window
    guard.onPointerUp(7);
    expect(guard.shouldPreventTouchEnd()).toBe(true);
    // Synthetic browser ghost click (detail === 1) is suppressed once and immediately disarms
    expect(guard.consumeClickSuppression(1)).toBe(true);
    expect(guard.isArmed()).toBe(false);
    expect(guard.consumeClickSuppression(1)).toBe(false);
  });

  it("immediately disarms on new pointerdown/keydown or pointercancel so next normal tap is never swallowed", () => {
    let nowMs = 5_000;
    const guard = createGhostClickGuard({
      suppressWindowMs: 450,
      now: () => nowMs,
    });

    // Case 1: outside release arms post-up suppression, no ghost click fires, user taps immediately 20ms later
    guard.armAfterPointerUp();
    expect(guard.isArmed()).toBe(true);
    nowMs += 20;
    guard.onNewInteraction();
    expect(guard.isArmed()).toBe(false);
    expect(guard.shouldPreventTouchEnd()).toBe(false);
    expect(guard.consumeClickSuppression(1)).toBe(false);

    // Case 2: pointercancel while waiting for finger lift clears guard
    guard.armWhilePointerDown(9);
    guard.onPointerCancel(9);
    expect(guard.isArmed()).toBe(false);
    expect(guard.consumeClickSuppression(1)).toBe(false);

    // Case 3: expires automatically after suppressWindowMs
    guard.armAfterPointerUp();
    nowMs += 500;
    expect(guard.isArmed()).toBe(false);
    expect(guard.consumeClickSuppression(1)).toBe(false);
  });
});

describe("createHomeGestureController cross-element multi-touch", () => {
  it("cancels blank long press and swipe when an external pointer starts on another element", () => {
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

    ctrl.onPointerDown(
      { pointerId: 1, clientX: 200, clientY: 500, button: 0 },
      { isBlankArea: true },
    );
    expect(ctrl.hasPendingTimer()).toBe(true);
    // Second finger touches Clock/Date outside HomeScreen blank handler
    ctrl.onExternalPointerDown(2);
    expect(ctrl.hasPendingTimer()).toBe(false);
    expect(ctrl.isTracking()).toBe(false);
    timers.advanceBy(600);
    expect(blankLongPresses).toBe(0);

    // Moving/releasing the original finger must not open drawer
    ctrl.onPointerMove({ pointerId: 1, clientX: 200, clientY: 380 });
    ctrl.onPointerUp({ pointerId: 1, clientX: 200, clientY: 380 });
    expect(swipeUps).toBe(0);

    // Next single-finger gesture still works cleanly
    ctrl.onPointerDown(
      { pointerId: 3, clientX: 200, clientY: 500, button: 0 },
      { isBlankArea: true },
    );
    ctrl.onPointerMove({ pointerId: 3, clientX: 200, clientY: 410 });
    ctrl.onPointerUp({ pointerId: 3, clientX: 200, clientY: 410 });
    expect(swipeUps).toBe(1);
  });
});

describe("createSafeTapController", () => {
  it("allows normal short tap, toggles pressed state, and never suppresses keyboard/TalkBack click (detail=0)", () => {
    const timers = createFakeTimers();
    const pressedHistory: boolean[] = [];

    const ctrl = createSafeTapController({
      getViewport: () => ({ width: 390, height: 844 }),
      onPressedChange: (pressed) => {
        pressedHistory.push(pressed);
      },
      now: timers.now,
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    ctrl.onPointerDown({ pointerId: 1, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    expect(ctrl.isPressed()).toBe(true);
    timers.advanceBy(120);
    ctrl.onPointerUp({ pointerId: 1, clientX: 82, clientY: 162, isInsideTarget: true });
    expect(ctrl.isPressed()).toBe(false);
    expect(pressedHistory).toEqual([true, false]);
    expect(ctrl.consumeClickSuppression(1)).toBe(false);
    expect(ctrl.consumeClickSuppression(0)).toBe(false);
  });

  it("cancels and suppresses click on long press (>= 500ms) and recovers on the next short tap", () => {
    const timers = createFakeTimers();
    let longPressCancels = 0;

    const ctrl = createSafeTapController({
      longPressCancelMs: 500,
      getViewport: () => ({ width: 390, height: 844 }),
      onLongPressCancel: () => {
        longPressCancels += 1;
      },
      now: timers.now,
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    ctrl.onPointerDown({ pointerId: 1, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    expect(ctrl.isPressed()).toBe(true);
    timers.advanceBy(500);
    expect(ctrl.isPressed()).toBe(false);
    expect(longPressCancels).toBe(1);

    ctrl.onPointerUp({ pointerId: 1, clientX: 80, clientY: 160, isInsideTarget: true });
    expect(ctrl.consumeClickSuppression(1)).toBe(true);
    expect(ctrl.consumeClickSuppression(1)).toBe(false);

    // Next normal short tap works immediately even if previous synthetic click never fired
    ctrl.onPointerDown({ pointerId: 2, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    timers.advanceBy(500);
    ctrl.onPointerUp({ pointerId: 2, clientX: 80, clientY: 160, isInsideTarget: true });
    timers.advanceBy(40);
    ctrl.onPointerDown({ pointerId: 3, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    timers.advanceBy(80);
    ctrl.onPointerUp({ pointerId: 3, clientX: 80, clientY: 160, isInsideTarget: true });
    expect(ctrl.consumeClickSuppression(1)).toBe(false);
  });

  it("suppresses click on move beyond tolerance, outside release, pointercancel, lostpointercapture, and cross-element multi-touch", () => {
    const timers = createFakeTimers();
    let outsideReleases = 0;

    const ctrl = createSafeTapController({
      moveTolerancePx: 10,
      getViewport: () => ({ width: 390, height: 844 }),
      onOutsideRelease: () => {
        outsideReleases += 1;
      },
      now: timers.now,
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    // 1. Move outside bounds & release outside
    ctrl.onPointerDown({ pointerId: 1, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    ctrl.onPointerMove({ pointerId: 1, clientX: 85, clientY: 160, isInsideTarget: false });
    expect(ctrl.isPressed()).toBe(false);
    ctrl.onPointerUp({ pointerId: 1, clientX: 85, clientY: 160, isInsideTarget: false });
    expect(outsideReleases).toBe(1);
    expect(ctrl.consumeClickSuppression(1)).toBe(true);
    expect(ctrl.consumeClickSuppression(0)).toBe(false);

    // 2. Cross-element multi-touch (second finger on Date or Home blank area)
    ctrl.onPointerDown({ pointerId: 2, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    expect(ctrl.isPressed()).toBe(true);
    ctrl.onExternalPointerDown(3);
    expect(ctrl.isPressed()).toBe(false);
    expect(ctrl.hasPendingTimer()).toBe(false);
    ctrl.onPointerUp({ pointerId: 2, clientX: 80, clientY: 160, isInsideTarget: true });
    expect(ctrl.consumeClickSuppression(1)).toBe(true);

    // 3. pointercancel clears pressed/timer and recovers cleanly on next tap
    ctrl.onPointerDown({ pointerId: 4, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    ctrl.onPointerCancel(4);
    expect(ctrl.isPressed()).toBe(false);
    expect(ctrl.isTracking()).toBe(false);
    expect(ctrl.consumeClickSuppression(1)).toBe(true);

    // 4. lostpointercapture clears pressed/timer and suppresses stray click
    ctrl.onPointerDown({ pointerId: 5, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    ctrl.onLostPointerCapture(5);
    expect(ctrl.isPressed()).toBe(false);
    expect(ctrl.isTracking()).toBe(false);
    expect(ctrl.consumeClickSuppression(1)).toBe(true);

    // 5. Recovery: next normal tap succeeds
    ctrl.onPointerDown({ pointerId: 6, clientX: 80, clientY: 160, button: 0, isPrimary: true });
    timers.advanceBy(60);
    ctrl.onPointerUp({ pointerId: 6, clientX: 80, clientY: 160, isInsideTarget: true });
    expect(ctrl.consumeClickSuppression(1)).toBe(false);
  });

  it("triggers onSwipeUp when swiping upward from clock/date outside OS edge zones and suppresses click", () => {
    const timers = createFakeTimers();
    let swipeUps = 0;

    const ctrl = createSafeTapController({
      getViewport: () => ({ width: 390, height: 844 }),
      getEdgeInsets: () => ({ left: 24, right: 24, top: 40, bottom: 40 }),
      onSwipeUp: () => {
        swipeUps += 1;
      },
      now: timers.now,
      setTimer: timers.setTimer,
      clearTimer: timers.clearTimer,
    });

    // Swipe up starting inside safe zone -> opens drawer once and suppresses click
    ctrl.onPointerDown({ pointerId: 1, clientX: 120, clientY: 220, button: 0, isPrimary: true });
    ctrl.onPointerMove({ pointerId: 1, clientX: 122, clientY: 140, isInsideTarget: false });
    expect(swipeUps).toBe(1);
    expect(ctrl.isPressed()).toBe(false);
    ctrl.onPointerUp({ pointerId: 1, clientX: 122, clientY: 130, isInsideTarget: false });
    expect(swipeUps).toBe(1);
    expect(ctrl.consumeClickSuppression(1)).toBe(true);

    // Swipe up starting in top OS edge zone -> does NOT open drawer
    ctrl.onPointerDown({ pointerId: 2, clientX: 120, clientY: 20, button: 0, isPrimary: true });
    ctrl.onPointerMove({ pointerId: 2, clientX: 120, clientY: -50, isInsideTarget: false });
    ctrl.onPointerUp({ pointerId: 2, clientX: 120, clientY: -60, isInsideTarget: false });
    expect(swipeUps).toBe(1);
  });
});

describe("computeExpandedHitRect", () => {
  it("unions base rect with negative ::after CSS offsets while never shrinking base rect or overlapping upward when top is 0", () => {
    const base = { left: 24, right: 140, top: 180, bottom: 200 };
    expect(computeExpandedHitRect(base, null)).toEqual(base);

    // Matches .clock-trigger--date::after { top: 0; right: -8px; bottom: -12px; left: -8px; }
    const expanded = computeExpandedHitRect(base, {
      top: 0,
      right: -8,
      bottom: -12,
      left: -8,
    });
    expect(expanded).toEqual({
      left: 16,
      right: 148,
      top: 180,
      bottom: 212,
    });

    // Positive insets (shrinking) never shrink below base rect
    expect(computeExpandedHitRect(base, { top: 4, right: 4, bottom: 4, left: 4 })).toEqual(base);
  });
});
