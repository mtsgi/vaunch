<script setup lang="ts" vapor>
import { computed } from "vue";
import {
  buildTypeFilterOptions,
  filterMetadataEntries,
  formatTruncationReason,
  formatUnavailableReason,
  formatValueNodeForDisplay,
  getOmittedMetadataCount,
  isAllMetadataEntriesOmitted,
  type FormattedValueDisplay,
  type MetadataTypeFilter,
} from "../launcher/metadataInspector";
import type {
  AppMetadataCollection,
  MetadataErrorInfo,
  TypedMetadataEntry,
} from "../plugins/launcher";

const {
  collection,
  isLoading,
  errorInfo = null,
  hasResolvedDetail,
  androidPlatform,
  isWideLayout,
  searchQuery,
  selectedType,
  expandedKeys,
} = defineProps<{
  collection: AppMetadataCollection;
  isLoading: boolean;
  errorInfo?: MetadataErrorInfo | null;
  hasResolvedDetail: boolean;
  androidPlatform: boolean;
  isWideLayout: boolean;
  searchQuery: string;
  selectedType: MetadataTypeFilter;
  expandedKeys: ReadonlySet<string>;
}>();

const emit = defineEmits<{
  "update:searchQuery": [value: string];
  "update:selectedType": [type: MetadataTypeFilter];
  resetFilters: [];
  toggleExpand: [key: string];
  copyKey: [entry: TypedMetadataEntry];
  copyValue: [entry: TypedMetadataEntry];
  copyEntryJson: [entry: TypedMetadataEntry];
  reload: [];
}>();

interface DisplayRow {
  entry: TypedMetadataEntry;
  display: FormattedValueDisplay;
}

const filterOptions = computed(() => buildTypeFilterOptions(collection.entries, selectedType));

const filteredRows = computed<DisplayRow[]>(() => {
  const matched = filterMetadataEntries(collection.entries, searchQuery, selectedType);
  return matched.map((entry) => ({
    entry,
    display: formatValueNodeForDisplay(entry.value),
  }));
});

const hasActiveFilter = computed(() => searchQuery.trim().length > 0 || selectedType !== "all");

const truncationReasonsText = computed(() =>
  collection.truncationReasons.map(formatTruncationReason).join("・"),
);

const allEntriesOmitted = computed(() => isAllMetadataEntriesOmitted(collection));

const omittedCountForDisplay = computed(() => getOmittedMetadataCount(collection));

function handleSearchInput(event: Event): void {
  const target = event.target as HTMLInputElement;
  emit("update:searchQuery", target.value);
}

function handleClearSearch(): void {
  emit("update:searchQuery", "");
}

function isExpanded(key: string): boolean {
  return expandedKeys.has(key);
}
</script>

<template>
  <div class="meta-tab-body">
    <div v-if="isLoading && !hasResolvedDetail" class="meta-state">
      メタデータを取得しています...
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

    <div
      v-else-if="collection.status === 'unavailable'"
      class="meta-state meta-state--error"
      role="alert"
    >
      <p class="meta-state-title">GET_META_DATA の Bundle を読み取れませんでした（取得不可）</p>
      <p class="meta-state-desc">
        理由: {{ formatUnavailableReason(collection.unavailableReason) }}
      </p>
      <button v-if="androidPlatform" type="button" class="text-btn" @click="emit('reload')">
        再取得
      </button>
    </div>

    <template v-else-if="collection.entries.length > 0">
      <div class="meta-controls">
        <div class="meta-search-field">
          <svg
            aria-hidden="true"
            class="search-icon"
            fill="none"
            height="18"
            stroke="currentColor"
            stroke-linecap="round"
            stroke-linejoin="round"
            stroke-width="1.8"
            viewBox="0 0 24 24"
            width="18"
          >
            <circle cx="11" cy="11" r="7" />
            <path d="m20 20-3.5-3.5" />
          </svg>
          <input
            class="search-input"
            enterkeyhint="search"
            type="search"
            :value="searchQuery"
            aria-label="メタデータのキーや値を検索"
            autocapitalize="off"
            autocomplete="off"
            placeholder="キー・値で検索"
            spellcheck="false"
            @input="handleSearchInput"
          />
          <button
            v-if="searchQuery.length > 0"
            type="button"
            aria-label="メタデータ検索をクリア"
            class="search-clear-btn"
            @mousedown.prevent
            @click="handleClearSearch"
          >
            <svg
              aria-hidden="true"
              fill="none"
              height="18"
              stroke="currentColor"
              stroke-linecap="round"
              stroke-linejoin="round"
              stroke-width="1.8"
              viewBox="0 0 24 24"
              width="18"
            >
              <path d="M18 6 6 18" />
              <path d="m6 6 12 12" />
            </svg>
          </button>
        </div>

        <div aria-label="型フィルター" class="meta-filter-chips" role="group">
          <button
            v-for="opt in filterOptions"
            :key="opt.id"
            type="button"
            class="meta-filter-chip"
            :class="{ 'is-active': selectedType === opt.id }"
            :aria-pressed="selectedType === opt.id"
            @click="emit('update:selectedType', opt.id)"
          >
            <span>{{ opt.label }}</span>
            <span class="meta-filter-chip-count mono">{{ opt.count }}</span>
          </button>
        </div>

        <div class="meta-count-bar">
          <span class="meta-count-text">
            表示 {{ filteredRows.length }} / {{ collection.returnedCount }} 件
            <template v-if="collection.omittedCount > 0">
              （元 {{ collection.totalCount }} 件中 {{ collection.omittedCount }} 件省略）
            </template>
          </span>
          <button
            v-if="hasActiveFilter"
            type="button"
            class="meta-inline-action-btn"
            @click="emit('resetFilters')"
          >
            条件を解除
          </button>
        </div>
      </div>

      <div
        v-if="collection.truncated"
        class="inline-banner inline-banner--warning meta-truncation-banner"
        role="note"
      >
        <span>
          安全上の取得上限に達したため一部データが省略されています
          <template v-if="collection.omittedCount > 0">
            （全 {{ collection.totalCount }} 件中 {{ collection.returnedCount }} 件を取得）
          </template>
          <template v-if="truncationReasonsText"> — 要因: {{ truncationReasonsText }}</template>
        </span>
      </div>

      <div v-if="filteredRows.length === 0" class="meta-state">
        <p class="meta-state-title">
          条件に一致するメタデータがありません（0 / {{ collection.returnedCount }} 件）。
        </p>
        <button type="button" class="text-btn" @click="emit('resetFilters')">
          検索・フィルターを解除
        </button>
      </div>

      <!-- 600 CSS px 以上: テーブル表示 (Q3) -->
      <div v-else-if="isWideLayout" class="meta-table-wrap">
        <table class="meta-table">
          <colgroup>
            <col class="meta-col-key" />
            <col class="meta-col-type" />
            <col class="meta-col-value" />
            <col class="meta-col-actions" />
          </colgroup>
          <thead>
            <tr>
              <th scope="col">キー</th>
              <th scope="col">型</th>
              <th scope="col">値</th>
              <th scope="col">コピー</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="row in filteredRows" :key="row.entry.key" class="meta-table-row">
              <td class="meta-table-cell meta-table-cell--key mono">{{ row.entry.key }}</td>
              <td class="meta-table-cell meta-table-cell--type">
                <span class="meta-entry-type mono">{{ row.entry.value.androidType }}</span>
                <span v-if="row.display.stateBadge" class="meta-state-badge">
                  {{ row.display.stateBadge }}
                </span>
              </td>
              <td class="meta-table-cell meta-table-cell--value">
                <div class="meta-entry-value mono">
                  {{ isExpanded(row.entry.key) ? row.display.fullText : row.display.previewText }}
                </div>
                <div v-if="row.display.resourceRefSummary" class="meta-resource-badge mono">
                  {{ row.display.resourceRefSummary }}
                </div>
                <div v-if="row.display.truncationLabel" class="meta-data-truncation-note">
                  {{ row.display.truncationLabel }}
                </div>
                <div v-if="row.display.isCollapsible" class="meta-collapse-row">
                  <button
                    type="button"
                    class="meta-expand-btn"
                    :aria-expanded="isExpanded(row.entry.key)"
                    @click="emit('toggleExpand', row.entry.key)"
                  >
                    {{
                      isExpanded(row.entry.key)
                        ? "折りたたむ"
                        : `展開（${row.display.charLength.toLocaleString("ja-JP")} 文字）`
                    }}
                  </button>
                </div>
              </td>
              <td class="meta-table-cell meta-table-cell--actions">
                <div class="meta-copy-group">
                  <button
                    type="button"
                    class="meta-copy-btn"
                    :aria-label="`${row.entry.key} のキーをコピー`"
                    @click="emit('copyKey', row.entry)"
                  >
                    キー
                  </button>
                  <button
                    type="button"
                    class="meta-copy-btn"
                    :aria-label="`${row.entry.key} の値をコピー`"
                    @click="emit('copyValue', row.entry)"
                  >
                    値
                  </button>
                  <button
                    type="button"
                    class="meta-copy-btn"
                    :aria-label="`${row.entry.key} の項目 JSON をコピー`"
                    @click="emit('copyEntryJson', row.entry)"
                  >
                    JSON
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>

      <!-- 600 CSS px 未満: 縦積みリスト表示 (Q3) -->
      <div v-else class="meta-entries">
        <article v-for="row in filteredRows" :key="row.entry.key" class="meta-entry">
          <div class="meta-entry-head">
            <span class="meta-entry-key mono">{{ row.entry.key }}</span>
            <span class="meta-entry-type-group">
              <span class="meta-entry-type mono">{{ row.entry.value.androidType }}</span>
              <span v-if="row.display.stateBadge" class="meta-state-badge">
                {{ row.display.stateBadge }}
              </span>
            </span>
          </div>

          <div class="meta-entry-value mono">
            {{ isExpanded(row.entry.key) ? row.display.fullText : row.display.previewText }}
          </div>

          <div v-if="row.display.resourceRefSummary" class="meta-resource-badge mono">
            {{ row.display.resourceRefSummary }}
          </div>

          <div v-if="row.display.truncationLabel" class="meta-data-truncation-note">
            {{ row.display.truncationLabel }}
          </div>

          <div class="meta-entry-footer">
            <button
              v-if="row.display.isCollapsible"
              type="button"
              class="meta-expand-btn"
              :aria-expanded="isExpanded(row.entry.key)"
              @click="emit('toggleExpand', row.entry.key)"
            >
              {{
                isExpanded(row.entry.key)
                  ? "折りたたむ"
                  : `展開（${row.display.charLength.toLocaleString("ja-JP")} 文字）`
              }}
            </button>

            <div class="meta-copy-group">
              <button
                type="button"
                class="meta-copy-btn"
                :aria-label="`${row.entry.key} のキーをコピー`"
                @click="emit('copyKey', row.entry)"
              >
                キー
              </button>
              <button
                type="button"
                class="meta-copy-btn"
                :aria-label="`${row.entry.key} の値をコピー`"
                @click="emit('copyValue', row.entry)"
              >
                値
              </button>
              <button
                type="button"
                class="meta-copy-btn"
                :aria-label="`${row.entry.key} の項目 JSON をコピー`"
                @click="emit('copyEntryJson', row.entry)"
              >
                JSON
              </button>
            </div>
          </div>
        </article>
      </div>
    </template>

    <div
      v-else-if="hasResolvedDetail && allEntriesOmitted"
      class="meta-state meta-state--truncated"
      role="note"
    >
      <p class="meta-state-title">
        安全上の取得上限に達したため、すべてのメタデータ項目が省略されました
      </p>
      <p class="meta-state-desc">
        元の件数: {{ collection.totalCount }} 件 / 省略件数: {{ omittedCountForDisplay }} 件（取得 0
        件）
      </p>
      <p class="meta-state-desc">省略理由: {{ truncationReasonsText || "安全上の取得上限" }}</p>
      <button v-if="androidPlatform" type="button" class="text-btn" @click="emit('reload')">
        再取得
      </button>
    </div>

    <div v-else-if="hasResolvedDetail" class="meta-state">
      取得成功: このアプリには GET_META_DATA エントリがありません（0 件）。
    </div>

    <div v-else-if="!androidPlatform" class="meta-state">
      Android 実機環境でのみ GET_META_DATA を取得できます。
    </div>

    <div v-else class="meta-state">
      <span>メタデータがまだ読み込まれていません。</span>
      <button type="button" class="text-btn" @click="emit('reload')">取得する</button>
    </div>
  </div>
</template>
