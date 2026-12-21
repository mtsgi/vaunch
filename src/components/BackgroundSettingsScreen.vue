<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, ref } from "vue";
import type { BackgroundSettingsV3, HomeBackgroundMode } from "../launcher/settings";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import {
  formatWallpaperOverlaySummary,
  formatWallpaperUnavailableMessage,
  WALLPAPER_COLOR_SOURCE_LABELS,
  WALLPAPER_KIND_LABELS,
  WALLPAPER_MODE_LABELS,
  WALLPAPER_TEXT_COLOR_LABELS,
  type ResolvedWallpaperVisual,
  type WallpaperEffectiveFailureReason,
} from "../launcher/wallpaper";
import type { WallpaperStateSnapshot } from "../plugins/launcher";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const {
  active,
  androidPlatform,
  background,
  wallpaperState,
  wallpaperVisual,
  wallpaperUnavailableReason = null,
  isRetryingWallpaper = false,
  wallpaperPickerError,
  isOpeningWallpaperPicker,
  settingsSnapshot,
} = defineProps<{
  active: boolean;
  androidPlatform: boolean;
  background: BackgroundSettingsV3;
  wallpaperState: WallpaperStateSnapshot;
  wallpaperVisual: ResolvedWallpaperVisual;
  wallpaperUnavailableReason?: WallpaperEffectiveFailureReason | null;
  isRetryingWallpaper?: boolean;
  wallpaperPickerError: string | null;
  isOpeningWallpaperPicker: boolean;
  settingsSnapshot: SettingsPersistenceSnapshot;
}>();

const emit = defineEmits<{
  back: [];
  updateBackgroundMode: [mode: HomeBackgroundMode];
  openPreview: [];
  openWallpaperPicker: [];
  dismissPickerError: [];
  retryWallpaper: [];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
}>();

const MODE_OPTIONS: ReadonlyArray<{ value: HomeBackgroundMode; label: string }> = [
  { value: "solid", label: WALLPAPER_MODE_LABELS.solid },
  { value: "wallpaper", label: WALLPAPER_MODE_LABELS.wallpaper },
];

const screenRef = ref<HTMLElement | null>(null);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

const isWriteBlocked = computed(() => settingsSnapshot.hydrationPhase === "unsupported_version");

const wallpaperRuntimeAvailable = computed(
  () => androidPlatform && wallpaperUnavailableReason === null && wallpaperState.supported,
);

const unavailableNotice = computed<string | null>(() => {
  if (wallpaperRuntimeAvailable.value) {
    return null;
  }
  const reason = wallpaperUnavailableReason ?? wallpaperState.unavailableReason;
  return formatWallpaperUnavailableMessage(reason, androidPlatform);
});

const textColorSummary = computed(() => {
  const modeLabel = WALLPAPER_TEXT_COLOR_LABELS[background.wallpaperTextColor];
  if (background.wallpaperTextColor !== "auto") {
    return modeLabel;
  }
  const resolvedLabel = wallpaperVisual.effectiveTextColor === "black" ? "黒" : "白";
  if (wallpaperVisual.autoTextFallbackUsed) {
    return `自動（色情報なしのため ${resolvedLabel}）`;
  }
  return `自動（現在 ${resolvedLabel}）`;
});

const overlaySummary = computed(() => {
  const base = formatWallpaperOverlaySummary(background, wallpaperVisual);
  const colorLabel = wallpaperVisual.overlayColor === "black" ? "黒" : "白";
  return `${base}・${colorLabel}オーバーレイ`;
});

const wallpaperInfoSummary = computed(() => {
  if (!androidPlatform) {
    return "利用対象外 (Web)";
  }
  if (!wallpaperRuntimeAvailable.value) {
    return "利用不可（単色背景で表示中）";
  }
  const kind = WALLPAPER_KIND_LABELS[wallpaperState.wallpaperKind];
  const color = WALLPAPER_COLOR_SOURCE_LABELS[wallpaperState.colorSource];
  return `${kind} / ${color}`;
});

const previewRowDescription = computed(() => {
  if (!wallpaperRuntimeAvailable.value) {
    return "現在の環境では実際の壁紙を使ったプレビューを利用できません";
  }
  if (background.mode === "solid") {
    return "単色モードのままでも、実際の壁紙を見ながら文字色とオーバーレイを事前調整して保存できます";
  }
  return "実際の壁紙を見ながら文字色とオーバーレイを調整します（適用を押したときのみ保存）";
});

const pickerRowDescription = computed(() => {
  if (!androidPlatform) {
    return "Android 実機で標準の壁紙変更画面を開きます";
  }
  if (!wallpaperState.setWallpaperAllowed) {
    return "端末のポリシーまたはユーザー制限により壁紙変更が制限されている可能性があります";
  }
  if (!wallpaperState.canOpenWallpaperPicker) {
    return "端末に標準の壁紙変更アプリが見つかりませんでした（タップして再確認）";
  }
  return "Android 標準の壁紙選択画面を開きます。変更後に戻ると表示へ自動反映されます";
});
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer settings-subpage-screen"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="背景"
    tabindex="-1"
  >
    <div class="settings-inner">
      <header class="subpage-header">
        <button type="button" aria-label="設定に戻る" class="icon-btn" @click="emit('back')">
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
            <path d="m15 18-6-6 6-6" />
          </svg>
        </button>

        <h1 class="subpage-title">背景</h1>
      </header>

      <div class="subpage-scroll">
        <SettingsStatusBanner
          :snapshot="settingsSnapshot"
          @retry-load="emit('retrySettingsLoad')"
          @retry-save="emit('retrySettingsSave')"
          @revert="emit('revertSettings')"
          @reset-unsupported="emit('resetUnsupportedSettings')"
        />

        <div v-if="unavailableNotice" class="inline-banner inline-banner--warning" role="status">
          <span class="inline-banner-text">{{ unavailableNotice }}</span>
          <div v-if="androidPlatform" class="inline-banner-actions">
            <button
              type="button"
              class="text-btn"
              :disabled="isRetryingWallpaper"
              @click="emit('retryWallpaper')"
            >
              {{ isRetryingWallpaper ? "再試行中..." : "再試行" }}
            </button>
          </div>
        </div>

        <section aria-label="背景モード" class="settings-section">
          <h2 class="section-label">背景モード</h2>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">ホーム画面の背景</span>
              <span class="settings-row-desc">
                「Android壁紙」ではホーム画面に現在の Android ホーム壁紙（静止画・ライブ壁紙）を表示します。アプリ一覧や設定画面は従来どおり単色のテーマ背景を使用します。
              </span>
            </div>

            <div
              aria-label="ホーム画面の背景モード"
              class="segmented-control segmented-control--two"
              role="radiogroup"
            >
              <button
                v-for="option in MODE_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': background.mode === option.value }"
                :aria-checked="background.mode === option.value"
                :disabled="
                  isWriteBlocked || (option.value === 'wallpaper' && !wallpaperRuntimeAvailable)
                "
                @click="emit('updateBackgroundMode', option.value)"
              >
                {{ option.label }}
              </button>
            </div>

            <p class="settings-note">
              単色へ切り替えても、壁紙用の文字色・オーバーレイ設定は保持されます。外観設定（テーマ・アクセントカラー・サイズ・アイコン形状）には影響しません。
            </p>
          </div>
        </section>

        <section aria-label="壁紙の表示設定" class="settings-section">
          <h2 class="section-label">壁紙の表示設定</h2>

          <dl class="info-list wallpaper-summary-list">
            <div class="info-row">
              <dt>文字色</dt>
              <dd>{{ textColorSummary }}</dd>
            </div>
            <div class="info-row">
              <dt>オーバーレイ</dt>
              <dd>{{ overlaySummary }}</dd>
            </div>
            <div class="info-row">
              <dt>現在の壁紙</dt>
              <dd>{{ wallpaperInfoSummary }}</dd>
            </div>
          </dl>

          <button
            type="button"
            class="settings-action-row settings-nav-row"
            :disabled="!wallpaperRuntimeAvailable"
            @click="emit('openPreview')"
          >
            <span class="settings-row-main">
              <span class="settings-row-title">実際の壁紙でプレビュー・調整</span>
              <span class="settings-row-desc">{{ previewRowDescription }}</span>
            </span>
            <svg
              aria-hidden="true"
              class="settings-nav-chevron"
              fill="none"
              height="18"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.8"
              viewBox="0 0 24 24"
              width="18"
            >
              <path d="m9 18 6-6-6-6" />
            </svg>
          </button>

          <p class="settings-note">
            写真や明暗差の大きい壁紙では、OSの色情報だけでは局所的なコントラストを確保できない場合があります。文字が読みにくい場合はプレビュー画面で文字色やオーバーレイの濃さを手動調整してください。
          </p>
        </section>

        <section aria-label="Android の壁紙" class="settings-section">
          <h2 class="section-label">Android の壁紙</h2>

          <div
            v-if="wallpaperPickerError"
            class="inline-banner inline-banner--error wallpaper-picker-banner"
            role="alert"
          >
            <span class="inline-banner-text">{{ wallpaperPickerError }}</span>
            <button type="button" class="text-btn" @click="emit('dismissPickerError')">
              閉じる
            </button>
          </div>

          <button
            type="button"
            class="settings-action-row"
            :disabled="!androidPlatform || isOpeningWallpaperPicker"
            @click="emit('openWallpaperPicker')"
          >
            <span class="settings-row-title">
              {{ isOpeningWallpaperPicker ? "壁紙変更画面を開いています..." : "Androidの壁紙を変更" }}
            </span>
            <span class="settings-row-desc">{{ pickerRowDescription }}</span>
          </button>
        </section>
      </div>
    </div>
  </section>
</template>
