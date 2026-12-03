<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, ref } from "vue";
import type { CacheLoadStatus } from "../launcher/cache";

const {
  active,
  androidPlatform,
  isDefaultHome,
  isCheckingHome,
  isRequestingHome,
  roleUnavailable,
  isLoadingApps,
  appCount,
  webApkCount,
  lastFetchMs,
  cacheStatus,
  cacheAgeMs,
  errorMessage,
  appVersion,
} = defineProps<{
  active: boolean;
  androidPlatform: boolean;
  isDefaultHome: boolean | null;
  isCheckingHome: boolean;
  isRequestingHome: boolean;
  roleUnavailable: boolean;
  isLoadingApps: boolean;
  appCount: number;
  webApkCount: number;
  lastFetchMs: number | null;
  cacheStatus: CacheLoadStatus;
  cacheAgeMs: number | null;
  errorMessage: string | null;
  appVersion: string;
}>();

const emit = defineEmits<{
  back: [];
  requestDefaultHome: [];
  openHomeSettings: [];
  refreshApps: [];
}>();

const screenRef = ref<HTMLElement | null>(null);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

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
</script>

<template>
  <section
    ref="screenRef"
    class="screen-layer settings-screen"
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
        <div v-if="errorMessage" class="inline-banner inline-banner--error" role="alert">
          <span class="inline-banner-text">{{ errorMessage }}</span>
        </div>

        <!-- ホーム画面(#4/#10)・外観(#9)・ジェスチャー(#13)は後続Issueでここへ追加 -->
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
              キャッシュと WebAPK 概要を再取得して一覧を最新化します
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
