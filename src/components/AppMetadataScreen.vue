<script setup lang="ts" vapor>
import { computed, nextTick, onMounted, ref } from "vue";
import type { IconDisplayRef } from "../launcher/iconLoader";
import type { FormattedMetadataEntry } from "../launcher/logic";
import type {
  AppMetadataResult,
  LauncherApp,
  MetadataErrorInfo,
  WebApkInfo,
} from "../plugins/launcher";
import AppIcon, { type AppIconEventPayload } from "./AppIcon.vue";

const {
  app,
  icon = null,
  active,
  detail,
  webApk,
  entries,
  isLoading,
  errorInfo = null,
  androidPlatform,
} = defineProps<{
  app: LauncherApp;
  icon?: IconDisplayRef | null;
  active: boolean;
  detail?: AppMetadataResult;
  webApk?: WebApkInfo;
  entries: readonly FormattedMetadataEntry[];
  isLoading: boolean;
  errorInfo?: MetadataErrorInfo | null;
  androidPlatform: boolean;
}>();

const emit = defineEmits<{
  back: [];
  reload: [app: LauncherApp];
  iconLoad: [payload: AppIconEventPayload];
  iconError: [payload: AppIconEventPayload];
}>();

const screenRef = ref<HTMLElement | null>(null);

onMounted(() => {
  void nextTick(() => {
    screenRef.value?.focus({ preventScroll: true });
  });
});

const appTypeLabel = computed(() => {
  if (app.isWebApk) {
    return "WebAPK (Chromium 推定)";
  }
  if (app.isSystemApp) {
    return "システムアプリ";
  }
  return "通常アプリ";
});

const systemAppLabel = computed(() => {
  if (app.isSystemApp === undefined) {
    return "(不明)";
  }
  return app.isSystemApp ? "はい" : "いいえ";
});

const hasResolvedDetail = computed(() => detail !== undefined);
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
    <div class="detail-inner">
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
          :disabled="isLoading"
          @click="emit('reload', app)"
        >
          {{ isLoading ? "取得中..." : "再取得" }}
        </button>
      </header>

      <div class="subpage-scroll">
        <div class="meta-app-summary">
          <AppIcon
            :app="app"
            :icon="icon"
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

        <section aria-label="基本情報" class="meta-section">
          <h2 class="section-label">基本情報</h2>
          <dl class="info-list">
            <div class="info-row">
              <dt>種別</dt>
              <dd>{{ appTypeLabel }}</dd>
            </div>
            <div class="info-row">
              <dt>パッケージ</dt>
              <dd class="mono">{{ app.packageName }}</dd>
            </div>
            <div class="info-row">
              <dt>コンポーネント</dt>
              <dd class="mono">{{ app.componentName }}</dd>
            </div>
            <div class="info-row">
              <dt>Target SDK</dt>
              <dd class="mono">
                {{ app.targetSdkVersion !== undefined ? app.targetSdkVersion : "(不明)" }}
              </dd>
            </div>
            <div class="info-row">
              <dt>システムアプリ</dt>
              <dd>{{ systemAppLabel }}</dd>
            </div>
            <div class="info-row">
              <dt>WebAPK 識別</dt>
              <dd>{{ app.isWebApk ? "はい (org.chromium.webapk.*)" : "いいえ" }}</dd>
            </div>
          </dl>
        </section>

        <section v-if="app.isWebApk" aria-label="WebAPK 情報" class="meta-section">
          <h2 class="section-label">WebAPK 情報</h2>
          <dl class="info-list">
            <div class="info-row">
              <dt>startUrl</dt>
              <dd class="mono">{{ webApk?.startUrl ?? "(未取得)" }}</dd>
            </div>
            <div class="info-row">
              <dt>scope</dt>
              <dd class="mono">{{ webApk?.scope ?? "(未取得)" }}</dd>
            </div>
            <div class="info-row">
              <dt>themeColor</dt>
              <dd class="mono">{{ webApk?.themeColor ?? "(未取得)" }}</dd>
            </div>
          </dl>
        </section>

        <section aria-label="GET_META_DATA" class="meta-section">
          <h2 class="section-label">
            PackageManager.GET_META_DATA
            <template v-if="hasResolvedDetail && !isLoading && !errorInfo">
              （{{ entries.length }} 件）
            </template>
          </h2>

          <div v-if="isLoading" class="meta-state">メタデータを取得しています...</div>

          <div v-else-if="errorInfo" class="meta-state meta-state--error" role="alert">
            <p class="meta-state-title">
              {{
                errorInfo.kind === "unavailable"
                  ? "パッケージのメタデータを取得できませんでした（取得不可）"
                  : "メタデータの取得に失敗しました"
              }}
            </p>
            <p class="meta-state-desc">{{ errorInfo.message }}</p>
            <button
              v-if="androidPlatform"
              type="button"
              class="text-btn"
              @click="emit('reload', app)"
            >
              再取得
            </button>
          </div>

          <div v-else-if="entries.length > 0" class="meta-entries">
            <div v-for="entry in entries" :key="entry.key" class="meta-entry">
              <div class="meta-entry-head">
                <span class="meta-entry-key mono">{{ entry.key }}</span>
                <span class="meta-entry-type mono">{{ entry.type }}</span>
              </div>
              <div class="meta-entry-value mono">{{ entry.value }}</div>
            </div>
          </div>

          <div v-else-if="hasResolvedDetail" class="meta-state">
            取得成功: このアプリには GET_META_DATA エントリがありません（0 件）。
          </div>

          <div v-else-if="!androidPlatform" class="meta-state">
            Android 実機環境でのみ GET_META_DATA を取得できます。
          </div>

          <div v-else class="meta-state">
            <span>メタデータがまだ読み込まれていません。</span>
            <button type="button" class="text-btn" @click="emit('reload', app)">取得する</button>
          </div>
        </section>
      </div>
    </div>
  </section>
</template>
