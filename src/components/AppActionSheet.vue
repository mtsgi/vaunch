<script setup lang="ts" vapor>
import { nextTick, onMounted, ref } from "vue";
import type { IconDisplayRef } from "../launcher/iconLoader";
import type { LauncherApp } from "../plugins/launcher";
import AppIcon, { type AppIconEventPayload } from "./AppIcon.vue";

const {
  app,
  icon = null,
  active,
  androidPlatform,
  isFavorite,
  favoriteDisabled = false,
} = defineProps<{
  app: LauncherApp;
  icon?: IconDisplayRef | null;
  active: boolean;
  androidPlatform: boolean;
  isFavorite: boolean;
  favoriteDisabled?: boolean;
}>();

const emit = defineEmits<{
  close: [];
  toggleFavorite: [app: LauncherApp];
  openAppInfo: [app: LauncherApp];
  openMetadata: [app: LauncherApp];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const sheetPanelRef = ref<HTMLElement | null>(null);

onMounted(() => {
  void nextTick(() => {
    sheetPanelRef.value?.focus({ preventScroll: true });
  });
});

function handleBackdropClick(): void {
  emit("close");
}

function handleToggleFavorite(): void {
  emit("toggleFavorite", app);
}

function handleOpenAppInfo(): void {
  emit("openAppInfo", app);
}

function handleOpenMetadata(): void {
  emit("openMetadata", app);
}
</script>

<template>
  <div
    class="sheet-layer"
    :inert="!active"
    :aria-hidden="!active"
    aria-modal="true"
    role="dialog"
    :aria-label="`${app.label} の操作`"
  >
    <button
      type="button"
      aria-label="操作シートを閉じる"
      class="sheet-backdrop"
      @click="handleBackdropClick"
    />

    <div ref="sheetPanelRef" class="sheet-panel" tabindex="-1">
      <div aria-hidden="true" class="sheet-handle" />

      <div class="sheet-header">
        <AppIcon
          :app="app"
          :icon="icon"
          size="sheet"
          @icon-load="emit('iconLoad', $event)"
          @icon-error="emit('iconError', $event)"
        />
        <div class="sheet-title-group">
          <div class="sheet-title-line">
            <span class="sheet-title">{{ app.label }}</span>
            <span v-if="app.isWebApk" class="app-row-web-tag">WEB</span>
          </div>
          <span class="sheet-subtitle">{{ app.packageName }}</span>
        </div>
      </div>

      <div class="sheet-actions">
        <button
          type="button"
          class="sheet-action-btn"
          :disabled="favoriteDisabled"
          @click="handleToggleFavorite"
        >
          <span class="sheet-action-label">
            {{ isFavorite ? "お気に入りから解除" : "お気に入りに追加" }}
          </span>
          <span class="sheet-action-desc">
            {{
              favoriteDisabled
                ? "新しい形式の設定データを保護中のため変更できません"
                : isFavorite
                  ? "ホーム画面のお気に入りから外す"
                  : "ホーム画面のお気に入りに表示する"
            }}
          </span>
        </button>

        <button
          v-if="androidPlatform"
          type="button"
          class="sheet-action-btn"
          @click="handleOpenAppInfo"
        >
          <span class="sheet-action-label">アプリ情報</span>
          <span class="sheet-action-desc">Android 標準のアプリ情報画面を開く</span>
        </button>

        <button type="button" class="sheet-action-btn" @click="handleOpenMetadata">
          <span class="sheet-action-label">メタデータを表示</span>
          <span class="sheet-action-desc">Vaunch で生メタデータを確認する</span>
        </button>
      </div>
    </div>
  </div>
</template>
