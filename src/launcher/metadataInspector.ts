import type {
  AppBasicInfo,
  AppMetadataCollection,
  AppMetadataEntry,
  AppMetadataResult,
  InspectedInstallSource,
  InspectedTimestampField,
  LauncherApp,
  MetadataExtractionLimits,
  MetadataTruncationReason,
  MetadataUnavailableReason,
  MetadataValueNode,
  PackageAvailabilityState,
  TypedMetadataEntry,
  WebApkDetailInfo,
} from "../plugins/launcher";

export const MAX_CLIPBOARD_BYTES = 393_216; // 384 KB UTF-8 (matches native guard)
export const DISPLAY_COLLAPSE_CHAR_THRESHOLD = 160;
export const DISPLAY_COLLAPSE_LINE_THRESHOLD = 3;
export const DISPLAY_COLLAPSE_STRUCTURED_ITEMS_THRESHOLD = 3;

export const DEFAULT_EXTRACTION_LIMITS: MetadataExtractionLimits = {
  maxTopLevelEntries: 500,
  maxStringLength: 16_384,
  maxCollectionItems: 100,
  maxByteArrayBytes: 256,
  maxNestedBundleEntries: 100,
  maxNestingDepth: 6,
  maxPayloadBytes: 262_144,
};

export type MetadataTabId = "basic" | "metadata" | "webapk" | "json";

export type MetadataTypeFilter =
  | "all"
  | "string"
  | "boolean"
  | "integer"
  | "long"
  | "float"
  | "double"
  | "bundle"
  | "array_list"
  | "null"
  | "resource_ref"
  | "other";

export interface MetadataTypeFilterOption {
  id: MetadataTypeFilter;
  label: string;
  count: number;
}

export interface NormalizedMetadataInspection {
  schemaVersion: number;
  inspectedAtIso: string | null;
  basicInfo: AppBasicInfo;
  metadataCollection: AppMetadataCollection;
  /** 通常アプリは null */
  webApk: WebApkDetailInfo | null;
}

export interface FormattedValueDisplay {
  fullText: string;
  previewText: string;
  isCollapsible: boolean;
  isStructured: boolean;
  charLength: number;
  lineCount: number;
  isTruncatedData: boolean;
  truncationLabel: string | null;
  resourceRefSummary: string | null;
  stateBadge: string | null;
}

export interface ParsedWebApkColorSwatch {
  raw: string;
  cssColor: string;
  normalizedHex: string;
  alpha: number;
}

export interface PreparedClipboardPayload {
  text: string;
  utf8Bytes: number;
  compactFallback: boolean;
  fitsLimit: boolean;
}

const CANONICAL_FILTER_ORDER: ReadonlyArray<{ id: MetadataTypeFilter; label: string }> = [
  { id: "all", label: "すべて" },
  { id: "string", label: "String" },
  { id: "boolean", label: "Boolean" },
  { id: "integer", label: "Integer" },
  { id: "long", label: "Long" },
  { id: "float", label: "Float" },
  { id: "double", label: "Double" },
  { id: "bundle", label: "Bundle" },
  { id: "array_list", label: "配列 / List" },
  { id: "null", label: "null" },
  { id: "resource_ref", label: "リソース参照" },
  { id: "other", label: "その他 / 状態" },
];

export function getAvailableMetadataTabs(isWebApk: boolean): MetadataTabId[] {
  return isWebApk ? ["basic", "metadata", "webapk", "json"] : ["basic", "metadata", "json"];
}

export function reconcileMetadataTab(current: MetadataTabId, isWebApk: boolean): MetadataTabId {
  if (current === "webapk" && !isWebApk) {
    return "basic";
  }
  return current;
}

export function measureUtf8Bytes(text: string): number {
  return new TextEncoder().encode(text).length;
}

/**
 * 既存レガシー形式・未取得状態・v2 ネイティブ応答をすべて単一の正規化モデルへ揃える。
 */
export function normalizeMetadataInspection(
  app: LauncherApp,
  detail?: AppMetadataResult | null,
): NormalizedMetadataInspection {
  const basicInfo: AppBasicInfo = detail?.basicInfo
    ? {
        ...detail.basicInfo,
        label: detail.basicInfo.label || app.label,
        packageName: detail.basicInfo.packageName || app.packageName,
        componentName: detail.basicInfo.componentName || app.componentName,
      }
    : buildFallbackBasicInfo(app);

  let metadataCollection: AppMetadataCollection;
  if (detail?.metadataCollection) {
    metadataCollection = detail.metadataCollection;
  } else {
    const legacyRecord: Record<string, AppMetadataEntry> | undefined =
      detail?.metadata ?? detail?.webApk?.metadata ?? app.metadata ?? app.webApk?.metadata;
    metadataCollection = convertLegacyRecordToCollection(legacyRecord, detail?.metadataStatus);
  }

  let webApk: WebApkDetailInfo | null = null;
  if (app.isWebApk) {
    const src: Partial<WebApkDetailInfo> = detail?.webApk ?? app.webApk ?? {};
    webApk = {
      ...(typeof src.startUrl === "string" ? { startUrl: src.startUrl } : {}),
      ...(typeof src.scope === "string" ? { scope: src.scope } : {}),
      ...(typeof src.themeColor === "string" ? { themeColor: src.themeColor } : {}),
      ...(typeof src.darkThemeColor === "string" ? { darkThemeColor: src.darkThemeColor } : {}),
      ...(typeof src.backgroundColor === "string" ? { backgroundColor: src.backgroundColor } : {}),
      ...(typeof src.darkBackgroundColor === "string"
        ? { darkBackgroundColor: src.darkBackgroundColor }
        : {}),
      ...(typeof src.manifestUrl === "string" ? { manifestUrl: src.manifestUrl } : {}),
      ...(typeof src.manifestId === "string" ? { manifestId: src.manifestId } : {}),
      ...(typeof src.displayMode === "string" ? { displayMode: src.displayMode } : {}),
      ...(typeof src.orientation === "string" ? { orientation: src.orientation } : {}),
      ...(typeof src.runtimeHost === "string" ? { runtimeHost: src.runtimeHost } : {}),
      ...(typeof src.runtimeHostApplicationName === "string"
        ? { runtimeHostApplicationName: src.runtimeHostApplicationName }
        : {}),
      ...(typeof src.shellApkVersion === "string" ? { shellApkVersion: src.shellApkVersion } : {}),
      ...(typeof src.distributor === "string" ? { distributor: src.distributor } : {}),
      ...(typeof src.isNewStyleWebApk === "boolean"
        ? { isNewStyleWebApk: src.isNewStyleWebApk }
        : {}),
      ...(typeof src.loggedIntentUrlParam === "string"
        ? { loggedIntentUrlParam: src.loggedIntentUrlParam }
        : {}),
      ...(typeof src.iconUrlsAndIconMurmur2Hashes === "string"
        ? { iconUrlsAndIconMurmur2Hashes: src.iconUrlsAndIconMurmur2Hashes }
        : {}),
      extraKeys: Array.isArray(src.extraKeys) ? src.extraKeys : [],
    };
  }

  return {
    schemaVersion: detail?.schemaVersion ?? 2,
    inspectedAtIso: detail?.inspectedAtIso ?? null,
    basicInfo,
    metadataCollection,
    webApk,
  };
}

function buildFallbackBasicInfo(app: LauncherApp): AppBasicInfo {
  return {
    label: app.label,
    packageName: app.packageName,
    componentName: app.componentName,
    isSystemApp: app.isSystemApp ?? null,
    isUpdatedSystemApp: null,
    isWebApk: app.isWebApk,
    versionName: { status: "unavailable", value: null, unavailableReason: "missing" },
    versionCode: {
      status: "unavailable",
      value: null,
      sourceApi: "unavailable",
      unavailableReason: "missing",
    },
    targetSdkVersion:
      app.targetSdkVersion !== undefined
        ? { status: "ok", value: app.targetSdkVersion }
        : { status: "unavailable", value: null, unavailableReason: "missing" },
    minSdkVersion: { status: "unavailable", value: null, unavailableReason: "missing" },
    firstInstallTime: {
      status: "unavailable",
      epochMs: null,
      iso: null,
      unavailableReason: "missing",
    },
    lastUpdateTime: {
      status: "unavailable",
      epochMs: null,
      iso: null,
      unavailableReason: "missing",
    },
    installSource: {
      status: "unavailable",
      installingPackageName: null,
      installingPackageLabel: null,
      initiatingPackageName: null,
      originatingPackageName: null,
      updateOwnerPackageName: null,
      packageSource: null,
      packageSourceCode: null,
      sourceApi: "unavailable",
      unavailableReason: "missing",
    },
  };
}

function convertLegacyRecordToCollection(
  record?: Record<string, AppMetadataEntry>,
  statusHint?: "ok" | "empty" | "unavailable",
): AppMetadataCollection {
  if (!record) {
    return {
      status: statusHint === "unavailable" ? "unavailable" : "empty",
      totalCount: 0,
      returnedCount: 0,
      omittedCount: 0,
      truncated: false,
      truncationReasons: [],
      limits: DEFAULT_EXTRACTION_LIMITS,
      entries: [],
    };
  }
  const entries: TypedMetadataEntry[] = Object.keys(record)
    .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0))
    .map((key) => {
      const legacy = record[key];
      const node: MetadataValueNode =
        legacy.type === "null"
          ? { kind: "null", androidType: "null", value: null }
          : legacy.type === "Boolean"
            ? { kind: "boolean", androidType: "Boolean", value: legacy.value === "true" }
            : legacy.type === "Integer" && /^-?\d+$/.test(legacy.value)
              ? { kind: "integer", androidType: "Integer", value: Number(legacy.value) }
              : legacy.type === "Long" && /^-?\d+$/.test(legacy.value)
                ? { kind: "long", androidType: "Long", value: legacy.value }
                : { kind: "string", androidType: legacy.type || "String", value: legacy.value };
      return { key, value: node };
    });

  return {
    status: entries.length > 0 ? "ok" : "empty",
    totalCount: entries.length,
    returnedCount: entries.length,
    omittedCount: 0,
    truncated: false,
    truncationReasons: [],
    limits: DEFAULT_EXTRACTION_LIMITS,
    entries,
  };
}

/**
 * WebAPK の extraKeys に対応する TypedMetadataEntry を元の metadataCollection.entries から安全に解決する。
 */
export function resolveWebApkExtraEntries(
  inspection: NormalizedMetadataInspection,
): TypedMetadataEntry[] {
  const keys = inspection.webApk?.extraKeys;
  if (!keys || keys.length === 0) {
    return [];
  }
  const entryMap = new Map<string, TypedMetadataEntry>();
  for (const entry of inspection.metadataCollection.entries) {
    entryMap.set(entry.key, entry);
  }
  const resolved: TypedMetadataEntry[] = [];
  for (const key of keys) {
    const found = entryMap.get(key);
    if (found) {
      resolved.push(found);
    }
  }
  return resolved;
}

// ====================
// Formatting & Display Collapse (Presentation Only)
// ====================

function formatNodeAsReadableLines(node: MetadataValueNode, indent = 0): string {
  const pad = "  ".repeat(indent);
  const childPad = "  ".repeat(indent + 1);
  switch (node.kind) {
    case "string":
    case "char_sequence":
    case "char":
      return node.value;
    case "boolean":
      return node.value ? "true" : "false";
    case "byte":
    case "short":
      return String(node.value);
    case "integer":
      return String(node.value);
    case "long":
      return node.value;
    case "float":
    case "double":
      if (node.numberState !== "finite") {
        return `${node.raw} (${formatFloatingStateLabel(node.numberState)})`;
      }
      return node.raw;
    case "null":
      return "null";
    case "byte_array": {
      const header = `byte[${node.totalLength}]`;
      if (node.bytes.length === 0) {
        return `${header} []`;
      }
      const suffix = node.truncated ? ` ... (+${node.omittedCount} bytes 省略)` : "";
      return `${header} ${node.hexPreview}${suffix}`;
    }
    case "array":
    case "list": {
      const header = `${node.androidType} (${node.totalLength} 件)`;
      if (node.items.length === 0) {
        return `${header} []`;
      }
      const lines = node.items.map((item, idx) => {
        const rendered = formatNodeAsReadableLines(item, indent + 1);
        return `${childPad}[${idx}] (${item.androidType}): ${rendered}`;
      });
      if (node.truncated && node.omittedCount > 0) {
        lines.push(`${childPad}... (上限により ${node.omittedCount} 要素を省略)`);
      }
      return `${header}\n${lines.join("\n")}`;
    }
    case "bundle": {
      const header = `Bundle (${node.totalCount} 件)`;
      if (node.entries.length === 0) {
        return `${header} {}`;
      }
      const lines = node.entries.map((child) => {
        const rendered = formatNodeAsReadableLines(child.value, indent + 1);
        return `${childPad}${child.key} (${child.value.androidType}): ${rendered}`;
      });
      if (node.truncated && node.omittedCount > 0) {
        lines.push(`${childPad}... (上限により ${node.omittedCount} 件を省略)`);
      }
      return `${header}\n${lines.join("\n")}`;
    }
    case "unsupported":
      return `[未対応型: ${node.androidType}]`;
    case "unavailable":
      return node.reason === "cyclic_reference"
        ? `[循環参照: ${node.androidType}]`
        : `[読み取り不可: ${node.androidType}]`;
    case "truncated":
      return `[取得上限により省略: ${formatTruncationReason(node.truncationReason)}]`;
    default: {
      const _exhaustive: never = node;
      return `${pad}${String(_exhaustive)}`;
    }
  }
}

export function formatFloatingStateLabel(
  state: MetadataValueNode extends never ? never : string,
): string {
  switch (state) {
    case "nan":
      return "非有限数 NaN";
    case "positive_infinity":
      return "非有限数 +Infinity";
    case "negative_infinity":
      return "非有限数 -Infinity";
    default:
      return state;
  }
}

function hasAnyNestedTruncation(node: MetadataValueNode): boolean {
  if (node.truncated) {
    return true;
  }
  if (node.kind === "array" || node.kind === "list") {
    return node.items.some(hasAnyNestedTruncation);
  }
  if (node.kind === "bundle") {
    return node.entries.some((child) => hasAnyNestedTruncation(child.value));
  }
  return false;
}

function buildNodeTruncationLabel(node: MetadataValueNode): string | null {
  if (node.kind === "string" || node.kind === "char_sequence") {
    if (node.truncated && node.originalLength !== undefined && node.returnedLength !== undefined) {
      return `取得上限により省略（元 ${node.originalLength.toLocaleString("ja-JP")} 文字中 ${node.returnedLength.toLocaleString("ja-JP")} 文字を取得）`;
    }
  }
  if (node.kind === "array" || node.kind === "list") {
    if (node.truncated && node.omittedCount > 0) {
      return `取得上限により ${node.omittedCount.toLocaleString("ja-JP")} 要素を省略（全 ${node.totalLength.toLocaleString("ja-JP")} 要素）`;
    }
  }
  if (node.kind === "byte_array") {
    if (node.truncated && node.omittedCount > 0) {
      return `取得上限により ${node.omittedCount.toLocaleString("ja-JP")} バイトを省略（全 ${node.totalLength.toLocaleString("ja-JP")} バイト）`;
    }
  }
  if (node.kind === "bundle") {
    if (node.truncated && node.omittedCount > 0) {
      return `取得上限により ${node.omittedCount.toLocaleString("ja-JP")} 件を省略（全 ${node.totalCount.toLocaleString("ja-JP")} 件）`;
    }
  }
  if (node.kind === "truncated") {
    return `取得上限により省略（${formatTruncationReason(node.truncationReason)}）`;
  }
  if (hasAnyNestedTruncation(node)) {
    return "ネスト内に取得上限による省略が含まれます";
  }
  return null;
}

export function formatValueNodeForDisplay(node: MetadataValueNode): FormattedValueDisplay {
  const fullText = formatNodeAsReadableLines(node);
  const lines = fullText.split("\n");
  const lineCount = lines.length;
  const charLength = fullText.length;
  const isStructured =
    node.kind === "bundle" ||
    node.kind === "array" ||
    node.kind === "list" ||
    node.kind === "byte_array";

  const structuredItemCount =
    node.kind === "bundle"
      ? node.entries.length
      : node.kind === "array" || node.kind === "list"
        ? node.items.length
        : 0;

  const isCollapsible = isStructured
    ? lineCount > DISPLAY_COLLAPSE_LINE_THRESHOLD + 1 ||
      charLength > DISPLAY_COLLAPSE_CHAR_THRESHOLD ||
      structuredItemCount > DISPLAY_COLLAPSE_STRUCTURED_ITEMS_THRESHOLD
    : lineCount > DISPLAY_COLLAPSE_LINE_THRESHOLD || charLength > DISPLAY_COLLAPSE_CHAR_THRESHOLD;

  let previewText = fullText;
  if (isCollapsible) {
    const maxLines = isStructured
      ? DISPLAY_COLLAPSE_LINE_THRESHOLD + 1
      : DISPLAY_COLLAPSE_LINE_THRESHOLD;
    const clippedLines = lines.slice(0, maxLines).join("\n");
    if (clippedLines.length > DISPLAY_COLLAPSE_CHAR_THRESHOLD) {
      previewText = `${clippedLines.slice(0, DISPLAY_COLLAPSE_CHAR_THRESHOLD)}…`;
    } else if (lines.length > maxLines) {
      previewText = `${clippedLines}\n…`;
    } else {
      previewText = `${clippedLines}…`;
    }
  }

  let resourceRefSummary: string | null = null;
  if (node.kind === "integer" && node.resourceRef) {
    const ref = node.resourceRef;
    resourceRefSummary = ref.name
      ? `リソース参照: ${ref.name} (${ref.hexId})`
      : `リソース参照: ${ref.hexId}`;
  }

  let stateBadge: string | null = null;
  if (node.kind === "null") {
    stateBadge = "null";
  } else if (node.kind === "unsupported") {
    stateBadge = "未対応型";
  } else if (node.kind === "unavailable") {
    stateBadge = node.reason === "cyclic_reference" ? "循環参照" : "読取不可";
  } else if (node.kind === "truncated") {
    stateBadge = "上限省略";
  } else if ((node.kind === "float" || node.kind === "double") && node.numberState !== "finite") {
    stateBadge = "非有限数";
  }

  const truncationLabel = buildNodeTruncationLabel(node);

  return {
    fullText,
    previewText,
    isCollapsible,
    isStructured,
    charLength,
    lineCount,
    isTruncatedData: truncationLabel !== null,
    truncationLabel,
    resourceRefSummary,
    stateBadge,
  };
}

/**
 * 「値をコピー」用の取得済み全文を返す（表示上の折りたたみの影響を一切受けない）。
 */
export function formatValueNodeForCopy(node: MetadataValueNode): string {
  switch (node.kind) {
    case "string":
    case "char_sequence":
    case "char":
      return node.value;
    case "boolean":
      return node.value ? "true" : "false";
    case "byte":
    case "short":
    case "integer":
      return String(node.value);
    case "long":
      return node.value;
    case "float":
    case "double":
      return node.raw;
    case "null":
      return "null";
    case "array":
    case "list":
    case "byte_array":
    case "bundle":
    case "unsupported":
    case "unavailable":
    case "truncated":
      return JSON.stringify(serializeValueNodeForJson(node), null, 2);
  }
}

// ====================
// Typed JSON Builders (Q7 & Q8)
// ====================

export function serializeValueNodeForJson(node: MetadataValueNode): Record<string, unknown> {
  const base: Record<string, unknown> = {
    kind: node.kind,
    androidType: node.androidType,
  };
  if (node.truncated) {
    base.truncated = true;
  }
  if (node.truncationReason) {
    base.truncationReason = node.truncationReason;
  }

  switch (node.kind) {
    case "string":
    case "char_sequence":
      base.value = node.value;
      if (node.originalLength !== undefined) base.originalLength = node.originalLength;
      if (node.returnedLength !== undefined) base.returnedLength = node.returnedLength;
      return base;
    case "boolean":
    case "byte":
    case "short":
    case "char":
    case "long":
      base.value = node.value;
      return base;
    case "integer":
      base.value = node.value;
      if (node.resourceRef) {
        base.resourceRef = { ...node.resourceRef };
      }
      return base;
    case "float":
    case "double":
      base.numberState = node.numberState;
      base.value = node.value;
      base.raw = node.raw;
      return base;
    case "null":
      base.value = null;
      return base;
    case "array":
    case "list":
      base.elementType = node.elementType;
      base.totalLength = node.totalLength;
      base.omittedCount = node.omittedCount;
      base.items = node.items.map(serializeValueNodeForJson);
      return base;
    case "byte_array":
      base.totalLength = node.totalLength;
      base.omittedCount = node.omittedCount;
      base.bytes = [...node.bytes];
      base.hexPreview = node.hexPreview;
      return base;
    case "bundle":
      base.totalCount = node.totalCount;
      base.omittedCount = node.omittedCount;
      base.entries = node.entries.map(buildEntryJsonObject);
      return base;
    case "unsupported":
    case "unavailable":
      base.value = null;
      base.reason = node.reason;
      return base;
    case "truncated":
      base.value = null;
      return base;
  }
}

export function buildEntryJsonObject(entry: TypedMetadataEntry): Record<string, unknown> {
  return {
    key: entry.key,
    ...serializeValueNodeForJson(entry.value),
  };
}

export function formatEntryJsonForCopy(entry: TypedMetadataEntry): string {
  return JSON.stringify(buildEntryJsonObject(entry), null, 2);
}

/**
 * basicInfo / metadata（検索・フィルター非依存の全取得エントリ）/ webApk（通常アプリは null）を統合した
 * 構造化 JSON オブジェクトを生成する。
 */
export function buildIntegratedJsonDocument(
  inspection: NormalizedMetadataInspection,
): Record<string, unknown> {
  const col = inspection.metadataCollection;
  const webApkDoc =
    inspection.webApk === null
      ? null
      : {
          startUrl: inspection.webApk.startUrl ?? null,
          scope: inspection.webApk.scope ?? null,
          themeColor: inspection.webApk.themeColor ?? null,
          ...(inspection.webApk.darkThemeColor !== undefined
            ? { darkThemeColor: inspection.webApk.darkThemeColor }
            : {}),
          ...(inspection.webApk.backgroundColor !== undefined
            ? { backgroundColor: inspection.webApk.backgroundColor }
            : {}),
          ...(inspection.webApk.darkBackgroundColor !== undefined
            ? { darkBackgroundColor: inspection.webApk.darkBackgroundColor }
            : {}),
          ...(inspection.webApk.manifestUrl !== undefined
            ? { manifestUrl: inspection.webApk.manifestUrl }
            : {}),
          ...(inspection.webApk.manifestId !== undefined
            ? { manifestId: inspection.webApk.manifestId }
            : {}),
          ...(inspection.webApk.displayMode !== undefined
            ? { displayMode: inspection.webApk.displayMode }
            : {}),
          ...(inspection.webApk.orientation !== undefined
            ? { orientation: inspection.webApk.orientation }
            : {}),
          ...(inspection.webApk.runtimeHost !== undefined
            ? { runtimeHost: inspection.webApk.runtimeHost }
            : {}),
          ...(inspection.webApk.runtimeHostApplicationName !== undefined
            ? { runtimeHostApplicationName: inspection.webApk.runtimeHostApplicationName }
            : {}),
          ...(inspection.webApk.shellApkVersion !== undefined
            ? { shellApkVersion: inspection.webApk.shellApkVersion }
            : {}),
          ...(inspection.webApk.distributor !== undefined
            ? { distributor: inspection.webApk.distributor }
            : {}),
          ...(inspection.webApk.isNewStyleWebApk !== undefined
            ? { isNewStyleWebApk: inspection.webApk.isNewStyleWebApk }
            : {}),
          ...(inspection.webApk.loggedIntentUrlParam !== undefined
            ? { loggedIntentUrlParam: inspection.webApk.loggedIntentUrlParam }
            : {}),
          ...(inspection.webApk.iconUrlsAndIconMurmur2Hashes !== undefined
            ? { iconUrlsAndIconMurmur2Hashes: inspection.webApk.iconUrlsAndIconMurmur2Hashes }
            : {}),
          extraKeys: [...(inspection.webApk.extraKeys ?? [])],
        };

  return {
    schemaVersion: inspection.schemaVersion,
    inspectedAt: inspection.inspectedAtIso,
    basicInfo: inspection.basicInfo,
    metadata: {
      status: col.status,
      ...(col.unavailableReason ? { unavailableReason: col.unavailableReason } : {}),
      totalCount: col.totalCount,
      returnedCount: col.returnedCount,
      omittedCount: col.omittedCount,
      truncated: col.truncated,
      truncationReasons: [...col.truncationReasons],
      limits: { ...col.limits },
      entries: col.entries.map(buildEntryJsonObject),
    },
    webApk: webApkDoc,
  };
}

export function formatIntegratedJson(
  inspection: NormalizedMetadataInspection,
  options?: { compact?: boolean },
): string {
  const doc = buildIntegratedJsonDocument(inspection);
  return options?.compact ? JSON.stringify(doc) : JSON.stringify(doc, null, 2);
}

/**
 * クリップボード転送上限を考慮して統合 JSON 文字列を準備する。
 * 整形 JSON が上限を超える場合は自動的にコンパクト JSON へフォールバックする。
 */
export function prepareIntegratedJsonForClipboard(
  inspection: NormalizedMetadataInspection,
  maxBytes: number = MAX_CLIPBOARD_BYTES,
): PreparedClipboardPayload {
  const pretty = formatIntegratedJson(inspection, { compact: false });
  const prettyBytes = measureUtf8Bytes(pretty);
  if (prettyBytes <= maxBytes) {
    return {
      text: pretty,
      utf8Bytes: prettyBytes,
      compactFallback: false,
      fitsLimit: true,
    };
  }
  const compact = formatIntegratedJson(inspection, { compact: true });
  const compactBytes = measureUtf8Bytes(compact);
  return {
    text: compact,
    utf8Bytes: compactBytes,
    compactFallback: true,
    fitsLimit: compactBytes <= maxBytes,
  };
}

// ====================
// Search & Type Filter (Q6)
// ====================

export function classifyPrimaryTypeFilter(entry: TypedMetadataEntry): MetadataTypeFilter {
  switch (entry.value.kind) {
    case "string":
    case "char_sequence":
    case "char":
      return "string";
    case "boolean":
      return "boolean";
    case "integer":
    case "byte":
    case "short":
      return "integer";
    case "long":
      return "long";
    case "float":
      return "float";
    case "double":
      return "double";
    case "bundle":
      return "bundle";
    case "array":
    case "list":
    case "byte_array":
      return "array_list";
    case "null":
      return "null";
    case "unsupported":
    case "unavailable":
    case "truncated":
      return "other";
  }
}

export function matchesMetadataTypeFilter(
  entry: TypedMetadataEntry,
  filter: MetadataTypeFilter,
): boolean {
  if (filter === "all") {
    return true;
  }
  if (filter === "resource_ref") {
    return entry.value.kind === "integer" && entry.value.resourceRef !== undefined;
  }
  return classifyPrimaryTypeFilter(entry) === filter;
}

export function buildTypeFilterOptions(
  entries: readonly TypedMetadataEntry[],
  selectedFilter: MetadataTypeFilter,
): MetadataTypeFilterOption[] {
  const counts = new Map<MetadataTypeFilter, number>();
  for (const item of CANONICAL_FILTER_ORDER) {
    counts.set(item.id, 0);
  }
  counts.set("all", entries.length);

  for (const entry of entries) {
    const primary = classifyPrimaryTypeFilter(entry);
    counts.set(primary, (counts.get(primary) ?? 0) + 1);
    if (entry.value.kind === "integer" && entry.value.resourceRef !== undefined) {
      counts.set("resource_ref", (counts.get("resource_ref") ?? 0) + 1);
    }
  }

  return CANONICAL_FILTER_ORDER.filter(
    (item) => item.id === "all" || item.id === selectedFilter || (counts.get(item.id) ?? 0) > 0,
  ).map((item) => ({
    id: item.id,
    label: item.label,
    count: counts.get(item.id) ?? 0,
  }));
}

export function buildEntrySearchText(entry: TypedMetadataEntry): string {
  const parts: string[] = [entry.key, entry.value.androidType];
  const display = formatValueNodeForDisplay(entry.value);
  parts.push(display.fullText);
  if (entry.value.kind === "integer" && entry.value.resourceRef) {
    parts.push(entry.value.resourceRef.hexId);
    if (entry.value.resourceRef.name) {
      parts.push(entry.value.resourceRef.name);
    }
  }
  return parts.join("\n").toLowerCase();
}

export function filterMetadataEntries(
  entries: readonly TypedMetadataEntry[],
  query: string,
  selectedType: MetadataTypeFilter,
): TypedMetadataEntry[] {
  const normalizedQuery = query.trim().toLowerCase();
  return entries.filter((entry) => {
    if (!matchesMetadataTypeFilter(entry, selectedType)) {
      return false;
    }
    if (normalizedQuery.length === 0) {
      return true;
    }
    return buildEntrySearchText(entry).includes(normalizedQuery);
  });
}

// ====================
// WebAPK Color Validation (Q5)
// ====================

const CHROMIUM_INVALID_COLOR_SENTINEL = 0x80000000n; // 2147483648L
const MAX_UNSIGNED_32BIT = 0xffffffffn;

function toHexByte(value: number): string {
  return value.toString(16).toUpperCase().padStart(2, "0");
}

function buildSwatchFromArgb(
  raw: string,
  a: number,
  r: number,
  g: number,
  b: number,
): ParsedWebApkColorSwatch {
  const alphaRatio = Math.round((a / 255) * 1000) / 1000;
  const cssColor = a === 255 ? `rgb(${r}, ${g}, ${b})` : `rgba(${r}, ${g}, ${b}, ${alphaRatio})`;
  const normalizedHex =
    a === 255
      ? `#${toHexByte(r)}${toHexByte(g)}${toHexByte(b)}`
      : `#${toHexByte(a)}${toHexByte(r)}${toHexByte(g)}${toHexByte(b)}`;
  return { raw, cssColor, normalizedHex, alpha: alphaRatio };
}

/**
 * WebAPK 色値（#RGB / #RRGGBB / Android #AARRGGBB / Chromium "4294967295L" / 符号付き32bit ARGB）を
 * 保守的に検証し、妥当な場合のみ色見本情報を返す。元値は常に保持する。
 */
export function parseWebApkColorSwatch(raw: string | undefined): ParsedWebApkColorSwatch | null {
  if (typeof raw !== "string") {
    return null;
  }
  const trimmed = raw.trim();
  if (trimmed.length === 0) {
    return null;
  }

  // #RGB
  const hex3 = /^#([0-9a-fA-F]{3})$/.exec(trimmed);
  if (hex3) {
    const [rHex, gHex, bHex] = hex3[1].split("");
    return buildSwatchFromArgb(
      raw,
      255,
      parseInt(rHex + rHex, 16),
      parseInt(gHex + gHex, 16),
      parseInt(bHex + bHex, 16),
    );
  }

  // #RRGGBB
  const hex6 = /^#([0-9a-fA-F]{6})$/.exec(trimmed);
  if (hex6) {
    const h = hex6[1];
    return buildSwatchFromArgb(
      raw,
      255,
      parseInt(h.slice(0, 2), 16),
      parseInt(h.slice(2, 4), 16),
      parseInt(h.slice(4, 6), 16),
    );
  }

  // Android #AARRGGBB
  const hex8 = /^#([0-9a-fA-F]{8})$/.exec(trimmed);
  if (hex8) {
    const h = hex8[1];
    return buildSwatchFromArgb(
      raw,
      parseInt(h.slice(0, 2), 16),
      parseInt(h.slice(2, 4), 16),
      parseInt(h.slice(4, 6), 16),
      parseInt(h.slice(6, 8), 16),
    );
  }

  // Chromium WebAPK unsigned 32-bit ARGB with trailing "L" (e.g. "4282562691L")
  const longL = /^(\d+)[lL]$/.exec(trimmed);
  if (longL) {
    try {
      const value = BigInt(longL[1]);
      if (value < 0n || value > MAX_UNSIGNED_32BIT || value === CHROMIUM_INVALID_COLOR_SENTINEL) {
        return null;
      }
      const n = Number(value);
      const a = (n >>> 24) & 0xff;
      const r = (n >>> 16) & 0xff;
      const g = (n >>> 8) & 0xff;
      const b = n & 0xff;
      return buildSwatchFromArgb(raw, a, r, g, b);
    } catch {
      return null;
    }
  }

  // Signed 32-bit Android ColorInt (negative values -2147483647..-1, excluding 0x80000000 sentinel)
  const signedInt = /^(-\d+)$/.exec(trimmed);
  if (signedInt) {
    try {
      const value = BigInt(signedInt[1]);
      if (value <= -2147483648n || value >= 0n) {
        return null;
      }
      const unsigned = Number(BigInt.asUintN(32, value));
      const a = (unsigned >>> 24) & 0xff;
      const r = (unsigned >>> 16) & 0xff;
      const g = (unsigned >>> 8) & 0xff;
      const b = unsigned & 0xff;
      return buildSwatchFromArgb(raw, a, r, g, b);
    } catch {
      return null;
    }
  }

  return null;
}

// ====================
// Display Labels & Localization Helpers
// ====================

const localDateTimeFormatter = new Intl.DateTimeFormat("ja-JP", {
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
  hour12: false,
});

export function formatUnavailableReason(reason?: MetadataUnavailableReason): string {
  switch (reason) {
    case "missing":
      return "未設定";
    case "api_unsupported":
      return "OS API 非対応";
    case "restricted":
      return "アクセス制限";
    case "not_found":
      return "参照不可";
    case "invalid":
      return "値不正";
    case "unreadable":
      return "読み取り不可";
    case "cyclic_reference":
      return "循環参照";
    case "error":
      return "取得エラー";
    default:
      return "不明";
  }
}

export function formatTruncationReason(reason: MetadataTruncationReason): string {
  switch (reason) {
    case "max_entries":
      return "件数上限";
    case "max_string_length":
      return "文字列長上限";
    case "max_items":
      return "配列・リスト要素数上限";
    case "max_bytes":
      return "バイト配列上限";
    case "max_depth":
      return "ネスト深度上限";
    case "max_payload_budget":
      return "転送サイズ上限";
  }
}

export function formatTimestampForDisplay(field: InspectedTimestampField): string {
  if (field.status !== "ok" || field.epochMs === null) {
    return `取得不可（${formatUnavailableReason(field.unavailableReason)}）`;
  }
  const date = new Date(field.epochMs);
  if (Number.isNaN(date.getTime())) {
    return field.iso ?? "取得不可（値不正）";
  }
  return localDateTimeFormatter.format(date);
}

export function formatPackageSourceLabel(source: string | null): string | null {
  switch (source) {
    case "store":
      return "ストア (store)";
    case "local_file":
      return "ローカルファイル (local_file)";
    case "downloaded_file":
      return "ダウンロードファイル (downloaded_file)";
    case "other":
      return "その他 (other)";
    case "unspecified":
      return "未指定 (unspecified)";
    case null:
      return null;
    default:
      return source;
  }
}

export function formatInstallSourcePrimary(source: InspectedInstallSource): string {
  if (source.status !== "ok") {
    return `取得不可（${formatUnavailableReason(source.unavailableReason)}）`;
  }
  if (source.installingPackageName) {
    return source.installingPackageLabel
      ? `${source.installingPackageLabel} (${source.installingPackageName})`
      : source.installingPackageName;
  }
  if (source.initiatingPackageName) {
    return source.initiatingPackageName;
  }
  const sourceLabel = formatPackageSourceLabel(source.packageSource);
  if (sourceLabel) {
    return sourceLabel;
  }
  return "取得不可（未設定）";
}

export function formatPackageAvailabilityNotice(
  state: PackageAvailabilityState,
  appLabel: string,
  replacementComponentName?: string | null,
): { title: string; description: string } {
  switch (state) {
    case "uninstalled":
      return {
        title: "対象アプリはアンインストールされました",
        description: `「${appLabel}」は端末から削除されたため、以前のメタデータをクリアしました。`,
      };
    case "disabled":
      return {
        title: "対象アプリは無効化されています",
        description: `「${appLabel}」は現在無効化されランチャーから利用できないため、以前のメタデータをクリアしました。`,
      };
    case "activity_changed":
      return {
        title: "対象アプリの起動コンポーネントが変更されました",
        description: replacementComponentName
          ? `「${appLabel}」の起動 Activity が変更されました（新コンポーネント: ${replacementComponentName}）。一覧から再度開いてください。`
          : `「${appLabel}」の起動 Activity が変更されたため、一覧から再度開いてください。`,
      };
    case "no_launcher_activity":
      return {
        title: "対象アプリはランチャー表示対象から外れました",
        description: `「${appLabel}」のパッケージは存在しますが、起動可能なランチャー Activity が見つからないため以前のメタデータをクリアしました。`,
      };
    case "visibility_restricted":
      return {
        title: "アクセス制限により対象アプリを参照できません",
        description: `「${appLabel}」はパッケージ可視性の制約により公開 API から参照できなくなったため、以前のメタデータをクリアしました。`,
      };
    case "removed_or_restricted":
    default:
      return {
        title: "対象アプリは削除されたか利用できなくなりました",
        description: `「${appLabel}」はアンインストール、無効化、またはパッケージ可視性の制約により参照できなくなったため、以前のメタデータをクリアしました。`,
      };
  }
}

/**
 * 取得上限によってすべてのメタデータ項目が省略された状態（本来の 0 件ではない）を判定する。
 */
export function isAllMetadataEntriesOmitted(collection: AppMetadataCollection): boolean {
  if (collection.status === "unavailable" || collection.entries.length > 0) {
    return false;
  }
  return collection.omittedCount > 0 || (collection.truncated && collection.totalCount > 0);
}

/**
 * 省略されたエントリ件数を算出する（totalCount - entries.length との整合を保証）。
 */
export function getOmittedMetadataCount(collection: AppMetadataCollection): number {
  return Math.max(collection.omittedCount, collection.totalCount - collection.entries.length, 0);
}
