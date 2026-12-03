<script setup lang="ts" vapor>
import { App as CapacitorApp } from "@capacitor/app";
import type { PluginListenerHandle } from "@capacitor/core";
import { computed, onMounted, onUnmounted, ref } from "vue";
import {
  applyAppMetadataDetailToApps,
  applyWebApkSummaryRevalidation,
  areAppListsEquivalent,
  carryOverCachedWebApkSummaries,
  getSafeLocalStorage,
  loadAppsCache,
  saveAppsCache,
  shouldPersistAppsCache,
} from "./launcher/cache";
import {
  filterApps,
  formatMetadataEntries,
  sortApps,
  type FormattedMetadataEntry,
} from "./launcher/logic";
import { emitPerf, nextVueMountId, scheduleAfterPaint } from "./launcher/perf";
import { AppsSyncCoordinator } from "./launcher/sync";
import {
  getPluginErrorCode,
  getPluginErrorMessage,
  getSafeErrorLogCode,
  isAndroidNative,
  Launcher,
  type AppMetadataResult,
  type LauncherApp,
  type WebApkInfo,
} from "./plugins/launcher";

const HOME_STATUS_DEDUP_MS = 300;

const androidPlatform = isAndroidNative();
const storage = androidPlatform ? getSafeLocalStorage() : null;
const initialCache = androidPlatform
  ? loadAppsCache(storage)
  : { status: "miss" as const, apps: [] as LauncherApp[], ageMs: null, savedAt: null };

const apps = ref<LauncherApp[]>(initialCache.apps);
const query = ref("");
const isLoading = ref(false);
const isCheckingHome = ref(false);
const isRequestingHome = ref(false);
const isDefaultHome = ref<boolean | null>(null);
const roleUnavailable = ref(false);
const errorMessage = ref<string | null>(null);
const lastFetchMs = ref<number | null>(null);
const expandedComponent = ref<string | null>(null);
const detailsByPackage = ref<Record<string, AppMetadataResult>>({});
const loadingMetadataPackage = ref<string | null>(null);
const metadataErrorByPackage = ref<Record<string, string>>({});

const syncCoordinator = new AppsSyncCoordinator();

let vueMountId = 0;
let isUnmounted = false;
let lastCacheSavedAt: number | null = initialCache.status === "hit" ? initialCache.savedAt : null;
let currentListSource: "empty" | "cache" | "native" =
  initialCache.apps.length > 0 ? "cache" : "empty";
let listRenderedReported = false;
let lastHomeCheckAt = 0;
let cancelFirstPaint: (() => void) | null = null;
let cancelListPaint: (() => void) | null = null;
let cancelSummarySchedule: (() => void) | null = null;

const filteredApps = computed(() => filterApps(apps.value, query.value));

const appCountText = computed(() => {
  const total = apps.value.length;
  const shown = filteredApps.value.length;
  if (query.value.trim().length > 0) {
    return `${shown} / ${total} 件`;
  }
  return `${total} 件`;
});

const homeStatusText = computed(() => {
  if (!androidPlatform) {
    return "Android 専用";
  }
  if (isCheckingHome.value && isDefaultHome.value === null) {
    return "HOME 確認中...";
  }
  return isDefaultHome.value ? "標準ホーム: 設定済み" : "標準ホーム: 未設定";
});

function getResolvedWebApk(app: LauncherApp): WebApkInfo | undefined {
  const detail = detailsByPackage.value[app.packageName];
  if (detail) {
    return detail.webApk;
  }
  return app.webApk;
}

function getResolvedMetadataEntries(app: LauncherApp): FormattedMetadataEntry[] {
  const detail = detailsByPackage.value[app.packageName];
  if (detail) {
    return formatMetadataEntries({ metadata: detail.metadata, webApk: detail.webApk });
  }
  return formatMetadataEntries(app);
}

function persistCacheIfNeeded(changed: boolean): void {
  const nowMs = Date.now();
  if (!shouldPersistAppsCache({ changed, lastSavedAt: lastCacheSavedAt, nowMs })) {
    return;
  }
  if (saveAppsCache(storage, apps.value, nowMs)) {
    lastCacheSavedAt = nowMs;
  }
}

async function refreshHomeStatus(options?: { force?: boolean }): Promise<boolean> {
  if (!androidPlatform || isCheckingHome.value) {
    return false;
  }
  const now = performance.now();
  if (!options?.force && lastHomeCheckAt > 0 && now - lastHomeCheckAt < HOME_STATUS_DEDUP_MS) {
    return false;
  }
  lastHomeCheckAt = now;
  isCheckingHome.value = true;
  try {
    const result = await Launcher.isDefaultHome();
    if (!isUnmounted) {
      isDefaultHome.value = result.value;
    }
    return true;
  } catch (error) {
    console.warn(`[Vaunch] isDefaultHome failed code=${getSafeErrorLogCode(error)}`);
    return false;
  } finally {
    isCheckingHome.value = false;
  }
}

function reportListRenderedOnce(source: "cache" | "native", count: number): void {
  if (listRenderedReported || count === 0) {
    return;
  }
  listRenderedReported = true;
  cancelListPaint?.();
  cancelListPaint = scheduleAfterPaint(() => {
    if (isUnmounted) {
      return;
    }
    emitPerf(
      "ui.listRendered",
      {
        source,
        count,
        atMs: Math.round(performance.now()),
      },
      vueMountId,
    );
  });
}

async function revalidateWebApkSummaries(expectedListGeneration: number): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const token = syncCoordinator.beginSummaryRevalidation(expectedListGeneration);
  if (!token) {
    return;
  }

  // キャッシュに startUrl が既に存在する場合も含め、インストール済み全 WebAPK を再検証する
  const uniquePackages = Array.from(
    new Set(apps.value.filter((app) => app.isWebApk).map((app) => app.packageName)),
  );
  if (uniquePackages.length === 0) {
    return;
  }

  const startedAt = performance.now();
  try {
    const { entries } = await Launcher.getWebApkSummaries({ packageNames: uniquePackages });
    if (isUnmounted || !syncCoordinator.isCurrentSummaryRequest(token)) {
      emitPerf(
        "webApkSummariesDiscarded",
        {
          requested: uniquePackages.length,
          elapsedMs: Math.round(performance.now() - startedAt),
        },
        vueMountId,
      );
      return;
    }

    const updated = applyWebApkSummaryRevalidation(apps.value, entries);
    const changed = !areAppListsEquivalent(apps.value, updated);
    if (changed) {
      apps.value = updated;
    }

    let okCount = 0;
    let notFoundCount = 0;
    let errorCount = 0;
    for (const entry of Object.values(entries)) {
      if (entry.status === "ok") okCount += 1;
      else if (entry.status === "not_found") notFoundCount += 1;
      else if (entry.status === "error") errorCount += 1;
    }

    if (changed || (okCount > 0 && errorCount === 0)) {
      persistCacheIfNeeded(changed);
    }

    emitPerf(
      "webApkSummaries",
      {
        requested: uniquePackages.length,
        okCount,
        notFoundCount,
        errorCount,
        changed,
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
  } catch (error) {
    const code = getSafeErrorLogCode(error);
    console.warn(`[Vaunch] getWebApkSummaries failed code=${code}`);
    emitPerf(
      "webApkSummariesFailed",
      {
        requested: uniquePackages.length,
        code,
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
  }
}

async function fetchApps(forceRefresh: boolean): Promise<void> {
  if (!androidPlatform) {
    return;
  }

  const token = syncCoordinator.beginListFetch(forceRefresh);
  if (!token) {
    return;
  }

  if (forceRefresh) {
    cancelSummarySchedule?.();
    detailsByPackage.value = {};
    metadataErrorByPackage.value = {};
    loadingMetadataPackage.value = null;
  }

  isLoading.value = true;
  errorMessage.value = null;
  const startedAt = performance.now();
  let shouldRunQueuedForceRefresh = false;

  try {
    const result = await Launcher.getApps({ forceRefresh });
    if (isUnmounted) {
      return;
    }
    if (!syncCoordinator.isCurrentListRequest(token)) {
      emitPerf(
        "getAppsDiscarded",
        {
          forceRefresh,
          elapsedMs: Math.round(performance.now() - startedAt),
        },
        vueMountId,
      );
      return;
    }

    const withTemporarySummaries = carryOverCachedWebApkSummaries(result.apps, apps.value);
    const sortedFresh = sortApps(withTemporarySummaries);
    const changed = !areAppListsEquivalent(apps.value, sortedFresh);
    if (changed) {
      apps.value = sortedFresh;
    }
    if (apps.value.length > 0 && currentListSource === "empty") {
      currentListSource = "native";
    }
    if (forceRefresh) {
      detailsByPackage.value = {};
      metadataErrorByPackage.value = {};
      if (expandedComponent.value !== null) {
        const expandedApp = apps.value.find((app) => app.componentName === expandedComponent.value);
        if (expandedApp) {
          void loadMetadataIfNeeded(expandedApp);
        } else {
          expandedComponent.value = null;
        }
      }
    }

    persistCacheIfNeeded(changed);

    const elapsedMs = Math.round(performance.now() - startedAt);
    lastFetchMs.value = elapsedMs;
    const webApkCount = apps.value.reduce((count, app) => count + (app.isWebApk ? 1 : 0), 0);

    emitPerf(
      "getApps",
      {
        count: apps.value.length,
        webApkCount,
        changed,
        forceRefresh,
        nativeSource: result.source ?? "unknown",
        nativeMs: result.nativeElapsedMs ?? -1,
        elapsedMs,
      },
      vueMountId,
    );

    reportListRenderedOnce("native", apps.value.length);

    if (webApkCount > 0) {
      cancelSummarySchedule?.();
      if (forceRefresh) {
        void revalidateWebApkSummaries(token.listGeneration);
      } else {
        // 初回表示の高速性を維持しつつ、描画後に全 WebAPK の概要情報を再検証する
        cancelSummarySchedule = scheduleAfterPaint(() => {
          void revalidateWebApkSummaries(token.listGeneration);
        });
      }
    }
  } catch (error) {
    if (!isUnmounted && syncCoordinator.isCurrentListRequest(token)) {
      errorMessage.value = `アプリ一覧の取得に失敗しました: ${getPluginErrorMessage(error)}`;
    }
    emitPerf(
      "getAppsFailed",
      {
        forceRefresh,
        code: getSafeErrorLogCode(error),
        keptCachedCount: apps.value.length,
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
  } finally {
    const finishState = syncCoordinator.finishListFetch(token);
    shouldRunQueuedForceRefresh = finishState.shouldRunQueuedForceRefresh;
    if (!shouldRunQueuedForceRefresh) {
      isLoading.value = false;
    }
  }

  if (shouldRunQueuedForceRefresh && !isUnmounted) {
    await fetchApps(true);
  }
}

async function handleRefresh(): Promise<void> {
  await fetchApps(true);
}

async function handleRequestDefaultHome(): Promise<void> {
  if (!androidPlatform || isRequestingHome.value) {
    return;
  }
  isRequestingHome.value = true;
  roleUnavailable.value = false;
  errorMessage.value = null;
  try {
    await Launcher.requestDefaultHome();
  } catch (error) {
    if (getPluginErrorCode(error) === "ROLE_UNAVAILABLE") {
      roleUnavailable.value = true;
    } else {
      errorMessage.value = `標準ホーム設定の開始に失敗しました: ${getPluginErrorMessage(error)}`;
    }
  } finally {
    isRequestingHome.value = false;
    await refreshHomeStatus({ force: true });
  }
}

async function handleLaunchApp(app: LauncherApp): Promise<void> {
  if (!androidPlatform) {
    return;
  }
  errorMessage.value = null;
  try {
    await Launcher.launchApp({ componentName: app.componentName });
  } catch (error) {
    errorMessage.value = `「${app.label}」を起動できませんでした（${getPluginErrorMessage(error)}）。一覧を更新します。`;
    await fetchApps(true);
  }
}

async function loadMetadataIfNeeded(app: LauncherApp): Promise<void> {
  if (!androidPlatform) {
    return;
  }
  const pkg = app.packageName;
  if (detailsByPackage.value[pkg] || loadingMetadataPackage.value === pkg) {
    return;
  }
  const token = syncCoordinator.beginMetadataFetch(pkg);
  loadingMetadataPackage.value = pkg;
  if (metadataErrorByPackage.value[pkg]) {
    const nextErrors = { ...metadataErrorByPackage.value };
    delete nextErrors[pkg];
    metadataErrorByPackage.value = nextErrors;
  }

  const startedAt = performance.now();
  try {
    const detail = await Launcher.getAppMetadata({ packageName: pkg });
    if (isUnmounted || !syncCoordinator.isCurrentMetadataRequest(token)) {
      return;
    }
    detailsByPackage.value = {
      ...detailsByPackage.value,
      [pkg]: detail,
    };
    if (app.isWebApk) {
      const updated = applyAppMetadataDetailToApps(apps.value, detail);
      if (!areAppListsEquivalent(apps.value, updated)) {
        apps.value = updated;
        persistCacheIfNeeded(true);
      }
    }
    emitPerf(
      "getAppMetadata",
      {
        isWebApk: app.isWebApk,
        entryCount: Object.keys(detail.metadata).length,
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
  } catch (error) {
    if (!isUnmounted && syncCoordinator.isCurrentMetadataRequest(token)) {
      metadataErrorByPackage.value = {
        ...metadataErrorByPackage.value,
        [pkg]: getPluginErrorMessage(error),
      };
      emitPerf(
        "getAppMetadataFailed",
        {
          isWebApk: app.isWebApk,
          code: getSafeErrorLogCode(error),
          elapsedMs: Math.round(performance.now() - startedAt),
        },
        vueMountId,
      );
    }
  } finally {
    if (loadingMetadataPackage.value === pkg && syncCoordinator.isCurrentMetadataRequest(token)) {
      loadingMetadataPackage.value = null;
    }
  }
}

function toggleMetadata(app: LauncherApp): void {
  const next = expandedComponent.value === app.componentName ? null : app.componentName;
  expandedComponent.value = next;
  if (next !== null) {
    void loadMetadataIfNeeded(app);
  }
}

function handleQueryInput(event: Event): void {
  const target = event.target as HTMLInputElement;
  query.value = target.value;
}

function clearQuery(): void {
  query.value = "";
}

let appStateListener: PluginListenerHandle | null = null;

function handleNormalReturn(source: "appStateChange" | "visibilitychange"): void {
  void refreshHomeStatus().then((checked) => {
    emitPerf(
      "resume",
      {
        source,
        homeChecked: checked,
        appCount: apps.value.length,
        hasQuery: query.value.trim().length > 0,
      },
      vueMountId,
    );
  });
}

function handleVisibilityChange(): void {
  if (document.visibilityState === "visible") {
    handleNormalReturn("visibilitychange");
  }
}

onMounted(() => {
  vueMountId = nextVueMountId();
  emitPerf(
    "vue.mounted",
    {
      android: androidPlatform,
      cacheState: initialCache.status,
      cachedCount: initialCache.apps.length,
      cacheAgeMs: initialCache.ageMs,
      atMs: Math.round(performance.now()),
    },
    vueMountId,
  );

  cancelFirstPaint = scheduleAfterPaint(() => {
    if (isUnmounted) {
      return;
    }
    emitPerf(
      "ui.firstPaint",
      {
        renderedCount: apps.value.length,
        listSource: currentListSource,
        atMs: Math.round(performance.now()),
      },
      vueMountId,
    );
  });

  if (initialCache.apps.length > 0) {
    reportListRenderedOnce("cache", initialCache.apps.length);
  }

  if (!androidPlatform) {
    return;
  }

  document.addEventListener("visibilitychange", handleVisibilityChange);

  // appStateChange の登録完了を待たず、初期取得と並列で実行して起動クリティカルパスを短縮する
  void CapacitorApp.addListener("appStateChange", ({ isActive }) => {
    if (isActive) {
      handleNormalReturn("appStateChange");
    }
  })
    .then((handle) => {
      if (isUnmounted) {
        void handle.remove();
        return;
      }
      appStateListener = handle;
    })
    .catch((error) => {
      console.warn(`[Vaunch] appStateChange listener failed code=${getSafeErrorLogCode(error)}`);
    });

  void Promise.all([refreshHomeStatus({ force: true }), fetchApps(false)]);
});

onUnmounted(() => {
  isUnmounted = true;
  cancelFirstPaint?.();
  cancelListPaint?.();
  cancelSummarySchedule?.();
  document.removeEventListener("visibilitychange", handleVisibilityChange);
  if (appStateListener) {
    void appStateListener.remove();
    appStateListener = null;
  }
  emitPerf("vue.unmounted", undefined, vueMountId);
});
</script>

<template>
  <main class="shell">
    <header class="header">
      <div class="header-row">
        <h1 class="title">Vaunch</h1>
        <div class="status-group">
          <span class="badge" :class="isDefaultHome ? 'badge-ok' : 'badge-warn'">
            {{ homeStatusText }}
          </span>
          <button
            v-if="androidPlatform && !isDefaultHome"
            type="button"
            class="btn btn-primary btn-small"
            :disabled="isRequestingHome"
            @click="handleRequestDefaultHome"
          >
            {{ isRequestingHome ? "設定画面を開いています..." : "標準ホームに設定" }}
          </button>
        </div>
      </div>

      <p v-if="!androidPlatform" class="notice">
        この環境は Android ネイティブではないため、アプリ一覧取得およびホーム設定機能は利用できません。Android 実機（APK）で検証してください。
      </p>

      <p v-if="roleUnavailable" class="notice">
        この端末では RoleManager による標準ホーム変更ダイアログを利用できません。一覧から端末の「設定」アプリを開き、「アプリ → デフォルトのアプリ → ホームアプリ」から Vaunch を選択してください。
      </p>

      <div v-if="errorMessage" class="notice notice-error" role="alert">
        <span>{{ errorMessage }}</span>
        <button
          v-if="androidPlatform"
          type="button"
          class="btn btn-small"
          :disabled="isLoading"
          @click="handleRefresh"
        >
          再試行
        </button>
      </div>
    </header>

    <section v-if="androidPlatform" aria-label="検索と操作" class="toolbar">
      <div class="search-row">
        <input
          class="search-input"
          type="search"
          :value="query"
          aria-label="アプリを検索"
          autocapitalize="off"
          autocomplete="off"
          placeholder="アプリ名またはパッケージ名で検索"
          spellcheck="false"
          @input="handleQueryInput"
        />
        <button v-if="query.length > 0" type="button" class="btn" @click="clearQuery">
          クリア
        </button>
      </div>

      <div class="meta-row">
        <span>
          {{ appCountText }}
          <template v-if="lastFetchMs !== null"> · {{ lastFetchMs }} ms</template>
        </span>
        <button type="button" class="btn btn-small" :disabled="isLoading" @click="handleRefresh">
          {{ isLoading ? "更新中..." : "手動更新" }}
        </button>
      </div>
    </section>

    <section v-if="androidPlatform" aria-label="アプリ一覧" class="list-container">
      <div v-if="isLoading && apps.length === 0" class="state-box">
        アプリ一覧を取得しています...
      </div>

      <div v-else-if="filteredApps.length === 0" class="state-box">
        <span v-if="query.trim().length > 0">
          「{{ query }}」に一致するアプリがありません。
        </span>
        <span v-else>起動可能なアプリが見つかりませんでした。</span>
      </div>

      <ul v-else class="app-list">
        <li v-for="app in filteredApps" :key="app.componentName" class="app-item">
          <div class="app-row">
            <button type="button" class="app-launch-btn" @click="handleLaunchApp(app)">
              <span class="app-label-line">
                <span class="app-label">{{ app.label }}</span>
                <span v-if="app.isWebApk" class="badge badge-webapk">
                  WebAPK
                </span>
              </span>
              <span v-if="app.isWebApk && getResolvedWebApk(app)?.startUrl" class="app-sub">
                {{ getResolvedWebApk(app)?.startUrl }}
              </span>
            </button>

            <button type="button" class="btn btn-small" @click.stop="toggleMetadata(app)">
              {{ expandedComponent === app.componentName ? "閉じる" : "詳細" }}
            </button>
          </div>

          <div v-if="expandedComponent === app.componentName" class="webapk-details">
            <div class="webapk-summary">
              <div>
                種別:
                {{
                  app.isWebApk ? "WebAPK (Chromium 推定)" : app.isSystemApp ? "システムアプリ" : "通常アプリ"
                }}
              </div>
              <div>package: {{ app.packageName }}</div>
              <div>component: {{ app.componentName }}</div>
              <div v-if="app.targetSdkVersion !== undefined">
                targetSdk: {{ app.targetSdkVersion }}
              </div>
              <template v-if="app.isWebApk">
                <div>startUrl: {{ getResolvedWebApk(app)?.startUrl ?? "(未取得)" }}</div>
                <div>scope: {{ getResolvedWebApk(app)?.scope ?? "(未取得)" }}</div>
                <div>themeColor: {{ getResolvedWebApk(app)?.themeColor ?? "(未取得)" }}</div>
              </template>
            </div>

            <div v-if="loadingMetadataPackage === app.packageName">
              GET_META_DATA: 取得しています...
            </div>
            <div v-else-if="metadataErrorByPackage[app.packageName]">
              GET_META_DATA: 取得に失敗しました（{{ metadataErrorByPackage[app.packageName] }}）
            </div>
            <div v-else-if="getResolvedMetadataEntries(app).length === 0">
              GET_META_DATA: メタデータなし（または取得不可）
            </div>
            <ul v-else class="webapk-meta-list">
              <li v-for="entry in getResolvedMetadataEntries(app)" :key="entry.key">
                {{ entry.key }} ({{ entry.type }}): {{ entry.value }}
              </li>
            </ul>
          </div>
        </li>
      </ul>
    </section>

    <p v-if="androidPlatform" class="footer-hint">
      元のホームへ戻すには一覧から「設定」を起動し、デフォルトのホームアプリを変更してください。
    </p>
  </main>
</template>
