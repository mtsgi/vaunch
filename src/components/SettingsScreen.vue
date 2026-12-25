<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, ref } from "vue";
import { formatAppearanceSummary } from "../launcher/appearance";
import type { CacheLoadStatus } from "../launcher/cache";
import { formatIconCacheSize } from "../launcher/iconLoader";
import {
  SETTINGS_SCHEMA_VERSION,
  type AppearanceSettingsV2,
  type BackgroundSettingsV3,
  type FavoritesAlign,
} from "../launcher/settings";
import type { SettingsPersistenceSnapshot } from "../launcher/settingsSync";
import { formatBackgroundSummary, formatWallpaperDiagnosticStatus } from "../launcher/wallpaper";
import type { IconCacheStats, WallpaperStateSnapshot } from "../plugins/launcher";
import SettingsStatusBanner from "./SettingsStatusBanner.vue";

const {
  active,
  hidden = false,
  androidPlatform,
  isDefaultHome,
  isCheckingHome,
  isRequestingHome,
  roleUnavailable,
  isLoadingApps,
  isClearingIconCache,
  iconCacheStats,
  appCount,
  webApkCount,
  favoriteCount,
  unavailableFavoriteCount,
  favoritesAlign,
  clockTargetSummary,
  dateTargetSummary,
  appearance,
  background,
  wallpaperState,
  runtimeWallpaperFailed = false,
  settingsSnapshot,
  lastFetchMs,
  cacheStatus,
  cacheAgeMs,
  autoSyncMonitoring = null,
  autoSyncCount = 0,
  autoSyncHasPendingError = false,
  errorMessage,
  appVersion,
} = defineProps<{
  active: boolean;
  hidden?: boolean;
  androidPlatform: boolean;
  isDefaultHome: boolean | null;
  isCheckingHome: boolean;
  isRequestingHome: boolean;
  roleUnavailable: boolean;
  isLoadingApps: boolean;
  isClearingIconCache: boolean;
  iconCacheStats: IconCacheStats | null;
  appCount: number;
  webApkCount: number;
  favoriteCount: number;
  unavailableFavoriteCount: number;
  favoritesAlign: FavoritesAlign;
  clockTargetSummary: string;
  dateTargetSummary: string;
  appearance: AppearanceSettingsV2;
  background: BackgroundSettingsV3;
  wallpaperState: WallpaperStateSnapshot;
  runtimeWallpaperFailed?: boolean;
  settingsSnapshot: SettingsPersistenceSnapshot;
  lastFetchMs: number | null;
  cacheStatus: CacheLoadStatus;
  cacheAgeMs: number | null;
  autoSyncMonitoring?: boolean | null;
  autoSyncCount?: number;
  autoSyncHasPendingError?: boolean;
  errorMessage: string | null;
  appVersion: string;
}>();

const emit = defineEmits<{
  back: [];
  openFavoritesManage: [];
  openClockTargetSettings: [];
  openDateTargetSettings: [];
  openBackgroundSettings: [];
  openAppearanceSettings: [];
  updateFavoritesAlign: [align: FavoritesAlign];
  retrySettingsLoad: [];
  retrySettingsSave: [];
  revertSettings: [];
  resetUnsupportedSettings: [];
  requestDefaultHome: [];
  openHomeSettings: [];
  refreshApps: [];
  clearIconCache: [];
}>();

const ALIGN_OPTIONS: ReadonlyArray<{ value: FavoritesAlign; label: string }> = [
  { value: "top", label: "上寄り" },
  { value: "center", label: "中央" },
  { value: "bottom", label: "下寄り" },
];

const screenRef = ref<HTMLElement | null>(null);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

const isSettingsWriteBlocked = computed(
  () => settingsSnapshot.hydrationPhase === "unsupported_version",
);

const favoritesManageSummary = computed(() => {
  if (favoriteCount === 0) {
    return "登録なし（アプリ一覧の長押しから追加）";
  }
  if (unavailableFavoriteCount > 0) {
    return `${favoriteCount} 件登録済み（うち ${unavailableFavoriteCount} 件が利用不可）`;
  }
  return `${favoriteCount} 件登録済み・並べ替えや解除`;
});

const backgroundSummary = computed(() =>
  formatBackgroundSummary(background, wallpaperState, runtimeWallpaperFailed, androidPlatform),
);

const wallpaperDiagnosticText = computed(() =>
  formatWallpaperDiagnosticStatus(wallpaperState, runtimeWallpaperFailed, androidPlatform),
);

const appearanceSummary = computed(() => formatAppearanceSummary(appearance));

const homeStatusText = computed(() => {
  if (!androidPlatform) {
    return "Android 専用";
  }
  if (isCheckingHome && isDefaultHome === null) {
    return "確認中...";
  }
  return isDefaultHome ? "設定済み" : "未設定";
});

const cacheStatusText = computed(() => {
  if (!androidPlatform) {
    return "利用対象外 (Web)";
  }
  switch (cacheStatus) {
    case "hit": {
      if (cacheAgeMs !== null) {
        const mins = Math.floor(cacheAgeMs / 60_000);
        return mins < 1 ? "ヒット（1分未満）" : `ヒット（約 ${mins} 分前）`;
      }
      return "ヒット";
    }
    case "miss":
      return "キャッシュなし";
    case "expired":
      return "期限切れ（再取得済み）";
    case "corrupt":
      return "破損を検出し破棄";
    case "storage_error":
      return "ストレージ利用不可";
    default:
      return cacheStatus;
  }
});

const settingsStorageText = computed(() => {
  const backendLabel = androidPlatform ? "SharedPreferences" : "localStorage (Web)";
  const detectedVersion = settingsSnapshot.detectedSchemaVersion ?? SETTINGS_SCHEMA_VERSION;
  let statusLabel: string;
  switch (settingsSnapshot.nativeLoadStatus) {
    case "pending":
      statusLabel = "読込中...";
      break;
    case "ok":
      statusLabel =
        detectedVersion < SETTINGS_SCHEMA_VERSION
          ? `正常 (v${detectedVersion} → v${SETTINGS_SCHEMA_VERSION})`
          : `正常 (v${detectedVersion})`;
      break;
    case "empty":
      statusLabel = "初期状態（未保存）";
      break;
    case "sanitized":
      statusLabel = `一部正規化して復旧 (v${detectedVersion})`;
      break;
    case "corrupt":
      statusLabel = "破損を検出し初期化";
      break;
    case "unsupported_version":
      statusLabel = `保護中（未知の v${settingsSnapshot.detectedSchemaVersion ?? "?"}）`;
      break;
    case "load_error":
      statusLabel = "読込失敗（保存一時停止中）";
      break;
    default:
      statusLabel = settingsSnapshot.nativeLoadStatus;
  }

  if (androidPlatform && settingsSnapshot.mirrorSyncState === "write_failed") {
    return `${backendLabel}: ${statusLabel} / 起動ミラー更新失敗（正本は保存済み）`;
  }
  return `${backendLabel}: ${statusLabel}`;
});

const iconCacheStatsText = computed(() => {
  if (!androidPlatform) {
    return "利用対象外 (Web)";
  }
  if (!iconCacheStats) {
    return "確認中...";
  }
  return `メモリ ${formatIconCacheSize(iconCacheStats.memoryBytes)} (${iconCacheStats.memoryEntries} 件) / ディスク ${formatIconCacheSize(iconCacheStats.diskBytes)} (${iconCacheStats.diskEntries} 件)`;
});

const autoSyncStatusText = computed(() => {
  if (!androidPlatform) {
    return "利用対象外 (Web)";
  }
  if (autoSyncMonitoring === null) {
    return "確認中...";
  }
  const base = autoSyncMonitoring ? "監視中" : "利用不可";
  const pendingSuffix = autoSyncHasPendingError ? "・再同期待ち" : "";
  return `${base}（自動同期 ${autoSyncCount} 回${pendingSuffix}）`;
});
</script>

<template>
  <section
    v-show="!hidden"
    ref="screenRef"
    class="screen-layer settings-screen"
    :hidden="hidden || undefined"
    :inert="!active"
    :aria-hidden="!active"
    aria-label="設定"
    tabindex="-1"
  >
    <div class="settings-inner">
      <header class="subpage-header">
        <button type="button" aria-label="ホームに戻る" class="icon-btn" @click="emit('back')">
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

        <h1 class="subpage-title">設定</h1>
      </header>

      <div class="subpage-scroll">
        <SettingsStatusBanner
          :snapshot="settingsSnapshot"
          show-corrupt-notice
          @retry-load="emit('retrySettingsLoad')"
          @retry-save="emit('retrySettingsSave')"
          @revert="emit('revertSettings')"
          @reset-unsupported="emit('resetUnsupportedSettings')"
        />

        <div v-if="errorMessage" class="inline-banner inline-banner--error" role="alert">
          <span class="inline-banner-text">{{ errorMessage }}</span>
        </div>

        <section aria-label="ホーム画面" class="settings-section">
          <h2 class="section-label">ホーム画面</h2>

          <div class="settings-control-block">
            <div class="settings-row-main">
              <span class="settings-row-title">お気に入りの配置</span>
              <span class="settings-row-desc">
                ホーム画面でのお気に入り一覧の縦位置を調整します（大画面では右側カラム内で配置）
              </span>
            </div>
            <div aria-label="お気に入りの配置" class="segmented-control" role="radiogroup">
              <button
                v-for="option in ALIGN_OPTIONS"
                :key="option.value"
                type="button"
                class="segmented-btn"
                role="radio"
                :class="{ 'is-selected': favoritesAlign === option.value }"
                :aria-checked="favoritesAlign === option.value"
                :disabled="isSettingsWriteBlocked"
                @click="emit('updateFavoritesAlign', option.value)"
              >
                {{ option.label }}
              </button>
            </div>
          </div>

          <button
            type="button"
            class="settings-action-row settings-nav-row"
            @click="emit('openFavoritesManage')"
          >
            <span class="settings-row-main">
              <span class="settings-row-title">お気に入りの管理</span>
              <span class="settings-row-desc">{{ favoritesManageSummary }}</span>
            </span>
            <svg
              aria-hidden="true"
              class="settings-nav-chevron"
              fill="none"
              height="18"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.8"
              viewBox="0 0 24 24"
              width="18"
            >
              <path d="m9 18 6-6-6-6" />
            </svg>
          </button>

          <button
            type="button"
            class="settings-action-row settings-nav-row"
            @click="emit('openClockTargetSettings')"
          >
            <span class="settings-row-main">
              <span class="settings-row-title">時計のタップ動作</span>
              <span class="settings-row-desc">{{ clockTargetSummary }}</span>
            </span>
            <svg
              aria-hidden="true"
              class="settings-nav-chevron"
              fill="none"
              height="18"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.8"
              viewBox="0 0 24 24"
              width="18"
            >
              <path d="m9 18 6-6-6-6" />
            </svg>
          </button>

          <button
            type="button"
            class="settings-action-row settings-nav-row"
            @click="emit('openDateTargetSettings')"
          >
            <span class="settings-row-main">
              <span class="settings-row-title">日付のタップ動作</span>
              <span class="settings-row-desc">{{ dateTargetSummary }}</span>
            </span>
            <svg
              aria-hidden="true"
              class="settings-nav-chevron"
              fill="none"
              height="18"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.8"
              viewBox="0 0 24 24"
              width="18"
            >
              <path d="m9 18 6-6-6-6" />
            </svg>
          </button>

          <button
            type="button"
            class="settings-action-row settings-nav-row"
            @click="emit('openBackgroundSettings')"
          >
            <span class="settings-row-main">
              <span class="settings-row-title">背景</span>
              <span class="settings-row-desc">{{ backgroundSummary }}</span>
            </span>
            <svg
              aria-hidden="true"
              class="settings-nav-chevron"
              fill="none"
              height="18"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.8"
              viewBox="0 0 24 24"
              width="18"
            >
              <path d="m9 18 6-6-6-6" />
            </svg>
          </button>
        </section>

        <section aria-label="外観" class="settings-section">
          <h2 class="section-label">外観</h2>

          <button
            type="button"
            class="settings-action-row settings-nav-row"
            @click="emit('openAppearanceSettings')"
          >
            <span class="settings-row-main">
              <span class="settings-row-title">外観のカスタマイズ</span>
              <span class="settings-row-desc">{{ appearanceSummary }}</span>
            </span>
            <span class="settings-appearance-row-right">
              <span aria-hidden="true" class="settings-accent-dot" />
              <svg
                aria-hidden="true"
                class="settings-nav-chevron"
                fill="none"
                height="18"
                stroke="currentColor"
                stroke-linecap="round"
                stroke-linejoin="round"
                stroke-width="1.8"
                viewBox="0 0 24 24"
                width="18"
              >
                <path d="m9 18 6-6-6-6" />
              </svg>
            </span>
          </button>
        </section>

        <!-- ジェスチャー(#13)は後続Issueでここへ追加 -->
        <section aria-label="ランチャー" class="settings-section">
          <h2 class="section-label">ランチャー</h2>

          <div class="settings-row">
            <div class="settings-row-main">
              <span class="settings-row-title">標準ホームアプリ</span>
              <span class="settings-row-desc">{{ homeStatusText }}</span>
            </div>
            <button
              v-if="androidPlatform && !isDefaultHome"
              type="button"
              class="settings-accent-btn"
              :disabled="isRequestingHome"
              @click="emit('requestDefaultHome')"
            >
              {{ isRequestingHome ? "開いています..." : "標準ホームに設定" }}
            </button>
          </div>

          <p v-if="roleUnavailable" class="settings-note">
            この端末では RoleManager ダイアログを利用できません。下の「ホームアプリ設定を開く」から Android 設定で Vaunch を選択してください。
          </p>

          <button
            v-if="androidPlatform"
            type="button"
            class="settings-action-row"
            @click="emit('openHomeSettings')"
          >
            <span class="settings-row-title">ホームアプリ設定を開く</span>
            <span class="settings-row-desc">
              Android のデフォルトホーム設定を開きます（元のランチャーへ戻す場合もこちらから変更できます）
            </span>
          </button>

          <p v-if="!androidPlatform" class="settings-note">
            この環境は Android ネイティブではないため、標準ホーム切替やアプリ列挙は Android 実機（APK）で動作します。
          </p>
        </section>

        <section aria-label="開発・診断" class="settings-section">
          <h2 class="section-label">開発・診断</h2>

          <button
            v-if="androidPlatform"
            type="button"
            class="settings-action-row"
            :disabled="isLoadingApps"
            @click="emit('refreshApps')"
          >
            <span class="settings-row-title">
              {{ isLoadingApps ? "アプリ一覧を更新中..." : "アプリ一覧を手動更新" }}
            </span>
            <span class="settings-row-desc">
              アプリ一覧・WebAPK 概要・アイコンのバージョン整合を再取得して最新化します
            </span>
          </button>

          <button
            v-if="androidPlatform"
            type="button"
            class="settings-action-row"
            :disabled="isClearingIconCache"
            @click="emit('clearIconCache')"
          >
            <span class="settings-row-title">
              {{ isClearingIconCache ? "アイコンキャッシュを削除中..." : "アイコンキャッシュをクリア" }}
            </span>
            <span class="settings-row-desc">
              端末内のアイコンキャッシュを削除し、表示に必要なアイコンを再取得します
            </span>
          </button>

          <dl class="info-list">
            <div class="info-row">
              <dt>検出アプリ数</dt>
              <dd class="mono">{{ appCount }} 件（WebAPK: {{ webApkCount }} 件）</dd>
            </div>
            <div class="info-row">
              <dt>最終取得時間</dt>
              <dd class="mono">{{ lastFetchMs !== null ? `${lastFetchMs} ms` : "未取得" }}</dd>
            </div>
            <div class="info-row">
              <dt>初期キャッシュ</dt>
              <dd>{{ cacheStatusText }}</dd>
            </div>
            <div class="info-row">
              <dt>アイコンキャッシュ</dt>
              <dd class="mono">{{ iconCacheStatsText }}</dd>
            </div>
            <div class="info-row">
              <dt>設定ストレージ</dt>
              <dd>{{ settingsStorageText }}</dd>
            </div>
            <div class="info-row">
              <dt>自動更新</dt>
              <dd>{{ autoSyncStatusText }}</dd>
            </div>
            <div class="info-row">
              <dt>壁紙状態</dt>
              <dd>{{ wallpaperDiagnosticText }}</dd>
            </div>
            <div class="info-row">
              <dt>診断ログ</dt>
              <dd class="mono">Logcat タグ: VaunchPerf</dd>
            </div>
          </dl>
        </section>

        <section aria-label="Vaunch について" class="settings-section">
          <h2 class="section-label">Vaunch について</h2>
          <dl class="info-list">
            <div class="info-row">
              <dt>バージョン</dt>
              <dd class="mono">v{{ appVersion }}</dd>
            </div>
            <div class="info-row">
              <dt>オープンソース</dt>
              <dd>Vue 3.6 Pure Vapor / Capacitor</dd>
            </div>
            <div class="info-row">
              <dt>GitHub</dt>
              <dd class="mono">
                <a
                  class="settings-link"
                  href="https://github.com/mtsgi/vaunch"
                  rel="noopener noreferrer"
                  target="_blank"
                >
                  github.com/mtsgi/vaunch
                </a>
              </dd>
            </div>
          </dl>
        </section>
      </div>
    </div>
  </section>
</template>
