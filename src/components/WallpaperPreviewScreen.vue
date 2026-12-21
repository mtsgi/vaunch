<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, ref } from "vue";
import type { IconDisplayMap } from "../launcher/iconLoader";
import type {
  FavoritesAlign,
  HomeBackgroundMode,
  WallpaperDisplaySettings,
  WallpaperOverlayMode,
  WallpaperTextColorMode,
} from "../launcher/settings";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import {
  clampOverlayOpacity,
  formatWallpaperPreviewFallbackMessage,
  WALLPAPER_OVERLAY_MODE_LABELS,
  WALLPAPER_TEXT_COLOR_LABELS,
  type ResolvedWallpaperVisual,
  type WallpaperEffectiveFailureReason,
} from "../launcher/wallpaper";
import type { LauncherApp } from "../plugins/launcher";
import AppIcon from "./AppIcon.vue";
import ClockDisplay from "./ClockDisplay.vue";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const {
  active,
  androidPlatform,
  now,
  favoriteApps,
  iconMap = {},
  favoritesAlign = "bottom",
  backgroundMode,
  draft,
  visual,
  wallpaperVisible,
  wallpaperUnavailableReason = null,
  isSubmitting = false,
  isRetryingWallpaper = false,
  settingsSnapshot,
} = defineProps<{
  active: boolean;
  androidPlatform: boolean;
  now: Date;
  favoriteApps: readonly LauncherApp[];
  iconMap?: IconDisplayMap;
  favoritesAlign?: FavoritesAlign;
  backgroundMode: HomeBackgroundMode;
  draft: WallpaperDisplaySettings;
  visual: ResolvedWallpaperVisual;
  wallpaperVisible: boolean;
  wallpaperUnavailableReason?: WallpaperEffectiveFailureReason | null;
  isSubmitting?: boolean;
  isRetryingWallpaper?: boolean;
  settingsSnapshot: SettingsPersistenceSnapshot;
}>();

const emit = defineEmits<{
  cancel: [];
  apply: [];
  updateDraft: [next: WallpaperDisplaySettings];
  retryWallpaper: [];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
}>();

const TEXT_COLOR_OPTIONS: ReadonlyArray<{ value: WallpaperTextColorMode; label: string }> = [
  { value: "auto", label: WALLPAPER_TEXT_COLOR_LABELS.auto },
  { value: "white", label: WALLPAPER_TEXT_COLOR_LABELS.white },
  { value: "black", label: WALLPAPER_TEXT_COLOR_LABELS.black },
];

const OVERLAY_MODE_OPTIONS: ReadonlyArray<{ value: WallpaperOverlayMode; label: string }> = [
  { value: "auto", label: WALLPAPER_OVERLAY_MODE_LABELS.auto },
  { value: "manual", label: WALLPAPER_OVERLAY_MODE_LABELS.manual },
];

interface SamplePreviewApp {
  id: string;
  label: string;
  initial: string;
}

const SAMPLE_PREVIEW_APPS: ReadonlyArray<SamplePreviewApp> = [
  { id: "sample-browser", label: "ブラウザ", initial: "B" },
  { id: "sample-messages", label: "メッセージ", initial: "M" },
  { id: "sample-camera", label: "カメラ", initial: "C" },
];

const MAX_PREVIEW_FAVORITES = 4;

const screenRef = ref<HTMLElement | null>(null);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

const isWriteBlocked = computed(() => settingsSnapshot.hydrationPhase === "unsupported_version");
const isApplyDisabled = computed(
  () => isWriteBlocked.value || isSubmitting || settingsSnapshot.isSaving,
);

const wallpaperFallbackMessage = computed<string | null>(() => {
  if (wallpaperVisible) {
    return null;
  }
  return formatWallpaperPreviewFallbackMessage(wallpaperUnavailableReason, androidPlatform);
});

const previewFavorites = computed(() => favoriteApps.slice(0, MAX_PREVIEW_FAVORITES));
const usingSampleItems = computed(() => previewFavorites.value.length === 0);

const textColorHelperText = computed(() => {
  const effectiveLabel = visual.effectiveTextColor === "black" ? "黒" : "白";
  if (draft.wallpaperTextColor !== "auto") {
    return `指定中: ${effectiveLabel}`;
  }
  if (visual.autoTextFallbackUsed) {
    return `色情報なしのため ${effectiveLabel}`;
  }
  return `自動判定: ${effectiveLabel}`;
});

const overlayHelperText = computed(() => {
  const colorLabel = visual.overlayColor === "black" ? "黒" : "白";
  if (visual.overlayOpacityPercent === 0) {
    return "なし (0%)";
  }
  if (visual.overlayOpacityPercent === 100) {
    return `${colorLabel} 100%（不透明）`;
  }
  return `${colorLabel} ${visual.overlayOpacityPercent}%`;
});

function handleSelectTextColor(mode: WallpaperTextColorMode): void {
  if (isSubmitting || draft.wallpaperTextColor === mode) {
    return;
  }
  emit("updateDraft", {
    ...draft,
    wallpaperTextColor: mode,
  });
}

function handleSelectOverlayMode(mode: WallpaperOverlayMode): void {
  if (isSubmitting || draft.wallpaperOverlayMode === mode) {
    return;
  }
  emit("updateDraft", {
    ...draft,
    wallpaperOverlayMode: mode,
  });
}

function handleOverlaySliderInput(event: Event): void {
  if (isSubmitting) {
    return;
  }
  const target = event.target as HTMLInputElement;
  const parsed = Number(target.value);
  const clamped = clampOverlayOpacity(parsed);
  if (draft.wallpaperOverlayOpacity === clamped && draft.wallpaperOverlayMode === "manual") {
    return;
  }
  emit("updateDraft", {
    ...draft,
    wallpaperOverlayMode: "manual",
    wallpaperOverlayOpacity: clamped,
  });
}
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer wallpaper-preview-screen"
    :data-wallpaper-fallback="wallpaperVisible ? undefined : 'true'"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="壁紙の表示プレビュー"
    tabindex="-1"
  >
    <div
      v-if="wallpaperVisible"
      aria-hidden="true"
      class="wallpaper-overlay-scrim"
      :style="{ backgroundColor: visual.overlayCssColor }"
    />

    <div class="wallpaper-preview-layout">
      <div
        aria-hidden="true"
        class="wallpaper-preview-stage"
        :data-wallpaper-text="wallpaperVisible ? visual.effectiveTextColor : undefined"
        :data-wallpaper-shadow="
          wallpaperVisible ? (visual.useTextShadow ? 'true' : 'false') : undefined
        "
      >
        <div class="wallpaper-preview-topbar">
          <span v-if="!wallpaperVisible" class="wallpaper-preview-fallback-chip">
            実壁紙を表示できません（単色フォールバック中）
          </span>
          <span class="wallpaper-preview-icon-indicator">
            <svg
              aria-hidden="true"
              fill="none"
              height="20"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.6"
              viewBox="0 0 24 24"
              width="20"
            >
              <circle cx="12" cy="12" r="3" />
              <path
                d="M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l-.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33h.08a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82v.08a1.65 1.65 0 0 0 1.51 1H21a2 2 0 1 1 0 4h-.09a1.65 1.65 0 0 0-1.51 1Z"
              />
            </svg>
          </span>
        </div>

        <div class="wallpaper-preview-stage-body">
          <div class="wallpaper-preview-clock">
            <ClockDisplay :now="now" />
          </div>

          <div class="wallpaper-preview-favorites" :data-align="favoritesAlign">
            <div v-if="usingSampleItems" class="wallpaper-preview-sample-badge">
              サンプル項目（お気に入り未登録時）
            </div>

            <ul v-if="!usingSampleItems" class="wallpaper-preview-favorites-list">
              <li
                v-for="app in previewFavorites"
                :key="app.componentName"
                class="wallpaper-preview-row"
              >
                <AppIcon :app="app" :icon="iconMap[app.componentName] ?? null" size="home" />
                <span class="wallpaper-preview-row-label">{{ app.label }}</span>
              </li>
            </ul>

            <ul v-else class="wallpaper-preview-favorites-list">
              <li
                v-for="sample in SAMPLE_PREVIEW_APPS"
                :key="sample.id"
                class="wallpaper-preview-row"
              >
                <span class="app-icon app-icon--home wallpaper-preview-sample-icon">
                  <span class="app-icon-fallback">{{ sample.initial }}</span>
                </span>
                <span class="wallpaper-preview-row-label">{{ sample.label }}</span>
              </li>
            </ul>
          </div>
        </div>

        <div class="wallpaper-preview-chevron-bar">
          <svg
            aria-hidden="true"
            fill="none"
            height="22"
            stroke="currentColor"
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-width="1.8"
            viewBox="0 0 24 24"
            width="22"
          >
            <path d="m18 15-6-6-6 6" />
          </svg>
        </div>
      </div>

      <aside aria-label="壁紙表示の調整" class="wallpaper-preview-controls">
        <div class="wallpaper-preview-controls-inner">
          <header class="wallpaper-preview-header">
            <button type="button" class="text-btn" :disabled="isSubmitting" @click="emit('cancel')">
              キャンセル
            </button>
            <h1 class="wallpaper-preview-title">壁紙の表示プレビュー</h1>
            <button
              type="button"
              class="settings-accent-btn wallpaper-preview-apply-btn"
              :disabled="isApplyDisabled"
              @click="emit('apply')"
            >
              {{ isSubmitting || settingsSnapshot.isSaving ? "保存中..." : "適用" }}
            </button>
          </header>

          <SettingsStatusBanner
            :snapshot="settingsSnapshot"
            @retry-load="emit('retrySettingsLoad')"
            @retry-save="emit('retrySettingsSave')"
            @revert="emit('revertSettings')"
            @reset-unsupported="emit('resetUnsupportedSettings')"
          />

          <div
            v-if="wallpaperFallbackMessage"
            class="inline-banner inline-banner--warning wallpaper-preview-fallback-banner"
            role="alert"
          >
            <span class="inline-banner-text">{{ wallpaperFallbackMessage }}</span>
            <div v-if="androidPlatform" class="inline-banner-actions">
              <button
                type="button"
                class="text-btn"
                :disabled="isRetryingWallpaper || isSubmitting"
                @click="emit('retryWallpaper')"
              >
                {{ isRetryingWallpaper ? "再試行中..." : "壁紙表示を再試行" }}
              </button>
            </div>
          </div>

          <p v-if="backgroundMode === 'solid'" class="wallpaper-preview-mode-note">
            現在の背景モードは「単色」です。「適用」を押すと文字色とオーバーレイ設定のみを保存します（背景モードは単色のまま維持されます）。
          </p>

          <div class="wallpaper-preview-group">
            <div class="wallpaper-preview-group-head">
              <span class="wallpaper-preview-group-label">文字色</span>
              <span class="wallpaper-preview-group-value">{{ textColorHelperText }}</span>
            </div>
            <div aria-label="壁紙の文字色" class="segmented-control" role="radiogroup">
              <button
                v-for="option in TEXT_COLOR_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': draft.wallpaperTextColor === option.value }"
                :aria-checked="draft.wallpaperTextColor === option.value"
                :disabled="isSubmitting"
                @click="handleSelectTextColor(option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <div class="wallpaper-preview-group">
            <div class="wallpaper-preview-group-head">
              <span class="wallpaper-preview-group-label">オーバーレイ</span>
              <span class="wallpaper-preview-group-value">{{ overlayHelperText }}</span>
            </div>
            <div
              aria-label="壁紙オーバーレイのモード"
              class="segmented-control segmented-control--two"
              role="radiogroup"
            >
              <button
                v-for="option in OVERLAY_MODE_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': draft.wallpaperOverlayMode === option.value }"
                :aria-checked="draft.wallpaperOverlayMode === option.value"
                :disabled="isSubmitting"
                @click="handleSelectOverlayMode(option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <div
            v-if="draft.wallpaperOverlayMode === 'manual'"
            class="wallpaper-preview-group wallpaper-slider-group"
          >
            <div class="wallpaper-preview-group-head">
              <label class="wallpaper-preview-group-label" for="wallpaper-overlay-range">
                オーバーレイの濃さ
              </label>
              <span class="wallpaper-preview-group-value mono">
                {{ draft.wallpaperOverlayOpacity }}%
              </span>
            </div>
            <div class="wallpaper-slider-row">
              <span class="wallpaper-slider-bound mono">0%</span>
              <input
                id="wallpaper-overlay-range"
                aria-label="オーバーレイの濃さ"
                :aria-valuetext="`${draft.wallpaperOverlayOpacity}%`"
                class="wallpaper-slider"
                :disabled="isSubmitting"
                max="100"
                min="0"
                step="1"
                type="range"
                :value="draft.wallpaperOverlayOpacity"
                @input="handleOverlaySliderInput"
              />
              <span class="wallpaper-slider-bound mono">100%</span>
            </div>
          </div>
        </div>
      </aside>
    </div>
  </section>
</template>
