<script setup lang="ts" vapor>
import { onUnmounted, ref, watch } from "vue";
import { createHomeGestureController } from "../launcher/gestures";
import type { LauncherApp } from "../plugins/launcher";
import AppRow from "./AppRow.vue";
import ClockDisplay from "./ClockDisplay.vue";

const {
  now,
  favoriteApps,
  favoritesAlign = "bottom",
  active,
  errorMessage,
  isLoading,
  androidPlatform,
} = defineProps<{
  now: Date;
  favoriteApps: readonly LauncherApp[];
  favoritesAlign?: "top" | "center" | "bottom";
  active: boolean;
  errorMessage: string | null;
  isLoading: boolean;
  androidPlatform: boolean;
}>();

const emit = defineEmits<{
  openDrawer: [];
  openSettings: [];
  launchApp: [app: LauncherApp];
  openActionSheet: [app: LauncherApp];
  refreshApps: [];
  dismissError: [];
}>();

const favoritesContainerRef = ref<HTMLElement | null>(null);

const homeGesture = createHomeGestureController({
  getViewport: () => ({
    width: typeof window !== "undefined" ? window.innerWidth : 0,
    height: typeof window !== "undefined" ? window.innerHeight : 0,
  }),
  onSwipeUp: () => {
    emit("openDrawer");
  },
  onBlankLongPress: () => {
    emit("openSettings");
  },
});

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      homeGesture.cancel();
    }
  },
);

onUnmounted(() => {
  homeGesture.dispose();
});

function isScrollableFavoritesTarget(target: EventTarget | null): boolean {
  const container = favoritesContainerRef.value;
  if (!container || !(target instanceof Node) || !container.contains(target)) {
    return false;
  }
  return container.scrollHeight > container.clientHeight + 2;
}

function isBlankAreaTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) {
    return true;
  }
  return target.closest("button, a, input, [data-home-non-blank]") === null;
}

function handlePointerDown(event: PointerEvent): void {
  if (!active) {
    return;
  }
  if (isScrollableFavoritesTarget(event.target)) {
    homeGesture.cancel();
    return;
  }
  if (event.target instanceof Element && event.target.closest("button, a, input") !== null) {
    homeGesture.cancel();
    return;
  }
  homeGesture.onPointerDown(
    {
      pointerId: event.pointerId,
      clientX: event.clientX,
      clientY: event.clientY,
      button: event.button,
      isPrimary: event.isPrimary,
    },
    { isBlankArea: isBlankAreaTarget(event.target) },
  );
}

function handlePointerMove(event: PointerEvent): void {
  homeGesture.onPointerMove({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
  });
}

function handlePointerUp(event: PointerEvent): void {
  homeGesture.onPointerUp({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
  });
}

function handlePointerCancel(event: PointerEvent): void {
  homeGesture.onPointerCancel(event.pointerId);
}

function handleContextMenu(event: MouseEvent): void {
  if (isBlankAreaTarget(event.target)) {
    event.preventDefault();
  }
}
</script>

<template>
  <main
    class="screen-layer home-screen"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="ホーム画面"
    @pointerdown="handlePointerDown"
    @pointermove="handlePointerMove"
    @pointerup="handlePointerUp"
    @pointercancel="handlePointerCancel"
    @contextmenu="handleContextMenu"
  >
    <div class="home-inner">
      <header class="home-topbar">
        <button
          type="button"
          aria-label="設定を開く"
          class="icon-btn home-settings-btn"
          @click="emit('openSettings')"
        >
          <svg
            aria-hidden="true"
            fill="none"
            height="22"
            stroke="currentColor"
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-width="1.6"
            viewBox="0 0 24 24"
            width="22"
          >
            <circle cx="12" cy="12" r="3" />
            <path
              d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.08a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.08a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1Z"
            />
          </svg>
        </button>
      </header>

      <div v-if="errorMessage" class="inline-banner inline-banner--error" role="alert">
        <span class="inline-banner-text">{{ errorMessage }}</span>
        <div class="inline-banner-actions">
          <button
            v-if="androidPlatform"
            type="button"
            class="text-btn"
            :disabled="isLoading"
            @click="emit('refreshApps')"
          >
            {{ isLoading ? "更新中..." : "一覧を更新" }}
          </button>
          <button type="button" class="text-btn" @click="emit('dismissError')">閉じる</button>
        </div>
      </div>

      <div class="home-body">
        <div class="home-clock-column" data-home-non-blank>
          <ClockDisplay :now="now" />
        </div>

        <div ref="favoritesContainerRef" class="home-favorites-column" :data-align="favoritesAlign">
          <ul v-if="favoriteApps.length > 0" class="home-favorites-list">
            <li
              v-for="app in favoriteApps"
              :key="app.componentName"
              class="home-favorite-item"
              data-home-non-blank
            >
              <AppRow
                :app="app"
                variant="home"
                :active="active"
                @launch="emit('launchApp', $event)"
                @long-press="emit('openActionSheet', $event)"
              />
            </li>
          </ul>
        </div>
      </div>

      <footer class="home-bottom-bar">
        <button
          type="button"
          aria-label="すべてのアプリを開く"
          class="icon-btn home-drawer-trigger"
          @click="emit('openDrawer')"
        >
          <svg
            aria-hidden="true"
            fill="none"
            height="24"
            stroke="currentColor"
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-width="1.8"
            viewBox="0 0 24 24"
            width="24"
          >
            <path d="m18 15-6-6-6 6" />
          </svg>
        </button>
      </footer>
    </div>
  </main>
</template>
