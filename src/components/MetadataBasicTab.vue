<script setup lang="ts" vapor>
import { computed } from "vue";
import {
  formatInstallSourcePrimary,
  formatPackageSourceLabel,
  formatTimestampForDisplay,
  formatUnavailableReason,
} from "../launcher/metadataInspector";
import type { AppBasicInfo, MetadataErrorInfo } from "../plugins/launcher";

const {
  basicInfo,
  isLoading,
  errorInfo = null,
  hasResolvedDetail,
  androidPlatform,
} = defineProps<{
  basicInfo: AppBasicInfo;
  isLoading: boolean;
  errorInfo?: MetadataErrorInfo | null;
  hasResolvedDetail: boolean;
  androidPlatform: boolean;
}>();

const emit = defineEmits<{
  reload: [];
}>();

const appTypeLabel = computed(() => {
  if (basicInfo.isWebApk) {
    return "WebAPK (Chromium 推定)";
  }
  if (basicInfo.isSystemApp === true) {
    return basicInfo.isUpdatedSystemApp ? "システムアプリ（更新済み）" : "システムアプリ";
  }
  if (basicInfo.isSystemApp === false) {
    return "通常アプリ";
  }
  return "不明";
});

const systemAppLabel = computed(() => {
  if (basicInfo.isSystemApp === null) {
    return "取得不可（不明）";
  }
  if (basicInfo.isSystemApp) {
    return basicInfo.isUpdatedSystemApp ? "はい（更新済み）" : "はい";
  }
  return "いいえ";
});

const versionNameLabel = computed(() => {
  if (basicInfo.versionName.status === "ok" && basicInfo.versionName.value !== null) {
    return basicInfo.versionName.value;
  }
  return hasResolvedDetail
    ? `取得不可（${formatUnavailableReason(basicInfo.versionName.unavailableReason)}）`
    : isLoading
      ? "取得中..."
      : "取得不可（未取得）";
});

const versionCodeLabel = computed(() => {
  if (basicInfo.versionCode.status === "ok" && basicInfo.versionCode.value !== null) {
    return basicInfo.versionCode.value;
  }
  return hasResolvedDetail
    ? `取得不可（${formatUnavailableReason(basicInfo.versionCode.unavailableReason)}）`
    : isLoading
      ? "取得中..."
      : "取得不可（未取得）";
});

const targetSdkLabel = computed(() => {
  if (basicInfo.targetSdkVersion.status === "ok" && basicInfo.targetSdkVersion.value !== null) {
    return String(basicInfo.targetSdkVersion.value);
  }
  return `取得不可（${formatUnavailableReason(basicInfo.targetSdkVersion.unavailableReason)}）`;
});

const minSdkLabel = computed(() => {
  if (basicInfo.minSdkVersion.status === "ok" && basicInfo.minSdkVersion.value !== null) {
    return String(basicInfo.minSdkVersion.value);
  }
  return hasResolvedDetail
    ? `取得不可（${formatUnavailableReason(basicInfo.minSdkVersion.unavailableReason)}）`
    : isLoading
      ? "取得中..."
      : "取得不可（未取得）";
});

const firstInstallLabel = computed(() => {
  if (!hasResolvedDetail && isLoading) {
    return "取得中...";
  }
  return formatTimestampForDisplay(basicInfo.firstInstallTime);
});

const lastUpdateLabel = computed(() => {
  if (!hasResolvedDetail && isLoading) {
    return "取得中...";
  }
  return formatTimestampForDisplay(basicInfo.lastUpdateTime);
});

const installSourceLabel = computed(() => {
  if (!hasResolvedDetail && isLoading) {
    return "取得中...";
  }
  return formatInstallSourcePrimary(basicInfo.installSource);
});

const packageSourceLabel = computed(() =>
  formatPackageSourceLabel(basicInfo.installSource.packageSource),
);
</script>

<template>
  <div class="meta-tab-body">
    <div v-if="errorInfo" class="meta-state meta-state--error" role="alert">
      <p class="meta-state-title">
        {{
          errorInfo.kind === "unavailable"
            ? "パッケージの詳細情報を取得できませんでした（取得不可）"
            : "詳細情報の取得に失敗しました"
        }}
      </p>
      <p class="meta-state-desc">{{ errorInfo.message }}</p>
      <button v-if="androidPlatform" type="button" class="text-btn" @click="emit('reload')">
        再取得
      </button>
    </div>

    <section aria-label="アプリ識別" class="meta-section">
      <h2 class="section-label">アプリ識別</h2>
      <dl class="info-list">
        <div class="info-row">
          <dt>種別</dt>
          <dd>{{ appTypeLabel }}</dd>
        </div>
        <div class="info-row">
          <dt>パッケージ</dt>
          <dd class="mono">{{ basicInfo.packageName }}</dd>
        </div>
        <div class="info-row">
          <dt>コンポーネント</dt>
          <dd class="mono">{{ basicInfo.componentName }}</dd>
        </div>
        <div class="info-row">
          <dt>システムアプリ</dt>
          <dd>{{ systemAppLabel }}</dd>
        </div>
        <div class="info-row">
          <dt>WebAPK 識別</dt>
          <dd>{{ basicInfo.isWebApk ? "はい (org.chromium.webapk.*)" : "いいえ" }}</dd>
        </div>
      </dl>
    </section>

    <section aria-label="バージョン・SDK" class="meta-section">
      <h2 class="section-label">バージョン・SDK</h2>
      <dl class="info-list">
        <div class="info-row">
          <dt>バージョン名</dt>
          <dd class="mono">{{ versionNameLabel }}</dd>
        </div>
        <div class="info-row">
          <dt>バージョンコード</dt>
          <dd class="mono">
            {{ versionCodeLabel }}
            <span v-if="basicInfo.versionCode.status === 'ok'" class="meta-inline-hint">
              ({{ basicInfo.versionCode.sourceApi }})
            </span>
          </dd>
        </div>
        <div class="info-row">
          <dt>Target SDK</dt>
          <dd class="mono">{{ targetSdkLabel }}</dd>
        </div>
        <div class="info-row">
          <dt>Min SDK</dt>
          <dd class="mono">{{ minSdkLabel }}</dd>
        </div>
      </dl>
    </section>

    <section aria-label="インストール日時・インストール元" class="meta-section">
      <h2 class="section-label">インストール情報</h2>
      <dl class="info-list">
        <div class="info-row">
          <dt>初回インストール日時</dt>
          <dd>
            <span>{{ firstInstallLabel }}</span>
            <span v-if="basicInfo.firstInstallTime.iso" class="meta-inline-hint mono">
              {{ basicInfo.firstInstallTime.iso }}
            </span>
          </dd>
        </div>
        <div class="info-row">
          <dt>最終更新日時</dt>
          <dd>
            <span>{{ lastUpdateLabel }}</span>
            <span v-if="basicInfo.lastUpdateTime.iso" class="meta-inline-hint mono">
              {{ basicInfo.lastUpdateTime.iso }}
            </span>
          </dd>
        </div>
        <div class="info-row">
          <dt>インストール元</dt>
          <dd class="mono">{{ installSourceLabel }}</dd>
        </div>
        <div v-if="basicInfo.installSource.initiatingPackageName" class="info-row">
          <dt>開始元パッケージ (initiating)</dt>
          <dd class="mono">{{ basicInfo.installSource.initiatingPackageName }}</dd>
        </div>
        <div v-if="basicInfo.installSource.originatingPackageName" class="info-row">
          <dt>配布元パッケージ (originating)</dt>
          <dd class="mono">{{ basicInfo.installSource.originatingPackageName }}</dd>
        </div>
        <div v-if="basicInfo.installSource.updateOwnerPackageName" class="info-row">
          <dt>更新オーナー (updateOwner)</dt>
          <dd class="mono">{{ basicInfo.installSource.updateOwnerPackageName }}</dd>
        </div>
        <div v-if="packageSourceLabel" class="info-row">
          <dt>パッケージソース (API 33+)</dt>
          <dd class="mono">{{ packageSourceLabel }}</dd>
        </div>
      </dl>
    </section>
  </div>
</template>
