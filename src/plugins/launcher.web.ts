import { WebPlugin } from "@capacitor/core";
import type {
  AckAppsChangedResult,
  AppMetadataResult,
  ApplyNativeAppearanceResult,
  ClearIconCacheResult,
  CopyToClipboardResult,
  GetAppIconsResult,
  GetAppsResult,
  IconCacheStats,
  LauncherPlugin,
  LaunchHomeTargetResult,
  LoadSettingsResult,
  PackageAvailabilityResult,
  PendingAppsChangedResult,
  PendingHomeIntentResult,
  SaveSettingsResult,
  WallpaperStateSnapshot,
  WebApkSummaryEntry,
} from "./launcher";

const WEB_SETTINGS_STORAGE_KEY = "vaunch.settings.v1";
const WEB_MAX_CLIPBOARD_BYTES = 393_216;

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

  async checkPackageAvailability(): Promise<PackageAvailabilityResult> {
    return { state: "check_failed", replacementComponentName: null };
  }

  async copyToClipboard(options: { text: string }): Promise<CopyToClipboardResult> {
    const bytes = new TextEncoder().encode(options.text).length;
    if (bytes > WEB_MAX_CLIPBOARD_BYTES) {
      const error = new Error("Clipboard payload exceeds safe size limit.") as Error & {
        code?: string;
      };
      error.code = "CLIPBOARD_TOO_LARGE";
      throw error;
    }
    if (
      typeof navigator === "undefined" ||
      !navigator.clipboard ||
      typeof navigator.clipboard.writeText !== "function"
    ) {
      throw this.unavailable("クリップボード API が利用できません。");
    }
    await navigator.clipboard.writeText(options.text);
    return { bytes };
  }

  async getWebApkSummaries(): Promise<{ entries: Record<string, WebApkSummaryEntry> }> {
    return { entries: {} };
  }

  async launchApp(): Promise<void> {
    throw this.unavailable("Launcher プラグインは Android 環境専用です。");
  }

  async launchHomeTarget(): Promise<LaunchHomeTargetResult> {
    throw this.unavailable("時計・カレンダーアプリの起動は Android 環境専用です。");
  }

  async cancelHomeTargetLaunch(): Promise<void> {
    // Web 環境ではネイティブ起動を行わないため no-op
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

  async applyNativeAppearance(): Promise<ApplyNativeAppearanceResult> {
    // Web 環境では常に安全な単色背景を使用し、壁紙透過は利用不可とする
    return {
      effectiveSurfaceMode: "solid",
      wallpaperSupported: false,
      unavailableReason: "web_environment",
    };
  }

  async getWallpaperState(): Promise<WallpaperStateSnapshot> {
    return {
      supported: false,
      unavailableReason: "web_environment",
      wallpaperKind: "unknown",
      canOpenWallpaperPicker: false,
      setWallpaperAllowed: false,
      touchEventsControlSupported: false,
      colorSource: "unavailable",
      supportsDarkText: null,
      primaryLuminance: null,
      luminanceSpread: null,
      seq: 1,
    };
  }

  async retryWallpaperDisplay(): Promise<WallpaperStateSnapshot> {
    return this.getWallpaperState();
  }

  async setWallpaperMonitoring(): Promise<void> {
    // Web 環境ではネイティブ壁紙監視は不要
  }

  async openWallpaperPicker(): Promise<void> {
    throw this.unavailable("Android 壁紙の変更は Android 環境専用です。");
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
