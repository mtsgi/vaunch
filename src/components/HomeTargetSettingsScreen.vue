<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import {
  getHomeTargetDefaultAppLabel,
  getHomeTargetKindLabel,
  reconcileTargetPickerDraft,
  type ResolvedHomeLaunchTarget,
} from "../launcher/homeTargets";
import type { IconDisplayMap } from "../launcher/iconLoader";
import { filterApps, type AppGroup } from "../launcher/logic";
import {
  cloneHomeLaunchTarget,
  createHomeLaunchTargetFromApp,
  type HomeLaunchTarget,
  type HomeLaunchTargetMode,
} from "../launcher/settings";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import type { HomeTargetKind, LauncherApp } from "../plugins/launcher";
import AppIcon, { type AppIconEventPayload } from "./AppIcon.vue";
import AppSearch from "./AppSearch.vue";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const PICKER_OBSERVER_ROOT_MARGIN = "240px 0px";
const FALLBACK_VISIBLE_LIMIT = 24;

const {
  active,
  kind,
  target,
  resolved,
  apps,
  groups,
  iconMap = {},
  isLoadingApps,
  androidPlatform,
  settingsSnapshot,
} = defineProps<{
  active: boolean;
  kind: HomeTargetKind;
  target: HomeLaunchTarget;
  resolved: ResolvedHomeLaunchTarget;
  apps: readonly LauncherApp[];
  groups: readonly AppGroup[];
  iconMap?: IconDisplayMap;
  isLoadingApps: boolean;
  androidPlatform: boolean;
  settingsSnapshot: SettingsPersistenceSnapshot;
}>();

const emit = defineEmits<{
  back: [];
  updateTarget: [target: HomeLaunchTarget];
  visibleComponentsChange: [componentNames: string[]];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const MODE_OPTIONS: ReadonlyArray<{ value: HomeLaunchTargetMode; label: string }> = [
  { value: "auto", label: "自動" },
  { value: "app", label: "アプリ指定" },
  { value: "disabled", label: "無効" },
];

const screenRef = ref<HTMLElement | null>(null);
const scrollAreaRef = ref<HTMLElement | null>(null);
const searchRef = ref<InstanceType<typeof AppSearch> | null>(null);

// 「アプリ指定」タブ押下後〜アプリ選択完了までの途中状態（永続化済み設定とは分離）
const isSelectingApp = ref(false);
const localQuery = ref("");
let prevTargetSnapshot: HomeLaunchTarget = cloneHomeLaunchTarget(target);

const isWriteBlocked = computed(() => settingsSnapshot.hydrationPhase === "unsupported_version");
const kindLabel = computed(() => getHomeTargetKindLabel(kind));
const defaultAppLabel = computed(() => getHomeTargetDefaultAppLabel(kind));
const screenTitle = computed(() => `${kindLabel.value}のタップ動作`);

const effectiveMode = computed<HomeLaunchTargetMode>(() => {
  if (target.mode === "app" || isSelectingApp.value) {
    return "app";
  }
  return target.mode;
});

const isSearching = computed(() => localQuery.value.trim().length > 0);
const filteredApps = computed(() => filterApps(apps, localQuery.value));

const selectedComponentName = computed<string | null>(() =>
  target.mode === "app" ? target.componentName : null,
);

const modeHelperText = computed(() => {
  if (effectiveMode.value === "auto") {
    return `端末内の${defaultAppLabel.value}を自動で検出して通常の起動画面を開きます（アプリ選択ダイアログは表示しません）。`;
  }
  if (effectiveMode.value === "disabled") {
    return `ホーム画面で${kindLabel.value}をタップしてもアプリを起動しません。外観は変更されず、押下演出や失敗通知も行いません。`;
  }
  if (target.mode !== "app") {
    return "一覧から起動するアプリを選択してください。アプリを選ぶまで現在の設定は変更されません。";
  }
  return "一覧から別のアプリをタップすると即座に起動先を変更できます（通常アプリ・WebAPK を区別せず選択可能）。";
});

function getUnavailableMonogram(label: string): string {
  const trimmed = label.trim();
  if (!trimmed) {
    return "?";
  }
  return Array.from(trimmed)[0]?.toUpperCase() ?? "?";
}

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
      if (!active || effectiveMode.value !== "app") {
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
      rootMargin: PICKER_OBSERVER_ROOT_MARGIN,
      threshold: 0,
    },
  );
  return iconObserver;
}

function syncIconObserver(): void {
  if (!active || effectiveMode.value !== "app") {
    teardownIconObserver();
    return;
  }

  const syncToken = ++observerSyncSeq;
  void nextTick(() => {
    if (syncToken !== observerSyncSeq || !active || effectiveMode.value !== "app") {
      return;
    }
    const rootEl = scrollAreaRef.value;
    if (!rootEl) {
      return;
    }

    if (typeof IntersectionObserver === "undefined") {
      visibleComponents.clear();
      const source = isSearching.value ? filteredApps.value : apps;
      for (let i = 0; i < Math.min(source.length, FALLBACK_VISIBLE_LIMIT); i += 1) {
        visibleComponents.add(source[i].componentName);
      }
      emitVisibleSnapshot();
      return;
    }

    const observer = ensureIconObserver(rootEl);
    const currentNodeList = rootEl.querySelectorAll("li.target-picker-item[data-component]");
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
  () => [kind] as const,
  () => {
    isSelectingApp.value = false;
    localQuery.value = "";
    prevTargetSnapshot = cloneHomeLaunchTarget(target);
    if (scrollAreaRef.value) {
      scrollAreaRef.value.scrollTop = 0;
    }
  },
);

watch(
  () => [
    target.mode,
    target.mode === "app" ? target.componentName : "",
    target.mode === "app" ? (target.label ?? "") : "",
    target.mode === "app" ? (target.isWebApk ?? false) : false,
    settingsSnapshot.hydrationPhase,
  ],
  () => {
    isSelectingApp.value = reconcileTargetPickerDraft({
      isSelectingApp: isSelectingApp.value,
      prevTarget: prevTargetSnapshot,
      nextTarget: target,
      hydrationPhase: settingsSnapshot.hydrationPhase,
    });
    prevTargetSnapshot = cloneHomeLaunchTarget(target);
  },
);

watch(
  () => [active, effectiveMode.value, localQuery.value, apps, filteredApps.value] as const,
  () => {
    syncIconObserver();
  },
  { immediate: true },
);

watch(
  () => active,
  (isActive) => {
    if (!isActive) {
      searchRef.value?.blurInput();
    }
  },
);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

onUnmounted(() => {
  teardownIconObserver();
});

function handleSelectMode(mode: HomeLaunchTargetMode): void {
  if (isWriteBlocked.value) {
    return;
  }
  if (mode === "auto") {
    isSelectingApp.value = false;
    searchRef.value?.blurInput();
    if (target.mode !== "auto") {
      emit("updateTarget", { mode: "auto" });
    }
    return;
  }
  if (mode === "disabled") {
    isSelectingApp.value = false;
    searchRef.value?.blurInput();
    if (target.mode !== "disabled") {
      emit("updateTarget", { mode: "disabled" });
    }
    return;
  }
  // mode === "app": 実際にアプリが選ばれるまで永続化済み設定は変更しない
  if (target.mode !== "app") {
    isSelectingApp.value = true;
  }
}

function handleSelectApp(app: LauncherApp): void {
  if (isWriteBlocked.value) {
    return;
  }
  isSelectingApp.value = false;
  emit("updateTarget", createHomeLaunchTargetFromApp(app));
}

function handleUpdateQuery(value: string): void {
  localQuery.value = value;
}

function handleClearQuery(): void {
  localQuery.value = "";
}
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer settings-subpage-screen"
    :inert="!active"
    :aria-hidden="!active"
    :aria-label="screenTitle"
    tabindex="-1"
  >
    <div class="settings-inner target-settings-inner">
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

        <h1 class="subpage-title">{{ screenTitle }}</h1>
      </header>

      <div ref="scrollAreaRef" class="subpage-scroll target-settings-scroll">
        <SettingsStatusBanner
          :snapshot="settingsSnapshot"
          @retry-load="emit('retrySettingsLoad')"
          @retry-save="emit('retrySettingsSave')"
          @revert="emit('revertSettings')"
          @reset-unsupported="emit('resetUnsupportedSettings')"
        />

        <section aria-label="動作モード" class="settings-section">
          <h2 class="section-label">動作モード</h2>

          <div class="settings-control-block">
            <div :aria-label="screenTitle" class="segmented-control" role="radiogroup">
              <button
                v-for="option in MODE_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': effectiveMode === option.value }"
                :aria-checked="effectiveMode === option.value"
                :disabled="isWriteBlocked"
                @click="handleSelectMode(option.value)"
              >
                {{ option.label }}
              </button>
            </div>
            <p class="settings-note">{{ modeHelperText }}</p>
          </div>
        </section>

        <section
          v-if="effectiveMode === 'app' && target.mode === 'app'"
          aria-label="現在の指定先"
          class="settings-section"
        >
          <h2 class="section-label">現在の指定先</h2>

          <div
            class="target-current-card"
            :class="{ 'target-current-card--unavailable': resolved.status === 'unavailable' }"
            :data-component="target.componentName"
            :data-status="resolved.status"
          >
            <div class="favorites-manage-main">
              <AppIcon
                v-if="resolved.app"
                :app="resolved.app"
                :icon="iconMap[resolved.app.componentName] ?? null"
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
                  getUnavailableMonogram(resolved.displayLabel ?? resolved.packageName ?? "?")
                }}</span>
              </span>

              <div class="favorites-manage-text">
                <div class="favorites-manage-title-line">
                  <span class="favorites-manage-label">{{
                    resolved.displayLabel ?? resolved.packageName
                  }}</span>
                  <span v-if="resolved.isWebApk" aria-hidden="true" class="app-row-web-tag"
                  >WEB</span>
                </div>
                <span v-if="resolved.status === 'unavailable'" class="favorites-manage-sub">
                  現在利用できません（{{ resolved.packageName }}）
                </span>
                <span v-else-if="resolved.status === 'unknown'" class="favorites-manage-sub">
                  アプリ一覧を確認中です（{{ resolved.packageName }}）
                </span>
              </div>
            </div>

            <p v-if="resolved.status === 'unavailable'" class="target-unavailable-note">
              指定したアプリが見つからないため、ホーム画面のタップ時は自動選択へ一時フォールバックします。設定は保持されており、同じアプリが再び利用可能になると自動で復帰します。
            </p>
          </div>
        </section>

        <section v-if="effectiveMode === 'app'" aria-label="アプリを選択" class="settings-section">
          <div class="target-picker-section-head">
            <h2 class="section-label">起動するアプリを選択</h2>
            <span v-if="apps.length > 0" class="target-picker-count">
              {{ isSearching ? `${filteredApps.length} / ${apps.length} 件` : `${apps.length} 件` }}
            </span>
          </div>

          <div v-if="!androidPlatform && apps.length === 0" class="drawer-state">
            Android 環境でインストール済みアプリから選択できます。
          </div>

          <div v-else-if="isLoadingApps && apps.length === 0" class="drawer-state">
            アプリ一覧を取得しています...
          </div>

          <div v-else-if="filteredApps.length === 0" class="drawer-state">
            <span v-if="isSearching">「{{ localQuery }}」に一致するアプリがありません。</span>
            <span v-else>起動可能なアプリが見つかりませんでした。</span>
          </div>

          <ul v-else-if="isSearching" class="drawer-grid-list target-picker-list">
            <li
              v-for="app in filteredApps"
              :key="app.componentName"
              class="target-picker-item"
              :data-component="app.componentName"
            >
              <button
                type="button"
                class="app-row-btn target-picker-row"
                :class="{ 'is-selected': selectedComponentName === app.componentName }"
                :aria-pressed="selectedComponentName === app.componentName"
                :disabled="isWriteBlocked"
                :data-component="app.componentName"
                @click="handleSelectApp(app)"
              >
                <AppIcon
                  :app="app"
                  :icon="iconMap[app.componentName] ?? null"
                  size="drawer"
                  @icon-load="emit('iconLoad', $event)"
                  @icon-error="emit('iconError', $event)"
                />
                <span class="app-row-label">{{ app.label }}</span>
                <span v-if="app.isWebApk" aria-hidden="true" class="app-row-web-tag">WEB</span>
                <span
                  v-if="selectedComponentName === app.componentName"
                  class="target-picker-selected-badge"
                >
                  選択中
                </span>
              </button>
            </li>
          </ul>

          <div v-else class="drawer-groups">
            <section
              v-for="group in groups"
              :key="group.key"
              class="drawer-group"
              :aria-label="group.label"
            >
              <h3 class="drawer-group-heading">{{ group.label }}</h3>
              <ul class="drawer-grid-list target-picker-list">
                <li
                  v-for="app in group.apps"
                  :key="app.componentName"
                  class="target-picker-item"
                  :data-component="app.componentName"
                >
                  <button
                    type="button"
                    class="app-row-btn target-picker-row"
                    :class="{ 'is-selected': selectedComponentName === app.componentName }"
                    :aria-pressed="selectedComponentName === app.componentName"
                    :disabled="isWriteBlocked"
                    :data-component="app.componentName"
                    @click="handleSelectApp(app)"
                  >
                    <AppIcon
                      :app="app"
                      :icon="iconMap[app.componentName] ?? null"
                      size="drawer"
                      @icon-load="emit('iconLoad', $event)"
                      @icon-error="emit('iconError', $event)"
                    />
                    <span class="app-row-label">{{ app.label }}</span>
                    <span v-if="app.isWebApk" aria-hidden="true" class="app-row-web-tag">WEB</span>
                    <span
                      v-if="selectedComponentName === app.componentName"
                      class="target-picker-selected-badge"
                    >
                      選択中
                    </span>
                  </button>
                </li>
              </ul>
            </section>
          </div>
        </section>
      </div>

      <AppSearch
        v-if="effectiveMode === 'app'"
        ref="searchRef"
        :query="localQuery"
        :result-count="filteredApps.length"
        :disabled="(!androidPlatform && apps.length === 0) || isWriteBlocked"
        :submit-on-enter="false"
        aria-label="指定するアプリを検索"
        placeholder="指定するアプリを検索"
        @update:query="handleUpdateQuery"
        @clear="handleClearQuery"
      />
    </div>
  </section>
</template>
