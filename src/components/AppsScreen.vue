<script setup lang="ts" vapor>
import { computed, nextTick, ref, watch } from "vue";
import type { AppGroup } from "../launcher/logic";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import type { LauncherApp } from "../plugins/launcher";
import AppRow from "./AppRow.vue";
import AppSearch from "./AppSearch.vue";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const {
  open,
  active,
  contentReady,
  apps,
  filteredApps,
  groups,
  query,
  isLoading,
  errorMessage,
  settingsSnapshot,
  androidPlatform,
  scrollResetSeq,
} = defineProps<{
  open: boolean;
  active: boolean;
  contentReady: boolean;
  apps: readonly LauncherApp[];
  filteredApps: readonly LauncherApp[];
  groups: readonly AppGroup[];
  query: string;
  isLoading: boolean;
  errorMessage: string | null;
  settingsSnapshot: SettingsPersistenceSnapshot;
  androidPlatform: boolean;
  scrollResetSeq: number;
}>();

const emit = defineEmits<{
  close: [];
  "update:query": [value: string];
  clearQuery: [];
  launchApp: [app: LauncherApp];
  launchFirst: [];
  openActionSheet: [app: LauncherApp];
  refreshApps: [];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
}>();

const drawerRef = ref<HTMLElement | null>(null);
const scrollAreaRef = ref<HTMLElement | null>(null);
const searchRef = ref<InstanceType<typeof AppSearch> | null>(null);

const isSearching = computed(() => query.trim().length > 0);

const countText = computed(() => {
  const total = apps.length;
  if (isSearching.value) {
    return `${filteredApps.length} / ${total} 件`;
  }
  return `${total} 件`;
});

watch(
  () => scrollResetSeq,
  () => {
    if (scrollAreaRef.value) {
      scrollAreaRef.value.scrollTop = 0;
    }
  },
);

watch(
  () => open,
  (isOpen) => {
    if (!isOpen) {
      searchRef.value?.blurInput();
      return;
    }
    // 検索入力欄へは自動フォーカスせず（IME 誤表示防止）、非入力のドロワーコンテナへフォーカスを移して背面操作を抑止する
    void nextTick(() => {
      if (open && active) {
        drawerRef.value?.focus({ preventScroll: true });
      }
    });
  },
);

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      searchRef.value?.blurInput();
    }
  },
);
</script>

<template>
  <section
    ref="drawerRef"
    class="screen-layer drawer-screen"
    :class="{ 'is-open': open }"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="アプリ一覧"
    tabindex="-1"
  >
    <div class="drawer-inner">
      <header class="drawer-header">
        <span class="drawer-count">{{ countText }}</span>
        <button
          type="button"
          aria-label="アプリ一覧を閉じる"
          class="icon-btn drawer-close-btn"
          @click="emit('close')"
        >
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
            <path d="M18 6 6 18" />
            <path d="m6 6 12 12" />
          </svg>
        </button>
      </header>

      <div class="drawer-settings-banner">
        <SettingsStatusBanner
          :snapshot="settingsSnapshot"
          @retry-load="emit('retrySettingsLoad')"
          @retry-save="emit('retrySettingsSave')"
          @revert="emit('revertSettings')"
          @reset-unsupported="emit('resetUnsupportedSettings')"
        />
      </div>

      <div
        v-if="errorMessage"
        class="inline-banner inline-banner--error drawer-banner"
        role="alert"
      >
        <span class="inline-banner-text">{{ errorMessage }}</span>
        <button
          v-if="androidPlatform"
          type="button"
          class="text-btn"
          :disabled="isLoading"
          @click="emit('refreshApps')"
        >
          {{ isLoading ? "更新中..." : "再試行" }}
        </button>
      </div>

      <div ref="scrollAreaRef" class="drawer-scroll">
        <template v-if="contentReady">
          <div v-if="!androidPlatform && apps.length === 0" class="drawer-state">
            Android 環境でインストール済みアプリを表示します。
          </div>

          <div v-else-if="isLoading && apps.length === 0" class="drawer-state">
            アプリ一覧を取得しています...
          </div>

          <div v-else-if="filteredApps.length === 0" class="drawer-state">
            <span v-if="isSearching">「{{ query }}」に一致するアプリがありません。</span>
            <span v-else>起動可能なアプリが見つかりませんでした。</span>
          </div>

          <!-- 検索中: グループ見出しを省略して優先順位順に表示し、先頭候補を控えめに強調 -->
          <ul v-else-if="isSearching" class="drawer-grid-list">
            <li
              v-for="(app, index) in filteredApps"
              :key="app.componentName"
              class="drawer-list-item"
            >
              <AppRow
                :app="app"
                variant="drawer"
                :highlighted="index === 0"
                :active="active"
                @launch="emit('launchApp', $event)"
                @long-press="emit('openActionSheet', $event)"
              />
            </li>
          </ul>

          <!-- 通常一覧: A〜Z・日本語・その他のグループ（大画面はグループ内 2 列） -->
          <div v-else class="drawer-groups">
            <section
              v-for="group in groups"
              :key="group.key"
              class="drawer-group"
              :aria-label="group.label"
            >
              <h2 class="drawer-group-heading">{{ group.label }}</h2>
              <ul class="drawer-grid-list">
                <li v-for="app in group.apps" :key="app.componentName" class="drawer-list-item">
                  <AppRow
                    :app="app"
                    variant="drawer"
                    :active="active"
                    @launch="emit('launchApp', $event)"
                    @long-press="emit('openActionSheet', $event)"
                  />
                </li>
              </ul>
            </section>
          </div>
        </template>
      </div>

      <AppSearch
        ref="searchRef"
        :query="query"
        :result-count="filteredApps.length"
        :disabled="!androidPlatform && apps.length === 0"
        @update:query="emit('update:query', $event)"
        @clear="emit('clearQuery')"
        @submit-first="emit('launchFirst')"
      />
    </div>
  </section>
</template>
