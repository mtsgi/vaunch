<script setup lang="ts" vapor>
import { App as CapacitorApp } from "@capacitor/app";
import type { PluginListenerHandle } from "@capacitor/core";
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from "vue";
import AppActionSheet from "./components/AppActionSheet.vue";
import type { AppIconEventPayload } from "./components/AppIcon.vue";
import AppearanceSettingsScreen from "./components/AppearanceSettingsScreen.vue";
import AppMetadataScreen, { type CopyFeedbackNotice } from "./components/AppMetadataScreen.vue";
import AppsScreen from "./components/AppsScreen.vue";
import BackgroundSettingsScreen from "./components/BackgroundSettingsScreen.vue";
import FavoritesSettingsScreen from "./components/FavoritesSettingsScreen.vue";
import HomeScreen from "./components/HomeScreen.vue";
import HomeTargetSettingsScreen from "./components/HomeTargetSettingsScreen.vue";
import SettingsScreen from "./components/SettingsScreen.vue";
import WallpaperPreviewScreen from "./components/WallpaperPreviewScreen.vue";
import {
  applyAppearanceToCurrentDocument,
  getSystemDarkMediaQuery,
  markAppearanceHydrated,
  readNativeBootAppearance,
  resolveEffectiveDark,
} from "./launcher/appearance";
import { AutoSyncRetryController } from "./launcher/autoSync";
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
import { getMsUntilNextMinute } from "./launcher/clock";
import {
  createAppLaunchCoordinator,
  formatHomeTargetLaunchError,
  formatHomeTargetSummary,
  resolveHomeLaunchTarget,
  type HomeTargetErrorBannerState,
  type ResolvedHomeLaunchTarget,
} from "./launcher/homeTargets";
import { IconLoader, type IconDisplayMap } from "./launcher/iconLoader";
import { filterApps, groupApps, sortApps } from "./launcher/logic";
import {
  formatEntryJsonForCopy,
  formatValueNodeForCopy,
  MAX_CLIPBOARD_BYTES,
  measureUtf8Bytes,
  normalizeMetadataInspection,
  prepareIntegratedJsonForClipboard,
  type MetadataTabId,
  type MetadataTypeFilter,
} from "./launcher/metadataInspector";
import {
  MetadataSessionController,
  updateObservedRemovedPackagesForDecision,
  type MetadataSessionSnapshot,
} from "./launcher/metadataSession";
import {
  createNativeAppearanceSyncController,
  isNativeAppearanceSyncTimeoutError,
  serializeNativeAppearanceKey,
  shouldSyncNativeAppearance,
} from "./launcher/nativeAppearanceSync";
import {
  applyExplicitHomeIntent,
  applyLaunchSuccessReset,
  closeActionSheetState,
  closeDrawerState,
  closeMetadataState,
  closeSettingsState,
  closeSettingsSubpageState,
  createInitialNavigationState,
  getActiveLayer,
  openActionSheetState,
  openDrawerState,
  openMetadataFromSheetState,
  openSettingsState,
  openSettingsSubpageState,
  reconcileNavigationWithApps,
  resolveBackAction,
  resolveWallpaperPreviewRenderPolicy,
  setSearchQueryState,
  type LauncherNavigationState,
  type MetadataReturnTarget,
} from "./launcher/navigation";
import { emitPerf, nextVueMountId, scheduleAfterPaint } from "./launcher/perf";
import {
  addFavorite,
  areWallpaperDisplaySettingsEquivalent,
  createFavoriteEntryFromApp,
  isFavoriteComponent,
  moveFavoriteByComponent,
  removeFavorite,
  resetAppearanceSettings,
  resolveFavoriteItems,
  setAccentColor,
  setClockLaunchTarget,
  setDateLaunchTarget,
  setDrawerItemSize,
  setFavoritesAlign,
  setHomeBackgroundMode,
  setHomeItemSize,
  setIconShape,
  setThemePreference,
  setWallpaperDisplaySettings,
  type AppearanceSettingsV2,
  type BackgroundSettingsV3,
  type FavoritesAlign,
  type HomeBackgroundMode,
  type HomeLaunchTarget,
  type IconMaskShape,
  type ItemSizePreset,
  type ResolvedFavoriteItem,
  type ThemePreference,
  type WallpaperDisplaySettings,
} from "./launcher/settings";
import {
  createSettingsPersistenceController,
  type SettingsPersistenceSnapshot,
} from "./launcher/settingsSync";
import { AppsSyncCoordinator, createAppsFetchRunner } from "./launcher/sync";
import {
  parseVaunchInsetsDetail,
  readInitialVaunchInsets,
  VAUNCH_INSETS_EVENT,
  ViewportImeTracker,
} from "./launcher/viewport";
import {
  applyDocumentSurface,
  createInitialWallpaperState,
  didNativeFallbackToSolidWallpaper,
  didTargetRequestWallpaperFeature,
  DrawerSurfaceTransitionController,
  isPreviewDockCoveringBottomNav,
  isReducedMotionPreferred,
  resolveNativeSurfacePlan,
  WallpaperPreviewSessionController,
  WallpaperStateGuard,
  type DrawerSurfacePhase,
  type NativeSurfacePlan,
  type WallpaperEffectiveFailureReason,
  type WallpaperPreviewSessionSnapshot,
} from "./launcher/wallpaper";
import {
  classifyMetadataError,
  getPluginErrorCode,
  getPluginErrorMessage,
  getSafeErrorLogCode,
  isAndroidNative,
  Launcher,
  type AppsChangedPayload,
  type GetAppsResult,
  type HomeTargetKind,
  type IconCacheStats,
  type LauncherApp,
  type TypedMetadataEntry,
  type WallpaperStateSnapshot,
} from "./plugins/launcher";

const HOME_STATUS_DEDUP_MS = 300;
const METADATA_COPY_FEEDBACK_MS = 2200;
const APP_VERSION = typeof __APP_VERSION__ === "string" ? __APP_VERSION__ : "0.1.0";

const androidPlatform = isAndroidNative();
const storage = androidPlatform ? getSafeLocalStorage() : null;
const initialCache = androidPlatform
  ? loadAppsCache(storage)
  : { status: "miss" as const, apps: [] as LauncherApp[], ageMs: null, savedAt: null };

// 共有状態（画面切替・画面サイズ変更で再初期化しない）
const apps = ref<LauncherApp[]>(initialCache.apps);
const hasAuthoritativeAppList = ref(false);
const isLoading = ref(false);
const isCheckingHome = ref(false);
const isRequestingHome = ref(false);
const isDefaultHome = ref<boolean | null>(null);
const roleUnavailable = ref(false);
const errorMessage = ref<string | null>(null);
const homeTargetError = ref<HomeTargetErrorBannerState | null>(null);
const lastFetchMs = ref<number | null>(null);
const metadataSession = new MetadataSessionController({
  onChange: (snapshot) => {
    metadataSessionSnapshot.value = snapshot;
  },
});
const metadataSessionSnapshot = ref<MetadataSessionSnapshot>(metadataSession.getSnapshot());
const metadataCopyFeedback = ref<CopyFeedbackNotice | null>(null);
const iconMap = ref<IconDisplayMap>({});
const iconCacheStats = ref<IconCacheStats | null>(null);
const isClearingIconCache = ref(false);
const autoSyncMonitoring = ref<boolean | null>(null);
const autoSyncCount = ref(0);
const autoSyncHasPendingError = ref(false);
const appLaunchCoordinator = createAppLaunchCoordinator();
const recentRemovedPackages = new Set<string>();
let metadataCopyFeedbackTimerId: ReturnType<typeof setTimeout> | null = null;

let vueMountId = 0;
let favoritesIconsReadyReported = false;
let favoritesIconsStartedAt: number | null = null;

const initialNativeBootAppearance = readNativeBootAppearance();

// 共通設定ストア（Android は SharedPreferences 正本＋localStorage 同期ミラー＋ネイティブ初期外観、Web は localStorage）
const settingsController = createSettingsPersistenceController({
  loadRaw: () => Launcher.loadSettings().then((res) => res.raw),
  saveRaw: (raw) => Launcher.saveSettings({ raw }).then(() => undefined),
  mirrorStorage: androidPlatform ? storage : null,
  initialNativeAppearance: initialNativeBootAppearance,
  formatError: getPluginErrorMessage,
  onStateChange: (snapshot) => {
    settingsSnapshot.value = snapshot;
  },
  onMirrorWriteFailed: (error) => {
    emitPerf(
      "settings.mirrorFailed",
      {
        code: getSafeErrorLogCode(error),
      },
      vueMountId,
    );
  },
  onLoadComplete: (info) => {
    emitPerf(
      "settings.load",
      {
        status: info.status,
        version: info.detectedVersion,
        replayedOps: info.replayedOps,
        elapsedMs: info.elapsedMs,
      },
      vueMountId,
    );
  },
  onSaveComplete: (info) => {
    emitPerf(
      "settings.save",
      {
        ok: info.ok,
        bytes: info.bytes,
        elapsedMs: info.elapsedMs,
        ...(info.error ? { code: getSafeErrorLogCode(info.error) } : {}),
      },
      vueMountId,
    );
  },
});

const settingsSnapshot = ref<SettingsPersistenceSnapshot>(settingsController.getSnapshot());

const systemDarkMediaQuery = getSystemDarkMediaQuery();
const systemIsDark = ref<boolean>(systemDarkMediaQuery?.matches ?? false);
const previewAccentColor = ref<string | null>(null);

// 壁紙のネイティブ実効状態・プレビューセッション競合制御・ドロワー透過遷移管理
const wallpaperState = ref<WallpaperStateSnapshot>(
  createInitialWallpaperState(
    androidPlatform,
    initialNativeBootAppearance?.wallpaperSupported ?? null,
  ),
);
const runtimeWallpaperFailed = ref(false);
const nativeWallpaperSyncFailedReason = ref<WallpaperEffectiveFailureReason | null>(null);
const isRetryingWallpaper = ref(false);
let wallpaperRecoveryGen = 0;
let activeWallpaperRetryId = 0;

const wallpaperStateGuard = new WallpaperStateGuard();
const previewSessionController = new WallpaperPreviewSessionController({
  onChange: (snapshot) => {
    previewSessionSnapshot.value = snapshot;
  },
});
const previewSessionSnapshot = ref<WallpaperPreviewSessionSnapshot>(
  previewSessionController.getSnapshot(),
);
const wallpaperPickerError = ref<string | null>(null);
const isOpeningWallpaperPicker = ref(false);
const drawerSurfacePhase = ref<DrawerSurfacePhase>("closed");
const previewDockCoversNavBar = ref(isPreviewDockCoveringBottomNav());

const drawerTransitionController = new DrawerSurfaceTransitionController({
  onPhaseChange: (phase) => {
    drawerSurfacePhase.value = phase;
  },
});

const nativeAppearanceSync = createNativeAppearanceSyncController({
  apply: (target) => Launcher.applyNativeAppearance(target),
  onApplied: (result, target) => {
    if (isUnmounted) {
      return;
    }
    if (didNativeFallbackToSolidWallpaper(target, result)) {
      const reason = result.unavailableReason ?? "window_error";
      wallpaperRecoveryGen += 1;
      runtimeWallpaperFailed.value = true;
      nativeWallpaperSyncFailedReason.value = null;
      wallpaperState.value = {
        ...wallpaperState.value,
        supported: false,
        unavailableReason: reason,
      };
      emitPerf(
        "wallpaper.nativeFallback",
        {
          reason,
        },
        vueMountId,
      );
    }
  },
  onError: (error, target) => {
    const code = getSafeErrorLogCode(error);
    console.warn(`[Vaunch] applyNativeAppearance failed code=${code}`);
    if (!isUnmounted && didTargetRequestWallpaperFeature(target)) {
      wallpaperRecoveryGen += 1;
      nativeWallpaperSyncFailedReason.value = isNativeAppearanceSyncTimeoutError(error)
        ? "native_sync_timeout"
        : "native_sync_failed";
    }
    emitPerf(
      "appearance.nativeSyncFailed",
      {
        code,
        theme: target.theme,
        surface: target.surfaceMode,
      },
      vueMountId,
    );
  },
  onRecovered: (target) => {
    emitPerf(
      "appearance.nativeSyncRecovered",
      {
        theme: target.theme,
        surface: target.surfaceMode,
      },
      vueMountId,
    );
  },
});

const iconLoader = new IconLoader({
  fetchBatch: (options) => Launcher.getAppIcons(options),
  maskShape: settingsSnapshot.value.settings.appearance.iconShape,
  onDisplayMapChange: (nextMap) => {
    iconMap.value = nextMap;
    reportFavoritesIconsReadyIfDone(nextMap);
  },
  onBatchComplete: (info) => {
    emitPerf(
      info.priority === "high" ? "icons.highBatch" : "icons.drawerBatch",
      {
        requested: info.requested,
        ok: info.ok,
        notFound: info.notFound,
        unavailable: info.unavailable,
        error: info.error,
        stale: info.stale,
        discarded: info.discarded,
        force: info.forceRegenerate,
        cancelled: info.cancelledQueued,
        elapsedMs: info.elapsedMs,
      },
      vueMountId,
    );
    if (!info.discarded && info.priority === "high") {
      reportFavoritesIconsReadyIfDone(iconMap.value);
    }
    if (!info.discarded && nav.value.settingsOpen && !isClearingIconCache.value) {
      void refreshIconCacheStats();
    }
  },
  onBatchError: (error, info) => {
    emitPerf(
      "icons.batchFailed",
      {
        requested: info.requested,
        code: getSafeErrorLogCode(error),
        elapsedMs: info.elapsedMs,
      },
      vueMountId,
    );
  },
});

// ナビゲーション状態
const nav = ref<LauncherNavigationState>(createInitialNavigationState());
// 初回ペイントの軽量性を保つため、ドロワー内リストは初回ペイント後または初回オープン時に描画を有効化し、以降は維持する
const drawerContentReady = ref(false);

// 時計（分単位更新・バックグラウンド抑制）
const clockNow = ref(new Date());

// IME 制御（Native SystemUiController 優先＋Web/例外 OEM 向け visualViewport フォールバック）
const initialNativeInsets = readInitialVaunchInsets();
const viewportImeTracker = new ViewportImeTracker(initialNativeInsets);
const viewportOverrideHeightPx = ref<number | null>(null);
const isVisualViewportImeFallback = ref(false);
const isImeDocked = ref(initialNativeInsets?.imeDocked ?? false);

const syncCoordinator = new AppsSyncCoordinator();
const autoSyncController = new AutoSyncRetryController();

let isUnmounted = false;
let isAppActive = true;
let lastCacheSavedAt: number | null = initialCache.status === "hit" ? initialCache.savedAt : null;
let currentListSource: "empty" | "cache" | "native" =
  initialCache.apps.length > 0 ? "cache" : "empty";
let listRenderedReported = false;
let lastHomeCheckAt = 0;
let cancelFirstPaint: (() => void) | null = null;
let cancelListPaint: (() => void) | null = null;
let cancelSummarySchedule: (() => void) | null = null;
let clockTimerId: ReturnType<typeof setTimeout> | null = null;
let viewportRecheckTimerId: ReturnType<typeof setTimeout> | null = null;
let preserveErrorOnNextFetch = false;

const filteredApps = computed(() => filterApps(apps.value, nav.value.query));
const groupedApps = computed(() => groupApps(apps.value));
const webApkCount = computed(() =>
  apps.value.reduce((count, app) => count + (app.isWebApk ? 1 : 0), 0),
);

const appByComponentMap = computed(() => {
  const map = new Map<string, LauncherApp>();
  for (const app of apps.value) {
    map.set(app.componentName, app);
  }
  return map;
});

const favoritesAlign = computed<FavoritesAlign>(
  () => settingsSnapshot.value.settings.home.favoritesAlign,
);

const clockLaunchTarget = computed<HomeLaunchTarget>(
  () => settingsSnapshot.value.settings.home.clockLaunchTarget,
);

const dateLaunchTarget = computed<HomeLaunchTarget>(
  () => settingsSnapshot.value.settings.home.dateLaunchTarget,
);

const resolvedClockTarget = computed<ResolvedHomeLaunchTarget>(() =>
  resolveHomeLaunchTarget(
    clockLaunchTarget.value,
    appByComponentMap.value,
    hasAuthoritativeAppList.value,
  ),
);

const resolvedDateTarget = computed<ResolvedHomeLaunchTarget>(() =>
  resolveHomeLaunchTarget(
    dateLaunchTarget.value,
    appByComponentMap.value,
    hasAuthoritativeAppList.value,
  ),
);

const clockTargetSummary = computed(() =>
  formatHomeTargetSummary("clock", resolvedClockTarget.value),
);

const dateTargetSummary = computed(() => formatHomeTargetSummary("date", resolvedDateTarget.value));

const activeHomeTargetSubpageKind = computed<HomeTargetKind | null>(() => {
  if (!nav.value.settingsOpen) {
    return null;
  }
  if (nav.value.settingsSubpage === "clock_target") {
    return "clock";
  }
  if (nav.value.settingsSubpage === "date_target") {
    return "date";
  }
  return null;
});

const appearanceSettings = computed<AppearanceSettingsV2>(
  () => settingsSnapshot.value.settings.appearance,
);

const backgroundSettings = computed<BackgroundSettingsV3>(
  () => settingsSnapshot.value.settings.background,
);

const effectiveDark = computed<boolean>(() =>
  resolveEffectiveDark(appearanceSettings.value.theme, systemIsDark.value),
);

const resolvedFavoriteItems = computed<ResolvedFavoriteItem[]>(() =>
  resolveFavoriteItems(settingsSnapshot.value.settings.home.favorites, appByComponentMap.value),
);

const favoriteApps = computed<LauncherApp[]>(() => {
  const resolved: LauncherApp[] = [];
  for (const item of resolvedFavoriteItems.value) {
    if (item.app) {
      resolved.push(item.app);
    }
  }
  return resolved;
});

const unavailableFavoriteCount = computed(() =>
  resolvedFavoriteItems.value.reduce((count, item) => count + (item.available ? 0 : 1), 0),
);

const isSettingsWriteBlocked = computed(
  () => settingsSnapshot.value.hydrationPhase === "unsupported_version",
);

const actionSheetApp = computed<LauncherApp | null>(() => {
  const component = nav.value.actionSheetComponent;
  return component ? (appByComponentMap.value.get(component) ?? null) : null;
});

const isActionSheetAppFavorite = computed(() => {
  const target = actionSheetApp.value;
  return (
    target !== null && isFavoriteComponent(settingsSnapshot.value.settings, target.componentName)
  );
});

const metadataApp = computed<LauncherApp | null>(() => {
  const component = nav.value.metadataComponent;
  if (!component) {
    return null;
  }
  const live = appByComponentMap.value.get(component);
  if (live) {
    return live;
  }
  const sessionTarget = metadataSessionSnapshot.value.targetApp;
  if (sessionTarget && sessionTarget.componentName === component) {
    return sessionTarget;
  }
  return null;
});

const activeLayer = computed(() =>
  getActiveLayer(nav.value, {
    hasActionSheetApp: actionSheetApp.value !== null,
    hasMetadataApp: metadataApp.value !== null,
  }),
);

const persistedBootBackground = computed<BackgroundSettingsV3 | null>(() =>
  settingsSnapshot.value.hydrationPhase === "ready"
    ? settingsSnapshot.value.lastConfirmedSettings.background
    : null,
);

const activeWallpaperPreviewDraft = computed<WallpaperDisplaySettings | null>(() =>
  nav.value.settingsOpen && nav.value.settingsSubpage === "background_preview"
    ? previewSessionSnapshot.value.draft
    : null,
);

const wallpaperPreviewRenderPolicy = computed(() =>
  resolveWallpaperPreviewRenderPolicy(nav.value, {
    hasActionSheetApp: actionSheetApp.value !== null,
    hasMetadataApp: metadataApp.value !== null,
    hasPreviewDraft: activeWallpaperPreviewDraft.value !== null,
  }),
);

const isWallpaperPreviewSubmitting = computed<boolean>(
  () => previewSessionSnapshot.value.isSubmitting,
);

const nativeSurfacePlan = computed<NativeSurfacePlan>(() =>
  resolveNativeSurfacePlan({
    androidPlatform,
    activeLayer: activeLayer.value,
    drawerOpen: nav.value.drawerOpen,
    drawerPhase: drawerSurfacePhase.value,
    actionSheetOrigin: nav.value.actionSheetOrigin,
    effectiveDark: effectiveDark.value,
    theme: appearanceSettings.value.theme,
    accentColor: appearanceSettings.value.accentColor,
    background: backgroundSettings.value,
    persistedBackground: persistedBootBackground.value,
    wallpaperState: wallpaperState.value,
    runtimeWallpaperFailed: runtimeWallpaperFailed.value,
    nativeSyncFailedReason: nativeWallpaperSyncFailedReason.value,
    previewDraft: activeWallpaperPreviewDraft.value,
    previewDockCoversNavBar: previewDockCoversNavBar.value,
  }),
);

const shouldMonitorWallpaper = computed<boolean>(
  () =>
    androidPlatform &&
    (backgroundSettings.value.mode === "wallpaper" ||
      (nav.value.settingsOpen &&
        (nav.value.settingsSubpage === "background" ||
          nav.value.settingsSubpage === "background_preview"))),
);

const initialAppearanceKey = serializeNativeAppearanceKey(nativeSurfacePlan.value.target);

// 初回ペイント前にネイティブ初期外観／ミラー／既定設定のテーマ・サイズ・補正アクセント・壁紙サーフェスを同期適用する
applyAppearanceToCurrentDocument(appearanceSettings.value, systemIsDark.value);
applyDocumentSurface(nativeSurfacePlan.value.documentSurface);

const shellStyle = computed(() =>
  viewportOverrideHeightPx.value !== null
    ? { height: `${viewportOverrideHeightPx.value}px` }
    : undefined,
);

function stopClockTimer(): void {
  if (clockTimerId !== null) {
    clearTimeout(clockTimerId);
    clockTimerId = null;
  }
}

function scheduleNextClockTick(): void {
  stopClockTimer();
  if (isUnmounted || !isAppActive) {
    return;
  }
  if (typeof document !== "undefined" && document.visibilityState === "hidden") {
    return;
  }
  const delayMs = getMsUntilNextMinute(clockNow.value);
  clockTimerId = setTimeout(() => {
    clockTimerId = null;
    clockNow.value = new Date();
    scheduleNextClockTick();
  }, delayMs);
}

function syncClockNow(): void {
  clockNow.value = new Date();
  scheduleNextClockTick();
}

function stopViewportRecheckTimer(): void {
  if (viewportRecheckTimerId !== null) {
    clearTimeout(viewportRecheckTimerId);
    viewportRecheckTimerId = null;
  }
}

function syncViewportHeight(): void {
  if (typeof window === "undefined" || isUnmounted) {
    return;
  }
  stopViewportRecheckTimer();
  previewDockCoversNavBar.value = isPreviewDockCoveringBottomNav();
  if (drawerSurfacePhase.value === "opening" || drawerSurfacePhase.value === "closing") {
    drawerTransitionController.forceSettle();
  }
  const vv = window.visualViewport;
  const evaluated = viewportImeTracker.evaluate({
    innerHeight: window.innerHeight,
    visualViewportHeight: vv ? vv.height : null,
    visualViewportScale: vv ? vv.scale : 1,
    nowMs: performance.now(),
  });
  viewportOverrideHeightPx.value = evaluated.overrideHeightPx;
  isVisualViewportImeFallback.value = evaluated.isVisualViewportFallbackActive;
  isImeDocked.value = evaluated.isImeDocked;
  if (evaluated.shouldRecheckAfterMs !== null) {
    viewportRecheckTimerId = setTimeout(() => {
      viewportRecheckTimerId = null;
      syncViewportHeight();
    }, evaluated.shouldRecheckAfterMs);
  }
}

function handleNativeInsetsEvent(event: Event): void {
  const detail = parseVaunchInsetsDetail((event as CustomEvent).detail);
  if (!detail) {
    return;
  }
  viewportImeTracker.onNativeInsets(detail, performance.now());
  syncViewportHeight();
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

async function revalidateWebApkSummaries(
  expectedListGeneration: number,
  targetPackages?: readonly string[],
  isFullRevalidation = true,
): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const uniquePackages =
    targetPackages !== undefined
      ? Array.from(new Set(targetPackages.map((pkg) => pkg.trim()).filter((pkg) => pkg.length > 0)))
      : Array.from(new Set(apps.value.filter((app) => app.isWebApk).map((app) => app.packageName)));
  if (uniquePackages.length === 0) {
    return;
  }

  const token = syncCoordinator.beginSummaryRevalidation(expectedListGeneration, {
    targetPackages: uniquePackages,
    isFullRevalidation,
  });
  if (!token) {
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

    syncCoordinator.markWebApkRevalidationCompleted(token);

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
        full: isFullRevalidation,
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

function clearMetadataCopyFeedback(): void {
  if (metadataCopyFeedbackTimerId !== null) {
    clearTimeout(metadataCopyFeedbackTimerId);
    metadataCopyFeedbackTimerId = null;
  }
  metadataCopyFeedback.value = null;
}

function showMetadataCopyFeedback(kind: "success" | "error", message: string): void {
  clearMetadataCopyFeedback();
  metadataCopyFeedback.value = { kind, message };
  metadataCopyFeedbackTimerId = setTimeout(() => {
    metadataCopyFeedbackTimerId = null;
    metadataCopyFeedback.value = null;
  }, METADATA_COPY_FEEDBACK_MS);
}

function closeMetadataSessionAndRelease(): void {
  const activeTarget = metadataSession.getTargetApp();
  if (activeTarget) {
    syncCoordinator.invalidateMetadataForPackages([activeTarget.packageName]);
  }
  metadataSession.close();
  clearMetadataCopyFeedback();
}

async function verifyMissingMetadataTargetAvailability(
  expectedSessionId: number,
  target: LauncherApp,
  observedRemovedEvent: boolean,
): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const checkHandle = metadataSession.beginAvailabilityCheck(expectedSessionId);
  if (!checkHandle) {
    return;
  }

  try {
    // 同一パッケージの別コンポーネントが一覧に存在する場合は、即座に起動 Activity 変更を検出可能
    const sibling = apps.value.find(
      (entry) =>
        entry.packageName === target.packageName && entry.componentName !== target.componentName,
    );
    if (sibling) {
      if (
        metadataSession.completeAvailabilityCheck(
          checkHandle,
          "activity_changed",
          sibling.componentName,
        )
      ) {
        clearMetadataCopyFeedback();
      }
      return;
    }

    try {
      const result = await Launcher.checkPackageAvailability({
        packageName: target.packageName,
        componentName: target.componentName,
        observedRemovedEvent,
      });
      if (isUnmounted || !metadataSession.isAvailabilityCheckCurrent(checkHandle)) {
        return;
      }
      if (apps.value.some((entry) => entry.componentName === target.componentName)) {
        return;
      }
      if (result.state !== "available" && result.state !== "check_failed") {
        if (
          metadataSession.completeAvailabilityCheck(
            checkHandle,
            result.state,
            result.replacementComponentName,
          )
        ) {
          clearMetadataCopyFeedback();
        }
      }
    } catch {
      // 確認 API 自体の失敗では安易にアンインストール断定せず、可視性制約を含む利用不可へ安全フォールバック
      if (isUnmounted || !metadataSession.isAvailabilityCheckCurrent(checkHandle)) {
        return;
      }
      if (apps.value.some((entry) => entry.componentName === target.componentName)) {
        return;
      }
      if (metadataSession.completeAvailabilityCheck(checkHandle, "removed_or_restricted", null)) {
        clearMetadataCopyFeedback();
      }
    }
  } finally {
    metadataSession.settleAvailabilityCheck(checkHandle);
  }
}

async function loadMetadataForActiveSession(app: LauncherApp): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const pkg = app.packageName;
  const token = syncCoordinator.beginMetadataFetch(pkg);
  const handle = metadataSession.beginLoad(token);
  if (!handle) {
    return;
  }

  const startedAt = performance.now();
  try {
    const detail = await Launcher.getAppMetadata({
      packageName: pkg,
      componentName: app.componentName,
    });
    if (isUnmounted) {
      return;
    }
    const isCurrent = syncCoordinator.isCurrentMetadataRequest(token);
    const applied = metadataSession.completeLoad(handle, detail, isCurrent);
    if (!applied) {
      return;
    }
    if (app.isWebApk) {
      const updated = applyAppMetadataDetailToApps(apps.value, detail);
      if (!areAppListsEquivalent(apps.value, updated)) {
        apps.value = updated;
        persistCacheIfNeeded(true);
      }
    }
    const returnedCount =
      detail.metadataCollection?.returnedCount ??
      (detail.metadata ? Object.keys(detail.metadata).length : 0);
    emitPerf(
      "getAppMetadata",
      {
        isWebApk: app.isWebApk,
        entryCount: returnedCount,
        truncated: detail.metadataCollection?.truncated ?? false,
        status: detail.metadataStatus ?? (returnedCount > 0 ? "ok" : "empty"),
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
  } catch (error) {
    if (isUnmounted) {
      return;
    }
    const isCurrent = syncCoordinator.isCurrentMetadataRequest(token);
    const classified = classifyMetadataError(error);
    const applied = metadataSession.failLoad(handle, classified, isCurrent);
    if (applied) {
      emitPerf(
        "getAppMetadataFailed",
        {
          isWebApk: app.isWebApk,
          code: getSafeErrorLogCode(error),
          kind: classified.kind,
          elapsedMs: Math.round(performance.now() - startedAt),
        },
        vueMountId,
      );
    }
  } finally {
    // 世代無効化後に後続再取得が開始されない場合でもローディング状態を必ず解除する
    metadataSession.settleLoad(handle);
  }
}

function isCurrentForeground(): boolean {
  return isAppActive && (typeof document === "undefined" || document.visibilityState !== "hidden");
}

function sendAckAppsChanged(seq: number | null): void {
  if (!androidPlatform || isUnmounted || seq === null || seq <= 0) {
    return;
  }
  void Launcher.ackAppsChanged({ seq }).catch(() => {
    // Ack 送信失敗でも次回 Ack または初期同期で安全に再収束する
  });
}

function invalidateActiveMetadataIfAffected(
  packages: ReadonlySet<string>,
  fullInvalidation: boolean,
): void {
  const activeTarget = metadataSession.getTargetApp();
  if (!activeTarget) {
    return;
  }
  if (fullInvalidation || packages.has(activeTarget.packageName)) {
    metadataSession.invalidateInFlight();
    metadataSession.invalidateAvailabilityChecks();
  }
}

function applyPackageCacheInvalidationsOnly(
  packages: readonly string[],
  fullInvalidation: boolean,
  seq: number,
): void {
  const targetSet = new Set(packages);
  if (fullInvalidation) {
    syncCoordinator.invalidateAllMetadata();
    invalidateActiveMetadataIfAffected(targetSet, true);
    iconLoader.invalidateForRefresh();
  } else if (targetSet.size > 0) {
    syncCoordinator.invalidateMetadataForPackages(targetSet);
    invalidateActiveMetadataIfAffected(targetSet, false);
    iconLoader.invalidatePackages(targetSet);
  }

  if (
    nav.value.metadataComponent !== null &&
    metadataSession.isOpen() &&
    metadataSessionSnapshot.value.status !== "removed"
  ) {
    const activeMetaApp = apps.value.find(
      (app) => app.componentName === nav.value.metadataComponent,
    );
    if (activeMetaApp) {
      if (fullInvalidation || targetSet.has(activeMetaApp.packageName)) {
        metadataSession.syncTargetApp(activeMetaApp);
        void loadMetadataForActiveSession(activeMetaApp);
      }
    } else {
      const currentTarget = metadataSession.getTargetApp();
      if (currentTarget && (fullInvalidation || targetSet.has(currentTarget.packageName))) {
        const observedRemoved = recentRemovedPackages.has(currentTarget.packageName);
        void verifyMissingMetadataTargetAvailability(
          metadataSession.getCurrentSessionId(),
          currentTarget,
          observedRemoved,
        );
      }
    }
  }

  // 最新一覧に存在するパッケージの古い削除シグナルを整理する
  const availablePackages = new Set(apps.value.map((app) => app.packageName));
  for (const pkg of Array.from(recentRemovedPackages)) {
    if (availablePackages.has(pkg)) {
      recentRemovedPackages.delete(pkg);
    }
  }

  const installedWebApks = Array.from(
    new Set(apps.value.filter((app) => app.isWebApk).map((app) => app.packageName)),
  );
  if (fullInvalidation) {
    syncCoordinator.markWebApkRevalidationNeeded({ full: true });
  } else {
    const affectedWebApks = installedWebApks.filter((pkg) => targetSet.has(pkg));
    if (affectedWebApks.length > 0) {
      syncCoordinator.markWebApkRevalidationNeeded({ packages: affectedWebApks });
    }
  }
  const webApkPlan = syncCoordinator.getPendingWebApkRevalidationTargets(installedWebApks);
  if (webApkPlan.packages.length > 0) {
    cancelSummarySchedule?.();
    void revalidateWebApkSummaries(
      syncCoordinator.currentListGeneration,
      webApkPlan.packages,
      webApkPlan.isFullRevalidation,
    );
  }

  const ackableSeq = autoSyncController.markCacheInvalidationOnlyCompleted({
    seq,
    packages,
    fullInvalidation,
  });
  sendAckAppsChanged(ackableSeq);
}

function handleAppsChangedEvent(payload: AppsChangedPayload, fromPending: boolean): void {
  if (!androidPlatform || isUnmounted) {
    return;
  }

  // 先に反映要否（already_applied / invalid_seq / 順序逆転した未反映パッケージ）を判定し、
  // 重複・古いイベントで有効な進行中メタデータ取得・利用可否確認・削除シグナルを破壊しない
  const decision = autoSyncController.onEventReceived(payload);
  emitPerf(
    "appsChangedReceived",
    {
      seq: payload.seq,
      fromPending,
      reasons: payload.reasons.join("|") || "none",
      pkgCount: payload.packageCount,
      eventCount: payload.eventCount,
      webApk: payload.webApkAffected,
      overflowed: payload.overflowed,
      applied: decision.shouldSyncList || decision.shouldInvalidateCachesOnly,
      skipReason: decision.skipReason,
    },
    vueMountId,
  );

  if (decision.shouldSyncList) {
    updateObservedRemovedPackagesForDecision(recentRemovedPackages, payload, decision);
    // 新規の対象変更イベントでは一覧取得完了を待たず即座に進行中メタデータ要求・利用可否確認を無効化する
    if (decision.fullInvalidation) {
      syncCoordinator.invalidateAllMetadata();
      invalidateActiveMetadataIfAffected(new Set(), true);
    } else if (decision.packages.length > 0) {
      const affectedSet = new Set(decision.packages);
      syncCoordinator.invalidateMetadataForPackages(affectedSet);
      invalidateActiveMetadataIfAffected(affectedSet, false);
    }
    void runAppsListFetch({
      trigger: "auto",
      packages: decision.packages,
      changeSeq: decision.targetChangeSeq,
      fullInvalidation: decision.fullInvalidation,
    });
  } else if (decision.shouldInvalidateCachesOnly) {
    updateObservedRemovedPackagesForDecision(recentRemovedPackages, payload, decision);
    applyPackageCacheInvalidationsOnly(
      decision.packages,
      decision.fullInvalidation,
      decision.targetChangeSeq,
    );
  } else if (decision.skipReason === "already_applied") {
    sendAckAppsChanged(autoSyncController.consumeAckableSeq());
  }
}

const runAppsListFetch = createAppsFetchRunner<GetAppsResult>({
  coordinator: syncCoordinator,
  extractChangeSeq: (result) => result.changeSeq,
  isUnmounted: () => isUnmounted,
  onLoadingChange: (loading) => {
    isLoading.value = loading;
  },
  onAttemptStart: (token) => {
    if (token.forceRefresh) {
      cancelSummarySchedule?.();
      // 手動全更新が失敗しても閲覧中メタデータのローディングが固着しないよう即座に進行中フラグを解除
      invalidateActiveMetadataIfAffected(new Set(), true);
    } else if (token.trigger === "auto") {
      if (token.fullInvalidation) {
        syncCoordinator.invalidateAllMetadata();
        invalidateActiveMetadataIfAffected(new Set(), true);
      } else if (token.changedPackages.length > 0) {
        const changedSet = new Set(token.changedPackages);
        syncCoordinator.invalidateMetadataForPackages(changedSet);
        invalidateActiveMetadataIfAffected(changedSet, false);
      }
    }
    if (token.trigger !== "auto") {
      if (!preserveErrorOnNextFetch) {
        errorMessage.value = null;
      }
      preserveErrorOnNextFetch = false;
    }
  },
  executeFetch: (forceRefresh) => Launcher.getApps({ forceRefresh }),
  onSuccess: (result, token, elapsedMs, context) => {
    const previousPackages = new Set(apps.value.map((app) => app.packageName));
    const previousWebApkPackages = new Set(
      apps.value.filter((app) => app.isWebApk).map((app) => app.packageName),
    );
    const effectiveFullInvalidation = token.forceRefresh || context.effectiveFullInvalidation;
    const changedPackagesSet = new Set(context.effectiveChangedPackages);

    const excludeWebApkCarryOver =
      token.trigger === "auto"
        ? effectiveFullInvalidation
          ? previousWebApkPackages
          : changedPackagesSet
        : undefined;

    const withTemporarySummaries = carryOverCachedWebApkSummaries(
      result.apps,
      apps.value,
      excludeWebApkCarryOver,
    );
    const sortedFresh = sortApps(withTemporarySummaries);
    const changed = !areAppListsEquivalent(apps.value, sortedFresh);
    if (changed) {
      apps.value = sortedFresh;
    }
    hasAuthoritativeAppList.value = true;
    if (apps.value.length > 0 && currentListSource === "empty") {
      currentListSource = "native";
    }
    if (token.trigger === "auto" && !preserveErrorOnNextFetch) {
      errorMessage.value = null;
    }

    const availableComponents = new Set(apps.value.map((app) => app.componentName));
    const availablePackages = new Set(apps.value.map((app) => app.packageName));
    const removedPackages: string[] = [];
    for (const pkg of previousPackages) {
      if (!availablePackages.has(pkg)) {
        removedPackages.push(pkg);
      }
    }

    const affectedMetadataPackages = new Set<string>(removedPackages);
    for (const pkg of changedPackagesSet) {
      affectedMetadataPackages.add(pkg);
    }

    if (effectiveFullInvalidation) {
      syncCoordinator.invalidateAllMetadata();
      invalidateActiveMetadataIfAffected(affectedMetadataPackages, true);
    } else if (affectedMetadataPackages.size > 0) {
      // 消失・更新パッケージの進行中メタデータ要求を無効化し、旧データ残留を防ぐ
      syncCoordinator.invalidateMetadataForPackages(affectedMetadataPackages);
      invalidateActiveMetadataIfAffected(affectedMetadataPackages, false);
    }

    // 正常な最新一覧の反映ごとに操作シート・メタデータ画面の整合を確認する
    // 操作シートは対象消失時に閉じ、メタデータ画面は専用削除・利用不可画面へ遷移させる（Q10）
    const reconciled = reconcileNavigationWithApps(nav.value, availableComponents, {
      keepMetadataOpenOnMissing: true,
    });
    if (reconciled.closedSheet || reconciled.closedMetadata) {
      nav.value = reconciled.next;
    }

    // アイコン無効化順序: (1) 消失コンポーネント整理 -> (2) 変更パッケージのみ無効化/再取得
    iconLoader.pruneMissingComponents(availableComponents);
    if (effectiveFullInvalidation) {
      iconLoader.invalidateForRefresh();
    } else if (changedPackagesSet.size > 0) {
      iconLoader.invalidatePackages(changedPackagesSet);
    }

    if (nav.value.metadataComponent !== null && metadataSession.isOpen()) {
      const currentTarget = metadataSession.getTargetApp();
      if (reconciled.metadataTargetMissing && currentTarget) {
        if (
          metadataSessionSnapshot.value.status !== "removed" &&
          !metadataSession.hasInFlightAvailabilityCheck()
        ) {
          const observedRemoved = recentRemovedPackages.has(currentTarget.packageName);
          syncCoordinator.invalidateMetadataForPackages([currentTarget.packageName]);
          metadataSession.invalidateInFlight();
          void verifyMissingMetadataTargetAvailability(
            metadataSession.getCurrentSessionId(),
            currentTarget,
            observedRemoved,
          );
        }
      } else {
        const activeMetaApp = apps.value.find(
          (app) => app.componentName === nav.value.metadataComponent,
        );
        if (activeMetaApp && metadataSessionSnapshot.value.status !== "removed") {
          metadataSession.syncTargetApp(activeMetaApp);
          if (effectiveFullInvalidation || changedPackagesSet.has(activeMetaApp.packageName)) {
            void loadMetadataForActiveSession(activeMetaApp);
          }
        }
      }
    }

    // 確認済みの削除シグナルを整理（依然インストールされているパッケージを消去）
    for (const pkg of Array.from(recentRemovedPackages)) {
      if (availablePackages.has(pkg)) {
        recentRemovedPackages.delete(pkg);
      }
    }

    persistCacheIfNeeded(changed);

    lastFetchMs.value = elapsedMs;
    const installedWebApks = Array.from(
      new Set(apps.value.filter((app) => app.isWebApk).map((app) => app.packageName)),
    );
    const totalWebApks = installedWebApks.length;

    const syncOutcome = autoSyncController.onSyncSuccess({
      trigger: token.trigger,
      completedChangeSeq: result.changeSeq,
      invalidatedPackages: context.effectiveChangedPackages,
      fullInvalidation: effectiveFullInvalidation,
    });
    autoSyncCount.value = syncOutcome.autoSyncCount;
    autoSyncHasPendingError.value = syncOutcome.hasPendingError;
    sendAckAppsChanged(syncOutcome.ackableSeq);

    emitPerf(
      "getApps",
      {
        trigger: token.trigger,
        count: apps.value.length,
        webApkCount: totalWebApks,
        changed,
        forceRefresh: token.forceRefresh,
        changeSeq: result.changeSeq ?? -1,
        nativeSource: result.source ?? "unknown",
        nativeMs: result.nativeElapsedMs ?? -1,
        elapsedMs,
      },
      vueMountId,
    );

    reportListRenderedOnce("native", apps.value.length);

    if (token.trigger === "initial" || effectiveFullInvalidation) {
      if (totalWebApks > 0) {
        syncCoordinator.markWebApkRevalidationNeeded({ full: true });
      }
    } else if (totalWebApks > 0) {
      const affectedWebApks = installedWebApks.filter(
        (pkg) => changedPackagesSet.has(pkg) || !previousWebApkPackages.has(pkg),
      );
      if (affectedWebApks.length > 0) {
        syncCoordinator.markWebApkRevalidationNeeded({ packages: affectedWebApks });
      }
    }

    const webApkPlan = syncCoordinator.getPendingWebApkRevalidationTargets(installedWebApks);
    if (webApkPlan.packages.length > 0) {
      cancelSummarySchedule?.();
      if (token.trigger === "initial") {
        // 初回表示の高速性を維持しつつ、描画後に全 WebAPK の概要情報を再検証する
        cancelSummarySchedule = scheduleAfterPaint(() => {
          void revalidateWebApkSummaries(
            token.listGeneration,
            webApkPlan.packages,
            webApkPlan.isFullRevalidation,
          );
        });
      } else {
        void revalidateWebApkSummaries(
          token.listGeneration,
          webApkPlan.packages,
          webApkPlan.isFullRevalidation,
        );
      }
    }

    if (nav.value.settingsOpen && !isClearingIconCache.value) {
      void refreshIconCacheStats();
    }

    // completedChangeSeq より新しい未反映変更が残っていれば取りこぼさず後続同期へ繋ぐ
    if (syncOutcome.hasRemainingPending && !syncCoordinator.hasQueuedFollowUp()) {
      void runAppsListFetch({
        trigger: "auto",
        packages: syncOutcome.remainingPackages,
        changeSeq: syncOutcome.remainingMaxChangeSeq,
        fullInvalidation: syncOutcome.remainingFullInvalidation,
      });
    }
  },
  onDiscarded: (token, elapsedMs) => {
    emitPerf(
      "getAppsDiscarded",
      {
        trigger: token.trigger,
        forceRefresh: token.forceRefresh,
        elapsedMs,
      },
      vueMountId,
    );
  },
  onError: (error, token, isCurrent, elapsedMs) => {
    const code = getSafeErrorLogCode(error);
    if (token.trigger === "auto" && isCurrent) {
      const failureOutcome = autoSyncController.onAutoSyncFailure({
        packages: token.changedPackages,
        fullInvalidation: token.fullInvalidation,
        targetChangeSeq: token.minChangeSeq,
        isForeground: isCurrentForeground(),
        onRetryTrigger: (retryRequest) => {
          if (isUnmounted || !isCurrentForeground()) {
            autoSyncController.onBackground();
            autoSyncHasPendingError.value = autoSyncController.hasPendingError();
            return;
          }
          void runAppsListFetch({
            trigger: "auto",
            packages: retryRequest.packages,
            changeSeq: retryRequest.changeSeq,
            fullInvalidation: retryRequest.fullInvalidation,
          });
        },
      });
      autoSyncHasPendingError.value = failureOutcome.hasPendingError;
      if (failureOutcome.scheduledRetryAttempt !== null) {
        emitPerf(
          "autoSyncRetry",
          {
            attempt: failureOutcome.scheduledRetryAttempt,
            delayMs: failureOutcome.delayMs ?? 0,
            pkgCount: token.changedPackages.length,
            code,
          },
          vueMountId,
        );
      } else if (failureOutcome.shouldShowErrorBanner) {
        errorMessage.value = `アプリ一覧の自動更新に失敗しました: ${getPluginErrorMessage(error)}`;
        emitPerf(
          "autoSyncFailed",
          {
            attempts: failureOutcome.attemptsUsed,
            pkgCount: token.changedPackages.length,
            code,
            keptCachedCount: apps.value.length,
          },
          vueMountId,
        );
      }
    } else if (isCurrent) {
      errorMessage.value = `アプリ一覧の取得に失敗しました: ${getPluginErrorMessage(error)}`;
    }
    emitPerf(
      "getAppsFailed",
      {
        trigger: token.trigger,
        forceRefresh: token.forceRefresh,
        code,
        keptCachedCount: apps.value.length,
        elapsedMs,
      },
      vueMountId,
    );
  },
});

async function fetchApps(
  forceRefresh: boolean,
  options?: { preserveError?: boolean },
): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  if (options?.preserveError) {
    preserveErrorOnNextFetch = true;
  }
  await runAppsListFetch(forceRefresh);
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

async function handleOpenHomeSettings(): Promise<void> {
  if (!androidPlatform) {
    return;
  }
  errorMessage.value = null;
  try {
    await Launcher.openHomeSettings();
  } catch (error) {
    errorMessage.value = `ホームアプリ設定を開けませんでした: ${getPluginErrorMessage(error)}`;
  }
}

async function handleLaunchApp(app: LauncherApp): Promise<void> {
  if (!androidPlatform) {
    return;
  }
  const token = appLaunchCoordinator.tryBegin({
    kind: "app",
    navSeq: nav.value.userNavigationSeq,
    activeLayer: activeLayer.value,
  });
  if (!token) {
    return;
  }
  errorMessage.value = null;
  homeTargetError.value = null;
  try {
    await Launcher.launchApp({ componentName: app.componentName });
    appLaunchCoordinator.finish(token, true);
    if (
      appLaunchCoordinator.shouldApplyOutcome(token, {
        isUnmounted,
        navSeq: nav.value.userNavigationSeq,
        activeLayer: activeLayer.value,
      })
    ) {
      // 外部アプリ起動成功後はホーム画面へ戻し、ドロワー・検索・スクロール・プレビュードラフトをリセットする
      previewAccentColor.value = null;
      previewSessionController.close();
      nav.value = applyLaunchSuccessReset(nav.value);
    }
  } catch (error) {
    appLaunchCoordinator.finish(token, false);
    if (
      appLaunchCoordinator.shouldApplyOutcome(token, {
        isUnmounted,
        navSeq: nav.value.userNavigationSeq,
        activeLayer: activeLayer.value,
      })
    ) {
      errorMessage.value = `「${app.label}」を起動できませんでした（${getPluginErrorMessage(error)}）。一覧を更新します。`;
      await fetchApps(true, { preserveError: true });
    }
  }
}

function cancelPendingHomeTargetLaunch(): void {
  const cancelledRequestId = appLaunchCoordinator.cancelInFlightHomeTarget();
  if (cancelledRequestId !== null && androidPlatform) {
    void Launcher.cancelHomeTargetLaunch({ requestId: cancelledRequestId }).catch(() => {
      // キャンセル通知失敗でもネイティブ側のライフサイクル判定および JS 側トークン検証で保護する
    });
  }
}

watch(
  () => [nav.value.userNavigationSeq, activeLayer.value] as const,
  () => {
    cancelPendingHomeTargetLaunch();
  },
  { flush: "sync" },
);

async function handleTapHomeTarget(kind: HomeTargetKind): Promise<void> {
  const target = kind === "clock" ? clockLaunchTarget.value : dateLaunchTarget.value;
  if (target.mode === "disabled" || activeLayer.value !== "home") {
    return;
  }
  const token = appLaunchCoordinator.tryBegin({
    kind,
    navSeq: nav.value.userNavigationSeq,
    activeLayer: activeLayer.value,
  });
  if (!token) {
    return;
  }
  errorMessage.value = null;
  homeTargetError.value = null;
  const resolved = kind === "clock" ? resolvedClockTarget.value : resolvedDateTarget.value;
  const startedAt = performance.now();

  try {
    // 手動指定時は JS 側の available / unavailable / unknown 状態にかかわらず常に
    // preferredComponentName をネイティブ側へ渡し、LauncherApps を最終正本として判定する
    const result = await Launcher.launchHomeTarget(
      target.mode === "app"
        ? { kind, preferredComponentName: target.componentName, requestId: token.id }
        : { kind, requestId: token.id },
    );
    appLaunchCoordinator.finish(token, true);
    emitPerf(
      "homeTargetLaunch",
      {
        kind,
        ok: true,
        mode: result.mode,
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
    if (
      appLaunchCoordinator.shouldApplyOutcome(token, {
        isUnmounted,
        navSeq: nav.value.userNavigationSeq,
        activeLayer: activeLayer.value,
      })
    ) {
      previewAccentColor.value = null;
      previewSessionController.close();
      nav.value = applyLaunchSuccessReset(nav.value);
    }
  } catch (error) {
    appLaunchCoordinator.finish(token, false);
    const code = getSafeErrorLogCode(error);
    emitPerf(
      "homeTargetLaunch",
      {
        kind,
        ok: false,
        code,
        elapsedMs: Math.round(performance.now() - startedAt),
      },
      vueMountId,
    );
    if (
      !appLaunchCoordinator.shouldApplyOutcome(token, {
        isUnmounted,
        navSeq: nav.value.userNavigationSeq,
        activeLayer: activeLayer.value,
      })
    ) {
      return;
    }
    const formatted = formatHomeTargetLaunchError(kind, error, {
      androidPlatform,
      manualLabel: target.mode === "app" ? resolved.displayLabel : null,
    });
    if (formatted !== null) {
      homeTargetError.value = {
        kind,
        message: formatted.message,
      };
      if (formatted.shouldRefreshApps && androidPlatform) {
        await fetchApps(true, { preserveError: true });
      }
    }
  }
}

async function handleLaunchFirstResult(): Promise<void> {
  const first = filteredApps.value[0];
  if (!first) {
    return;
  }
  await handleLaunchApp(first);
}

async function handleOpenAppInfo(app: LauncherApp): Promise<void> {
  nav.value = closeActionSheetState(nav.value);
  if (!androidPlatform) {
    return;
  }
  errorMessage.value = null;
  try {
    await Launcher.openAppInfo({
      componentName: app.componentName,
      packageName: app.packageName,
    });
  } catch (error) {
    errorMessage.value = `アプリ情報画面を開けませんでした: ${getPluginErrorMessage(error)}`;
  }
}

function reportFavoritesIconsReadyIfDone(currentMap: IconDisplayMap): void {
  if (isUnmounted || favoritesIconsReadyReported || favoritesIconsStartedAt === null) {
    return;
  }
  const favs = favoriteApps.value;
  if (favs.length === 0) {
    return;
  }
  let loaded = 0;
  for (const app of favs) {
    if (currentMap[app.componentName]) {
      loaded += 1;
    }
  }
  if (
    loaded < favs.length &&
    (iconLoader.getPendingCount() > 0 || iconLoader.getActiveBatchCount() > 0)
  ) {
    return;
  }
  favoritesIconsReadyReported = true;
  const elapsedMs = Math.max(0, Math.round(performance.now() - favoritesIconsStartedAt));
  emitPerf(
    "icons.favoritesReady",
    {
      count: favs.length,
      loaded,
      failed: Math.max(0, favs.length - loaded),
      elapsedMs,
      atMs: Math.round(performance.now()),
    },
    vueMountId,
  );
}

function syncHomeFavoriteIconTargets(): void {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const components = favoriteApps.value.map((app) => app.componentName);
  if (components.length > 0 && favoritesIconsStartedAt === null) {
    favoritesIconsStartedAt = performance.now();
  }
  iconLoader.setScopeTargets("home", components, "high");
}

function syncSecondaryIconScopes(): void {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  iconLoader.setScopeTargets(
    "sheet",
    actionSheetApp.value ? [actionSheetApp.value.componentName] : [],
    "high",
  );
  iconLoader.setScopeTargets(
    "metadata",
    metadataApp.value ? [metadataApp.value.componentName] : [],
    "high",
  );
  if (nav.value.settingsOpen && nav.value.settingsSubpage === "favorites") {
    const components: string[] = [];
    for (const item of resolvedFavoriteItems.value) {
      if (item.app) {
        components.push(item.app.componentName);
      }
    }
    iconLoader.setScopeTargets("favorites_settings", components, "high");
  } else {
    iconLoader.clearScope("favorites_settings");
  }

  const targetKind = activeHomeTargetSubpageKind.value;
  if (targetKind !== null) {
    const activeResolved =
      targetKind === "clock" ? resolvedClockTarget.value : resolvedDateTarget.value;
    iconLoader.setScopeTargets(
      "home_target_current",
      activeResolved.app ? [activeResolved.app.componentName] : [],
      "high",
    );
  } else {
    iconLoader.clearScope("home_target_current");
    iconLoader.clearScope("home_target_picker");
  }
}

async function refreshIconCacheStats(): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  try {
    const stats = await Launcher.getIconCacheStats();
    if (!isUnmounted) {
      iconCacheStats.value = stats;
    }
  } catch (error) {
    console.warn(`[Vaunch] getIconCacheStats failed code=${getSafeErrorLogCode(error)}`);
  }
}

async function handleClearIconCache(): Promise<void> {
  if (!androidPlatform || isClearingIconCache.value || isUnmounted) {
    return;
  }
  isClearingIconCache.value = true;
  errorMessage.value = null;
  const startedAt = performance.now();
  try {
    const cleared = await iconLoader.clearWithBarrier(() => Launcher.clearIconCache());
    if (!isUnmounted) {
      emitPerf(
        "icons.cacheCleared",
        {
          clearedFiles: cleared.clearedFiles,
          clearedBytes: cleared.clearedBytes,
          elapsedMs: Math.round(performance.now() - startedAt),
        },
        vueMountId,
      );
    }
  } catch (error) {
    if (!isUnmounted) {
      errorMessage.value = `アイコンキャッシュの削除に失敗しました: ${getPluginErrorMessage(error)}`;
      emitPerf(
        "icons.cacheClearFailed",
        {
          code: getSafeErrorLogCode(error),
          elapsedMs: Math.round(performance.now() - startedAt),
        },
        vueMountId,
      );
    }
  } finally {
    if (!isUnmounted) {
      isClearingIconCache.value = false;
      void refreshIconCacheStats();
    }
  }
}

function handleDrawerVisibleComponentsChange(componentNames: string[]): void {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  iconLoader.setScopeTargets("drawer", nav.value.drawerOpen ? componentNames : [], "normal");
}

function handleHomeTargetPickerVisibleComponentsChange(componentNames: string[]): void {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  iconLoader.setScopeTargets(
    "home_target_picker",
    activeHomeTargetSubpageKind.value !== null ? componentNames : [],
    "normal",
  );
}

function handleIconLoad(payload: AppIconEventPayload): void {
  iconLoader.reportImageLoad(payload.componentName, payload.url, payload.token);
}

function handleIconError(payload: AppIconEventPayload): void {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  iconLoader.reportImageError(payload.componentName, payload.url, payload.token);
}

function handleDrawerTransitionEnd(propertyName: string): void {
  drawerTransitionController.onTransitionEnd(propertyName);
}

function handleOpenDrawer(): void {
  drawerContentReady.value = true;
  nav.value = openDrawerState(nav.value);
}

function handleCloseDrawer(): void {
  iconLoader.clearScope("drawer");
  nav.value = closeDrawerState(nav.value, { resetSearch: true });
}

function handleOpenSettings(): void {
  nav.value = openSettingsState(nav.value);
  void refreshIconCacheStats();
}

function handleCloseSettings(): void {
  nav.value = closeSettingsState(nav.value);
}

function handleOpenFavoritesManage(): void {
  nav.value = openSettingsSubpageState(nav.value, "favorites");
}

function handleOpenHomeTargetSettings(kind: HomeTargetKind): void {
  homeTargetError.value = null;
  nav.value = openSettingsSubpageState(
    nav.value,
    kind === "clock" ? "clock_target" : "date_target",
  );
}

function handleDismissHomeTargetError(): void {
  homeTargetError.value = null;
}

function handleUpdateHomeTarget(kind: HomeTargetKind, nextTarget: HomeLaunchTarget): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  if (homeTargetError.value?.kind === kind) {
    homeTargetError.value = null;
  }
  void settingsController.mutate((current) =>
    kind === "clock"
      ? setClockLaunchTarget(current, nextTarget)
      : setDateLaunchTarget(current, nextTarget),
  );
}

function handleOpenBackgroundSettings(): void {
  wallpaperPickerError.value = null;
  nav.value = openSettingsSubpageState(nav.value, "background");
  if (androidPlatform && !isUnmounted) {
    void refreshWallpaperState({ refresh: true });
  }
}

function handleOpenWallpaperPreview(): void {
  if (!nativeSurfacePlan.value.wallpaperRuntimeAvailable) {
    return;
  }
  previewSessionController.open(backgroundSettings.value);
  nav.value = openSettingsSubpageState(nav.value, "background_preview");
}

function handleUpdateWallpaperDraft(next: WallpaperDisplaySettings): void {
  previewSessionController.updateDraft(next);
}

function handleCancelWallpaperPreview(): void {
  if (previewSessionController.isSubmitting()) {
    return;
  }
  previewSessionController.close();
  nav.value = closeSettingsSubpageState(nav.value);
}

async function handleApplyWallpaperPreview(): Promise<void> {
  if (isSettingsWriteBlocked.value || settingsSnapshot.value.isSaving) {
    return;
  }
  const token = previewSessionController.beginApply();
  if (!token) {
    return;
  }
  try {
    const beforeSnapshot = settingsController.getSnapshot();
    const shouldRetrySameFailedSave =
      beforeSnapshot.saveError !== null &&
      areWallpaperDisplaySettingsEquivalent(beforeSnapshot.settings.background, token.draftToSave);
    if (shouldRetrySameFailedSave) {
      await settingsController.retrySave();
    } else {
      await settingsController.mutate((current) =>
        setWallpaperDisplaySettings(current, token.draftToSave),
      );
    }
    if (isUnmounted) {
      return;
    }
    const latest = settingsController.getSnapshot();
    const outcome = previewSessionController.finishApply(token, {
      saveError: latest.saveError,
      currentBackground: latest.settings.background,
    });
    if (
      outcome.shouldClosePreview &&
      nav.value.settingsOpen &&
      nav.value.settingsSubpage === "background_preview"
    ) {
      nav.value = closeSettingsSubpageState(nav.value);
    }
  } catch (error) {
    previewSessionController.abortOperation(token);
    throw error;
  }
}

function handleOpenAppearanceSettings(): void {
  nav.value = openSettingsSubpageState(nav.value, "appearance");
}

function handleCloseSettingsSubpage(): void {
  previewAccentColor.value = null;
  if (nav.value.settingsSubpage === "background_preview") {
    previewSessionController.close();
  } else if (nav.value.settingsSubpage === "background") {
    wallpaperPickerError.value = null;
  }
  nav.value = closeSettingsSubpageState(nav.value);
}

function applyWallpaperSnapshot(
  snapshot: WallpaperStateSnapshot,
  options?: { force?: boolean },
): void {
  if (isUnmounted) {
    return;
  }
  if (!wallpaperStateGuard.shouldAccept(snapshot, options)) {
    return;
  }
  wallpaperState.value = snapshot;
  if (!snapshot.supported && snapshot.unavailableReason === "window_error") {
    wallpaperRecoveryGen += 1;
    runtimeWallpaperFailed.value = true;
    nativeWallpaperSyncFailedReason.value = null;
  }
}

async function refreshWallpaperState(options?: {
  refresh?: boolean;
  allowRecoveryWhenSupported?: boolean;
}): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const recoveryGen = options?.allowRecoveryWhenSupported
    ? ++wallpaperRecoveryGen
    : wallpaperRecoveryGen;
  try {
    const snapshot = await Launcher.getWallpaperState({ refresh: options?.refresh ?? true });
    if (isUnmounted) {
      return;
    }
    applyWallpaperSnapshot(snapshot);
    if (options?.allowRecoveryWhenSupported && recoveryGen === wallpaperRecoveryGen) {
      if (snapshot.supported) {
        runtimeWallpaperFailed.value = false;
        nativeWallpaperSyncFailedReason.value = null;
        await nextTick();
        if (!isUnmounted && recoveryGen === wallpaperRecoveryGen) {
          await syncNativeAppearanceIfNeeded(true);
        }
      } else {
        nativeWallpaperSyncFailedReason.value = null;
        runtimeWallpaperFailed.value = snapshot.unavailableReason === "window_error";
      }
    }
  } catch (error) {
    const code = getSafeErrorLogCode(error);
    console.warn(`[Vaunch] getWallpaperState failed code=${code}`);
    emitPerf(
      "wallpaper.stateFailed",
      {
        code,
      },
      vueMountId,
    );
  }
}

async function handleRetryWallpaperDisplay(): Promise<void> {
  if (!androidPlatform || isUnmounted || isRetryingWallpaper.value) {
    return;
  }
  const retryId = ++activeWallpaperRetryId;
  const recoveryGen = ++wallpaperRecoveryGen;
  isRetryingWallpaper.value = true;
  try {
    const snapshot = await Launcher.retryWallpaperDisplay();
    if (isUnmounted || recoveryGen !== wallpaperRecoveryGen) {
      return;
    }
    applyWallpaperSnapshot(snapshot);
    if (snapshot.supported) {
      runtimeWallpaperFailed.value = false;
      nativeWallpaperSyncFailedReason.value = null;
      await nextTick();
      if (!isUnmounted && recoveryGen === wallpaperRecoveryGen) {
        await syncNativeAppearanceIfNeeded(true);
      }
    } else {
      nativeWallpaperSyncFailedReason.value = null;
      runtimeWallpaperFailed.value = snapshot.unavailableReason === "window_error";
    }
  } catch (error) {
    if (isUnmounted || recoveryGen !== wallpaperRecoveryGen) {
      return;
    }
    const code = getSafeErrorLogCode(error);
    console.warn(`[Vaunch] retryWallpaperDisplay failed code=${code}`);
    emitPerf(
      "wallpaper.retryFailed",
      {
        code,
      },
      vueMountId,
    );
  } finally {
    if (!isUnmounted && retryId === activeWallpaperRetryId) {
      isRetryingWallpaper.value = false;
    }
  }
}

async function syncWallpaperMonitoring(enabled: boolean): Promise<void> {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  try {
    await Launcher.setWallpaperMonitoring({ enabled });
  } catch (error) {
    console.warn(`[Vaunch] setWallpaperMonitoring failed code=${getSafeErrorLogCode(error)}`);
  }
}

async function handleOpenWallpaperPicker(): Promise<void> {
  if (!androidPlatform || isOpeningWallpaperPicker.value) {
    return;
  }
  isOpeningWallpaperPicker.value = true;
  wallpaperPickerError.value = null;
  try {
    await Launcher.openWallpaperPicker();
  } catch (error) {
    const code = getPluginErrorCode(error);
    if (code === "WALLPAPER_CHANGE_DISALLOWED") {
      wallpaperPickerError.value = "端末のポリシーまたはユーザー制限により、壁紙を変更できません。";
    } else if (code === "WALLPAPER_PICKER_UNAVAILABLE") {
      wallpaperPickerError.value =
        "この端末では標準の壁紙変更画面が見つかりませんでした。Android の設定アプリから壁紙を変更してください。";
    } else {
      wallpaperPickerError.value = `Android の壁紙変更画面を開けませんでした: ${getPluginErrorMessage(error)}`;
    }
    void refreshWallpaperState({ refresh: true });
  } finally {
    if (!isUnmounted) {
      isOpeningWallpaperPicker.value = false;
    }
  }
}

function handleDismissWallpaperPickerError(): void {
  wallpaperPickerError.value = null;
}

async function syncNativeAppearanceIfNeeded(retryOnSameTarget = false): Promise<void> {
  const snapshot = settingsSnapshot.value;
  const target = nativeSurfacePlan.value.target;
  const shouldSync = shouldSyncNativeAppearance({
    hydrationPhase: snapshot.hydrationPhase,
    currentTarget: target,
    initialTargetKey: initialAppearanceKey,
    hasSyncedNativeBefore: nativeAppearanceSync.getSnapshot().desiredKey !== null,
  });
  if (!shouldSync) {
    return;
  }
  markAppearanceHydrated();
  if (!androidPlatform || isUnmounted) {
    return;
  }
  const beforeInFlight = nativeAppearanceSync.getSnapshot().inFlight;
  const syncPromise = nativeAppearanceSync.requestSync(target);
  const startedNow = !beforeInFlight && nativeAppearanceSync.getSnapshot().inFlight;
  if (startedNow || beforeInFlight) {
    await syncPromise;
    return;
  }
  if (retryOnSameTarget) {
    await nativeAppearanceSync.retryIfNeeded();
  }
}

watch(
  () => [
    appearanceSettings.value.theme,
    appearanceSettings.value.homeItemSize,
    appearanceSettings.value.drawerItemSize,
    appearanceSettings.value.iconShape,
    appearanceSettings.value.accentColor,
    systemIsDark.value,
    previewAccentColor.value,
  ],
  () => {
    applyAppearanceToCurrentDocument(
      appearanceSettings.value,
      systemIsDark.value,
      previewAccentColor.value,
    );
  },
);

watch(
  () => nativeSurfacePlan.value.documentSurface,
  (surface) => {
    applyDocumentSurface(surface);
  },
);

watch(
  () =>
    [
      serializeNativeAppearanceKey(nativeSurfacePlan.value.target),
      settingsSnapshot.value.hydrationPhase,
    ] as const,
  (_next, prev) => {
    const phaseChanged = prev !== undefined && prev[1] !== settingsSnapshot.value.hydrationPhase;
    void syncNativeAppearanceIfNeeded(phaseChanged);
  },
);

watch(
  () => appearanceSettings.value.iconShape,
  (nextShape) => {
    iconLoader.setMaskShape(nextShape);
  },
);

watch(
  () => favoriteApps.value.map((app) => app.componentName).join("\n"),
  () => {
    syncHomeFavoriteIconTargets();
  },
);

watch(
  () => [
    actionSheetApp.value?.componentName ?? "",
    metadataApp.value?.componentName ?? "",
    nav.value.settingsOpen,
    nav.value.settingsSubpage,
    resolvedFavoriteItems.value.map((item) => item.app?.componentName ?? "").join("\n"),
    resolvedClockTarget.value.app?.componentName ?? "",
    resolvedDateTarget.value.app?.componentName ?? "",
  ],
  () => {
    syncSecondaryIconScopes();
  },
);

watch(
  () => nav.value.drawerOpen,
  (isOpen) => {
    drawerTransitionController.onDrawerOpenChanged(isOpen, isReducedMotionPreferred());
    if (!isOpen) {
      iconLoader.clearScope("drawer");
    }
  },
);

watch(
  () => nav.value.settingsOpen,
  (isOpen) => {
    if (isOpen) {
      drawerTransitionController.forceSettle();
      void refreshIconCacheStats();
      if (androidPlatform && wallpaperState.value.seq === 0) {
        void refreshWallpaperState({ refresh: false });
      }
    } else {
      previewAccentColor.value = null;
      previewSessionController.close();
      wallpaperPickerError.value = null;
    }
  },
);

watch(
  () => nav.value.metadataComponent,
  (component) => {
    if (component !== null) {
      drawerTransitionController.forceSettle();
    } else {
      closeMetadataSessionAndRelease();
    }
  },
);

watch(shouldMonitorWallpaper, (enabled) => {
  if (!androidPlatform || isUnmounted) {
    return;
  }
  void syncWallpaperMonitoring(enabled);
  if (enabled) {
    void refreshWallpaperState({ refresh: true });
  }
});

function handleToggleFavorite(app: LauncherApp): void {
  nav.value = closeActionSheetState(nav.value);
  if (isSettingsWriteBlocked.value) {
    return;
  }
  // 初期読込完了前に操作された場合も「追加/解除」の明示意図を正本へ安全に再適用する
  const shouldAdd = !isFavoriteComponent(settingsSnapshot.value.settings, app.componentName);
  const entry = createFavoriteEntryFromApp(app);
  void settingsController.mutate((current) =>
    shouldAdd ? addFavorite(current, entry) : removeFavorite(current, app.componentName),
  );
}

function handleUpdateFavoritesAlign(align: FavoritesAlign): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => setFavoritesAlign(current, align));
}

function handleUpdateBackgroundMode(mode: HomeBackgroundMode): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  if (mode === "wallpaper" && !nativeSurfacePlan.value.wallpaperRuntimeAvailable) {
    return;
  }
  void settingsController.mutate((current) => setHomeBackgroundMode(current, mode));
}

function handleUpdateTheme(theme: ThemePreference): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => setThemePreference(current, theme));
}

function handleUpdateHomeItemSize(size: ItemSizePreset): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => setHomeItemSize(current, size));
}

function handleUpdateDrawerItemSize(size: ItemSizePreset): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => setDrawerItemSize(current, size));
}

function handleUpdateIconShape(shape: IconMaskShape): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => setIconShape(current, shape));
}

function handleUpdateAccentColor(hex: string): void {
  previewAccentColor.value = null;
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => setAccentColor(current, hex));
}

function handlePreviewAccentColor(hex: string | null): void {
  if (isSettingsWriteBlocked.value) {
    previewAccentColor.value = null;
    return;
  }
  previewAccentColor.value = hex;
}

function handleResetAppearance(): void {
  previewAccentColor.value = null;
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => resetAppearanceSettings(current));
}

function handleMoveFavoriteUp(componentName: string): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) =>
    moveFavoriteByComponent(current, componentName, "up"),
  );
}

function handleMoveFavoriteDown(componentName: string): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) =>
    moveFavoriteByComponent(current, componentName, "down"),
  );
}

function handleRemoveFavorite(componentName: string): void {
  if (isSettingsWriteBlocked.value) {
    return;
  }
  void settingsController.mutate((current) => removeFavorite(current, componentName));
}

function handleRetrySettingsLoad(): void {
  void settingsController.retryLoad();
}

async function handleRetrySettingsSave(): Promise<void> {
  const token = previewSessionController.isOpen()
    ? previewSessionController.beginRetrySave()
    : null;
  if (previewSessionController.isOpen() && !token) {
    return;
  }
  if (androidPlatform && !isUnmounted) {
    void nativeAppearanceSync.retryIfNeeded();
  }
  try {
    await settingsController.retrySave();
    if (isUnmounted || !token) {
      return;
    }
    const latest = settingsController.getSnapshot();
    const outcome = previewSessionController.finishRetrySave(token, {
      saveError: latest.saveError,
      currentBackground: latest.settings.background,
    });
    if (
      outcome.shouldClosePreview &&
      nav.value.settingsOpen &&
      nav.value.settingsSubpage === "background_preview"
    ) {
      nav.value = closeSettingsSubpageState(nav.value);
    }
  } catch (error) {
    if (token) {
      previewSessionController.abortOperation(token);
    }
    throw error;
  }
}

async function handleRevertSettings(): Promise<void> {
  previewAccentColor.value = null;
  const token = previewSessionController.isOpen() ? previewSessionController.beginRevert() : null;
  if (previewSessionController.isOpen() && !token) {
    return;
  }
  try {
    await settingsController.revertToPersisted();
    if (isUnmounted) {
      return;
    }
    if (token) {
      previewSessionController.finishRevert(
        token,
        settingsController.getSnapshot().settings.background,
      );
    }
    if (androidPlatform) {
      void syncNativeAppearanceIfNeeded(true);
    }
  } catch (error) {
    if (token) {
      previewSessionController.abortOperation(token);
    }
    throw error;
  }
}

function handleResetUnsupportedSettings(): void {
  previewAccentColor.value = null;
  previewSessionController.close();
  void settingsController.resetUnsupportedVersionSettings();
}

function handleOpenActionSheet(app: LauncherApp, origin: MetadataReturnTarget): void {
  nav.value = openActionSheetState(nav.value, app.componentName, origin);
}

function handleCloseActionSheet(): void {
  nav.value = closeActionSheetState(nav.value);
}

function handleOpenMetadata(app: LauncherApp): void {
  const prevTarget = metadataSession.getTargetApp();
  if (prevTarget) {
    syncCoordinator.invalidateMetadataForPackages([prevTarget.packageName]);
  }
  clearMetadataCopyFeedback();
  metadataSession.open(app);
  nav.value = openMetadataFromSheetState(nav.value, app.componentName);
  void loadMetadataForActiveSession(app);
}

function handleCloseMetadata(): void {
  closeMetadataSessionAndRelease();
  nav.value = closeMetadataState(nav.value);
}

function handleReloadMetadata(app: LauncherApp): void {
  if (metadataSessionSnapshot.value.status === "removed") {
    return;
  }
  void loadMetadataForActiveSession(app);
}

function handleSelectMetadataTab(tab: MetadataTabId): void {
  metadataSession.setActiveTab(tab);
}

function handleUpdateMetadataSearch(query: string): void {
  metadataSession.setSearchQuery(query);
}

function handleUpdateMetadataTypeFilter(type: MetadataTypeFilter): void {
  metadataSession.setSelectedType(type);
}

function handleResetMetadataFilters(): void {
  metadataSession.resetFilters();
}

function handleToggleMetadataExpand(key: string): void {
  metadataSession.toggleExpandedKey(key);
}

async function copyMetadataText(text: string, successLabel: string): Promise<void> {
  if (isUnmounted || metadataSessionSnapshot.value.status === "removed") {
    return;
  }
  const bytes = measureUtf8Bytes(text);
  if (bytes > MAX_CLIPBOARD_BYTES) {
    showMetadataCopyFeedback("error", "サイズ上限を超えたためコピーできませんでした");
    return;
  }
  try {
    await Launcher.copyToClipboard({ text, label: "Vaunch Metadata" });
    if (!isUnmounted && metadataSession.getSnapshot().status !== "removed") {
      showMetadataCopyFeedback("success", `${successLabel}をコピーしました`);
    }
  } catch (error) {
    if (!isUnmounted && metadataSession.getSnapshot().status !== "removed") {
      const code = getPluginErrorCode(error);
      showMetadataCopyFeedback(
        "error",
        code === "CLIPBOARD_TOO_LARGE"
          ? "サイズ上限を超えたためコピーできませんでした"
          : "クリップボードへコピーできませんでした",
      );
    }
  }
}

function handleCopyMetadataKey(entry: TypedMetadataEntry): void {
  void copyMetadataText(entry.key, "キー");
}

function handleCopyMetadataValue(entry: TypedMetadataEntry): void {
  void copyMetadataText(formatValueNodeForCopy(entry.value), "値");
}

function handleCopyMetadataEntryJson(entry: TypedMetadataEntry): void {
  void copyMetadataText(formatEntryJsonForCopy(entry), "項目 JSON");
}

function handleCopyMetadataFullJson(): void {
  const target = metadataApp.value;
  const detail = metadataSessionSnapshot.value.detail;
  if (!target || !detail || metadataSessionSnapshot.value.status === "removed") {
    return;
  }
  const inspection = normalizeMetadataInspection(target, detail);
  const prepared = prepareIntegratedJsonForClipboard(inspection, MAX_CLIPBOARD_BYTES);
  if (!prepared.fitsLimit) {
    showMetadataCopyFeedback("error", "全体 JSON が転送上限を超えたためコピーできませんでした");
    return;
  }
  void copyMetadataText(
    prepared.text,
    prepared.compactFallback ? "全体 JSON（圧縮形式）" : "全体 JSON",
  );
}

function handleCopyMetadataRawText(payload: { text: string; label: string }): void {
  void copyMetadataText(payload.text, payload.label);
}

function handleUpdateQuery(nextQuery: string): void {
  nav.value = setSearchQueryState(nav.value, nextQuery);
}

function handleClearQuery(): void {
  nav.value = setSearchQueryState(nav.value, "");
}

function handleDismissError(): void {
  errorMessage.value = null;
}

function handleBackPressed(): void {
  const { next, outcome } = resolveBackAction(nav.value);
  if (outcome === "closed_metadata") {
    closeMetadataSessionAndRelease();
  } else if (outcome === "closed_wallpaper_preview") {
    previewSessionController.close();
  } else if (outcome === "closed_settings_subpage") {
    previewAccentColor.value = null;
    wallpaperPickerError.value = null;
  } else if (outcome === "closed_settings") {
    previewAccentColor.value = null;
    previewSessionController.close();
    wallpaperPickerError.value = null;
  }
  nav.value = next;
  emitPerf(
    "back",
    {
      outcome,
      layer: activeLayer.value,
    },
    vueMountId,
  );
}

function handleHomeIntentEvent(
  seq: number,
  fromPendingSync: boolean,
  expectedUserNavigationSeq?: number,
): void {
  const { next, applied, reason } = applyExplicitHomeIntent(nav.value, {
    seq,
    fromPendingSync,
    expectedUserNavigationSeq,
  });
  if (reason === "reset_to_home" || reason === "already_home") {
    cancelPendingHomeTargetLaunch();
  }
  if (applied) {
    closeMetadataSessionAndRelease();
    previewAccentColor.value = null;
    previewSessionController.close();
    wallpaperPickerError.value = null;
  }
  nav.value = next;
  emitPerf(
    "homeIntent",
    {
      seq,
      fromPendingSync,
      applied,
      reason,
    },
    vueMountId,
  );
}

function handleGlobalKeyDown(event: KeyboardEvent): void {
  if (event.key !== "Escape" || event.isComposing) {
    return;
  }
  const activeEl = document.activeElement;
  if (activeEl instanceof HTMLInputElement || activeEl instanceof HTMLTextAreaElement) {
    // Web 環境でも Android の「1回目で入力/IME解除 → 2回目でドロワー閉じ」と整合させる
    event.preventDefault();
    activeEl.blur();
    return;
  }
  if (activeLayer.value !== "home") {
    event.preventDefault();
    handleBackPressed();
  }
}

let appStateListener: PluginListenerHandle | null = null;
let backPressedListener: PluginListenerHandle | null = null;
let homeIntentListener: PluginListenerHandle | null = null;
let appsChangedListener: PluginListenerHandle | null = null;
let wallpaperChangedListener: PluginListenerHandle | null = null;

function handleNormalReturn(source: "appStateChange" | "visibilitychange"): void {
  syncClockNow();
  appLaunchCoordinator.onActivityResume();
  if (androidPlatform && !isUnmounted) {
    void nativeAppearanceSync.retryIfNeeded();
    // 通常の Activity 復帰ではプレビュードラフトを維持しつつ、壁紙関連画面・壁紙モード・同期失敗時のみ状態を再確認する
    // （ネイティブ側の runtime failure 解除は onStart() または明示的 retryWallpaperDisplay() のみが行う）
    if (
      shouldMonitorWallpaper.value ||
      runtimeWallpaperFailed.value ||
      nativeWallpaperSyncFailedReason.value !== null
    ) {
      void refreshWallpaperState({ refresh: true, allowRecoveryWhenSupported: true });
    }
  }
  const recovery = autoSyncController.onForegroundReturn();
  autoSyncHasPendingError.value = autoSyncController.hasPendingError();
  if (recovery.shouldRecover) {
    emitPerf(
      "autoSyncRecovery",
      {
        source,
        pkgCount: recovery.packages.length,
        full: recovery.fullInvalidation,
      },
      vueMountId,
    );
    void runAppsListFetch({
      trigger: "auto",
      packages: recovery.packages,
      changeSeq: recovery.changeSeq,
      fullInvalidation: recovery.fullInvalidation,
    });
  }
  void refreshHomeStatus().then((checked) => {
    emitPerf(
      "resume",
      {
        source,
        homeChecked: checked,
        appCount: apps.value.length,
        hasQuery: nav.value.query.trim().length > 0,
        layer: activeLayer.value,
      },
      vueMountId,
    );
  });
}

function handleEnterBackground(): void {
  stopClockTimer();
  autoSyncController.onBackground();
  autoSyncHasPendingError.value = autoSyncController.hasPendingError();
}

function handleVisibilityChange(): void {
  if (document.visibilityState === "visible") {
    isAppActive = true;
    handleNormalReturn("visibilitychange");
  } else {
    handleEnterBackground();
  }
}

function handleSystemColorSchemeChange(event: MediaQueryListEvent): void {
  systemIsDark.value = event.matches;
}

onMounted(() => {
  vueMountId = nextVueMountId();
  syncClockNow();
  const hydratedInsets = readInitialVaunchInsets();
  if (hydratedInsets) {
    viewportImeTracker.onNativeInsets(hydratedInsets, performance.now());
  }
  syncViewportHeight();

  if (systemDarkMediaQuery) {
    systemIsDark.value = systemDarkMediaQuery.matches;
    if (typeof systemDarkMediaQuery.addEventListener === "function") {
      systemDarkMediaQuery.addEventListener("change", handleSystemColorSchemeChange);
    } else if (typeof systemDarkMediaQuery.addListener === "function") {
      systemDarkMediaQuery.addListener(handleSystemColorSchemeChange);
    }
  }

  if (typeof window !== "undefined") {
    window.addEventListener("keydown", handleGlobalKeyDown);
    window.addEventListener("resize", syncViewportHeight);
    window.addEventListener(VAUNCH_INSETS_EVENT, handleNativeInsetsEvent);
    window.visualViewport?.addEventListener("resize", syncViewportHeight);
  }
  document.addEventListener("visibilitychange", handleVisibilityChange);

  emitPerf(
    "vue.mounted",
    {
      android: androidPlatform,
      cacheState: initialCache.status,
      cachedCount: initialCache.apps.length,
      cacheAgeMs: initialCache.ageMs,
      settingsMirror: settingsSnapshot.value.mirrorLoadStatus,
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
    // 初回ペイント完了後にドロワー内リストの準備を有効化（初回表示をブロックしない）
    drawerContentReady.value = true;
  });

  if (initialCache.apps.length > 0) {
    reportListRenderedOnce("cache", initialCache.apps.length);
  }

  if (!androidPlatform) {
    void settingsController.hydrate();
    return;
  }

  const mountNavSeq = nav.value.userNavigationSeq;

  // 各リスナー登録を待たず、初期取得と並列で実行して起動クリティカルパスを短縮する
  void CapacitorApp.addListener("appStateChange", ({ isActive }) => {
    isAppActive = isActive;
    if (isActive) {
      handleNormalReturn("appStateChange");
    } else {
      handleEnterBackground();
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

  void Launcher.addListener("backPressed", () => {
    handleBackPressed();
  })
    .then((handle) => {
      if (isUnmounted) {
        void handle.remove();
        return;
      }
      backPressedListener = handle;
    })
    .catch((error) => {
      console.warn(`[Vaunch] backPressed listener failed code=${getSafeErrorLogCode(error)}`);
    });

  void Launcher.addListener("homeIntent", ({ seq }) => {
    handleHomeIntentEvent(seq, false);
  })
    .then((handle) => {
      if (isUnmounted) {
        void handle.remove();
        return;
      }
      homeIntentListener = handle;
      // リスナー登録前に届いた保留 HOME Intent を取りこぼさないよう初期同期する
      return Launcher.consumePendingHomeIntent().then(({ seq }) => {
        if (!isUnmounted && seq !== null) {
          handleHomeIntentEvent(seq, true, mountNavSeq);
        }
      });
    })
    .catch((error) => {
      console.warn(`[Vaunch] homeIntent listener failed code=${getSafeErrorLogCode(error)}`);
    });

  void Launcher.addListener("appsChanged", (payload) => {
    handleAppsChangedEvent(payload, false);
  })
    .then((handle) => {
      if (isUnmounted) {
        void handle.remove();
        return;
      }
      appsChangedListener = handle;
      // リスナー登録前・WebView 復旧前に発生した未反映変更を非破壊的に回収し、監視状態も復元する
      // （ジャーナルの削除は一覧反映＋キャッシュ無効化完了後の明示的な ackAppsChanged に統一する）
      return Launcher.consumePendingAppsChanged().then((res) => {
        if (isUnmounted) {
          return;
        }
        autoSyncMonitoring.value = res.monitoring;
        if (res.event !== null) {
          handleAppsChangedEvent(res.event, true);
        }
      });
    })
    .catch((error) => {
      console.warn(`[Vaunch] appsChanged listener failed code=${getSafeErrorLogCode(error)}`);
    });

  void Launcher.addListener("wallpaperChanged", (snapshot) => {
    applyWallpaperSnapshot(snapshot);
  })
    .then((handle) => {
      if (isUnmounted) {
        void handle.remove();
        return;
      }
      wallpaperChangedListener = handle;
      if (shouldMonitorWallpaper.value) {
        void syncWallpaperMonitoring(true);
        void refreshWallpaperState({ refresh: false });
      }
    })
    .catch((error) => {
      console.warn(`[Vaunch] wallpaperChanged listener failed code=${getSafeErrorLogCode(error)}`);
    });

  void Promise.all([
    refreshHomeStatus({ force: true }),
    fetchApps(false),
    settingsController.hydrate(),
  ]);

  // 初期キャッシュ・設定ミラーから解決済みのお気に入りアイコンを専用ネイティブワーカーで優先取得する
  syncHomeFavoriteIconTargets();
});

onUnmounted(() => {
  isUnmounted = true;
  closeMetadataSessionAndRelease();
  cancelPendingHomeTargetLaunch();
  appLaunchCoordinator.dispose();
  drawerTransitionController.dispose();
  iconLoader.dispose();
  settingsController.dispose();
  nativeAppearanceSync.dispose();
  autoSyncController.dispose();
  stopClockTimer();
  stopViewportRecheckTimer();
  syncCoordinator.invalidatePending();
  cancelFirstPaint?.();
  cancelListPaint?.();
  cancelSummarySchedule?.();
  if (systemDarkMediaQuery) {
    if (typeof systemDarkMediaQuery.removeEventListener === "function") {
      systemDarkMediaQuery.removeEventListener("change", handleSystemColorSchemeChange);
    } else if (typeof systemDarkMediaQuery.removeListener === "function") {
      systemDarkMediaQuery.removeListener(handleSystemColorSchemeChange);
    }
  }
  if (typeof window !== "undefined") {
    window.removeEventListener("keydown", handleGlobalKeyDown);
    window.removeEventListener("resize", syncViewportHeight);
    window.removeEventListener(VAUNCH_INSETS_EVENT, handleNativeInsetsEvent);
    window.visualViewport?.removeEventListener("resize", syncViewportHeight);
  }
  document.removeEventListener("visibilitychange", handleVisibilityChange);
  if (appStateListener) {
    void appStateListener.remove();
    appStateListener = null;
  }
  if (backPressedListener) {
    void backPressedListener.remove();
    backPressedListener = null;
  }
  if (homeIntentListener) {
    void homeIntentListener.remove();
    homeIntentListener = null;
  }
  if (appsChangedListener) {
    void appsChangedListener.remove();
    appsChangedListener = null;
  }
  if (wallpaperChangedListener) {
    void wallpaperChangedListener.remove();
    wallpaperChangedListener = null;
  }
  emitPerf("vue.unmounted", undefined, vueMountId);
});
</script>

<template>
  <div
    class="launcher-root"
    :style="shellStyle"
    :data-vv-ime-fallback="isVisualViewportImeFallback ? 'true' : undefined"
    :data-ime-docked="isImeDocked ? 'true' : undefined"
    :data-active-layer="activeLayer"
  >
    <HomeScreen
      :now="clockNow"
      :favorite-apps="favoriteApps"
      :icon-map="iconMap"
      :favorites-align="favoritesAlign"
      :home-item-size="appearanceSettings.homeItemSize"
      :wallpaper-active="nativeSurfacePlan.homeWallpaperVisible"
      :wallpaper-visual="nativeSurfacePlan.homeVisual"
      :clock-interactive="clockLaunchTarget.mode !== 'disabled'"
      :date-interactive="dateLaunchTarget.mode !== 'disabled'"
      :clock-resolved="resolvedClockTarget"
      :date-resolved="resolvedDateTarget"
      :active="activeLayer === 'home'"
      :hidden="wallpaperPreviewRenderPolicy.hideUnderlyingScreens"
      :error-message="activeLayer === 'home' ? errorMessage : null"
      :home-target-error="activeLayer === 'home' ? homeTargetError : null"
      :settings-snapshot="settingsSnapshot"
      :is-loading="isLoading"
      :android-platform="androidPlatform"
      @open-drawer="handleOpenDrawer"
      @open-settings="handleOpenSettings"
      @tap-clock="handleTapHomeTarget('clock')"
      @tap-date="handleTapHomeTarget('date')"
      @open-home-target-settings="handleOpenHomeTargetSettings"
      @dismiss-home-target-error="handleDismissHomeTargetError"
      @launch-app="handleLaunchApp"
      @open-action-sheet="handleOpenActionSheet($event, 'home')"
      @refresh-apps="handleRefresh"
      @dismiss-error="handleDismissError"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
      @icon-load="handleIconLoad"
      @icon-error="handleIconError"
    />

    <AppsScreen
      :open="nav.drawerOpen"
      :active="activeLayer === 'drawer'"
      :hidden="wallpaperPreviewRenderPolicy.hideUnderlyingScreens"
      :content-ready="drawerContentReady || nav.drawerOpen"
      :apps="apps"
      :filtered-apps="filteredApps"
      :groups="groupedApps"
      :icon-map="iconMap"
      :query="nav.query"
      :is-loading="isLoading"
      :error-message="errorMessage"
      :settings-snapshot="settingsSnapshot"
      :android-platform="androidPlatform"
      :scroll-reset-seq="nav.drawerScrollResetSeq"
      @close="handleCloseDrawer"
      @update:query="handleUpdateQuery"
      @clear-query="handleClearQuery"
      @launch-app="handleLaunchApp"
      @launch-first="handleLaunchFirstResult"
      @open-action-sheet="handleOpenActionSheet($event, 'drawer')"
      @refresh-apps="handleRefresh"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
      @visible-components-change="handleDrawerVisibleComponentsChange"
      @drawer-transition-end="handleDrawerTransitionEnd"
      @icon-load="handleIconLoad"
      @icon-error="handleIconError"
    />

    <SettingsScreen
      v-if="nav.settingsOpen"
      :active="activeLayer === 'settings'"
      :hidden="wallpaperPreviewRenderPolicy.hideUnderlyingScreens"
      :android-platform="androidPlatform"
      :is-default-home="isDefaultHome"
      :is-checking-home="isCheckingHome"
      :is-requesting-home="isRequestingHome"
      :role-unavailable="roleUnavailable"
      :is-loading-apps="isLoading"
      :is-clearing-icon-cache="isClearingIconCache"
      :icon-cache-stats="iconCacheStats"
      :app-count="apps.length"
      :web-apk-count="webApkCount"
      :favorite-count="resolvedFavoriteItems.length"
      :unavailable-favorite-count="unavailableFavoriteCount"
      :favorites-align="favoritesAlign"
      :clock-target-summary="clockTargetSummary"
      :date-target-summary="dateTargetSummary"
      :appearance="appearanceSettings"
      :background="backgroundSettings"
      :wallpaper-state="wallpaperState"
      :runtime-wallpaper-failed="runtimeWallpaperFailed || nativeWallpaperSyncFailedReason !== null"
      :settings-snapshot="settingsSnapshot"
      :last-fetch-ms="lastFetchMs"
      :cache-status="initialCache.status"
      :cache-age-ms="initialCache.ageMs"
      :auto-sync-monitoring="autoSyncMonitoring"
      :auto-sync-count="autoSyncCount"
      :auto-sync-has-pending-error="autoSyncHasPendingError"
      :error-message="errorMessage"
      :app-version="APP_VERSION"
      @back="handleCloseSettings"
      @open-favorites-manage="handleOpenFavoritesManage"
      @open-clock-target-settings="handleOpenHomeTargetSettings('clock')"
      @open-date-target-settings="handleOpenHomeTargetSettings('date')"
      @open-background-settings="handleOpenBackgroundSettings"
      @open-appearance-settings="handleOpenAppearanceSettings"
      @update-favorites-align="handleUpdateFavoritesAlign"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
      @request-default-home="handleRequestDefaultHome"
      @open-home-settings="handleOpenHomeSettings"
      @refresh-apps="handleRefresh"
      @clear-icon-cache="handleClearIconCache"
    />

    <FavoritesSettingsScreen
      v-if="nav.settingsOpen && nav.settingsSubpage === 'favorites'"
      :active="activeLayer === 'settings_subpage'"
      :items="resolvedFavoriteItems"
      :icon-map="iconMap"
      :settings-snapshot="settingsSnapshot"
      @back="handleCloseSettingsSubpage"
      @move-up="handleMoveFavoriteUp"
      @move-down="handleMoveFavoriteDown"
      @remove="handleRemoveFavorite"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
      @icon-load="handleIconLoad"
      @icon-error="handleIconError"
    />

    <HomeTargetSettingsScreen
      v-if="activeHomeTargetSubpageKind !== null"
      :active="activeLayer === 'settings_subpage'"
      :kind="activeHomeTargetSubpageKind"
      :target="activeHomeTargetSubpageKind === 'clock' ? clockLaunchTarget : dateLaunchTarget"
      :resolved="activeHomeTargetSubpageKind === 'clock' ? resolvedClockTarget : resolvedDateTarget"
      :apps="apps"
      :groups="groupedApps"
      :icon-map="iconMap"
      :is-loading-apps="isLoading"
      :android-platform="androidPlatform"
      :settings-snapshot="settingsSnapshot"
      @back="handleCloseSettingsSubpage"
      @update-target="handleUpdateHomeTarget(activeHomeTargetSubpageKind, $event)"
      @visible-components-change="handleHomeTargetPickerVisibleComponentsChange"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
      @icon-load="handleIconLoad"
      @icon-error="handleIconError"
    />

    <BackgroundSettingsScreen
      v-if="wallpaperPreviewRenderPolicy.showBackgroundSettings"
      :active="activeLayer === 'settings_subpage'"
      :android-platform="androidPlatform"
      :background="backgroundSettings"
      :wallpaper-state="wallpaperState"
      :wallpaper-visual="nativeSurfacePlan.homeVisual"
      :wallpaper-unavailable-reason="nativeSurfacePlan.effectiveFailureReason"
      :is-retrying-wallpaper="isRetryingWallpaper"
      :wallpaper-picker-error="wallpaperPickerError"
      :is-opening-wallpaper-picker="isOpeningWallpaperPicker"
      :settings-snapshot="settingsSnapshot"
      @back="handleCloseSettingsSubpage"
      @update-background-mode="handleUpdateBackgroundMode"
      @open-preview="handleOpenWallpaperPreview"
      @open-wallpaper-picker="handleOpenWallpaperPicker"
      @dismiss-picker-error="handleDismissWallpaperPickerError"
      @retry-wallpaper="handleRetryWallpaperDisplay"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
    />

    <WallpaperPreviewScreen
      v-if="wallpaperPreviewRenderPolicy.showWallpaperPreview && activeWallpaperPreviewDraft"
      :active="activeLayer === 'wallpaper_preview'"
      :android-platform="androidPlatform"
      :now="clockNow"
      :favorite-apps="favoriteApps"
      :icon-map="iconMap"
      :favorites-align="favoritesAlign"
      :background-mode="backgroundSettings.mode"
      :draft="activeWallpaperPreviewDraft"
      :visual="nativeSurfacePlan.previewVisual"
      :wallpaper-visible="nativeSurfacePlan.previewWallpaperVisible"
      :wallpaper-unavailable-reason="nativeSurfacePlan.effectiveFailureReason"
      :is-submitting="isWallpaperPreviewSubmitting"
      :is-retrying-wallpaper="isRetryingWallpaper"
      :settings-snapshot="settingsSnapshot"
      @cancel="handleCancelWallpaperPreview"
      @apply="handleApplyWallpaperPreview"
      @update-draft="handleUpdateWallpaperDraft"
      @retry-wallpaper="handleRetryWallpaperDisplay"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
    />

    <AppearanceSettingsScreen
      v-if="nav.settingsOpen && nav.settingsSubpage === 'appearance'"
      :active="activeLayer === 'settings_subpage'"
      :appearance="appearanceSettings"
      :effective-dark="effectiveDark"
      :settings-snapshot="settingsSnapshot"
      @back="handleCloseSettingsSubpage"
      @update-theme="handleUpdateTheme"
      @update-home-item-size="handleUpdateHomeItemSize"
      @update-drawer-item-size="handleUpdateDrawerItemSize"
      @update-icon-shape="handleUpdateIconShape"
      @update-accent-color="handleUpdateAccentColor"
      @preview-accent-color="handlePreviewAccentColor"
      @reset-appearance="handleResetAppearance"
      @retry-settings-load="handleRetrySettingsLoad"
      @retry-settings-save="handleRetrySettingsSave"
      @revert-settings="handleRevertSettings"
      @reset-unsupported-settings="handleResetUnsupportedSettings"
    />

    <AppMetadataScreen
      v-if="metadataApp"
      :app="metadataApp"
      :icon="iconMap[metadataApp.componentName] ?? null"
      :active="activeLayer === 'metadata'"
      :session="metadataSessionSnapshot"
      :copy-feedback="metadataCopyFeedback"
      :android-platform="androidPlatform"
      @back="handleCloseMetadata"
      @reload="handleReloadMetadata"
      @select-tab="handleSelectMetadataTab"
      @update:search-query="handleUpdateMetadataSearch"
      @update:selected-type="handleUpdateMetadataTypeFilter"
      @reset-filters="handleResetMetadataFilters"
      @toggle-expand="handleToggleMetadataExpand"
      @copy-key="handleCopyMetadataKey"
      @copy-value="handleCopyMetadataValue"
      @copy-entry-json="handleCopyMetadataEntryJson"
      @copy-full-json="handleCopyMetadataFullJson"
      @copy-text="handleCopyMetadataRawText"
      @icon-load="handleIconLoad"
      @icon-error="handleIconError"
    />

    <AppActionSheet
      v-if="actionSheetApp"
      :app="actionSheetApp"
      :icon="iconMap[actionSheetApp.componentName] ?? null"
      :active="activeLayer === 'sheet'"
      :android-platform="androidPlatform"
      :is-favorite="isActionSheetAppFavorite"
      :favorite-disabled="isSettingsWriteBlocked"
      @close="handleCloseActionSheet"
      @toggle-favorite="handleToggleFavorite"
      @open-app-info="handleOpenAppInfo"
      @open-metadata="handleOpenMetadata"
      @icon-load="handleIconLoad"
      @icon-error="handleIconError"
    />
  </div>
</template>
