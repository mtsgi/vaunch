import { WebPlugin } from "@capacitor/core";
import type { AppMetadataResult, GetAppsResult, LauncherPlugin, WebApkSummary } from "./launcher";

export class LauncherWeb extends WebPlugin implements LauncherPlugin {
  async getApps(): Promise<GetAppsResult> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async getAppMetadata(): Promise<AppMetadataResult> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async getWebApkSummaries(): Promise<{ summaries: Record<string, WebApkSummary> }> {
    return { summaries: {} };
  }

  async launchApp(): Promise<void> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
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
