import { WebPlugin } from "@capacitor/core";
import type {
  AckAppsChangedResult,
  AppMetadataResult,
  ClearIconCacheResult,
  GetAppIconsResult,
  GetAppsResult,
  IconCacheStats,
  LauncherPlugin,
  LoadSettingsResult,
  PendingAppsChangedResult,
  PendingHomeIntentResult,
  SaveSettingsResult,
  WebApkSummaryEntry,
} from "./launcher";

const WEB_SETTINGS_STORAGE_KEY = "vaunch.settings.v1";

export class LauncherWeb extends WebPlugin implements LauncherPlugin {
  async getApps(): Promise<GetAppsResult> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async getAppIcons(): Promise<GetAppIconsResult> {
    return { entries: {} };
  }

  async clearIconCache(): Promise<ClearIconCacheResult> {
    return { clearedFiles: 0, clearedBytes: 0 };
  }

  async getIconCacheStats(): Promise<IconCacheStats> {
    return { memoryBytes: 0, memoryEntries: 0, diskBytes: 0, diskEntries: 0 };
  }

  async getAppMetadata(): Promise<AppMetadataResult> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async getWebApkSummaries(): Promise<{ entries: Record<string, WebApkSummaryEntry> }> {
    return { entries: {} };
  }

  async launchApp(): Promise<void> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async openAppInfo(): Promise<void> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async openHomeSettings(): Promise<void> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async consumePendingHomeIntent(): Promise<PendingHomeIntentResult> {
    return { seq: null };
  }

  async consumePendingAppsChanged(): Promise<PendingAppsChangedResult> {
    return { event: null, monitoring: false, currentChangeSeq: 0 };
  }

  async ackAppsChanged(): Promise<AckAppsChangedResult> {
    return { acked: false, currentChangeSeq: 0 };
  }

  async loadSettings(): Promise<LoadSettingsResult> {
    if (typeof window === "undefined" || !("localStorage" in window)) {
      return { raw: null };
    }
    return { raw: window.localStorage.getItem(WEB_SETTINGS_STORAGE_KEY) };
  }

  async saveSettings(options: { raw: string }): Promise<SaveSettingsResult> {
    if (typeof window === "undefined" || !("localStorage" in window)) {
      throw this.unavailable("ブラウザストレージが利用できません。");
    }
    window.localStorage.setItem(WEB_SETTINGS_STORAGE_KEY, options.raw);
    return { bytes: new TextEncoder().encode(options.raw).length };
  }

  async applyNativeAppearance(): Promise<void> {
    // Web 環境では CSS 変数・color-scheme のみで完結するためネイティブ同期は不要
  }

  async isDefaultHome(): Promise<{ value: boolean }> {
    return { value: false };
  }

  async requestDefaultHome(): Promise<void> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async logPerfEvent(): Promise<void> {
    // Web 環境では console 出力のみ使用し、ネイティブログ送信は行わない
  }
}
