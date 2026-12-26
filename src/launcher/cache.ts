import type {
  AppMetadataResult,
  LauncherApp,
  WebApkInfo,
  WebApkSummary,
  WebApkSummaryEntry,
} from "../plugins/launcher";
import { sortApps } from "./logic";

export const APPS_CACHE_STORAGE_KEY = "vaunch.apps.cache.v1";
export const APPS_CACHE_VERSION = 1;
export const APPS_CACHE_MAX_AGE_MS = 24 * 60 * 60 * 1000;
export const APPS_CACHE_TOUCH_INTERVAL_MS = 60 * 60 * 1000;
const MAX_FUTURE_CLOCK_SKEW_MS = 60 * 1000;

export type CacheLoadStatus = "hit" | "miss" | "expired" | "corrupt" | "storage_error";

export interface CacheLoadResult {
  status: CacheLoadStatus;
  apps: LauncherApp[];
  ageMs: number | null;
  savedAt: number | null;
}

interface StoredAppsCacheV1 {
  version: number;
  savedAt: number;
  apps: LauncherApp[];
}

export function getSafeLocalStorage(): Storage | null {
  try {
    if (typeof window === "undefined" || !("localStorage" in window)) {
      return null;
    }
    return window.localStorage;
  } catch {
    return null;
  }
}

function sanitizeOptionalString(value: unknown): string | undefined {
  return typeof value === "string" && value.length > 0 ? value : undefined;
}

export function sanitizeWebApkSummary(raw: unknown): WebApkInfo | undefined {
  if (typeof raw !== "object" || raw === null) {
    return undefined;
  }
  const obj = raw as Record<string, unknown>;
  const startUrl = sanitizeOptionalString(obj.startUrl);
  const scope = sanitizeOptionalString(obj.scope);
  const themeColor = sanitizeOptionalString(obj.themeColor);
  if (startUrl === undefined && scope === undefined && themeColor === undefined) {
    return undefined;
  }
  const summary: WebApkInfo = {};
  if (startUrl !== undefined) summary.startUrl = startUrl;
  if (scope !== undefined) summary.scope = scope;
  if (themeColor !== undefined) summary.themeColor = themeColor;
  return summary;
}

function withReplacedWebApk(app: LauncherApp, summary: WebApkInfo | undefined): LauncherApp {
  if (summary === undefined) {
    if (app.webApk === undefined) {
      return app;
    }
    const { webApk: _removed, ...rest } = app;
    return rest;
  }
  if (
    app.webApk?.startUrl === summary.startUrl &&
    app.webApk?.scope === summary.scope &&
    app.webApk?.themeColor === summary.themeColor &&
    app.webApk?.metadata === undefined
  ) {
    return app;
  }
  return {
    ...app,
    webApk: summary,
  };
}

/**
 * 端末内キャッシュへ保存する軽量形式へ変換する（肥大化する全件 metadata マップは除外する）。
 */
export function toCacheableApp(app: LauncherApp): LauncherApp {
  const result: LauncherApp = {
    packageName: app.packageName,
    componentName: app.componentName,
    label: app.label,
    icon: null,
    isWebApk: app.isWebApk,
  };
  if (typeof app.isSystemApp === "boolean") {
    result.isSystemApp = app.isSystemApp;
  }
  if (typeof app.targetSdkVersion === "number" && Number.isFinite(app.targetSdkVersion)) {
    result.targetSdkVersion = app.targetSdkVersion;
  }
  if (app.isWebApk && app.webApk) {
    const summary = sanitizeWebApkSummary(app.webApk);
    if (summary) {
      result.webApk = summary;
    }
  }
  return result;
}

function validateCachedApp(raw: unknown): LauncherApp | null {
  if (typeof raw !== "object" || raw === null) {
    return null;
  }
  const obj = raw as Record<string, unknown>;
  if (
    typeof obj.packageName !== "string" ||
    obj.packageName.length === 0 ||
    typeof obj.componentName !== "string" ||
    obj.componentName.length === 0 ||
    typeof obj.label !== "string" ||
    obj.label.length === 0 ||
    typeof obj.isWebApk !== "boolean"
  ) {
    return null;
  }

  const app: LauncherApp = {
    packageName: obj.packageName,
    componentName: obj.componentName,
    label: obj.label,
    icon: null,
    isWebApk: obj.isWebApk,
  };

  if (typeof obj.isSystemApp === "boolean") {
    app.isSystemApp = obj.isSystemApp;
  }
  if (typeof obj.targetSdkVersion === "number" && Number.isFinite(obj.targetSdkVersion)) {
    app.targetSdkVersion = obj.targetSdkVersion;
  }
  if (app.isWebApk) {
    const webApk = sanitizeWebApkSummary(obj.webApk);
    if (webApk) {
      app.webApk = webApk;
    }
  }
  return app;
}

function tryRemoveCache(storage: Storage): void {
  try {
    storage.removeItem(APPS_CACHE_STORAGE_KEY);
  } catch {
    // 削除失敗は起動継続を妨げない
  }
}

export function loadAppsCache(storage: Storage | null, nowMs = Date.now()): CacheLoadResult {
  if (!storage) {
    return { status: "storage_error", apps: [], ageMs: null, savedAt: null };
  }

  let rawText: string | null;
  try {
    rawText = storage.getItem(APPS_CACHE_STORAGE_KEY);
  } catch {
    return { status: "storage_error", apps: [], ageMs: null, savedAt: null };
  }

  if (rawText === null) {
    return { status: "miss", apps: [], ageMs: null, savedAt: null };
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(rawText);
  } catch {
    tryRemoveCache(storage);
    return { status: "corrupt", apps: [], ageMs: null, savedAt: null };
  }

  if (typeof parsed !== "object" || parsed === null) {
    tryRemoveCache(storage);
    return { status: "corrupt", apps: [], ageMs: null, savedAt: null };
  }

  const envelope = parsed as Partial<StoredAppsCacheV1>;
  if (
    envelope.version !== APPS_CACHE_VERSION ||
    typeof envelope.savedAt !== "number" ||
    !Number.isFinite(envelope.savedAt) ||
    !Array.isArray(envelope.apps)
  ) {
    tryRemoveCache(storage);
    return { status: "corrupt", apps: [], ageMs: null, savedAt: null };
  }

  const ageMs = nowMs - envelope.savedAt;
  if (ageMs > APPS_CACHE_MAX_AGE_MS || ageMs < -MAX_FUTURE_CLOCK_SKEW_MS) {
    tryRemoveCache(storage);
    return {
      status: "expired",
      apps: [],
      ageMs: Math.max(0, Math.round(ageMs)),
      savedAt: null,
    };
  }

  const validated: LauncherApp[] = [];
  for (const item of envelope.apps) {
    const app = validateCachedApp(item);
    if (!app) {
      tryRemoveCache(storage);
      return { status: "corrupt", apps: [], ageMs: null, savedAt: null };
    }
    validated.push(app);
  }

  return {
    status: "hit",
    apps: sortApps(validated),
    ageMs: Math.max(0, Math.round(ageMs)),
    savedAt: envelope.savedAt,
  };
}

export function saveAppsCache(
  storage: Storage | null,
  apps: readonly LauncherApp[],
  nowMs = Date.now(),
): boolean {
  if (!storage) {
    return false;
  }

  const payload: StoredAppsCacheV1 = {
    version: APPS_CACHE_VERSION,
    savedAt: nowMs,
    apps: apps.map(toCacheableApp),
  };

  try {
    storage.setItem(APPS_CACHE_STORAGE_KEY, JSON.stringify(payload));
    return true;
  } catch {
    return false;
  }
}

export function shouldPersistAppsCache(options: {
  changed: boolean;
  lastSavedAt: number | null;
  nowMs?: number;
  touchIntervalMs?: number;
}): boolean {
  const {
    changed,
    lastSavedAt,
    nowMs = Date.now(),
    touchIntervalMs = APPS_CACHE_TOUCH_INTERVAL_MS,
  } = options;
  if (changed || lastSavedAt === null) {
    return true;
  }
  return nowMs - lastSavedAt >= touchIntervalMs;
}

export function extractWebApkSummaryMap(
  apps: readonly LauncherApp[],
): Record<string, WebApkSummary> {
  const summaries: Record<string, WebApkSummary> = {};
  for (const app of apps) {
    if (!app.isWebApk || !app.webApk) {
      continue;
    }
    const summary = sanitizeWebApkSummary(app.webApk);
    if (summary) {
      summaries[app.packageName] = summary;
    }
  }
  return summaries;
}

/**
 * getApps() 直後（WebAPK 再検証完了前）に、依然インストールされている WebAPK の既知サマリを一時引き継ぎする。
 * 削除されたアプリは freshApps に含まれないため自動的に除外され、excludePackages に含まれる更新対象も
 * 旧サマリ引き継ぎを抑止して最新再検証で置き換える。
 */
export function carryOverCachedWebApkSummaries(
  freshApps: readonly LauncherApp[],
  previousApps: readonly LauncherApp[],
  excludePackages?: ReadonlySet<string>,
): LauncherApp[] {
  const known = extractWebApkSummaryMap(previousApps);
  return freshApps.map((app) => {
    if (!app.isWebApk) {
      return app;
    }
    if (excludePackages?.has(app.packageName)) {
      return withReplacedWebApk(app, undefined);
    }
    const existing = known[app.packageName];
    if (!existing) {
      return app;
    }
    return withReplacedWebApk(app, existing);
  });
}

/**
 * WebAPK 概要再検証の応答をアプリ一覧へ反映する。
 * - status="ok": 取得結果で完全置換（削除されたフィールドや空メタデータは確実に消去）
 * - status="not_found": パッケージ不在として既存 webApk サマリを消去
 * - status="error": 一時失敗として既存キャッシュ値を保持
 */
export function applyWebApkSummaryRevalidation(
  apps: readonly LauncherApp[],
  entries: Readonly<Record<string, WebApkSummaryEntry>>,
): LauncherApp[] {
  return apps.map((app) => {
    if (!app.isWebApk) {
      return app;
    }
    const entry = entries[app.packageName];
    if (!entry || entry.status === "error") {
      return app;
    }
    if (entry.status === "not_found") {
      return withReplacedWebApk(app, undefined);
    }
    const authoritative = sanitizeWebApkSummary(entry.summary);
    return withReplacedWebApk(app, authoritative);
  });
}

const WEBAPK_SUMMARY_META_KEYS = new Set([
  "org.chromium.webapk.shell_apk.startUrl",
  "org.chromium.webapk.shell_apk.scope",
  "org.chromium.webapk.shell_apk.themeColor",
]);

/**
 * 詳細取得結果 (getAppMetadata) が、既存の WebAPK 概要キャッシュを安全に置換できる
 * 完全な正常取得結果であるかを判定する。
 *
 * - metadataStatus / metadataCollection.status が "unavailable" の場合は不可（既存キャッシュ保持）
 * - 取得上限による省略（truncated / omittedCount > 0 / returnedCount < totalCount / truncationReasons 非空）
 *   や主要 WebAPK キー自身の読取不可・省略がある場合は部分結果として上書きしない
 * - 完全な正常取得（ok / empty）で項目消失が確定した場合のみ true を返す
 */
export function isAuthoritativeAppMetadataDetailForWebApkSummary(
  detail: AppMetadataResult,
): boolean {
  if (detail.metadataStatus === "unavailable") {
    return false;
  }
  const col = detail.metadataCollection;
  if (!col) {
    return true;
  }
  if (col.status === "unavailable") {
    return false;
  }
  if (
    col.truncated ||
    col.omittedCount > 0 ||
    col.returnedCount < col.totalCount ||
    col.entries.length < col.totalCount ||
    col.truncationReasons.length > 0
  ) {
    return false;
  }
  for (const entry of col.entries) {
    if (!WEBAPK_SUMMARY_META_KEYS.has(entry.key)) {
      continue;
    }
    if (
      entry.value.kind === "unavailable" ||
      entry.value.kind === "truncated" ||
      entry.value.truncated === true
    ) {
      return false;
    }
  }
  return true;
}

/**
 * 個別詳細取得 (getAppMetadata) 成功時の WebAPK サマリで対象アプリを更新する。
 * 省略・取得不可・部分取得の不完全な結果では既存の WebAPK 概要キャッシュを上書きしない。
 * 完全な正常取得で項目の消失が確定した場合は従来どおり反映する。
 */
export function applyAppMetadataDetailToApps(
  apps: readonly LauncherApp[],
  detail: AppMetadataResult,
): LauncherApp[] {
  if (!isAuthoritativeAppMetadataDetailForWebApkSummary(detail)) {
    return [...apps];
  }
  return apps.map((app) => {
    if (!app.isWebApk || app.packageName !== detail.packageName) {
      return app;
    }
    const authoritative = sanitizeWebApkSummary(detail.webApk);
    return withReplacedWebApk(app, authoritative);
  });
}

export function areAppListsEquivalent(
  a: readonly LauncherApp[],
  b: readonly LauncherApp[],
): boolean {
  if (a.length !== b.length) {
    return false;
  }
  for (let i = 0; i < a.length; i += 1) {
    const left = a[i];
    const right = b[i];
    if (
      left.componentName !== right.componentName ||
      left.packageName !== right.packageName ||
      left.label !== right.label ||
      left.isWebApk !== right.isWebApk ||
      left.isSystemApp !== right.isSystemApp ||
      left.targetSdkVersion !== right.targetSdkVersion ||
      left.webApk?.startUrl !== right.webApk?.startUrl ||
      left.webApk?.scope !== right.webApk?.scope ||
      left.webApk?.themeColor !== right.webApk?.themeColor
    ) {
      return false;
    }
  }
  return true;
}
