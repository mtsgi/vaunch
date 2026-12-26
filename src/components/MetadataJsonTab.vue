<script setup lang="ts" vapor>
import { computed } from "vue";
import {
  formatIntegratedJson,
  formatTruncationReason,
  measureUtf8Bytes,
  type NormalizedMetadataInspection,
} from "../launcher/metadataInspector";
import type { MetadataErrorInfo } from "../plugins/launcher";

const {
  inspection,
  isLoading,
  errorInfo = null,
  hasResolvedDetail,
  androidPlatform,
  active,
} = defineProps<{
  inspection: NormalizedMetadataInspection;
  isLoading: boolean;
  errorInfo?: MetadataErrorInfo | null;
  hasResolvedDetail: boolean;
  androidPlatform: boolean;
  active: boolean;
}>();

const emit = defineEmits<{
  copyFullJson: [];
  reload: [];
}>();

const formattedJson = computed(() => {
  if (!active || !hasResolvedDetail) {
    return "";
  }
  return formatIntegratedJson(inspection, { compact: false });
});

const jsonByteSummary = computed(() => {
  if (!formattedJson.value) {
    return null;
  }
  const bytes = measureUtf8Bytes(formattedJson.value);
  if (bytes >= 1024) {
    return `${(bytes / 1024).toFixed(1)} KB`;
  }
  return `${bytes} B`;
});

const truncationReasonsText = computed(() =>
  inspection.metadataCollection.truncationReasons.map(formatTruncationReason).join("・"),
);
</script>

<template>
  <div class="meta-tab-body">
    <div v-if="isLoading && !hasResolvedDetail" class="meta-state">
      統合 JSON を生成するためメタデータを取得しています...
    </div>

    <div v-else-if="errorInfo" class="meta-state meta-state--error" role="alert">
      <p class="meta-state-title">
        {{
          errorInfo.kind === "unavailable"
            ? "パッケージのメタデータを取得できませんでした（取得不可）"
            : "メタデータの取得に失敗しました"
        }}
      </p>
      <p class="meta-state-desc">{{ errorInfo.message }}</p>
      <button v-if="androidPlatform" type="button" class="text-btn" @click="emit('reload')">
        再取得
      </button>
    </div>

    <template v-else-if="hasResolvedDetail">
      <div class="meta-json-toolbar">
        <div class="meta-json-meta">
          <span>取得済み全データ（検索・型フィルター非依存）</span>
          <span v-if="jsonByteSummary" class="mono meta-inline-hint">
            {{ inspection.metadataCollection.returnedCount }} 件 / {{ jsonByteSummary }}
          </span>
        </div>
        <button
          type="button"
          class="meta-copy-btn meta-copy-btn--primary"
          @click="emit('copyFullJson')"
        >
          全体 JSON をコピー
        </button>
      </div>

      <div
        v-if="inspection.metadataCollection.truncated"
        class="inline-banner inline-banner--warning meta-truncation-banner"
        role="note"
      >
        <span>
          安全上の取得上限により一部が省略されています（全
          {{ inspection.metadataCollection.totalCount }} 件中
          {{ inspection.metadataCollection.returnedCount }} 件収録
          <template v-if="truncationReasonsText"> / {{ truncationReasonsText }}</template>
          ）。
        </span>
      </div>

      <pre class="meta-json-pre mono"><code>{{ formattedJson }}</code></pre>
    </template>

    <div v-else-if="!androidPlatform" class="meta-state">
      Android 実機環境でのみ統合 JSON を取得できます。
    </div>

    <div v-else class="meta-state">
      <span>メタデータがまだ読み込まれていません。</span>
      <button type="button" class="text-btn" @click="emit('reload')">取得する</button>
    </div>
  </div>
</template>
