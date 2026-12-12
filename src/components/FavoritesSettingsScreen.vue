<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, ref } from "vue";
import type { IconDisplayMap } from "../launcher/iconLoader";
import type { ResolvedFavoriteItem } from "../launcher/settings";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import AppIcon, { type AppIconEventPayload } from "./AppIcon.vue";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const {
  active,
  items,
  iconMap = {},
  settingsSnapshot,
} = defineProps<{
  active: boolean;
  items: readonly ResolvedFavoriteItem[];
  iconMap?: IconDisplayMap;
  settingsSnapshot: SettingsPersistenceSnapshot;
}>();

const emit = defineEmits<{
  back: [];
  moveUp: [componentName: string];
  moveDown: [componentName: string];
  remove: [componentName: string];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const screenRef = ref<HTMLElement | null>(null);

const isEditBlocked = computed(() => settingsSnapshot.hydrationPhase === "unsupported_version");

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

function getUnavailableMonogram(label: string): string {
  const trimmed = label.trim();
  if (!trimmed) {
    return "?";
  }
  return Array.from(trimmed)[0]?.toUpperCase() ?? "?";
}
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer settings-subpage-screen"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="お気に入りの管理"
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

        <h1 class="subpage-title">お気に入りの管理</h1>
        <span class="subpage-count">{{ items.length }} 件</span>
      </header>

      <div class="subpage-scroll">
        <SettingsStatusBanner
          :snapshot="settingsSnapshot"
          @retry-load="emit('retrySettingsLoad')"
          @retry-save="emit('retrySettingsSave')"
          @revert="emit('revertSettings')"
          @reset-unsupported="emit('resetUnsupportedSettings')"
        />

        <div v-if="items.length === 0" class="favorites-empty">
          <p class="favorites-empty-title">お気に入りはまだ登録されていません</p>
          <p class="favorites-empty-desc">
            アプリ一覧でアプリを長押しし、「お気に入りに追加」から登録できます。
          </p>
        </div>

        <ul v-else aria-label="登録済みのお気に入りアプリ" class="favorites-manage-list">
          <li
            v-for="(item, index) in items"
            :key="item.entry.componentName"
            class="favorites-manage-row"
            :class="{ 'favorites-manage-row--unavailable': !item.available }"
            :data-component="item.entry.componentName"
          >
            <div class="favorites-manage-main">
              <AppIcon
                v-if="item.app"
                :app="item.app"
                :icon="iconMap[item.app.componentName] ?? null"
                size="drawer"
                @icon-load="emit('iconLoad', $event)"
                @icon-error="emit('iconError', $event)"
              />
              <span
                v-else
                aria-hidden="true"
                class="app-icon app-icon--drawer app-icon--unavailable"
              >
                <span class="app-icon-fallback">{{
                  getUnavailableMonogram(item.displayLabel)
                }}</span>
              </span>

              <div class="favorites-manage-text">
                <div class="favorites-manage-title-line">
                  <span class="favorites-manage-label">{{ item.displayLabel }}</span>
                  <span v-if="item.isWebApk" aria-hidden="true" class="app-row-web-tag">WEB</span>
                </div>
                <span v-if="!item.available" class="favorites-manage-sub">
                  現在利用できません（{{ item.packageName }}）
                </span>
              </div>
            </div>

            <div class="favorites-manage-controls">
              <button
                type="button"
                class="icon-btn favorites-manage-btn"
                :aria-label="`${item.displayLabel} を上へ移動`"
                :disabled="index === 0 || isEditBlocked"
                @click="emit('moveUp', item.entry.componentName)"
              >
                <svg
                  aria-hidden="true"
                  fill="none"
                  height="20"
                  stroke="currentColor"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  stroke-width="1.8"
                  viewBox="0 0 24 24"
                  width="20"
                >
                  <path d="m18 15-6-6-6 6" />
                </svg>
              </button>

              <button
                type="button"
                class="icon-btn favorites-manage-btn"
                :aria-label="`${item.displayLabel} を下へ移動`"
                :disabled="index === items.length - 1 || isEditBlocked"
                @click="emit('moveDown', item.entry.componentName)"
              >
                <svg
                  aria-hidden="true"
                  fill="none"
                  height="20"
                  stroke="currentColor"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  stroke-width="1.8"
                  viewBox="0 0 24 24"
                  width="20"
                >
                  <path d="m6 9 6 6 6-6" />
                </svg>
              </button>

              <button
                type="button"
                class="icon-btn favorites-manage-btn favorites-manage-btn--remove"
                :aria-label="`${item.displayLabel} をお気に入りから解除`"
                :disabled="isEditBlocked"
                @click="emit('remove', item.entry.componentName)"
              >
                <svg
                  aria-hidden="true"
                  fill="none"
                  height="19"
                  stroke="currentColor"
                  stroke-linecap="round"
                  stroke-linejoin="round"
                  stroke-width="1.8"
                  viewBox="0 0 24 24"
                  width="19"
                >
                  <path d="M18 6 6 18" />
                  <path d="m6 6 12 12" />
                </svg>
              </button>
            </div>
          </li>
        </ul>
      </div>
    </div>
  </section>
</template>
