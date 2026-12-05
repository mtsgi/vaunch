<script setup lang="ts" vapor>
import { nextTick, onMounted, ref } from "vue";
import type { LauncherApp } from "../plugins/launcher";
import AppIcon from "./AppIcon.vue";

const { app, active, androidPlatform } = defineProps<{
  app: LauncherApp;
  active: boolean;
  androidPlatform: boolean;
}>();

const emit = defineEmits<{
  close: [];
  openAppInfo: [app: LauncherApp];
  openMetadata: [app: LauncherApp];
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
        <AppIcon :app="app" size="sheet" />
        <div class="sheet-title-group">
          <div class="sheet-title-line">
            <span class="sheet-title">{{ app.label }}</span>
            <span v-if="app.isWebApk" class="app-row-web-tag">WEB</span>
          </div>
          <span class="sheet-subtitle">{{ app.packageName }}</span>
        </div>
      </div>

      <!-- お気に入り追加/解除アクションは #4（永続化）実装時にここへ統合予定 -->
      <div class="sheet-actions">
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
