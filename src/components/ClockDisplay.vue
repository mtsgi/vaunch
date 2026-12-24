<script setup lang="ts" vapor>
import { computed, onUnmounted, ref, watch } from "vue";
import { formatClock } from "../launcher/clock";
import {
  armGlobalPostGestureClickGuard,
  computeExpandedHitRect,
  createSafeTapController,
  type EdgeExclusionInsets,
} from "../launcher/gestures";
import { formatHomeTargetAriaLabel, type ResolvedHomeLaunchTarget } from "../launcher/homeTargets";

const {
  now,
  active = true,
  clockInteractive = false,
  dateInteractive = false,
  clockResolved = null,
  dateResolved = null,
  getEdgeInsets,
} = defineProps<{
  now: Date;
  active?: boolean;
  clockInteractive?: boolean;
  dateInteractive?: boolean;
  clockResolved?: ResolvedHomeLaunchTarget | null;
  dateResolved?: ResolvedHomeLaunchTarget | null;
  getEdgeInsets?: () => EdgeExclusionInsets;
}>();

const emit = defineEmits<{
  tapClock: [];
  tapDate: [];
  swipeUp: [];
}>();

const formatted = computed(() => formatClock(now));
const clockBtnRef = ref<HTMLButtonElement | null>(null);
const dateBtnRef = ref<HTMLButtonElement | null>(null);
const clockPressed = ref(false);
const datePressed = ref(false);

let windowListenersAttached = false;

const clockAriaLabel = computed(() => {
  if (clockResolved) {
    return formatHomeTargetAriaLabel("clock", formatted.value.timeText, clockResolved);
  }
  return `${formatted.value.timeText}、時計アプリを起動`;
});

const dateAriaLabel = computed(() => {
  if (dateResolved) {
    return formatHomeTargetAriaLabel("date", formatted.value.dateText, dateResolved);
  }
  return `${formatted.value.dateText}、カレンダーアプリを起動`;
});

function getViewportRect(): { width: number; height: number } {
  return {
    width: typeof window !== "undefined" ? window.innerWidth : 0,
    height: typeof window !== "undefined" ? window.innerHeight : 0,
  };
}

function parseCssPx(value: string): number {
  if (!value || value === "auto") {
    return 0;
  }
  const parsed = Number.parseFloat(value);
  return Number.isFinite(parsed) ? parsed : 0;
}

function isInsideElementBounds(el: HTMLElement | null, clientX: number, clientY: number): boolean {
  if (!el) {
    return true;
  }
  const rect = el.getBoundingClientRect();
  if (rect.width === 0 && rect.height === 0) {
    return true;
  }
  let bounds = {
    left: rect.left,
    right: rect.right,
    top: rect.top,
    bottom: rect.bottom,
  };
  if (typeof window !== "undefined" && typeof window.getComputedStyle === "function") {
    const afterStyle = window.getComputedStyle(el, "::after");
    if (
      afterStyle.position === "absolute" &&
      afterStyle.content !== "none" &&
      afterStyle.content !== "normal"
    ) {
      bounds = computeExpandedHitRect(bounds, {
        top: parseCssPx(afterStyle.top),
        right: parseCssPx(afterStyle.right),
        bottom: parseCssPx(afterStyle.bottom),
        left: parseCssPx(afterStyle.left),
      });
    }
  }
  return (
    clientX >= bounds.left &&
    clientX <= bounds.right &&
    clientY >= bounds.top &&
    clientY <= bounds.bottom
  );
}

function handleSwipeUpFromTrigger(pointerId: number, phase: "move" | "up"): void {
  // 時計／日付領域からの上スワイプでドロワーを開く際、指離し直後のゴーストクリックを抑止する
  if (phase === "move") {
    armGlobalPostGestureClickGuard("awaiting_up", pointerId);
  } else {
    armGlobalPostGestureClickGuard("after_up");
  }
  clockTap.cancel();
  dateTap.cancel();
  detachWindowListeners();
  emit("swipeUp");
}

const clockTap = createSafeTapController({
  getViewport: getViewportRect,
  getEdgeInsets: () =>
    getEdgeInsets ? getEdgeInsets() : { left: 24, right: 24, top: 36, bottom: 36 },
  onPressedChange: (pressed) => {
    clockPressed.value = pressed;
  },
  onSwipeUp: handleSwipeUpFromTrigger,
  onLongPressCancel: (pointerId) => {
    armGlobalPostGestureClickGuard("awaiting_up", pointerId);
  },
  onOutsideRelease: () => {
    armGlobalPostGestureClickGuard("after_up");
  },
});

const dateTap = createSafeTapController({
  getViewport: getViewportRect,
  getEdgeInsets: () =>
    getEdgeInsets ? getEdgeInsets() : { left: 24, right: 24, top: 36, bottom: 36 },
  onPressedChange: (pressed) => {
    datePressed.value = pressed;
  },
  onSwipeUp: handleSwipeUpFromTrigger,
  onLongPressCancel: (pointerId) => {
    armGlobalPostGestureClickGuard("awaiting_up", pointerId);
  },
  onOutsideRelease: () => {
    armGlobalPostGestureClickGuard("after_up");
  },
});

function detachWindowListeners(): void {
  if (!windowListenersAttached || typeof window === "undefined") {
    return;
  }
  windowListenersAttached = false;
  window.removeEventListener("pointerdown", handleWindowPointerDown, true);
  window.removeEventListener("pointermove", handleWindowPointerMove, true);
  window.removeEventListener("pointerup", handleWindowPointerUp, true);
  window.removeEventListener("pointercancel", handleWindowPointerCancel, true);
  window.removeEventListener("blur", handleWindowBlur);
}

function attachWindowListeners(): void {
  if (windowListenersAttached || typeof window === "undefined") {
    return;
  }
  windowListenersAttached = true;
  window.addEventListener("pointerdown", handleWindowPointerDown, true);
  window.addEventListener("pointermove", handleWindowPointerMove, true);
  window.addEventListener("pointerup", handleWindowPointerUp, true);
  window.addEventListener("pointercancel", handleWindowPointerCancel, true);
  window.addEventListener("blur", handleWindowBlur);
}

function syncWindowListeners(): void {
  if (!clockTap.isTracking() && !dateTap.isTracking()) {
    detachWindowListeners();
  }
}

function handleWindowPointerDown(event: PointerEvent): void {
  // 時計⇔日付間やホーム空白領域をまたぐマルチタッチを確実に検出し誤起動を防ぐ
  clockTap.onExternalPointerDown(event.pointerId);
  dateTap.onExternalPointerDown(event.pointerId);
}

function handleWindowPointerMove(event: PointerEvent): void {
  if (clockTap.isTracking()) {
    clockTap.onPointerMove({
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      isInsideTarget: isInsideElementBounds(clockBtnRef.value, event.clientX, event.clientY),
    });
  }
  if (dateTap.isTracking()) {
    dateTap.onPointerMove({
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      isInsideTarget: isInsideElementBounds(dateBtnRef.value, event.clientX, event.clientY),
    });
  }
  syncWindowListeners();
}

function handleWindowPointerUp(event: PointerEvent): void {
  if (clockTap.isTracking()) {
    clockTap.onPointerUp({
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      isInsideTarget: isInsideElementBounds(clockBtnRef.value, event.clientX, event.clientY),
    });
  }
  if (dateTap.isTracking()) {
    dateTap.onPointerUp({
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      isInsideTarget: isInsideElementBounds(dateBtnRef.value, event.clientX, event.clientY),
    });
  }
  syncWindowListeners();
}

function handleWindowPointerCancel(event: PointerEvent): void {
  clockTap.onPointerCancel(event.pointerId);
  dateTap.onPointerCancel(event.pointerId);
  syncWindowListeners();
}

function handleWindowBlur(): void {
  clockTap.cancel();
  dateTap.cancel();
  detachWindowListeners();
}

watch(
  () => [active, clockInteractive, dateInteractive] as const,
  ([isActive, clockEnabled, dateEnabled]) => {
    if (!isActive || !clockEnabled) {
      clockTap.cancel();
    }
    if (!isActive || !dateEnabled) {
      dateTap.cancel();
    }
    syncWindowListeners();
  },
);

onUnmounted(() => {
  clockTap.dispose();
  dateTap.dispose();
  detachWindowListeners();
});

function handleClockPointerDown(event: PointerEvent): void {
  if (!active || !clockInteractive) {
    return;
  }
  if (dateTap.isTracking()) {
    // 別要素（日付）を押下中に時計へ触れたマルチタッチを双方で即時無効化する
    dateTap.onExternalPointerDown(event.pointerId);
    clockTap.onPointerDown({
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      button: event.button,
      isPrimary: false,
    });
    return;
  }
  clockTap.onPointerDown({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    button: event.button,
    isPrimary: event.isPrimary,
  });
  if (clockTap.isTracking()) {
    attachWindowListeners();
  }
}

function handleDatePointerDown(event: PointerEvent): void {
  if (!active || !dateInteractive) {
    return;
  }
  if (clockTap.isTracking()) {
    // 別要素（時計）を押下中に日付へ触れたマルチタッチを双方で即時無効化する
    clockTap.onExternalPointerDown(event.pointerId);
    dateTap.onPointerDown({
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      button: event.button,
      isPrimary: false,
    });
    return;
  }
  dateTap.onPointerDown({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    button: event.button,
    isPrimary: event.isPrimary,
  });
  if (dateTap.isTracking()) {
    attachWindowListeners();
  }
}

function handleClockPointerLeave(event: PointerEvent): void {
  clockTap.onPointerLeave(event.pointerId);
}

function handleDatePointerLeave(event: PointerEvent): void {
  dateTap.onPointerLeave(event.pointerId);
}

function handleClockLostPointerCapture(event: PointerEvent): void {
  clockTap.onLostPointerCapture(event.pointerId);
  syncWindowListeners();
}

function handleDateLostPointerCapture(event: PointerEvent): void {
  dateTap.onLostPointerCapture(event.pointerId);
  syncWindowListeners();
}

function handleClockClick(event: MouseEvent): void {
  if (!active || !clockInteractive) {
    return;
  }
  if (clockTap.consumeClickSuppression(event.detail)) {
    event.preventDefault();
    event.stopPropagation();
    return;
  }
  emit("tapClock");
}

function handleDateClick(event: MouseEvent): void {
  if (!active || !dateInteractive) {
    return;
  }
  if (dateTap.consumeClickSuppression(event.detail)) {
    event.preventDefault();
    event.stopPropagation();
    return;
  }
  emit("tapDate");
}

function handleContextMenu(event: MouseEvent): void {
  event.preventDefault();
}
</script>

<template>
  <section aria-label="現在時刻と日付" class="clock-display">
    <button
      v-if="clockInteractive"
      ref="clockBtnRef"
      type="button"
      class="clock-trigger clock-trigger--time"
      :class="{ 'is-pressed': clockPressed }"
      :aria-label="clockAriaLabel"
      data-clock-trigger="clock"
      @pointerdown="handleClockPointerDown"
      @pointerleave="handleClockPointerLeave"
      @lostpointercapture="handleClockLostPointerCapture"
      @click="handleClockClick"
      @contextmenu="handleContextMenu"
    >
      <time aria-hidden="true" class="clock-time" :datetime="formatted.isoDateTime">{{
        formatted.timeText
      }}</time>
    </button>
    <time v-else class="clock-time" :datetime="formatted.isoDateTime">{{
      formatted.timeText
    }}</time>

    <button
      v-if="dateInteractive"
      ref="dateBtnRef"
      type="button"
      class="clock-trigger clock-trigger--date"
      :class="{ 'is-pressed': datePressed }"
      :aria-label="dateAriaLabel"
      data-clock-trigger="date"
      @pointerdown="handleDatePointerDown"
      @pointerleave="handleDatePointerLeave"
      @lostpointercapture="handleDateLostPointerCapture"
      @click="handleDateClick"
      @contextmenu="handleContextMenu"
    >
      <span aria-hidden="true" class="clock-date">{{ formatted.dateText }}</span>
    </button>
    <p v-else class="clock-date">{{ formatted.dateText }}</p>
  </section>
</template>
