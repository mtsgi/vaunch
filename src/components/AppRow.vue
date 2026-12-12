<script setup lang="ts" vapor>
import { computed, onUnmounted, ref, watch } from "vue";
import { armGlobalPostGestureClickGuard, createLongPressController } from "../launcher/gestures";
import type { IconDisplayRef } from "../launcher/iconLoader";
import type { LauncherApp } from "../plugins/launcher";
import AppIcon, { type AppIconEventPayload } from "./AppIcon.vue";

const {
  app,
  icon = null,
  variant,
  highlighted = false,
  active = true,
} = defineProps<{
  app: LauncherApp;
  icon?: IconDisplayRef | null;
  variant: "home" | "drawer";
  highlighted?: boolean;
  active?: boolean;
}>();

const emit = defineEmits<{
  launch: [app: LauncherApp];
  longPress: [app: LauncherApp];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const buttonRef = ref<HTMLButtonElement | null>(null);
let windowListenersAttached = false;

const longPress = createLongPressController({
  onLongPress: (pointerId) => {
    armGlobalPostGestureClickGuard("awaiting_up", pointerId);
    emit("longPress", app);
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
  window.removeEventListener("pointerup", handleWindowPointerUp, true);
  window.removeEventListener("pointercancel", handleWindowPointerCancel, true);
  window.removeEventListener("blur", handleWindowBlur);
}

function attachWindowListeners(): void {
  if (windowListenersAttached || typeof window === "undefined") {
    return;
  }
  windowListenersAttached = true;
  window.addEventListener("pointerup", handleWindowPointerUp, true);
  window.addEventListener("pointercancel", handleWindowPointerCancel, true);
  window.addEventListener("blur", handleWindowBlur);
}

function syncWindowListeners(): void {
  if (!longPress.isTracking()) {
    detachWindowListeners();
  }
}

function handleWindowPointerUp(event: PointerEvent): void {
  longPress.onPointerUp({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    isInsideTarget: isInsideButtonBounds(event.clientX, event.clientY),
  });
  syncWindowListeners();
}

function handleWindowPointerCancel(event: PointerEvent): void {
  longPress.onPointerCancel(event.pointerId);
  syncWindowListeners();
}

function handleWindowBlur(): void {
  longPress.cancel();
  detachWindowListeners();
}

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      longPress.cancel();
      detachWindowListeners();
    }
  },
);

onUnmounted(() => {
  longPress.dispose();
  detachWindowListeners();
});

const rowClasses = computed(() => ({
  "app-row-wrap": true,
  "app-row-wrap--home": variant === "home",
  "app-row-wrap--drawer": variant === "drawer",
  "app-row-wrap--highlighted": highlighted,
}));

function isInsideButtonBounds(clientX: number, clientY: number): boolean {
  const el = buttonRef.value;
  if (!el) {
    return true;
  }
  const rect = el.getBoundingClientRect();
  if (rect.width === 0 && rect.height === 0) {
    return true;
  }
  return (
    clientX >= rect.left && clientX <= rect.right && clientY >= rect.top && clientY <= rect.bottom
  );
}

function handlePointerDown(event: PointerEvent): void {
  longPress.onPointerDown({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    button: event.button,
    isPrimary: event.isPrimary,
  });
  if (longPress.isTracking()) {
    attachWindowListeners();
  }
}

function handlePointerMove(event: PointerEvent): void {
  longPress.onPointerMove({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    isInsideTarget: isInsideButtonBounds(event.clientX, event.clientY),
  });
}

function handlePointerUp(event: PointerEvent): void {
  longPress.onPointerUp({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    isInsideTarget: isInsideButtonBounds(event.clientX, event.clientY),
  });
  syncWindowListeners();
}

function handlePointerLeave(event: PointerEvent): void {
  longPress.onPointerLeave(event.pointerId);
  syncWindowListeners();
}

function handleLostPointerCapture(event: PointerEvent): void {
  longPress.onLostPointerCapture(event.pointerId);
  syncWindowListeners();
}

function handlePointerCancel(event: PointerEvent): void {
  longPress.onPointerCancel(event.pointerId);
  syncWindowListeners();
}

function handleClick(event: MouseEvent): void {
  if (longPress.consumeClickSuppression()) {
    event.preventDefault();
    event.stopPropagation();
    return;
  }
  emit("launch", app);
}

function handleContextMenu(event: MouseEvent): void {
  // Android WebView の既定テキスト選択/コンテキストメニューを抑止する。
  event.preventDefault();
  const pointerType = "pointerType" in event ? (event as PointerEvent).pointerType : undefined;
  // タッチ/ペン長押し由来の contextmenu では進行中の独自長押しタイマーを潰さず、
  // 独自コントローラ側（領域判定・移動許容・ゴースト click 抑止）へ一元化する。
  if (pointerType === "touch" || pointerType === "pen") {
    return;
  }
  // マウス右クリックやキーボード ContextMenu は操作シートを開く代替導線とする。
  if (event.button === 2 || (!longPress.isTracking() && event.detail === 0)) {
    longPress.cancel();
    detachWindowListeners();
    emit("longPress", app);
  }
}

function handleKeyDown(event: KeyboardEvent): void {
  if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10")) {
    event.preventDefault();
    longPress.cancel();
    detachWindowListeners();
    emit("longPress", app);
  }
}

function handleMenuClick(): void {
  longPress.cancel();
  detachWindowListeners();
  emit("longPress", app);
}
</script>

<template>
  <div :class="rowClasses">
    <button
      ref="buttonRef"
      type="button"
      class="app-row-btn"
      :data-component="app.componentName"
      :data-package="app.packageName"
      :aria-label="app.isWebApk ? `${app.label}（Webアプリ）を起動` : `${app.label}を起動`"
      @pointerdown="handlePointerDown"
      @pointermove="handlePointerMove"
      @pointerup="handlePointerUp"
      @pointerleave="handlePointerLeave"
      @lostpointercapture="handleLostPointerCapture"
      @pointercancel="handlePointerCancel"
      @click="handleClick"
      @contextmenu="handleContextMenu"
      @keydown="handleKeyDown"
    >
      <AppIcon
        :app="app"
        :icon="icon"
        :size="variant"
        @icon-load="emit('iconLoad', $event)"
        @icon-error="emit('iconError', $event)"
      />
      <span class="app-row-label">{{ app.label }}</span>
      <span v-if="app.isWebApk" aria-hidden="true" class="app-row-web-tag">WEB</span>
    </button>

    <!-- TalkBack / キーボード操作向けの操作シート代替導線（通常視覚表示では非露出、フォーカス時のみ表示） -->
    <button
      type="button"
      class="app-row-a11y-action"
      :aria-label="`${app.label}の操作メニューを開く`"
      @click="handleMenuClick"
    >
      操作
    </button>
  </div>
</template>
