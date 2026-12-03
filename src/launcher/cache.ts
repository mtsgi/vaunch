import type { LauncherApp, WebApkInfo, WebApkSummary } from "../plugins/launcher";
import { sortApps } from "./logic";

export const APPS_CACHE_STORAGE_KEY = "vaunch.apps.cache.v1";
export const APPS_CACHE_VERSION = 1;
export const APPS_CACHE_MAX_AGE_MS = 7 * 24 * 60 * 60 * 1000;
const MAX_FUTURE_CLOCK_SKEW_MS = 60 * 1000;

export type CacheLoadStatus = "hit" | "miss" | "expired" | "corrupt" | "storage_error";

export interface CacheLoadResult {
  status: CacheLoadStatus;
  apps: LauncherApp[];
  ageMs: number | null;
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

function sanitizeWebApkSummary(raw: unknown): WebApkInfo | undefined {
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
    return { status: "storage_error", apps: [], ageMs: null };
  }

  let rawText: string | null;
  try {
    rawText = storage.getItem(APPS_CACHE_STORAGE_KEY);
  } catch {
    return { status: "storage_error", apps: [], ageMs: null };
  }

  if (rawText === null) {
    return { status: "miss", apps: [], ageMs: null };
  }

  let parsed: unknown;
  try {
    parsed = JSON.parse(rawText);
  } catch {
    tryRemoveCache(storage);
    return { status: "corrupt", apps: [], ageMs: null };
  }

  if (typeof parsed !== "object" || parsed === null) {
    tryRemoveCache(storage);
    return { status: "corrupt", apps: [], ageMs: null };
  }

  const envelope = parsed as Partial<StoredAppsCacheV1>;
  if (
    envelope.version !== APPS_CACHE_VERSION ||
    typeof envelope.savedAt !== "number" ||
    !Number.isFinite(envelope.savedAt) ||
    !Array.isArray(envelope.apps)
  ) {
    tryRemoveCache(storage);
    return { status: "corrupt", apps: [], ageMs: null };
  }

  const ageMs = nowMs - envelope.savedAt;
  if (ageMs > APPS_CACHE_MAX_AGE_MS || ageMs < -MAX_FUTURE_CLOCK_SKEW_MS) {
    tryRemoveCache(storage);
    return { status: "expired", apps: [], ageMs: Math.max(0, Math.round(ageMs)) };
  }

  const validated: LauncherApp[] = [];
  for (const item of envelope.apps) {
    const app = validateCachedApp(item);
    if (!app) {
      tryRemoveCache(storage);
      return { status: "corrupt", apps: [], ageMs: null };
    }
    validated.push(app);
  }

  return {
    status: "hit",
    apps: sortApps(validated),
    ageMs: Math.max(0, Math.round(ageMs)),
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

export function mergeWebApkSummariesIntoApps(
  apps: readonly LauncherApp[],
  summaries: Readonly<Record<string, WebApkSummary>>,
): LauncherApp[] {
  return apps.map((app) => {
    if (!app.isWebApk) {
      return app;
    }
    const summary = summaries[app.packageName];
    if (!summary) {
      return app;
    }
    const merged: WebApkInfo = {
      ...app.webApk,
      ...summary,
    };
    return {
      ...app,
      webApk: merged,
    };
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
