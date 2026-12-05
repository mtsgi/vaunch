import type { AppMetadataEntry, LauncherApp, WebApkInfo } from "../plugins/launcher";

export const WEBAPK_PACKAGE_PREFIXES = ["org.chromium.webapk."] as const;

const jaCollator = new Intl.Collator("ja", { sensitivity: "base" });

const LATIN_LETTER_REGEX = /^[A-Za-z]$/;
const JAPANESE_CHAR_REGEX =
  /^[\u3005\u3006\u3041-\u3096\u309D-\u309F\u30A1-\u30FA\u30FD-\u30FF\u3400-\u4DBF\u4E00-\u9FFF\uF900-\uFAFF]$/;

export type AppGroupKey =
  | "A"
  | "B"
  | "C"
  | "D"
  | "E"
  | "F"
  | "G"
  | "H"
  | "I"
  | "J"
  | "K"
  | "L"
  | "M"
  | "N"
  | "O"
  | "P"
  | "Q"
  | "R"
  | "S"
  | "T"
  | "U"
  | "V"
  | "W"
  | "X"
  | "Y"
  | "Z"
  | "ja"
  | "other";

export interface AppGroup {
  key: AppGroupKey;
  label: string;
  apps: LauncherApp[];
}

export type SearchMatchRank = 0 | 1 | 2 | 3;

export const DEFAULT_COMPOSITION_GUARD_MS = 120;

export function isLikelyWebApkPackage(packageName: string): boolean {
  const normalized = packageName.trim().toLowerCase();
  return WEBAPK_PACKAGE_PREFIXES.some((prefix) => normalized.startsWith(prefix));
}

export function normalizeSearchText(text: string): string {
  return text.trim().normalize("NFKC").toLowerCase();
}

export function compareApps(a: LauncherApp, b: LauncherApp): number {
  const labelDiff = jaCollator.compare(a.label, b.label);
  if (labelDiff !== 0) {
    return labelDiff;
  }
  if (a.componentName < b.componentName) {
    return -1;
  }
  if (a.componentName > b.componentName) {
    return 1;
  }
  return 0;
}

export function sortApps(apps: readonly LauncherApp[]): LauncherApp[] {
  return [...apps].sort(compareApps);
}

/**
 * 検索クエリ（正規化済み）に対する一致優先度を返す。
 * 0: 名前完全一致 > 1: 名前前方一致 > 2: 名前部分一致 > 3: パッケージ名一致
 */
export function rankAppSearchMatch(
  app: LauncherApp,
  normalizedQuery: string,
): SearchMatchRank | null {
  if (normalizedQuery.length === 0) {
    return null;
  }
  const normalizedLabel = normalizeSearchText(app.label);
  if (normalizedLabel === normalizedQuery) {
    return 0;
  }
  if (normalizedLabel.startsWith(normalizedQuery)) {
    return 1;
  }
  if (normalizedLabel.includes(normalizedQuery)) {
    return 2;
  }
  const normalizedPackage = normalizeSearchText(app.packageName);
  if (normalizedPackage.includes(normalizedQuery)) {
    return 3;
  }
  return null;
}

export function filterApps(apps: readonly LauncherApp[], query: string): LauncherApp[] {
  const normalizedQuery = normalizeSearchText(query);
  if (normalizedQuery.length === 0) {
    return [...apps];
  }
  const ranked: Array<{ app: LauncherApp; rank: SearchMatchRank }> = [];
  for (const app of apps) {
    const rank = rankAppSearchMatch(app, normalizedQuery);
    if (rank !== null) {
      ranked.push({ app, rank });
    }
  }
  ranked.sort((left, right) => {
    if (left.rank !== right.rank) {
      return left.rank - right.rank;
    }
    return compareApps(left.app, right.app);
  });
  return ranked.map((item) => item.app);
}

export function classifyAppGroup(label: string): { key: AppGroupKey; label: string } {
  const normalized = label.trim().normalize("NFKC");
  const firstChar = Array.from(normalized)[0];
  if (!firstChar) {
    return { key: "other", label: "その他" };
  }
  if (LATIN_LETTER_REGEX.test(firstChar)) {
    const upper = firstChar.toUpperCase() as AppGroupKey;
    return { key: upper, label: upper };
  }
  if (JAPANESE_CHAR_REGEX.test(firstChar)) {
    return { key: "ja", label: "日本語" };
  }
  return { key: "other", label: "その他" };
}

function getGroupOrder(key: AppGroupKey): number {
  if (key === "ja") {
    return 26;
  }
  if (key === "other") {
    return 27;
  }
  return key.charCodeAt(0) - 65;
}

/**
 * アプリ一覧を A〜Z、日本語、その他の安定したグループへ分類・整列する。
 */
export function groupApps(apps: readonly LauncherApp[]): AppGroup[] {
  const buckets = new Map<AppGroupKey, AppGroup>();
  for (const app of apps) {
    const { key, label } = classifyAppGroup(app.label);
    let group = buckets.get(key);
    if (!group) {
      group = { key, label, apps: [] };
      buckets.set(key, group);
    }
    group.apps.push(app);
  }

  const ordered = Array.from(buckets.values()).sort(
    (a, b) => getGroupOrder(a.key) - getGroupOrder(b.key),
  );
  for (const group of ordered) {
    group.apps.sort(compareApps);
  }
  return ordered;
}

export interface EnterLaunchDecisionInput {
  key: string;
  query: string;
  resultCount: number;
  isComposing: boolean;
  eventIsComposing?: boolean;
  keyCode?: number;
  nowMs?: number;
  lastCompositionEndAtMs?: number | null;
  compositionGuardMs?: number;
}

/**
 * 検索欄での Enter キー押下時に先頭候補を起動すべきかを判定する。
 * 空クエリ・0 件・日本語 IME 変換中（および変換確定直後の同一操作）では起動しない。
 */
export function shouldLaunchOnEnter(input: EnterLaunchDecisionInput): boolean {
  if (input.key !== "Enter") {
    return false;
  }
  if (input.query.trim().length === 0 || input.resultCount <= 0) {
    return false;
  }
  if (input.isComposing || input.eventIsComposing || input.keyCode === 229) {
    return false;
  }
  const guardMs = input.compositionGuardMs ?? DEFAULT_COMPOSITION_GUARD_MS;
  if (
    guardMs > 0 &&
    input.nowMs !== undefined &&
    input.lastCompositionEndAtMs !== null &&
    input.lastCompositionEndAtMs !== undefined &&
    input.nowMs >= input.lastCompositionEndAtMs &&
    input.nowMs - input.lastCompositionEndAtMs < guardMs
  ) {
    return false;
  }
  return true;
}

/**
 * アプリアイコン未取得時（#7 まで）のフォールバック表示用 1 文字モノグラムを抽出する。
 */
export function getAppFallbackMonogram(app: Pick<LauncherApp, "label" | "packageName">): string {
  const source = app.label.trim() || app.packageName.trim();
  const normalized = source.normalize("NFKC");
  const first = Array.from(normalized)[0];
  if (!first) {
    return "?";
  }
  return LATIN_LETTER_REGEX.test(first) ? first.toUpperCase() : first;
}

export interface FormattedMetadataEntry {
  key: string;
  type: string;
  value: string;
}

export function formatMetadataEntries(
  source?: Pick<LauncherApp, "metadata" | "webApk"> | Pick<WebApkInfo, "metadata">,
): FormattedMetadataEntry[] {
  const metadata: Record<string, AppMetadataEntry> | undefined =
    source && "webApk" in source ? (source.metadata ?? source.webApk?.metadata) : source?.metadata;
  if (!metadata) {
    return [];
  }
  return Object.entries(metadata)
    .map(([key, entry]) => ({
      key,
      type: entry.type,
      value: entry.value,
    }))
    .sort((a, b) => (a.key < b.key ? -1 : a.key > b.key ? 1 : 0));
}

export function createSingleFlightRunner<T, A extends unknown[]>(
  task: (...args: A) => Promise<T>,
): (...args: A) => Promise<T | null> {
  let inFlight = false;
  return async (...args: A) => {
    if (inFlight) {
      return null;
    }
    inFlight = true;
    try {
      return await task(...args);
    } finally {
      inFlight = false;
    }
  };
}
