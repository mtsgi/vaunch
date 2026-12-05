import { WebPlugin } from "@capacitor/core";
import type {
  AppMetadataResult,
  GetAppsResult,
  LauncherPlugin,
  PendingHomeIntentResult,
  WebApkSummaryEntry,
} from "./launcher";

export class LauncherWeb extends WebPlugin implements LauncherPlugin {
  async getApps(): Promise<GetAppsResult> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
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
