<script setup lang="ts" vapor>
import { computed, onUnmounted, watch } from "vue";
import { createLongPressController } from "../launcher/gestures";
import type { LauncherApp } from "../plugins/launcher";
import AppIcon from "./AppIcon.vue";

const {
  app,
  variant,
  highlighted = false,
  active = true,
} = defineProps<{
  app: LauncherApp;
  variant: "home" | "drawer";
  highlighted?: boolean;
  active?: boolean;
}>();

const emit = defineEmits<{
  launch: [app: LauncherApp];
  longPress: [app: LauncherApp];
}>();

const longPress = createLongPressController({
  onLongPress: () => {
    emit("longPress", app);
  },
});

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      longPress.cancel();
    }
  },
);

onUnmounted(() => {
  longPress.dispose();
});

const rowClasses = computed(() => ({
  "app-row-wrap": true,
  "app-row-wrap--home": variant === "home",
  "app-row-wrap--drawer": variant === "drawer",
  "app-row-wrap--highlighted": highlighted,
}));

function handlePointerDown(event: PointerEvent): void {
  longPress.onPointerDown({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    button: event.button,
    isPrimary: event.isPrimary,
  });
}

function handlePointerMove(event: PointerEvent): void {
  longPress.onPointerMove({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
  });
}

function handlePointerUp(event: PointerEvent): void {
  longPress.onPointerUp({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
  });
}

function handlePointerCancel(event: PointerEvent): void {
  longPress.onPointerCancel(event.pointerId);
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
  // マウス右クリックやキーボード ContextMenu は操作シートを開く代替導線とする。
  event.preventDefault();
  longPress.cancel();
  if (event.button === 2 || event.detail === 0) {
    emit("longPress", app);
  }
}

function handleKeyDown(event: KeyboardEvent): void {
  if (event.key === "ContextMenu" || (event.shiftKey && event.key === "F10")) {
    event.preventDefault();
    longPress.cancel();
    emit("longPress", app);
  }
}

function handleMenuClick(): void {
  longPress.cancel();
  emit("longPress", app);
}
</script>

<template>
  <div :class="rowClasses">
    <button
      type="button"
      class="app-row-btn"
      :data-component="app.componentName"
      :data-package="app.packageName"
      :aria-label="app.isWebApk ? `${app.label}（Webアプリ）を起動` : `${app.label}を起動`"
      @pointerdown="handlePointerDown"
      @pointermove="handlePointerMove"
      @pointerup="handlePointerUp"
      @pointercancel="handlePointerCancel"
      @click="handleClick"
      @contextmenu="handleContextMenu"
      @keydown="handleKeyDown"
    >
      <AppIcon :app="app" :size="variant" />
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
