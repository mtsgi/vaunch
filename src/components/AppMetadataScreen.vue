<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, onUnmounted, ref } from "vue";
import type { IconDisplayRef } from "../launcher/iconLoader";
import {
  formatPackageAvailabilityNotice,
  getAvailableMetadataTabs,
  normalizeMetadataInspection,
  resolveWebApkExtraEntries,
  type MetadataTabId,
  type MetadataTypeFilter,
} from "../launcher/metadataInspector";
import type { MetadataSessionSnapshot } from "../launcher/metadataSession";
import type { LauncherApp, TypedMetadataEntry } from "../plugins/launcher";
import AppIcon, { type AppIconEventPayload } from "./AppIcon.vue";
import MetadataBasicTab from "./MetadataBasicTab.vue";
import MetadataEntriesTab from "./MetadataEntriesTab.vue";
import MetadataJsonTab from "./MetadataJsonTab.vue";
import MetadataWebApkTab from "./MetadataWebApkTab.vue";

export interface CopyFeedbackNotice {
  kind: "success" | "error";
  message: string;
}

const TAB_LABELS: Record<MetadataTabId, string> = {
  basic: "基本情報",
  metadata: "メタデータ",
  webapk: "WebAPK",
  json: "JSON",
};

const {
  app,
  icon = null,
  active,
  session,
  copyFeedback = null,
  androidPlatform,
} = defineProps<{
  app: LauncherApp;
  icon?: IconDisplayRef | null;
  active: boolean;
  session: MetadataSessionSnapshot;
  copyFeedback?: CopyFeedbackNotice | null;
  androidPlatform: boolean;
}>();

const emit = defineEmits<{
  back: [];
  reload: [app: LauncherApp];
  selectTab: [tab: MetadataTabId];
  "update:searchQuery": [query: string];
  "update:selectedType": [type: MetadataTypeFilter];
  resetFilters: [];
  toggleExpand: [key: string];
  copyKey: [entry: TypedMetadataEntry];
  copyValue: [entry: TypedMetadataEntry];
  copyEntryJson: [entry: TypedMetadataEntry];
  copyFullJson: [];
  copyText: [payload: { text: string; label: string }];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const screenRef = ref<HTMLElement | null>(null);
const isWideLayout = ref(false);

let mediaQuery: MediaQueryList | null = null;

function handleMediaChange(event: MediaQueryListEvent): void {
  isWideLayout.value = event.matches;
}

onMounted(() => {
  if (typeof window !== "undefined" && typeof window.matchMedia === "function") {
    mediaQuery = window.matchMedia("(min-width: 600px)");
    isWideLayout.value = mediaQuery.matches;
    if (typeof mediaQuery.addEventListener === "function") {
      mediaQuery.addEventListener("change", handleMediaChange);
    } else if (typeof mediaQuery.addListener === "function") {
      mediaQuery.addListener(handleMediaChange);
    }
  }
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

onUnmounted(() => {
  if (mediaQuery) {
    if (typeof mediaQuery.removeEventListener === "function") {
      mediaQuery.removeEventListener("change", handleMediaChange);
    } else if (typeof mediaQuery.removeListener === "function") {
      mediaQuery.removeListener(handleMediaChange);
    }
    mediaQuery = null;
  }
});

const isRemoved = computed(() => session.status === "removed");
const hasResolvedDetail = computed(() => session.detail !== null && !isRemoved.value);

const inspection = computed(() =>
  normalizeMetadataInspection(app, isRemoved.value ? null : session.detail),
);

const tabs = computed<MetadataTabId[]>(() => getAvailableMetadataTabs(app.isWebApk));

const webApkExtraEntries = computed(() => resolveWebApkExtraEntries(inspection.value));

const removedNotice = computed(() => {
  if (!isRemoved.value) {
    return null;
  }
  return formatPackageAvailabilityNotice(
    session.removalState ?? "removed_or_restricted",
    app.label,
    session.replacementComponentName,
  );
});

function handleTabKeyDown(event: KeyboardEvent, currentIndex: number): void {
  const list = tabs.value;
  if (list.length <= 1) {
    return;
  }
  let nextIndex: number | null = null;
  if (event.key === "ArrowRight") {
    nextIndex = (currentIndex + 1) % list.length;
  } else if (event.key === "ArrowLeft") {
    nextIndex = (currentIndex - 1 + list.length) % list.length;
  } else if (event.key === "Home") {
    nextIndex = 0;
  } else if (event.key === "End") {
    nextIndex = list.length - 1;
  }
  if (nextIndex !== null) {
    event.preventDefault();
    emit("selectTab", list[nextIndex]);
  }
}
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer detail-screen"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="アプリメタデータ"
    tabindex="-1"
  >
    <div class="detail-inner detail-inner--inspector">
      <header class="subpage-header">
        <button type="button" aria-label="前の画面に戻る" class="icon-btn" @click="emit('back')">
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

        <h1 class="subpage-title">メタデータ</h1>

        <button
          v-if="androidPlatform"
          type="button"
          class="text-btn subpage-action-btn"
          :disabled="session.isLoading || isRemoved"
          @click="emit('reload', app)"
        >
          {{ session.isLoading ? "取得中..." : "再取得" }}
        </button>
      </header>

      <div class="meta-app-summary meta-app-summary--sticky">
        <AppIcon
          :app="app"
          :icon="isRemoved ? null : icon"
          size="sheet"
          @icon-load="emit('iconLoad', $event)"
          @icon-error="emit('iconError', $event)"
        />
        <div class="meta-app-titles">
          <div class="sheet-title-line">
            <span class="meta-app-name">{{ app.label }}</span>
            <span v-if="app.isWebApk" class="app-row-web-tag">WEB</span>
          </div>
          <span class="meta-app-pkg">{{ app.packageName }}</span>
        </div>
      </div>

      <div
        v-if="copyFeedback && !isRemoved"
        class="meta-copy-toast"
        :class="{
          'meta-copy-toast--error': copyFeedback.kind === 'error',
        }"
        aria-live="polite"
        role="status"
      >
        {{ copyFeedback.message }}
      </div>

      <!-- 対象アプリ削除・無効化・Activity変更・可視性制約時の専用状態表示 (Q10) -->
      <div v-if="isRemoved && removedNotice" class="subpage-scroll">
        <div class="meta-state meta-state--removed" role="alert">
          <p class="meta-state-title">{{ removedNotice.title }}</p>
          <p class="meta-state-desc">{{ removedNotice.description }}</p>
          <p class="meta-state-desc mono">{{ app.componentName }}</p>
          <button type="button" class="text-btn" @click="emit('back')">前の画面に戻る</button>
        </div>
      </div>

      <template v-else>
        <div aria-label="メタデータ表示切替" class="meta-tablist" role="tablist">
          <button
            v-for="(tabId, idx) in tabs"
            :id="`meta-tab-${tabId}`"
            :key="tabId"
            type="button"
            class="meta-tab-btn"
            role="tab"
            :class="{ 'is-active': session.activeTab === tabId }"
            :aria-selected="session.activeTab === tabId"
            :aria-controls="`meta-panel-${tabId}`"
            :tabindex="session.activeTab === tabId ? 0 : -1"
            @click="emit('selectTab', tabId)"
            @keydown="handleTabKeyDown($event, idx)"
          >
            {{ TAB_LABELS[tabId] }}
            <span v-if="tabId === 'metadata' && hasResolvedDetail" class="meta-tab-count mono">
              {{ inspection.metadataCollection.returnedCount }}
            </span>
          </button>
        </div>

        <div
          :id="`meta-panel-${session.activeTab}`"
          class="subpage-scroll meta-tabpanel"
          role="tabpanel"
          :aria-labelledby="`meta-tab-${session.activeTab}`"
        >
          <MetadataBasicTab
            v-if="session.activeTab === 'basic'"
            :basic-info="inspection.basicInfo"
            :is-loading="session.isLoading"
            :error-info="session.errorInfo"
            :has-resolved-detail="hasResolvedDetail"
            :android-platform="androidPlatform"
            @reload="emit('reload', app)"
          />

          <MetadataEntriesTab
            v-else-if="session.activeTab === 'metadata'"
            :collection="inspection.metadataCollection"
            :is-loading="session.isLoading"
            :error-info="session.errorInfo"
            :has-resolved-detail="hasResolvedDetail"
            :android-platform="androidPlatform"
            :is-wide-layout="isWideLayout"
            :search-query="session.searchQuery"
            :selected-type="session.selectedType"
            :expanded-keys="session.expandedKeys"
            @update:search-query="emit('update:searchQuery', $event)"
            @update:selected-type="emit('update:selectedType', $event)"
            @reset-filters="emit('resetFilters')"
            @toggle-expand="emit('toggleExpand', $event)"
            @copy-key="emit('copyKey', $event)"
            @copy-value="emit('copyValue', $event)"
            @copy-entry-json="emit('copyEntryJson', $event)"
            @reload="emit('reload', app)"
          />

          <MetadataWebApkTab
            v-else-if="session.activeTab === 'webapk' && app.isWebApk"
            :web-apk="inspection.webApk"
            :extra-entries="webApkExtraEntries"
            :is-loading="session.isLoading"
            :error-info="session.errorInfo"
            :has-resolved-detail="hasResolvedDetail"
            :android-platform="androidPlatform"
            :expanded-keys="session.expandedKeys"
            @copy-text="emit('copyText', $event)"
            @copy-key="emit('copyKey', $event)"
            @copy-value="emit('copyValue', $event)"
            @copy-entry-json="emit('copyEntryJson', $event)"
            @toggle-expand="emit('toggleExpand', $event)"
            @reload="emit('reload', app)"
          />

          <MetadataJsonTab
            v-else-if="session.activeTab === 'json'"
            :inspection="inspection"
            :is-loading="session.isLoading"
            :error-info="session.errorInfo"
            :has-resolved-detail="hasResolvedDetail"
            :android-platform="androidPlatform"
            :active="session.activeTab === 'json'"
            @copy-full-json="emit('copyFullJson')"
            @reload="emit('reload', app)"
          />
        </div>
      </template>
    </div>
  </section>
</template>
