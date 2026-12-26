import { Capacitor, registerPlugin, type PluginListenerHandle } from "@capacitor/core";

export interface AppMetadataEntry {
  type: string;
  value: string;
}

export type WebApkMetadataEntry = AppMetadataEntry;

export type MetadataFieldStatus = "ok" | "unavailable";

export type MetadataUnavailableReason =
  | "missing"
  | "api_unsupported"
  | "restricted"
  | "not_found"
  | "invalid"
  | "unreadable"
  | "cyclic_reference"
  | "error";

export type MetadataTruncationReason =
  | "max_entries"
  | "max_string_length"
  | "max_items"
  | "max_bytes"
  | "max_depth"
  | "max_payload_budget";

export type FloatingNumberState = "finite" | "nan" | "positive_infinity" | "negative_infinity";

export interface MetadataResourceRef {
  id: number;
  hexId: string;
  name: string | null;
  typeName: string | null;
  packageName: string | null;
  verifiedBy: "manifest_resource_attr";
}

export interface MetadataValueBase {
  androidType: string;
  truncated?: boolean;
  truncationReason?: MetadataTruncationReason;
}

export type MetadataValueNode =
  | (MetadataValueBase & {
      kind: "string" | "char_sequence";
      value: string;
      originalLength?: number;
      returnedLength?: number;
    })
  | (MetadataValueBase & {
      kind: "boolean";
      value: boolean;
    })
  | (MetadataValueBase & {
      kind: "byte" | "short";
      value: number;
    })
  | (MetadataValueBase & {
      kind: "integer";
      value: number;
      resourceRef?: MetadataResourceRef;
    })
  | (MetadataValueBase & {
      kind: "char";
      value: string;
    })
  | (MetadataValueBase & {
      kind: "long";
      value: string;
    })
  | (MetadataValueBase & {
      kind: "float" | "double";
      numberState: FloatingNumberState;
      value: number | null;
      raw: string;
    })
  | (MetadataValueBase & {
      kind: "null";
      value: null;
    })
  | (MetadataValueBase & {
      kind: "array" | "list";
      elementType: string;
      totalLength: number;
      omittedCount: number;
      items: MetadataValueNode[];
    })
  | (MetadataValueBase & {
      kind: "byte_array";
      totalLength: number;
      omittedCount: number;
      bytes: number[];
      hexPreview: string;
    })
  | (MetadataValueBase & {
      kind: "bundle";
      totalCount: number;
      omittedCount: number;
      entries: TypedMetadataEntry[];
    })
  | (MetadataValueBase & {
      kind: "unsupported";
      value: null;
      reason: "unsupported_type";
    })
  | (MetadataValueBase & {
      kind: "unavailable";
      value: null;
      reason: "unreadable" | "cyclic_reference";
    })
  | (MetadataValueBase & {
      kind: "truncated";
      value: null;
      truncated: true;
      truncationReason: "max_depth" | "max_payload_budget";
    });

export interface TypedMetadataEntry {
  key: string;
  value: MetadataValueNode;
}

export interface MetadataExtractionLimits {
  maxTopLevelEntries: number;
  maxStringLength: number;
  maxCollectionItems: number;
  maxByteArrayBytes: number;
  maxNestedBundleEntries: number;
  maxNestingDepth: number;
  maxPayloadBytes: number;
}

export interface AppMetadataCollection {
  status: "ok" | "empty" | "unavailable";
  unavailableReason?: MetadataUnavailableReason;
  totalCount: number;
  returnedCount: number;
  omittedCount: number;
  truncated: boolean;
  truncationReasons: MetadataTruncationReason[];
  limits: MetadataExtractionLimits;
  entries: TypedMetadataEntry[];
}

export interface InspectedStringField {
  status: MetadataFieldStatus;
  value: string | null;
  unavailableReason?: MetadataUnavailableReason;
}

export interface InspectedNumberField {
  status: MetadataFieldStatus;
  value: number | null;
  unavailableReason?: MetadataUnavailableReason;
}

export interface InspectedTimestampField {
  status: MetadataFieldStatus;
  epochMs: number | null;
  iso: string | null;
  unavailableReason?: MetadataUnavailableReason;
}

export interface InspectedVersionCodeField {
  status: MetadataFieldStatus;
  value: string | null;
  sourceApi: "longVersionCode" | "versionCode" | "unavailable";
  unavailableReason?: MetadataUnavailableReason;
}

export interface InspectedInstallSource {
  status: MetadataFieldStatus;
  installingPackageName: string | null;
  installingPackageLabel: string | null;
  initiatingPackageName: string | null;
  originatingPackageName: string | null;
  updateOwnerPackageName: string | null;
  packageSource: string | null;
  packageSourceCode: number | null;
  sourceApi: "getInstallSourceInfo" | "getInstallerPackageName" | "unavailable";
  unavailableReason?: MetadataUnavailableReason;
}

export interface AppBasicInfo {
  label: string;
  packageName: string;
  componentName: string;
  isSystemApp: boolean | null;
  isUpdatedSystemApp: boolean | null;
  isWebApk: boolean;
  versionName: InspectedStringField;
  versionCode: InspectedVersionCodeField;
  targetSdkVersion: InspectedNumberField;
  minSdkVersion: InspectedNumberField;
  firstInstallTime: InspectedTimestampField;
  lastUpdateTime: InspectedTimestampField;
  installSource: InspectedInstallSource;
}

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

export interface WebApkDetailInfo extends WebApkSummary {
  darkThemeColor?: string;
  backgroundColor?: string;
  darkBackgroundColor?: string;
  manifestUrl?: string;
  manifestId?: string;
  displayMode?: string;
  orientation?: string;
  runtimeHost?: string;
  runtimeHostApplicationName?: string;
  shellApkVersion?: string;
  distributor?: string;
  isNewStyleWebApk?: boolean;
  loggedIntentUrlParam?: string;
  iconUrlsAndIconMurmur2Hashes?: string;
  extraKeys?: string[];
  metadata?: Record<string, AppMetadataEntry>;
}

export type PackageAvailabilityState =
  | "available"
  | "uninstalled"
  | "removed_or_restricted"
  | "disabled"
  | "activity_changed"
  | "no_launcher_activity"
  | "visibility_restricted"
  | "check_failed";

export interface PackageAvailabilityResult {
  state: PackageAvailabilityState;
  replacementComponentName: string | null;
}

export interface CopyToClipboardResult {
  bytes: number;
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
  changeSeq?: number;
}

export type AppChangeReason =
  | "added"
  | "removed"
  | "changed"
  | "available"
  | "unavailable"
  | "suspended"
  | "unsuspended";

export interface AppsChangedPayload {
  seq: number;
  reasons: AppChangeReason[];
  packages: string[];
  removedPackages?: string[];
  packageCount: number;
  eventCount: number;
  webApkAffected: boolean;
  overflowed: boolean;
}

export interface PendingAppsChangedResult {
  event: AppsChangedPayload | null;
  monitoring: boolean;
  currentChangeSeq: number;
}

export interface AckAppsChangedResult {
  acked: boolean;
  currentChangeSeq: number;
}

export type AppMetadataStatus = "ok" | "empty" | "unavailable";

export interface AppMetadataResult {
  schemaVersion?: number;
  packageName: string;
  componentName?: string;
  inspectedAtIso?: string;
  basicInfo?: AppBasicInfo;
  metadataCollection?: AppMetadataCollection;
  metadata?: Record<string, AppMetadataEntry>;
  metadataStatus?: AppMetadataStatus;
  webApk?: WebApkDetailInfo | null;
}

export interface HomeIntentPayload {
  seq: number;
}

export interface PendingHomeIntentResult {
  seq: number | null;
}

export interface PerfEventPayload {
  event: string;
  jsBootId?: string;
  vueMountId?: number;
  fields?: Record<string, string | number | boolean | null | undefined>;
}

export interface LoadSettingsResult {
  raw: string | null;
}

export interface SaveSettingsResult {
  bytes?: number;
}

export type IconMaskShape = "system" | "rounded" | "circle";

export type AppIconEntryStatus = "ok" | "not_found" | "unavailable" | "error" | "stale";

export interface AppIconEntry {
  status: AppIconEntryStatus;
  url?: string;
}

export interface GetAppIconsOptions {
  componentNames: string[];
  maskShape?: IconMaskShape;
  forceRegenerate?: boolean;
}

export interface GetAppIconsResult {
  entries: Record<string, AppIconEntry>;
}

export interface ClearIconCacheResult {
  clearedFiles: number;
  clearedBytes: number;
}

export interface IconCacheStats {
  memoryBytes: number;
  memoryEntries: number;
  diskBytes: number;
  diskEntries: number;
}

export type WallpaperKind = "static" | "live" | "unknown";

export type WallpaperColorSource = "hints" | "palette" | "unavailable";

export type WallpaperUnavailableReason =
  | "web_environment"
  | "not_supported"
  | "service_unavailable"
  | "window_error"
  | null;

export interface WallpaperStateSnapshot {
  supported: boolean;
  unavailableReason: WallpaperUnavailableReason;
  wallpaperKind: WallpaperKind;
  canOpenWallpaperPicker: boolean;
  setWallpaperAllowed: boolean;
  touchEventsControlSupported: boolean;
  colorSource: WallpaperColorSource;
  supportsDarkText: boolean | null;
  primaryLuminance: number | null;
  luminanceSpread: number | null;
  seq: number;
}

export interface ApplyNativeAppearanceBootBackground {
  mode: "solid" | "wallpaper";
  wallpaperTextColor: "auto" | "white" | "black";
  wallpaperOverlayMode: "auto" | "manual";
  wallpaperOverlayOpacity: number;
}

export interface ApplyNativeAppearanceOptions {
  theme: "system" | "light" | "dark";
  accentColor?: string;
  surfaceMode?: "solid" | "wallpaper";
  showWallpaperFlag?: boolean;
  windowFormatTranslucent?: boolean;
  lightStatusBarIcons?: boolean | null;
  lightNavigationBarIcons?: boolean | null;
  enforceNavigationBarContrast?: boolean | null;
  bootBackground?: ApplyNativeAppearanceBootBackground | null;
  bootBackgroundMode?: "solid" | "wallpaper";
}

export interface ApplyNativeAppearanceResult {
  effectiveSurfaceMode: "solid" | "wallpaper";
  wallpaperSupported: boolean;
  unavailableReason: WallpaperUnavailableReason;
}

export type HomeTargetKind = "clock" | "date";

export type HomeTargetLaunchMode = "manual" | "auto" | "fallback_auto";

export interface LaunchHomeTargetOptions {
  kind: HomeTargetKind;
  preferredComponentName?: string;
  requestId?: number;
}

export interface LaunchHomeTargetResult {
  mode: HomeTargetLaunchMode;
  componentName: string;
}

export interface LauncherPlugin {
  getApps(options?: GetAppsOptions): Promise<GetAppsResult>;
  getAppIcons(options: GetAppIconsOptions): Promise<GetAppIconsResult>;
  clearIconCache(): Promise<ClearIconCacheResult>;
  getIconCacheStats(): Promise<IconCacheStats>;
  getAppMetadata(options: {
    packageName: string;
    componentName?: string;
  }): Promise<AppMetadataResult>;
  checkPackageAvailability(options: {
    packageName: string;
    componentName: string;
    observedRemovedEvent?: boolean;
  }): Promise<PackageAvailabilityResult>;
  copyToClipboard(options: { text: string; label?: string }): Promise<CopyToClipboardResult>;
  getWebApkSummaries(options: {
    packageNames: string[];
  }): Promise<{ entries: Record<string, WebApkSummaryEntry> }>;
  launchApp(options: { componentName: string }): Promise<void>;
  launchHomeTarget(options: LaunchHomeTargetOptions): Promise<LaunchHomeTargetResult>;
  cancelHomeTargetLaunch(options?: { requestId?: number }): Promise<void>;
  openAppInfo(options: { componentName?: string; packageName: string }): Promise<void>;
  openHomeSettings(): Promise<void>;
  consumePendingHomeIntent(): Promise<PendingHomeIntentResult>;
  consumePendingAppsChanged(): Promise<PendingAppsChangedResult>;
  ackAppsChanged(options: { seq: number }): Promise<AckAppsChangedResult>;
  loadSettings(): Promise<LoadSettingsResult>;
  saveSettings(options: { raw: string }): Promise<SaveSettingsResult>;
  applyNativeAppearance(
    options: ApplyNativeAppearanceOptions,
  ): Promise<ApplyNativeAppearanceResult>;
  getWallpaperState(options?: { refresh?: boolean }): Promise<WallpaperStateSnapshot>;
  retryWallpaperDisplay(): Promise<WallpaperStateSnapshot>;
  setWallpaperMonitoring(options: { enabled: boolean }): Promise<void>;
  openWallpaperPicker(): Promise<void>;
  isDefaultHome(): Promise<{ value: boolean }>;
  requestDefaultHome(): Promise<void>;
  logPerfEvent(options: PerfEventPayload): Promise<void>;
  addListener(eventName: "backPressed", listenerFunc: () => void): Promise<PluginListenerHandle>;
  addListener(
    eventName: "homeIntent",
    listenerFunc: (payload: HomeIntentPayload) => void,
  ): Promise<PluginListenerHandle>;
  addListener(
    eventName: "appsChanged",
    listenerFunc: (payload: AppsChangedPayload) => void,
  ): Promise<PluginListenerHandle>;
  addListener(
    eventName: "wallpaperChanged",
    listenerFunc: (payload: WallpaperStateSnapshot) => void,
  ): Promise<PluginListenerHandle>;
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

export interface MetadataErrorInfo {
  kind: "unavailable" | "failed";
  code: string;
  message: string;
}

/**
 * getAppMetadata 失敗時のエラーコードから、API で判別可能な範囲で
 * 「取得不可（パッケージ不在・アクセス制限）」と「取得失敗」を区別する。
 */
export function classifyMetadataError(error: unknown): MetadataErrorInfo {
  const code = getPluginErrorCode(error) ?? "METADATA_FAILED";
  if (code === "PACKAGE_NOT_FOUND") {
    return {
      kind: "unavailable",
      code,
      message:
        "対象パッケージが見つからないか、公開 API から参照できません（アンインストール済み、または可視性制限）。",
    };
  }
  if (code === "SECURITY_ERROR") {
    return {
      kind: "unavailable",
      code,
      message: "アクセス制限によりこのパッケージのメタデータを参照できませんでした。",
    };
  }
  if (code === "PAYLOAD_TOO_LARGE") {
    return {
      kind: "failed",
      code,
      message: "メタデータのサイズが安全上限（256 KB）を超えたため取得できませんでした。",
    };
  }
  return {
    kind: "failed",
    code,
    message: getPluginErrorMessage(error),
  };
}
