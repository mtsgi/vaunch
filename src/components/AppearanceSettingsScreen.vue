<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import {
  ACCENT_COLOR_PRESETS,
  contrastRatioRgb,
  DARK_ON_ACCENT_HEX,
  DARK_ON_ACCENT_RGB,
  hexToRgb,
  isHexInputOverlong,
  LIGHT_ON_ACCENT_HEX,
  parseAccentColorInput,
  resolveThemeAccent,
  WHITE_RGB,
} from "../launcher/appearance";
import {
  DEFAULT_ACCENT_COLOR,
  isDefaultAppearanceSettings,
  normalizeStoredHexColor,
  type AppearanceSettingsV2,
  type IconMaskShape,
  type ItemSizePreset,
  type ThemePreference,
} from "../launcher/settings";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const { active, appearance, effectiveDark, settingsSnapshot } = defineProps<{
  active: boolean;
  appearance: AppearanceSettingsV2;
  effectiveDark: boolean;
  settingsSnapshot: SettingsPersistenceSnapshot;
}>();

const emit = defineEmits<{
  back: [];
  updateTheme: [theme: ThemePreference];
  updateHomeItemSize: [size: ItemSizePreset];
  updateDrawerItemSize: [size: ItemSizePreset];
  updateIconShape: [shape: IconMaskShape];
  updateAccentColor: [hex: string];
  previewAccentColor: [hex: string | null];
  resetAppearance: [];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
}>();

const THEME_OPTIONS: ReadonlyArray<{ value: ThemePreference; label: string }> = [
  { value: "system", label: "システム連動" },
  { value: "light", label: "ライト" },
  { value: "dark", label: "ダーク" },
];

const SIZE_OPTIONS: ReadonlyArray<{ value: ItemSizePreset; label: string }> = [
  { value: "small", label: "小" },
  { value: "medium", label: "中" },
  { value: "large", label: "大" },
];

const ICON_SHAPE_OPTIONS: ReadonlyArray<{ value: IconMaskShape; label: string }> = [
  { value: "system", label: "端末標準" },
  { value: "rounded", label: "角丸" },
  { value: "circle", label: "円形" },
];

const screenRef = ref<HTMLElement | null>(null);
const hexDraft = ref(appearance.accentColor);
const hexError = ref<string | null>(null);
const pickerPreviewHex = ref<string | null>(null);
const confirmingResetAll = ref(false);

const isWriteBlocked = computed(() => settingsSnapshot.hydrationPhase === "unsupported_version");

const isDefaultAccent = computed(
  () =>
    appearance.accentColor === DEFAULT_ACCENT_COLOR &&
    pickerPreviewHex.value === null &&
    hexError.value === null &&
    hexDraft.value.trim().toUpperCase() === DEFAULT_ACCENT_COLOR,
);

const isDefaultAll = computed(() => isDefaultAppearanceSettings(appearance));

const activeSourceHex = computed(() => pickerPreviewHex.value ?? appearance.accentColor);

const pickerValue = computed(() => activeSourceHex.value.toLowerCase());

const resolvedAccent = computed(() => resolveThemeAccent(activeSourceHex.value, effectiveDark));

function getSwatchCheckColor(hex: string): string {
  const rgb = hexToRgb(hex);
  if (!rgb) {
    return LIGHT_ON_ACCENT_HEX;
  }
  return contrastRatioRgb(WHITE_RGB, rgb) >= contrastRatioRgb(DARK_ON_ACCENT_RGB, rgb)
    ? LIGHT_ON_ACCENT_HEX
    : DARK_ON_ACCENT_HEX;
}

function clearDraftPreview(): void {
  if (pickerPreviewHex.value !== null) {
    pickerPreviewHex.value = null;
    emit("previewAccentColor", null);
  }
}

watch(
  () => appearance.accentColor,
  (nextHex) => {
    hexDraft.value = nextHex;
    hexError.value = null;
    clearDraftPreview();
  },
);

watch(
  () => isDefaultAll.value,
  (isDef) => {
    if (isDef) {
      confirmingResetAll.value = false;
    }
  },
);

watch(
  () => settingsSnapshot.hydrationPhase,
  (phase) => {
    if (phase === "unsupported_version") {
      confirmingResetAll.value = false;
      hexDraft.value = appearance.accentColor;
      hexError.value = null;
      clearDraftPreview();
    }
  },
);

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      clearDraftPreview();
      hexDraft.value = appearance.accentColor;
      hexError.value = null;
    }
  },
);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

onUnmounted(() => {
  clearDraftPreview();
});

function handleSelectPreset(hex: string): void {
  if (isWriteBlocked.value) {
    return;
  }
  clearDraftPreview();
  hexError.value = null;
  hexDraft.value = hex;
  emit("updateAccentColor", hex);
}

function handlePickerInput(event: Event): void {
  if (isWriteBlocked.value) {
    return;
  }
  const target = event.target as HTMLInputElement;
  const normalized = normalizeStoredHexColor(target.value);
  if (!normalized) {
    return;
  }
  pickerPreviewHex.value = normalized;
  hexDraft.value = normalized;
  hexError.value = null;
  emit("previewAccentColor", normalized);
}

function handlePickerChange(event: Event): void {
  if (isWriteBlocked.value) {
    return;
  }
  const target = event.target as HTMLInputElement;
  const normalized = normalizeStoredHexColor(target.value);
  clearDraftPreview();
  if (!normalized) {
    hexDraft.value = appearance.accentColor;
    return;
  }
  hexDraft.value = normalized;
  hexError.value = null;
  emit("updateAccentColor", normalized);
}

function handleHexInput(event: Event): void {
  const target = event.target as HTMLInputElement;
  hexDraft.value = target.value;
  if (isHexInputOverlong(target.value)) {
    const check = parseAccentColorInput(target.value);
    hexError.value = check.error;
    return;
  }
  if (hexError.value !== null) {
    const check = parseAccentColorInput(target.value);
    if (check.ok) {
      hexError.value = null;
    }
  }
}

function commitHexInput(): void {
  if (isWriteBlocked.value) {
    return;
  }
  const validation = parseAccentColorInput(hexDraft.value);
  if (!validation.ok || !validation.normalizedHex) {
    hexError.value = validation.error;
    return;
  }
  const hadPreview = pickerPreviewHex.value !== null;
  clearDraftPreview();
  hexError.value = null;
  hexDraft.value = validation.normalizedHex;
  if (validation.normalizedHex !== appearance.accentColor || hadPreview) {
    emit("updateAccentColor", validation.normalizedHex);
  }
}

function handleHexKeyDown(event: KeyboardEvent): void {
  if (event.key === "Enter" && !event.isComposing) {
    event.preventDefault();
    commitHexInput();
  }
}

function handleResetAccentColor(): void {
  if (isWriteBlocked.value) {
    return;
  }
  clearDraftPreview();
  hexError.value = null;
  hexDraft.value = DEFAULT_ACCENT_COLOR;
  emit("updateAccentColor", DEFAULT_ACCENT_COLOR);
}

function handleRequestResetAll(): void {
  if (isWriteBlocked.value || isDefaultAll.value) {
    return;
  }
  confirmingResetAll.value = true;
}

function handleCancelResetAll(): void {
  confirmingResetAll.value = false;
}

function handleConfirmResetAll(): void {
  if (isWriteBlocked.value) {
    return;
  }
  confirmingResetAll.value = false;
  clearDraftPreview();
  hexError.value = null;
  hexDraft.value = DEFAULT_ACCENT_COLOR;
  emit("resetAppearance");
}

function handleRevertSettings(): void {
  confirmingResetAll.value = false;
  clearDraftPreview();
  hexError.value = null;
  hexDraft.value = appearance.accentColor;
  emit("revertSettings");
}
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer settings-subpage-screen"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="外観"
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

        <h1 class="subpage-title">外観</h1>
      </header>

      <div class="subpage-scroll">
        <SettingsStatusBanner
          :snapshot="settingsSnapshot"
          @retry-load="emit('retrySettingsLoad')"
          @retry-save="emit('retrySettingsSave')"
          @revert="handleRevertSettings"
          @reset-unsupported="emit('resetUnsupportedSettings')"
        />

        <section aria-label="テーマ" class="settings-section">
          <h2 class="section-label">テーマ</h2>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">配色モード</span>
              <span class="settings-row-desc">
                システム連動時は Android のダークテーマ設定に追従します。起動直前の OS スプラッシュ画面は OS 仕様上システム設定に従いますが、それ以降の起動背景・システムバー・画面描画は選択した配色モードで一致します。
              </span>
            </div>
            <div aria-label="配色モード" class="segmented-control" role="radiogroup">
              <button
                v-for="option in THEME_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': appearance.theme === option.value }"
                :aria-checked="appearance.theme === option.value"
                :disabled="isWriteBlocked"
                @click="emit('updateTheme', option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>
        </section>

        <section aria-label="文字・アイコンサイズ" class="settings-section">
          <h2 class="section-label">文字・アイコンサイズ</h2>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">ホーム画面</span>
              <span class="settings-row-desc">
                お気に入り一覧の文字・アイコン・行間サイズを切り替えます（端末のフォント拡大にも追従）
              </span>
            </div>
            <div aria-label="ホーム画面のサイズ" class="segmented-control" role="radiogroup">
              <button
                v-for="option in SIZE_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': appearance.homeItemSize === option.value }"
                :aria-checked="appearance.homeItemSize === option.value"
                :disabled="isWriteBlocked"
                @click="emit('updateHomeItemSize', option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">アプリ一覧</span>
              <span class="settings-row-desc">
                ドロワー内のアプリ名・アイコン・行間サイズを切り替えます
              </span>
            </div>
            <div aria-label="アプリ一覧のサイズ" class="segmented-control" role="radiogroup">
              <button
                v-for="option in SIZE_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': appearance.drawerItemSize === option.value }"
                :aria-checked="appearance.drawerItemSize === option.value"
                :disabled="isWriteBlocked"
                @click="emit('updateDrawerItemSize', option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>
        </section>

        <section aria-label="アイコン形状" class="settings-section">
          <h2 class="section-label">アイコン形状</h2>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">マスク形状</span>
              <span class="settings-row-desc">
                Android のアダプティブアイコンに適用します。アイコン本来の色合いは変更しません。
              </span>
            </div>
            <div aria-label="アイコンのマスク形状" class="segmented-control" role="radiogroup">
              <button
                v-for="option in ICON_SHAPE_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': appearance.iconShape === option.value }"
                :aria-checked="appearance.iconShape === option.value"
                :disabled="isWriteBlocked"
                @click="emit('updateIconShape', option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>
        </section>

        <section aria-label="アクセントカラー" class="settings-section">
          <h2 class="section-label">アクセントカラー</h2>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">プリセット</span>
              <span class="settings-row-desc">
                見出し・ボタン・フォーカス枠・検索先頭候補に適用します
              </span>
            </div>

            <div
              aria-label="アクセントカラーのプリセット"
              class="color-swatch-grid"
              role="radiogroup"
            >
              <button
                v-for="preset in ACCENT_COLOR_PRESETS"
                :key="preset.id"
                type="button"
                class="color-swatch-btn"
                role="radio"
                :class="{ 'is-selected': activeSourceHex === preset.hex }"
                :aria-checked="activeSourceHex === preset.hex"
                :aria-label="`${preset.label} ${preset.hex}`"
                :disabled="isWriteBlocked"
                @click="handleSelectPreset(preset.hex)"
              >
                <span
                  class="color-swatch-circle"
                  :style="{
                    backgroundColor: preset.hex,
                    color: getSwatchCheckColor(preset.hex),
                  }"
                >
                  <svg
                    v-if="activeSourceHex === preset.hex"
                    aria-hidden="true"
                    fill="none"
                    height="18"
                    stroke="currentColor"
                    stroke-linecap="round"
                    stroke-linejoin="round"
                    stroke-width="2.4"
                    viewBox="0 0 24 24"
                    width="18"
                  >
                    <path d="M20 6 9 17l-5-5" />
                  </svg>
                </span>
              </button>
            </div>
          </div>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">カスタムカラー</span>
              <span class="settings-row-desc">
                カラーピッカーまたは HEX コード（#RRGGBB）で自由に指定できます
              </span>
            </div>

            <div class="accent-custom-row">
              <label class="color-picker-wrap" :class="{ 'is-disabled': isWriteBlocked }">
                <span
                  aria-hidden="true"
                  class="color-picker-preview"
                  :style="{ backgroundColor: activeSourceHex }"
                />
                <input
                  aria-label="カラーピッカーでアクセントカラーを選択"
                  class="color-picker-native"
                  type="color"
                  :disabled="isWriteBlocked"
                  :value="pickerValue"
                  @input="handlePickerInput"
                  @change="handlePickerChange"
                />
              </label>

              <div class="hex-input-field" :class="{ 'is-invalid': hexError !== null }">
                <input
                  aria-label="HEX カラーコード"
                  type="text"
                  :aria-invalid="hexError !== null ? 'true' : undefined"
                  autocapitalize="characters"
                  autocomplete="off"
                  class="hex-input mono"
                  :disabled="isWriteBlocked"
                  inputmode="text"
                  placeholder="#42B883"
                  spellcheck="false"
                  :value="hexDraft"
                  @input="handleHexInput"
                  @keydown="handleHexKeyDown"
                  @blur="commitHexInput"
                />
              </div>

              <button
                type="button"
                class="appearance-outline-btn"
                :disabled="isWriteBlocked"
                @click="commitHexInput"
              >
                適用
              </button>

              <button
                type="button"
                class="text-btn"
                :disabled="isWriteBlocked || isDefaultAccent"
                @click="handleResetAccentColor"
              >
                既定色に戻す
              </button>
            </div>

            <p v-if="hexError" class="accent-input-error" role="alert">
              {{ hexError }}
            </p>

            <div v-if="resolvedAccent.adjusted" class="accent-contrast-note" role="status">
              <span
                aria-hidden="true"
                class="accent-contrast-chip"
                :style="{ backgroundColor: resolvedAccent.appliedHex }"
              />
              <span>
                現在のテーマで視認性を確保するため、{{
                  resolvedAccent.appliedHex
                }} に自動調整して適用しています。
              </span>
            </div>
          </div>
        </section>

        <section aria-label="リセット" class="settings-section">
          <h2 class="section-label">リセット</h2>

          <div class="settings-row">
            <div class="settings-row-main">
              <span class="settings-row-title">外観設定を初期値に戻す</span>
              <span class="settings-row-desc">
                テーマ・サイズ・アイコン形状・アクセントカラーのみ初期化します（お気に入り・背景設定は保持されます）
              </span>
            </div>

            <div class="appearance-reset-actions">
              <template v-if="!confirmingResetAll">
                <button
                  type="button"
                  class="appearance-outline-btn"
                  :disabled="isWriteBlocked || isDefaultAll"
                  @click="handleRequestResetAll"
                >
                  初期値に戻す
                </button>
              </template>
              <template v-else>
                <button
                  type="button"
                  class="text-btn text-btn--danger"
                  :disabled="isWriteBlocked"
                  @click="handleConfirmResetAll"
                >
                  本当に戻す
                </button>
                <button type="button" class="text-btn" @click="handleCancelResetAll">
                  キャンセル
                </button>
              </template>
            </div>
          </div>
        </section>
      </div>
    </div>
  </section>
</template>
