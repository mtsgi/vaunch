<script setup lang="ts" vapor>
import { computed } from "vue";
import {
  DISPLAY_COLLAPSE_CHAR_THRESHOLD,
  formatValueNodeForDisplay,
  parseWebApkColorSwatch,
  type ParsedWebApkColorSwatch,
} from "../launcher/metadataInspector";
import type { MetadataErrorInfo, TypedMetadataEntry, WebApkDetailInfo } from "../plugins/launcher";

const {
  webApk,
  extraEntries,
  isLoading,
  errorInfo = null,
  hasResolvedDetail,
  androidPlatform,
  expandedKeys,
} = defineProps<{
  webApk: WebApkDetailInfo | null;
  extraEntries: readonly TypedMetadataEntry[];
  isLoading: boolean;
  errorInfo?: MetadataErrorInfo | null;
  hasResolvedDetail: boolean;
  androidPlatform: boolean;
  expandedKeys: ReadonlySet<string>;
}>();

const emit = defineEmits<{
  copyText: [payload: { text: string; label: string }];
  copyKey: [entry: TypedMetadataEntry];
  copyValue: [entry: TypedMetadataEntry];
  copyEntryJson: [entry: TypedMetadataEntry];
  toggleExpand: [key: string];
  reload: [];
}>();

interface WebApkFieldItem {
  id: string;
  label: string;
  value: string;
  swatch: ParsedWebApkColorSwatch | null;
  collapsible: boolean;
  preview: string;
}

const themeColorSwatch = computed(() => parseWebApkColorSwatch(webApk?.themeColor));

const extendedFields = computed<WebApkFieldItem[]>(() => {
  if (!webApk) {
    return [];
  }
  const items: Array<{ id: string; label: string; raw?: string; isColor?: boolean }> = [
    { id: "webapk.manifestUrl", label: "Manifest URL", raw: webApk.manifestUrl },
    { id: "webapk.manifestId", label: "Manifest ID", raw: webApk.manifestId },
    {
      id: "webapk.backgroundColor",
      label: "Background Color",
      raw: webApk.backgroundColor,
      isColor: true,
    },
    {
      id: "webapk.darkThemeColor",
      label: "Dark Theme Color",
      raw: webApk.darkThemeColor,
      isColor: true,
    },
    {
      id: "webapk.darkBackgroundColor",
      label: "Dark Background Color",
      raw: webApk.darkBackgroundColor,
      isColor: true,
    },
    { id: "webapk.displayMode", label: "Display Mode", raw: webApk.displayMode },
    { id: "webapk.orientation", label: "Orientation", raw: webApk.orientation },
    {
      id: "webapk.runtimeHost",
      label: "ホストブラウザ",
      raw:
        webApk.runtimeHostApplicationName && webApk.runtimeHost
          ? `${webApk.runtimeHostApplicationName} (${webApk.runtimeHost})`
          : (webApk.runtimeHost ?? webApk.runtimeHostApplicationName),
    },
    { id: "webapk.shellApkVersion", label: "Shell APK バージョン", raw: webApk.shellApkVersion },
    { id: "webapk.distributor", label: "Distributor", raw: webApk.distributor },
    {
      id: "webapk.isNewStyleWebApk",
      label: "New Style WebAPK",
      raw: webApk.isNewStyleWebApk !== undefined ? String(webApk.isNewStyleWebApk) : undefined,
    },
    {
      id: "webapk.loggedIntentUrlParam",
      label: "Logged Intent URL Param",
      raw: webApk.loggedIntentUrlParam,
    },
    {
      id: "webapk.iconUrls",
      label: "Icon URLs & Murmur2 Hashes",
      raw: webApk.iconUrlsAndIconMurmur2Hashes,
    },
  ];

  const out: WebApkFieldItem[] = [];
  for (const item of items) {
    if (item.raw === undefined || item.raw.length === 0) {
      continue;
    }
    const collapsible = item.raw.length > DISPLAY_COLLAPSE_CHAR_THRESHOLD;
    out.push({
      id: item.id,
      label: item.label,
      value: item.raw,
      swatch: item.isColor ? parseWebApkColorSwatch(item.raw) : null,
      collapsible,
      preview: collapsible ? `${item.raw.slice(0, DISPLAY_COLLAPSE_CHAR_THRESHOLD)}…` : item.raw,
    });
  }
  return out;
});

const extraDisplayRows = computed(() =>
  extraEntries.map((entry) => ({
    entry,
    display: formatValueNodeForDisplay(entry.value),
  })),
);

function isExpanded(key: string): boolean {
  return expandedKeys.has(key);
}
</script>

<template>
  <div class="meta-tab-body">
    <div v-if="errorInfo" class="meta-state meta-state--error" role="alert">
      <p class="meta-state-title">
        {{
          errorInfo.kind === "unavailable"
            ? "WebAPK メタデータを取得できませんでした（取得不可）"
            : "WebAPK メタデータの取得に失敗しました"
        }}
      </p>
      <p class="meta-state-desc">{{ errorInfo.message }}</p>
      <button v-if="androidPlatform" type="button" class="text-btn" @click="emit('reload')">
        再取得
      </button>
    </div>

    <section aria-label="WebAPK 概要" class="meta-section">
      <h2 class="section-label">WebAPK 概要</h2>
      <dl class="info-list">
        <div class="info-row">
          <dt>startUrl</dt>
          <dd class="mono meta-copyable-row">
            <span class="meta-copyable-text">
              {{
                webApk?.startUrl ??
                  (hasResolvedDetail ? "取得不可（未設定）" : isLoading ? "取得中..." : "取得不可（未取得）")
              }}
            </span>
            <button
              v-if="webApk?.startUrl"
              type="button"
              aria-label="startUrl をコピー"
              class="meta-copy-btn"
              @click="emit('copyText', { text: webApk.startUrl, label: 'startUrl' })"
            >
              コピー
            </button>
          </dd>
        </div>

        <div class="info-row">
          <dt>scope</dt>
          <dd class="mono meta-copyable-row">
            <span class="meta-copyable-text">
              {{
                webApk?.scope ??
                  (hasResolvedDetail ? "取得不可（未設定）" : isLoading ? "取得中..." : "取得不可（未取得）")
              }}
            </span>
            <button
              v-if="webApk?.scope"
              type="button"
              aria-label="scope をコピー"
              class="meta-copy-btn"
              @click="emit('copyText', { text: webApk.scope, label: 'scope' })"
            >
              コピー
            </button>
          </dd>
        </div>

        <div class="info-row">
          <dt>themeColor</dt>
          <dd class="mono meta-copyable-row">
            <span class="meta-color-value-wrap">
              <span
                v-if="themeColorSwatch"
                class="meta-color-swatch"
                :style="{ backgroundColor: themeColorSwatch.cssColor }"
                aria-hidden="true"
              />
              <span class="meta-copyable-text">
                {{
                  webApk?.themeColor ??
                    (hasResolvedDetail ? "取得不可（未設定）" : isLoading ? "取得中..." : "取得不可（未取得）")
                }}
              </span>
              <span
                v-if="themeColorSwatch && themeColorSwatch.normalizedHex !== webApk?.themeColor"
                class="meta-inline-hint"
              >
                ({{ themeColorSwatch.normalizedHex }})
              </span>
            </span>
            <button
              v-if="webApk?.themeColor"
              type="button"
              aria-label="themeColor をコピー"
              class="meta-copy-btn"
              @click="emit('copyText', { text: webApk.themeColor, label: 'themeColor' })"
            >
              コピー
            </button>
          </dd>
        </div>
      </dl>
    </section>

    <section v-if="extendedFields.length > 0" aria-label="WebAPK 拡張情報" class="meta-section">
      <h2 class="section-label">確認できた WebAPK 固有情報</h2>
      <dl class="info-list">
        <div v-for="field in extendedFields" :key="field.id" class="info-row">
          <dt>{{ field.label }}</dt>
          <dd class="mono meta-copyable-row">
            <div class="meta-webapk-value-col">
              <span class="meta-color-value-wrap">
                <span
                  v-if="field.swatch"
                  class="meta-color-swatch"
                  :style="{ backgroundColor: field.swatch.cssColor }"
                  aria-hidden="true"
                />
                <span class="meta-copyable-text">
                  {{ isExpanded(field.id) ? field.value : field.preview }}
                </span>
                <span
                  v-if="field.swatch && field.swatch.normalizedHex !== field.value"
                  class="meta-inline-hint"
                >
                  ({{ field.swatch.normalizedHex }})
                </span>
              </span>
              <button
                v-if="field.collapsible"
                type="button"
                class="meta-expand-btn"
                :aria-expanded="isExpanded(field.id)"
                @click="emit('toggleExpand', field.id)"
              >
                {{
                  isExpanded(field.id)
                    ? "折りたたむ"
                    : `展開（${field.value.length.toLocaleString("ja-JP")} 文字）`
                }}
              </button>
            </div>
            <button
              type="button"
              class="meta-copy-btn"
              :aria-label="`${field.label} をコピー`"
              @click="emit('copyText', { text: field.value, label: field.label })"
            >
              コピー
            </button>
          </dd>
        </div>
      </dl>
    </section>

    <section
      v-if="extraDisplayRows.length > 0"
      aria-label="その他の WebAPK メタデータ"
      class="meta-section"
    >
      <h2 class="section-label">その他の WebAPK メタデータ（{{ extraDisplayRows.length }} 件）</h2>
      <div class="meta-entries">
        <article v-for="row in extraDisplayRows" :key="row.entry.key" class="meta-entry">
          <div class="meta-entry-head">
            <span class="meta-entry-key mono">{{ row.entry.key }}</span>
            <span class="meta-entry-type mono">{{ row.entry.value.androidType }}</span>
          </div>
          <div class="meta-entry-value mono">
            {{ isExpanded(row.entry.key) ? row.display.fullText : row.display.previewText }}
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
    </section>

    <p class="meta-footnote">
      端末内の公開 API および取得済みメタデータのみから表示しています（マニフェスト URL
      へのネットワーク取得は行いません）。元の項目は「メタデータ」タブにも残ります。
    </p>
  </div>
</template>
