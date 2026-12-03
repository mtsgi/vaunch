import { Capacitor, registerPlugin } from "@capacitor/core";

export interface AppMetadataEntry {
  type: string;
  value: string;
}

export type WebApkMetadataEntry = AppMetadataEntry;

export interface WebApkInfo {
  startUrl?: string;
  scope?: string;
  themeColor?: string;
  metadata?: Record<string, AppMetadataEntry>;
}

export interface WebApkSummary {
  startUrl?: string;
  scope?: string;
  themeColor?: string;
}

export type WebApkSummaryEntryStatus = "ok" | "not_found" | "error";

export interface WebApkSummaryEntry {
  status: WebApkSummaryEntryStatus;
  summary?: WebApkSummary;
}

export interface LauncherApp {
  packageName: string;
  componentName: string;
  label: string;
  icon: string | null;
  isWebApk: boolean;
  isSystemApp?: boolean;
  targetSdkVersion?: number;
  metadata?: Record<string, AppMetadataEntry>;
  webApk?: WebApkInfo;
}

export interface GetAppsOptions {
  forceRefresh?: boolean;
}

export interface GetAppsResult {
  apps: LauncherApp[];
  source?: string;
  nativeElapsedMs?: number;
}

export interface AppMetadataResult {
  packageName: string;
  metadata: Record<string, AppMetadataEntry>;
  webApk?: WebApkInfo;
}

export interface PerfEventPayload {
  event: string;
  jsBootId?: string;
  vueMountId?: number;
  fields?: Record<string, string | number | boolean | null | undefined>;
}

export interface LauncherPlugin {
  getApps(options?: GetAppsOptions): Promise<GetAppsResult>;
  getAppMetadata(options: { packageName: string }): Promise<AppMetadataResult>;
  getWebApkSummaries(options: {
    packageNames: string[];
  }): Promise<{ entries: Record<string, WebApkSummaryEntry> }>;
  launchApp(options: { componentName: string }): Promise<void>;
  isDefaultHome(): Promise<{ value: boolean }>;
  requestDefaultHome(): Promise<void>;
  logPerfEvent(options: PerfEventPayload): Promise<void>;
}

export const Launcher = registerPlugin<LauncherPlugin>("Launcher", {
  web: () => import("./launcher.web").then((m) => new m.LauncherWeb()),
});

export function isAndroidNative(): boolean {
  return Capacitor.isNativePlatform() && Capacitor.getPlatform() === "android";
}

export function getPluginErrorCode(error: unknown): string | undefined {
  if (typeof error === "object" && error !== null && "code" in error) {
    const code = (error as { code?: unknown }).code;
    if (typeof code === "string" && code.length > 0) {
      return code;
    }
  }
  return undefined;
}

/**
 * 診断ログ向けに機微情報（パッケージ名や URL 等を含み得る message）を除外し、
 * エラーコードまたは例外クラス名のみを返す。
 */
export function getSafeErrorLogCode(error: unknown): string {
  const code = getPluginErrorCode(error);
  if (code) {
    return code;
  }
  if (error instanceof Error && error.name.length > 0) {
    return error.name;
  }
  return "UNKNOWN";
}

export function getPluginErrorMessage(error: unknown): string {
  if (error instanceof Error && error.message.length > 0) {
    return error.message;
  }
  if (typeof error === "object" && error !== null && "message" in error) {
    const message = (error as { message?: unknown }).message;
    if (typeof message === "string" && message.length > 0) {
      return message;
    }
  }
  return "不明なエラーが発生しました。";
}
