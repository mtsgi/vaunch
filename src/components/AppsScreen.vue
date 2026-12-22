<script setup lang="ts" vapor>
import { computed, nextTick, onUnmounted, ref, watch } from "vue";
import type { IconDisplayMap } from "../launcher/iconLoader";
import type { AppGroup } from "../launcher/logic";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import type { LauncherApp } from "../plugins/launcher";
import type { AppIconEventPayload } from "./AppIcon.vue";
import AppRow from "./AppRow.vue";
import AppSearch from "./AppSearch.vue";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const DRAWER_OBSERVER_ROOT_MARGIN = "240px 0px";
const FALLBACK_VISIBLE_LIMIT = 24;

const {
  open,
  active,
  hidden = false,
  contentReady,
  apps,
  filteredApps,
  groups,
  iconMap = {},
  query,
  isLoading,
  errorMessage,
  settingsSnapshot,
  androidPlatform,
  scrollResetSeq,
} = defineProps<{
  open: boolean;
  active: boolean;
  hidden?: boolean;
  contentReady: boolean;
  apps: readonly LauncherApp[];
  filteredApps: readonly LauncherApp[];
  groups: readonly AppGroup[];
  iconMap?: IconDisplayMap;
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
  visibleComponentsChange: [componentNames: string[]];
  drawerTransitionEnd: [propertyName: string];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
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

let iconObserver: IntersectionObserver | null = null;
const observedElements = new Set<Element>();
const visibleComponents = new Set<string>();
let lastEmittedKey = "";
let observerSyncSeq = 0;

function emitVisibleSnapshot(): void {
  const list = Array.from(visibleComponents);
  const nextKey = list.join("\n");
  if (nextKey === lastEmittedKey) {
    return;
  }
  lastEmittedKey = nextKey;
  emit("visibleComponentsChange", list);
}

function teardownIconObserver(): void {
  observerSyncSeq += 1;
  if (iconObserver) {
    iconObserver.disconnect();
    iconObserver = null;
  }
  observedElements.clear();
  if (visibleComponents.size > 0) {
    visibleComponents.clear();
  }
  emitVisibleSnapshot();
}

function ensureIconObserver(rootEl: HTMLElement): IntersectionObserver {
  if (iconObserver) {
    return iconObserver;
  }
  iconObserver = new IntersectionObserver(
    (entries) => {
      if (!open) {
        return;
      }
      let changed = false;
      for (const entry of entries) {
        const comp = (entry.target as HTMLElement).dataset.component;
        if (!comp) {
          continue;
        }
        if (entry.isIntersecting) {
          if (!visibleComponents.has(comp)) {
            visibleComponents.add(comp);
            changed = true;
          }
        } else if (visibleComponents.delete(comp)) {
          changed = true;
        }
      }
      if (changed) {
        emitVisibleSnapshot();
      }
    },
    {
      root: rootEl,
      rootMargin: DRAWER_OBSERVER_ROOT_MARGIN,
      threshold: 0,
    },
  );
  return iconObserver;
}

function syncIconObserver(): void {
  // ドロワーが閉じている間（contentReady=true でも非表示中）は一切アイコン取得を走らせない
  if (!open || !contentReady) {
    teardownIconObserver();
    return;
  }

  const syncToken = ++observerSyncSeq;
  void nextTick(() => {
    if (syncToken !== observerSyncSeq || !open || !contentReady) {
      return;
    }
    const rootEl = scrollAreaRef.value;
    if (!rootEl) {
      return;
    }

    if (typeof IntersectionObserver === "undefined") {
      visibleComponents.clear();
      const source = isSearching.value ? filteredApps : apps;
      for (let i = 0; i < Math.min(source.length, FALLBACK_VISIBLE_LIMIT); i += 1) {
        visibleComponents.add(source[i].componentName);
      }
      emitVisibleSnapshot();
      return;
    }

    const observer = ensureIconObserver(rootEl);
    const currentNodeList = rootEl.querySelectorAll("li.drawer-list-item[data-component]");
    const currentElements = new Set<Element>();
    const currentComponents = new Set<string>();

    for (const node of currentNodeList) {
      const comp = (node as HTMLElement).dataset.component;
      if (!comp) {
        continue;
      }
      currentElements.add(node);
      currentComponents.add(comp);
      if (!observedElements.has(node)) {
        observer.observe(node);
        observedElements.add(node);
      }
    }

    for (const prevEl of Array.from(observedElements)) {
      if (!currentElements.has(prevEl)) {
        observer.unobserve(prevEl);
        observedElements.delete(prevEl);
      }
    }

    let pruned = false;
    for (const comp of Array.from(visibleComponents)) {
      if (!currentComponents.has(comp)) {
        visibleComponents.delete(comp);
        pruned = true;
      }
    }
    if (pruned) {
      emitVisibleSnapshot();
    }
  });
}

watch(
  () => [open, contentReady, query, apps, filteredApps] as const,
  () => {
    syncIconObserver();
  },
  { immediate: true },
);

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

onUnmounted(() => {
  teardownIconObserver();
});

function handleDrawerTransitionEnd(event: TransitionEvent): void {
  if (event.target !== drawerRef.value) {
    return;
  }
  emit("drawerTransitionEnd", event.propertyName);
}
</script>

<template>
  <section
    v-show="!hidden"
    ref="drawerRef"
    class="screen-layer drawer-screen"
    :class="{ 'is-open': open }"
    :hidden="hidden || undefined"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="アプリ一覧"
    tabindex="-1"
    @transitionend="handleDrawerTransitionEnd"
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
              :data-component="app.componentName"
            >
              <AppRow
                :app="app"
                :icon="iconMap[app.componentName] ?? null"
                variant="drawer"
                :highlighted="index === 0"
                :active="active"
                @launch="emit('launchApp', $event)"
                @long-press="emit('openActionSheet', $event)"
                @icon-load="emit('iconLoad', $event)"
                @icon-error="emit('iconError', $event)"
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
                <li
                  v-for="app in group.apps"
                  :key="app.componentName"
                  class="drawer-list-item"
                  :data-component="app.componentName"
                >
                  <AppRow
                    :app="app"
                    :icon="iconMap[app.componentName] ?? null"
                    variant="drawer"
                    :active="active"
                    @launch="emit('launchApp', $event)"
                    @long-press="emit('openActionSheet', $event)"
                    @icon-load="emit('iconLoad', $event)"
                    @icon-error="emit('iconError', $event)"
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
