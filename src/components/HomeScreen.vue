<script setup lang="ts" vapor>
import { nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import {
  armGlobalPostGestureClickGuard,
  createHomeGestureController,
  type EdgeExclusionInsets,
} from "../launcher/gestures";
import type { HomeTargetErrorBannerState, ResolvedHomeLaunchTarget } from "../launcher/homeTargets";
import type { IconDisplayMap } from "../launcher/iconLoader";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import {
  parseVaunchInsetsDetail,
  readInitialVaunchInsets,
  resolveDynamicEdgeExclusionInsets,
  VAUNCH_INSETS_EVENT,
} from "../launcher/viewport";
import type { ResolvedWallpaperVisual } from "../launcher/wallpaper";
import type { HomeTargetKind, LauncherApp } from "../plugins/launcher";
import type { AppIconEventPayload } from "./AppIcon.vue";
import AppRow from "./AppRow.vue";
import ClockDisplay from "./ClockDisplay.vue";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const {
  now,
  favoriteApps,
  iconMap = {},
  favoritesAlign = "bottom",
  homeItemSize = "medium",
  wallpaperActive = false,
  wallpaperVisual = null,
  clockInteractive = false,
  dateInteractive = false,
  clockResolved = null,
  dateResolved = null,
  active,
  hidden = false,
  errorMessage,
  homeTargetError = null,
  settingsSnapshot,
  isLoading,
  androidPlatform,
} = defineProps<{
  now: Date;
  favoriteApps: readonly LauncherApp[];
  iconMap?: IconDisplayMap;
  favoritesAlign?: "top" | "center" | "bottom";
  homeItemSize?: "small" | "medium" | "large";
  wallpaperActive?: boolean;
  wallpaperVisual?: ResolvedWallpaperVisual | null;
  clockInteractive?: boolean;
  dateInteractive?: boolean;
  clockResolved?: ResolvedHomeLaunchTarget | null;
  dateResolved?: ResolvedHomeLaunchTarget | null;
  active: boolean;
  hidden?: boolean;
  errorMessage: string | null;
  homeTargetError?: HomeTargetErrorBannerState | null;
  settingsSnapshot: SettingsPersistenceSnapshot;
  isLoading: boolean;
  androidPlatform: boolean;
}>();

const emit = defineEmits<{
  openDrawer: [];
  openSettings: [];
  tapClock: [];
  tapDate: [];
  openHomeTargetSettings: [kind: HomeTargetKind];
  dismissHomeTargetError: [];
  launchApp: [app: LauncherApp];
  openActionSheet: [app: LauncherApp];
  refreshApps: [];
  dismissError: [];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const homeRef = ref<HTMLElement | null>(null);
const favoritesContainerRef = ref<HTMLElement | null>(null);
const isFavoritesScrollable = ref(false);

let capturedPointerId: number | null = null;
let windowListenersAttached = false;
let favoritesResizeObserver: ResizeObserver | null = null;
let nativeGestureInsets: EdgeExclusionInsets | null = readInitialVaunchInsets()?.gesture ?? null;

function handleNativeInsetsUpdate(event: Event): void {
  const detail = parseVaunchInsetsDetail((event as CustomEvent).detail);
  if (detail) {
    nativeGestureInsets = detail.gesture;
  }
}

function getDynamicEdgeInsets(): EdgeExclusionInsets {
  return resolveDynamicEdgeExclusionInsets(nativeGestureInsets, {
    width: typeof window !== "undefined" ? window.innerWidth : 0,
    height: typeof window !== "undefined" ? window.innerHeight : 0,
  });
}

const homeGesture = createHomeGestureController({
  getViewport: () => ({
    width: typeof window !== "undefined" ? window.innerWidth : 0,
    height: typeof window !== "undefined" ? window.innerHeight : 0,
  }),
  getEdgeInsets: getDynamicEdgeInsets,
  onSwipeUp: () => {
    releaseCaptureIfNeeded();
    detachWindowListeners();
    emit("openDrawer");
  },
  onBlankLongPress: (pointerId) => {
    armGlobalPostGestureClickGuard("awaiting_up", pointerId);
    releaseCaptureIfNeeded();
    detachWindowListeners();
    emit("openSettings");
  },
});

function updateFavoritesScrollable(): void {
  const container = favoritesContainerRef.value;
  if (!container) {
    isFavoritesScrollable.value = false;
    return;
  }
  isFavoritesScrollable.value = container.scrollHeight > container.clientHeight + 2;
}

function releaseCaptureIfNeeded(pointerId?: number): void {
  const targetId = pointerId ?? capturedPointerId;
  const el = homeRef.value;
  if (targetId !== null && el) {
    try {
      if (typeof el.hasPointerCapture === "function" && el.hasPointerCapture(targetId)) {
        el.releasePointerCapture(targetId);
      }
    } catch {
      // 合成イベントや既に解放済みのキャプチャは無視
    }
  }
  if (pointerId === undefined || capturedPointerId === pointerId) {
    capturedPointerId = null;
  }
}

function detachWindowListeners(): void {
  if (!windowListenersAttached || typeof window === "undefined") {
    return;
  }
  windowListenersAttached = false;
  window.removeEventListener("pointerdown", handleWindowPointerDown, true);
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
  window.addEventListener("pointerup", handleWindowPointerUp, true);
  window.addEventListener("pointercancel", handleWindowPointerCancel, true);
  window.addEventListener("blur", handleWindowBlur);
}

function syncTrackingCleanup(pointerId?: number): void {
  if (!homeGesture.isTracking()) {
    releaseCaptureIfNeeded(pointerId);
    detachWindowListeners();
  }
}

function handleWindowPointerDown(event: PointerEvent): void {
  // 空白領域を押下中に時計・日付等の別要素へ 2 本目の指が触れたマルチタッチを即時キャンセルする
  homeGesture.onExternalPointerDown(event.pointerId);
  syncTrackingCleanup(event.pointerId);
}

function handleWindowPointerUp(event: PointerEvent): void {
  homeGesture.onPointerUp({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
  });
  syncTrackingCleanup(event.pointerId);
}

function handleWindowPointerCancel(event: PointerEvent): void {
  homeGesture.onPointerCancel(event.pointerId);
  syncTrackingCleanup(event.pointerId);
}

function handleWindowBlur(): void {
  homeGesture.cancel();
  releaseCaptureIfNeeded();
  detachWindowListeners();
}

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      homeGesture.cancel();
      releaseCaptureIfNeeded();
      detachWindowListeners();
    } else {
      void nextTick(updateFavoritesScrollable);
    }
  },
);

watch(
  () => [favoriteApps.length, favoritesAlign, homeItemSize] as const,
  () => {
    void nextTick(updateFavoritesScrollable);
  },
);

onMounted(() => {
  updateFavoritesScrollable();
  nativeGestureInsets = readInitialVaunchInsets()?.gesture ?? nativeGestureInsets;
  if (typeof window !== "undefined") {
    window.addEventListener("resize", updateFavoritesScrollable);
    window.addEventListener(VAUNCH_INSETS_EVENT, handleNativeInsetsUpdate);
  }
  if (typeof ResizeObserver !== "undefined" && favoritesContainerRef.value) {
    favoritesResizeObserver = new ResizeObserver(() => {
      updateFavoritesScrollable();
    });
    favoritesResizeObserver.observe(favoritesContainerRef.value);
  }
});

onUnmounted(() => {
  homeGesture.dispose();
  releaseCaptureIfNeeded();
  detachWindowListeners();
  if (typeof window !== "undefined") {
    window.removeEventListener("resize", updateFavoritesScrollable);
    window.removeEventListener(VAUNCH_INSETS_EVENT, handleNativeInsetsUpdate);
  }
  favoritesResizeObserver?.disconnect();
  favoritesResizeObserver = null;
});

function isScrollableFavoritesTarget(target: EventTarget | null): boolean {
  const container = favoritesContainerRef.value;
  if (!container || !(target instanceof Node) || !container.contains(target)) {
    return false;
  }
  const scrollable = container.scrollHeight > container.clientHeight + 2;
  if (scrollable !== isFavoritesScrollable.value) {
    isFavoritesScrollable.value = scrollable;
  }
  return scrollable;
}

function isBlankAreaTarget(target: EventTarget | null): boolean {
  if (!(target instanceof Element)) {
    return true;
  }
  return target.closest("button, a, input, [data-home-non-blank]") === null;
}

function isInsideHomeBounds(clientX: number, clientY: number): boolean {
  const el = homeRef.value;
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
  if (!active) {
    return;
  }
  if (isScrollableFavoritesTarget(event.target)) {
    homeGesture.cancel();
    releaseCaptureIfNeeded();
    detachWindowListeners();
    return;
  }
  if (event.target instanceof Element && event.target.closest("button, a, input") !== null) {
    homeGesture.cancel();
    releaseCaptureIfNeeded();
    detachWindowListeners();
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

  if (homeGesture.isTracking()) {
    attachWindowListeners();
    const el = homeRef.value;
    if (el && typeof el.setPointerCapture === "function") {
      try {
        el.setPointerCapture(event.pointerId);
        capturedPointerId = event.pointerId;
      } catch {
        // 合成イベント等では pointer capture 不可のため window リスナーでフォールバックする
      }
    }
  }
}

function handlePointerMove(event: PointerEvent): void {
  homeGesture.onPointerMove({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
    isInsideTarget: isInsideHomeBounds(event.clientX, event.clientY),
  });
}

function handlePointerUp(event: PointerEvent): void {
  homeGesture.onPointerUp({
    pointerId: event.pointerId,
    clientX: event.clientX,
    clientY: event.clientY,
  });
  syncTrackingCleanup(event.pointerId);
}

function handlePointerLeave(event: PointerEvent): void {
  homeGesture.onPointerLeave(event.pointerId);
}

function handleLostPointerCapture(event: PointerEvent): void {
  homeGesture.onLostPointerCapture(event.pointerId);
  releaseCaptureIfNeeded(event.pointerId);
  syncTrackingCleanup(event.pointerId);
}

function handlePointerCancel(event: PointerEvent): void {
  homeGesture.onPointerCancel(event.pointerId);
  syncTrackingCleanup(event.pointerId);
}

function handleContextMenu(event: MouseEvent): void {
  if (isBlankAreaTarget(event.target)) {
    event.preventDefault();
  }
}
</script>

<template>
  <main
    v-show="!hidden"
    ref="homeRef"
    class="screen-layer home-screen"
    :hidden="hidden || undefined"
    :data-wallpaper-active="wallpaperActive ? 'true' : undefined"
    :data-wallpaper-text="
      wallpaperActive && wallpaperVisual ? wallpaperVisual.effectiveTextColor : undefined
    "
    :data-wallpaper-shadow="
      wallpaperActive && wallpaperVisual && wallpaperVisual.useTextShadow ? 'true' : undefined
    "
    :inert="!active"
    :aria-hidden="!active"
    aria-label="ホーム画面"
    @pointerdown="handlePointerDown"
    @pointermove="handlePointerMove"
    @pointerup="handlePointerUp"
    @pointerleave="handlePointerLeave"
    @lostpointercapture="handleLostPointerCapture"
    @pointercancel="handlePointerCancel"
    @contextmenu="handleContextMenu"
  >
    <div
      v-if="wallpaperActive && wallpaperVisual"
      aria-hidden="true"
      class="wallpaper-overlay-scrim"
      :style="{ backgroundColor: wallpaperVisual.overlayCssColor }"
    />
    <div aria-hidden="true" class="home-gesture-backdrop" />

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

      <SettingsStatusBanner
        v-if="active"
        :snapshot="settingsSnapshot"
        @retry-load="emit('retrySettingsLoad')"
        @retry-save="emit('retrySettingsSave')"
        @revert="emit('revertSettings')"
        @reset-unsupported="emit('resetUnsupportedSettings')"
      />

      <div
        v-if="errorMessage"
        class="inline-banner inline-banner--error"
        data-home-non-blank
        role="alert"
      >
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

      <div
        v-if="homeTargetError"
        class="inline-banner inline-banner--error"
        data-home-non-blank
        data-home-target-error
        role="alert"
      >
        <span class="inline-banner-text">{{ homeTargetError.message }}</span>
        <div class="inline-banner-actions">
          <button
            type="button"
            class="text-btn"
            @click="emit('openHomeTargetSettings', homeTargetError.kind)"
          >
            設定を開く
          </button>
          <button type="button" class="text-btn" @click="emit('dismissHomeTargetError')">
            閉じる
          </button>
        </div>
      </div>

      <div class="home-body">
        <div class="home-clock-column" data-home-non-blank>
          <ClockDisplay
            :now="now"
            :active="active"
            :clock-interactive="clockInteractive"
            :date-interactive="dateInteractive"
            :clock-resolved="clockResolved"
            :date-resolved="dateResolved"
            :get-edge-insets="getDynamicEdgeInsets"
            @tap-clock="emit('tapClock')"
            @tap-date="emit('tapDate')"
            @swipe-up="emit('openDrawer')"
          />
        </div>

        <div
          ref="favoritesContainerRef"
          class="home-favorites-column"
          :data-align="favoritesAlign"
          :data-scrollable="isFavoritesScrollable ? 'true' : 'false'"
        >
          <ul v-if="favoriteApps.length > 0" class="home-favorites-list">
            <li
              v-for="app in favoriteApps"
              :key="app.componentName"
              class="home-favorite-item"
              data-home-non-blank
            >
              <AppRow
                :app="app"
                :icon="iconMap[app.componentName] ?? null"
                variant="home"
                :active="active"
                @launch="emit('launchApp', $event)"
                @long-press="emit('openActionSheet', $event)"
                @icon-load="emit('iconLoad', $event)"
                @icon-error="emit('iconError', $event)"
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
