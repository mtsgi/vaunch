import type {
  ApplyNativeAppearanceResult,
  WallpaperColorSource,
  WallpaperKind,
  WallpaperStateSnapshot,
  WallpaperUnavailableReason,
} from "../plugins/launcher";
import { compositeRgbOver, contrastRatioRgb, type RgbColor } from "./appearance";
import type { NormalizedNativeAppearanceTarget } from "./nativeAppearanceSync";
import type { ActiveLayer, MetadataReturnTarget } from "./navigation";
import {
  areWallpaperDisplaySettingsEquivalent,
  cloneBackgroundSettings,
  type BackgroundSettingsV3,
  type HomeBackgroundMode,
  type ThemePreference,
  type WallpaperDisplaySettings,
  type WallpaperOverlayMode,
  type WallpaperTextColorMode,
} from "./settings";

export type EffectiveWallpaperTextColor = "white" | "black";
export type WallpaperOverlayColor = "black" | "white";

export type WallpaperEffectiveFailureReason =
  | Exclude<WallpaperUnavailableReason, null>
  | "native_sync_failed"
  | "native_sync_timeout";

export interface ResolvedWallpaperVisual {
  effectiveTextColor: EffectiveWallpaperTextColor;
  overlayColor: WallpaperOverlayColor;
  overlayOpacityPercent: number;
  overlayCssColor: string;
  useTextShadow: boolean;
  autoTextFallbackUsed: boolean;
}

export type DrawerSurfacePhase = "closed" | "opening" | "open_settled" | "closing";

export interface NativeSurfacePlanInput {
  androidPlatform: boolean;
  activeLayer: ActiveLayer;
  drawerOpen: boolean;
  drawerPhase: DrawerSurfacePhase;
  actionSheetOrigin: MetadataReturnTarget;
  effectiveDark: boolean;
  theme: ThemePreference;
  accentColor: string;
  background: BackgroundSettingsV3;
  /**
   * 永続化確定済みの背景設定。
   * - 未確定（pending / load_failed / unsupported_version）時は null を渡し、ネイティブ起動設定を上書きしない。
   * - 保存失敗中・保存進行中は lastConfirmedSettings.background を渡し、未確定値やプレビュードラフトを混同しない。
   */
  persistedBackground?: BackgroundSettingsV3 | null;
  wallpaperState: WallpaperStateSnapshot;
  runtimeWallpaperFailed: boolean;
  nativeSyncFailedReason?: WallpaperEffectiveFailureReason | null;
  previewDraft: WallpaperDisplaySettings | null;
  previewDockCoversNavBar: boolean;
}

export interface NativeSurfacePlan {
  wallpaperRuntimeAvailable: boolean;
  effectiveFailureReason: WallpaperEffectiveFailureReason | null;
  homeWallpaperVisible: boolean;
  previewWallpaperVisible: boolean;
  documentSurface: "solid" | "wallpaper";
  homeVisual: ResolvedWallpaperVisual;
  previewVisual: ResolvedWallpaperVisual;
  target: NormalizedNativeAppearanceTarget;
}

export const WALLPAPER_WHITE_TEXT_RGB: RgbColor = { r: 0xff, g: 0xff, b: 0xff };
export const WALLPAPER_BLACK_TEXT_RGB: RgbColor = { r: 0x11, g: 0x13, b: 0x17 };
export const WALLPAPER_BLACK_OVERLAY_RGB: RgbColor = { r: 0x00, g: 0x00, b: 0x00 };
export const WALLPAPER_WHITE_OVERLAY_RGB: RgbColor = { r: 0xff, g: 0xff, b: 0xff };

/**
 * 色情報取得不能時（API 24〜26 / WallpaperColors == null）の自動オーバーレイ濃さ。
 * - 白文字 (#FFFFFF) + 黒 54% オーバーレイ: 純白壁紙 (#FFFFFF) 上でも合成色 #757575 で WCAG 2.1 AA (4.61:1 >= 4.5:1) を満たす。
 * - 黒文字 (#111317) + 白 56% オーバーレイ: 純黒壁紙 (#000000) 上でも合成色 #8F8F8F で WCAG 2.1 AA (5.83:1 >= 4.5:1) を満たす。
 */
export const UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY = 54;
export const UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY = 56;

export const OVERLAY_SHADOW_DISABLE_THRESHOLD = 85;
export const OVERLAY_NAV_CONTRAST_DISABLE_THRESHOLD = 85;

export const DRAWER_OPEN_SETTLE_TIMEOUT_MS = 280;
export const DRAWER_CLOSE_SETTLE_TIMEOUT_MS = 240;

export const WALLPAPER_MODE_LABELS: Readonly<Record<HomeBackgroundMode, string>> = {
  solid: "単色",
  wallpaper: "Android壁紙",
};

export const WALLPAPER_TEXT_COLOR_LABELS: Readonly<Record<WallpaperTextColorMode, string>> = {
  auto: "自動",
  white: "白",
  black: "黒",
};

export const WALLPAPER_OVERLAY_MODE_LABELS: Readonly<Record<WallpaperOverlayMode, string>> = {
  auto: "自動",
  manual: "手動",
};

export const WALLPAPER_KIND_LABELS: Readonly<Record<WallpaperKind, string>> = {
  static: "静止画壁紙",
  live: "ライブ壁紙",
  unknown: "種別不明",
};

export const WALLPAPER_COLOR_SOURCE_LABELS: Readonly<Record<WallpaperColorSource, string>> = {
  hints: "OS 色ヒント",
  palette: "代表色輝度",
  unavailable: "色情報なし（安全既定値）",
};

/**
 * 初期の壁紙スナップショットを生成する。
 * Android 起動直後（非同期の初回壁紙色取得完了前）は colorSource="unavailable" の暫定状態とし、
 * ネイティブ起動側 (WallpaperCore.resolveBootWallpaperUi) と同一の暫定配色で一致させる。
 */
export function createInitialWallpaperState(
  androidPlatform: boolean,
  bootSupportedHint: boolean | null = null,
): WallpaperStateSnapshot {
  if (!androidPlatform) {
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
      seq: 0,
    };
  }
  const supported = bootSupportedHint !== false;
  return {
    supported,
    unavailableReason: supported ? null : "not_supported",
    wallpaperKind: "unknown",
    canOpenWallpaperPicker: true,
    setWallpaperAllowed: true,
    touchEventsControlSupported: false,
    colorSource: "unavailable",
    supportsDarkText: null,
    primaryLuminance: null,
    luminanceSpread: null,
    seq: 0,
  };
}

export function resolveEffectiveWallpaperTextColor(
  setting: WallpaperTextColorMode,
  snapshot: Pick<WallpaperStateSnapshot, "supportsDarkText">,
): { effectiveTextColor: EffectiveWallpaperTextColor; autoFallbackUsed: boolean } {
  if (setting === "white") {
    return { effectiveTextColor: "white", autoFallbackUsed: false };
  }
  if (setting === "black") {
    return { effectiveTextColor: "black", autoFallbackUsed: false };
  }
  if (snapshot.supportsDarkText === true) {
    return { effectiveTextColor: "black", autoFallbackUsed: false };
  }
  if (snapshot.supportsDarkText === false) {
    return { effectiveTextColor: "white", autoFallbackUsed: false };
  }
  return { effectiveTextColor: "white", autoFallbackUsed: true };
}

/**
 * 実効文字色と壁紙色情報から、自動オーバーレイの濃さ (0..100%) を算出する。
 * Android 側 WallpaperCore.resolveAutoOverlayOpacity と完全に同一のアルゴリズム・閾値を使用する。
 */
export function resolveAutoWallpaperOverlayOpacity(
  effectiveTextColor: EffectiveWallpaperTextColor,
  snapshot: Pick<
    WallpaperStateSnapshot,
    "colorSource" | "supportsDarkText" | "primaryLuminance" | "luminanceSpread"
  >,
): number {
  const lum = snapshot.primaryLuminance;
  const spread = snapshot.luminanceSpread;
  const hasLuminance =
    snapshot.colorSource !== "unavailable" && lum !== null && Number.isFinite(lum);

  if (!hasLuminance) {
    if (snapshot.supportsDarkText === true) {
      return effectiveTextColor === "black" ? 28 : UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY;
    }
    if (snapshot.supportsDarkText === false) {
      return effectiveTextColor === "white" ? 24 : UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY;
    }
    return effectiveTextColor === "white"
      ? UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY
      : UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY;
  }

  const clampedLum = Math.max(0, Math.min(1, lum));
  const mixedBump = spread !== null && Number.isFinite(spread) && spread >= 0.35 ? 8 : 0;

  if (effectiveTextColor === "white") {
    let base: number;
    if (clampedLum <= 0.12) {
      base = 16;
    } else if (clampedLum <= 0.35) {
      base = 28;
    } else if (clampedLum < 0.7) {
      base = 46;
    } else {
      base = 54;
    }
    return Math.min(56, base + mixedBump);
  }

  let base: number;
  if (clampedLum >= 0.78) {
    base = 18;
  } else if (clampedLum >= 0.45) {
    base = 32;
  } else if (clampedLum > 0.15) {
    base = 52;
  } else {
    base = 58;
  }
  return Math.min(62, base + mixedBump);
}

export function clampOverlayOpacity(raw: number): number {
  if (!Number.isFinite(raw)) {
    return 0;
  }
  return Math.max(0, Math.min(100, Math.round(raw)));
}

export function formatOverlayCssColor(
  color: WallpaperOverlayColor,
  opacityPercent: number,
): string {
  const clamped = clampOverlayOpacity(opacityPercent);
  const alpha = clamped / 100;
  const rgb = color === "black" ? "0, 0, 0" : "255, 255, 255";
  return `rgba(${rgb}, ${alpha})`;
}

export function resolveWallpaperVisual(
  display: WallpaperDisplaySettings,
  snapshot: Pick<
    WallpaperStateSnapshot,
    "colorSource" | "supportsDarkText" | "primaryLuminance" | "luminanceSpread"
  >,
): ResolvedWallpaperVisual {
  const { effectiveTextColor, autoFallbackUsed } = resolveEffectiveWallpaperTextColor(
    display.wallpaperTextColor,
    snapshot,
  );
  const overlayColor: WallpaperOverlayColor = effectiveTextColor === "white" ? "black" : "white";
  const overlayOpacityPercent =
    display.wallpaperOverlayMode === "manual"
      ? clampOverlayOpacity(display.wallpaperOverlayOpacity)
      : resolveAutoWallpaperOverlayOpacity(effectiveTextColor, snapshot);

  return {
    effectiveTextColor,
    overlayColor,
    overlayOpacityPercent,
    overlayCssColor: formatOverlayCssColor(overlayColor, overlayOpacityPercent),
    useTextShadow: overlayOpacityPercent < OVERLAY_SHADOW_DISABLE_THRESHOLD,
    autoTextFallbackUsed: autoFallbackUsed,
  };
}

/**
 * 任意の壁紙単色に対する実効文字色・オーバーレイ合成後の WCAG 2.1 コントラスト比を算出する。
 */
export function computeWallpaperTextContrast(
  visual: ResolvedWallpaperVisual,
  wallpaperBgRgb: RgbColor,
): number {
  const overlayRgb =
    visual.overlayColor === "black" ? WALLPAPER_BLACK_OVERLAY_RGB : WALLPAPER_WHITE_OVERLAY_RGB;
  const textRgb =
    visual.effectiveTextColor === "white" ? WALLPAPER_WHITE_TEXT_RGB : WALLPAPER_BLACK_TEXT_RGB;
  const compositedBg = compositeRgbOver(
    overlayRgb,
    visual.overlayOpacityPercent / 100,
    wallpaperBgRgb,
  );
  return contrastRatioRgb(textRgb, compositedBg);
}

export function createWallpaperDraft(background: BackgroundSettingsV3): WallpaperDisplaySettings {
  return {
    wallpaperTextColor: background.wallpaperTextColor,
    wallpaperOverlayMode: background.wallpaperOverlayMode,
    wallpaperOverlayOpacity: background.wallpaperOverlayOpacity,
  };
}

export function isWallpaperDraftDirty(
  draft: WallpaperDisplaySettings | null,
  background: BackgroundSettingsV3,
): boolean {
  if (!draft) {
    return false;
  }
  return !areWallpaperDisplaySettingsEquivalent(draft, background);
}

export function resolveEffectiveWallpaperFailureReason(input: {
  androidPlatform: boolean;
  wallpaperState: WallpaperStateSnapshot;
  runtimeWallpaperFailed: boolean;
  nativeSyncFailedReason?: WallpaperEffectiveFailureReason | null;
}): WallpaperEffectiveFailureReason | null {
  if (!input.androidPlatform) {
    return "web_environment";
  }
  if (input.nativeSyncFailedReason) {
    return input.nativeSyncFailedReason;
  }
  if (input.runtimeWallpaperFailed) {
    return input.wallpaperState.unavailableReason ?? "window_error";
  }
  if (!input.wallpaperState.supported) {
    return input.wallpaperState.unavailableReason ?? "not_supported";
  }
  return null;
}

/**
 * 保存設定・プレビュードラフト・ネイティブ実効状態の 3 層を分離した上で、
 * 現在画面に対応するネイティブウィンドウ・システムバー・CSS サーフェス計画を決定する。
 *
 * - API 24〜33（touchEventsControlSupported=false）ではプライバシーを優先し、
 *   完全に画面を覆う不透明画面（設定・メタデータ・展開完了後ドロワー）で showWallpaperFlag を解除する。
 * - API 34+（touchEventsControlSupported=true）では公開 API でライブ壁紙タッチ転送を無効化できるため、
 *   壁紙モード中は画面遷移時の点滅を防ぐ目的で FLAG_SHOW_WALLPAPER と PixelFormat.TRANSLUCENT を維持する。
 */
export function resolveNativeSurfacePlan(input: NativeSurfacePlanInput): NativeSurfacePlan {
  const effectiveFailureReason = resolveEffectiveWallpaperFailureReason({
    androidPlatform: input.androidPlatform,
    wallpaperState: input.wallpaperState,
    runtimeWallpaperFailed: input.runtimeWallpaperFailed,
    nativeSyncFailedReason: input.nativeSyncFailedReason,
  });
  const wallpaperRuntimeAvailable = effectiveFailureReason === null;

  const homeVisual = resolveWallpaperVisual(input.background, input.wallpaperState);
  const previewVisual = resolveWallpaperVisual(
    input.previewDraft ?? input.background,
    input.wallpaperState,
  );

  const homeWallpaperVisible = wallpaperRuntimeAvailable && input.background.mode === "wallpaper";
  const previewWallpaperVisible =
    wallpaperRuntimeAvailable && input.activeLayer === "wallpaper_preview";

  const isDrawerAnimating = input.drawerPhase === "opening" || input.drawerPhase === "closing";

  const isHomeSurfaceLayer =
    input.activeLayer === "home" ||
    (input.activeLayer === "sheet" && input.actionSheetOrigin === "home");

  const isDrawerSlideShowingHome =
    homeWallpaperVisible &&
    isDrawerAnimating &&
    (input.activeLayer === "drawer" || input.activeLayer === "home");

  const surfaceMode: "solid" | "wallpaper" =
    previewWallpaperVisible ||
    (homeWallpaperVisible && (isHomeSurfaceLayer || isDrawerSlideShowingHome))
      ? "wallpaper"
      : "solid";

  const wallpaperSessionActive =
    wallpaperRuntimeAvailable &&
    (input.background.mode === "wallpaper" || input.activeLayer === "wallpaper_preview");

  // PixelFormat.TRANSLUCENT と FLAG_SHOW_WALLPAPER を分離制御する
  const windowFormatTranslucent = wallpaperSessionActive;
  const showWallpaperFlag =
    surfaceMode === "wallpaper"
      ? true
      : wallpaperSessionActive && input.wallpaperState.touchEventsControlSupported;

  let lightStatusBarIcons: boolean = !input.effectiveDark;
  let lightNavigationBarIcons: boolean = !input.effectiveDark;
  let enforceNavigationBarContrast = false;

  if (previewWallpaperVisible) {
    const draftDarkIcons = previewVisual.effectiveTextColor === "black";
    lightStatusBarIcons = draftDarkIcons;
    if (input.previewDockCoversNavBar) {
      lightNavigationBarIcons = !input.effectiveDark;
      enforceNavigationBarContrast = false;
    } else {
      lightNavigationBarIcons = draftDarkIcons;
      enforceNavigationBarContrast =
        previewVisual.overlayOpacityPercent < OVERLAY_NAV_CONTRAST_DISABLE_THRESHOLD;
    }
  } else if (
    homeWallpaperVisible &&
    input.activeLayer === "sheet" &&
    input.actionSheetOrigin === "home"
  ) {
    // 上端（ステータスバー）: ライトテーマの 25% 暗スクリム＋明壁紙のみ暗アイコン、それ以外は明アイコン
    lightStatusBarIcons = !input.effectiveDark && homeVisual.effectiveTextColor === "black";
    // 下端（ナビバー）: 不透明テーマ背景の操作シート本体に一致させる
    lightNavigationBarIcons = !input.effectiveDark;
    enforceNavigationBarContrast = false;
  } else if (homeWallpaperVisible && input.activeLayer === "home") {
    const homeDarkIcons = homeVisual.effectiveTextColor === "black";
    lightStatusBarIcons = homeDarkIcons;
    lightNavigationBarIcons = homeDarkIcons;
    enforceNavigationBarContrast =
      homeVisual.overlayOpacityPercent < OVERLAY_NAV_CONTRAST_DISABLE_THRESHOLD;
  } else if (homeWallpaperVisible && isDrawerSlideShowingHome) {
    const homeDarkIcons = homeVisual.effectiveTextColor === "black";
    lightStatusBarIcons = homeDarkIcons;
    if (input.drawerPhase === "opening") {
      // 下から不透明ドロワーがせり上がるため、下端はドロワーのテーマ色に合わせる
      lightNavigationBarIcons = !input.effectiveDark;
      enforceNavigationBarContrast = false;
    } else {
      lightNavigationBarIcons = homeDarkIcons;
      enforceNavigationBarContrast =
        homeVisual.overlayOpacityPercent < OVERLAY_NAV_CONTRAST_DISABLE_THRESHOLD;
    }
  } else {
    // 単色ホーム・展開完了後ドロワー・ドロワー起点シート・設定・背景設定・メタデータ・プレビュー単色フォールバック
    lightStatusBarIcons = !input.effectiveDark;
    lightNavigationBarIcons = !input.effectiveDark;
    enforceNavigationBarContrast = false;
  }

  const bootBackground: BackgroundSettingsV3 | null =
    input.persistedBackground === undefined
      ? cloneBackgroundSettings(input.background)
      : input.persistedBackground
        ? cloneBackgroundSettings(input.persistedBackground)
        : null;

  return {
    wallpaperRuntimeAvailable,
    effectiveFailureReason,
    homeWallpaperVisible,
    previewWallpaperVisible,
    documentSurface: surfaceMode,
    homeVisual,
    previewVisual,
    target: {
      theme: input.theme,
      accentColor: input.accentColor,
      surfaceMode,
      showWallpaperFlag,
      windowFormatTranslucent,
      lightStatusBarIcons,
      lightNavigationBarIcons,
      enforceNavigationBarContrast,
      bootBackground,
    },
  };
}

export function didTargetRequestWallpaperFeature(
  target: NormalizedNativeAppearanceTarget,
): boolean {
  return (
    target.surfaceMode === "wallpaper" || target.showWallpaperFlag || target.windowFormatTranslucent
  );
}

/**
 * ネイティブ適用結果から Web 側がランタイム壁紙フォールバックへ切り替えるべきか判定する。
 */
export function didNativeFallbackToSolidWallpaper(
  requested: NormalizedNativeAppearanceTarget,
  applied: ApplyNativeAppearanceResult,
): boolean {
  if (!didTargetRequestWallpaperFeature(requested)) {
    return false;
  }
  if (!applied.wallpaperSupported) {
    return true;
  }
  return requested.surfaceMode === "wallpaper" && applied.effectiveSurfaceMode !== "wallpaper";
}

export type WallpaperPreviewOperationKind = "apply" | "retry_save" | "revert";

export interface WallpaperPreviewSessionToken {
  sessionId: number;
  opId: number;
  kind: WallpaperPreviewOperationKind;
}

export interface WallpaperPreviewApplyToken extends WallpaperPreviewSessionToken {
  kind: "apply";
  draftToSave: WallpaperDisplaySettings;
}

export interface WallpaperPreviewSessionSnapshot {
  sessionId: number | null;
  draft: WallpaperDisplaySettings | null;
  activeOperationKind: WallpaperPreviewOperationKind | null;
  isSubmitting: boolean;
  hasFailedAppliedDraft: boolean;
}

function cloneWallpaperDisplay(display: WallpaperDisplaySettings): WallpaperDisplaySettings {
  return {
    wallpaperTextColor: display.wallpaperTextColor,
    wallpaperOverlayMode: display.wallpaperOverlayMode,
    wallpaperOverlayOpacity: clampOverlayOpacity(display.wallpaperOverlayOpacity),
  };
}

/**
 * 壁紙プレビューのセッション世代と非同期保存・再試行・復元の競合を制御する純粋ステートマシン。
 *
 * 保証する不変条件:
 * 1. 適用・再試行・復元処理中（isSubmitting=true）はドラフト編集と重複適用を拒否する。
 * 2. プレビューを開くたびに sessionId を単調増加させ、キャンセル・Back・HOME・再入場後に
 *    古い非同期保存／再試行／復元が完了しても新しいプレビューを閉じたりドラフトを破壊しない。
 * 3. このセッションで「適用」したが保存失敗した値（lastFailedAppliedDraft）と、
 *    未適用のドラフト編集を区別し、別設定の失敗や失敗後の新規ドラフト編集がある状態での
 *    再試行成功／復元完了で未適用ドラフトを消失させない。
 */
export class WallpaperPreviewSessionController {
  private nextSessionId = 0;
  private nextOpId = 0;
  private sessionId: number | null = null;
  private draft: WallpaperDisplaySettings | null = null;
  private activeOperation: {
    sessionId: number;
    opId: number;
    kind: WallpaperPreviewOperationKind;
    submittedDraft: WallpaperDisplaySettings | null;
  } | null = null;
  private lastFailedAppliedDraft: WallpaperDisplaySettings | null = null;
  private readonly onChange?: (snapshot: WallpaperPreviewSessionSnapshot) => void;

  constructor(options?: { onChange?: (snapshot: WallpaperPreviewSessionSnapshot) => void }) {
    this.onChange = options?.onChange;
  }

  getSnapshot(): WallpaperPreviewSessionSnapshot {
    return {
      sessionId: this.sessionId,
      draft: this.draft ? cloneWallpaperDisplay(this.draft) : null,
      activeOperationKind: this.activeOperation?.kind ?? null,
      isSubmitting: this.activeOperation !== null,
      hasFailedAppliedDraft: this.lastFailedAppliedDraft !== null,
    };
  }

  isOpen(): boolean {
    return this.sessionId !== null;
  }

  isSubmitting(): boolean {
    return this.activeOperation !== null;
  }

  open(baseBackground: BackgroundSettingsV3): number {
    this.nextSessionId += 1;
    this.sessionId = this.nextSessionId;
    this.draft = createWallpaperDraft(baseBackground);
    this.activeOperation = null;
    this.lastFailedAppliedDraft = null;
    this.emit();
    return this.sessionId;
  }

  close(): void {
    if (
      this.sessionId === null &&
      this.draft === null &&
      this.activeOperation === null &&
      this.lastFailedAppliedDraft === null
    ) {
      return;
    }
    this.sessionId = null;
    this.draft = null;
    this.activeOperation = null;
    this.lastFailedAppliedDraft = null;
    this.emit();
  }

  updateDraft(next: WallpaperDisplaySettings): boolean {
    if (this.sessionId === null || this.activeOperation !== null) {
      return false;
    }
    this.draft = cloneWallpaperDisplay(next);
    this.emit();
    return true;
  }

  beginApply(): WallpaperPreviewApplyToken | null {
    if (this.sessionId === null || this.draft === null || this.activeOperation !== null) {
      return null;
    }
    this.nextOpId += 1;
    const draftToSave = cloneWallpaperDisplay(this.draft);
    const op = {
      sessionId: this.sessionId,
      opId: this.nextOpId,
      kind: "apply" as const,
      submittedDraft: draftToSave,
    };
    this.activeOperation = op;
    this.emit();
    return {
      sessionId: op.sessionId,
      opId: op.opId,
      kind: "apply",
      draftToSave: cloneWallpaperDisplay(draftToSave),
    };
  }

  finishApply(
    token: WallpaperPreviewApplyToken,
    result: { saveError: string | null; currentBackground: BackgroundSettingsV3 },
  ): { shouldClosePreview: boolean; stale: boolean } {
    if (
      this.sessionId !== token.sessionId ||
      this.activeOperation === null ||
      this.activeOperation.opId !== token.opId ||
      this.activeOperation.kind !== "apply"
    ) {
      return { shouldClosePreview: false, stale: true };
    }
    const submitted = this.activeOperation.submittedDraft;
    this.activeOperation = null;

    if (result.saveError === null) {
      this.lastFailedAppliedDraft = null;
      const matchesDraft =
        submitted !== null &&
        this.draft !== null &&
        areWallpaperDisplaySettingsEquivalent(this.draft, submitted);
      const matchesCurrent =
        submitted !== null &&
        areWallpaperDisplaySettingsEquivalent(result.currentBackground, submitted);
      if (matchesDraft && matchesCurrent) {
        this.close();
        return { shouldClosePreview: true, stale: false };
      }
      this.emit();
      return { shouldClosePreview: false, stale: false };
    }

    this.lastFailedAppliedDraft = submitted ? cloneWallpaperDisplay(submitted) : null;
    this.emit();
    return { shouldClosePreview: false, stale: false };
  }

  beginRetrySave(): WallpaperPreviewSessionToken | null {
    if (this.sessionId === null || this.activeOperation !== null) {
      return null;
    }
    this.nextOpId += 1;
    const op = {
      sessionId: this.sessionId,
      opId: this.nextOpId,
      kind: "retry_save" as const,
      submittedDraft: this.lastFailedAppliedDraft
        ? cloneWallpaperDisplay(this.lastFailedAppliedDraft)
        : null,
    };
    this.activeOperation = op;
    this.emit();
    return {
      sessionId: op.sessionId,
      opId: op.opId,
      kind: "retry_save",
    };
  }

  finishRetrySave(
    token: WallpaperPreviewSessionToken,
    result: { saveError: string | null; currentBackground: BackgroundSettingsV3 },
  ): { shouldClosePreview: boolean; stale: boolean } {
    if (
      this.sessionId !== token.sessionId ||
      this.activeOperation === null ||
      this.activeOperation.opId !== token.opId ||
      this.activeOperation.kind !== "retry_save"
    ) {
      return { shouldClosePreview: false, stale: true };
    }
    const failedApplied = this.activeOperation.submittedDraft;
    this.activeOperation = null;

    if (result.saveError === null) {
      this.lastFailedAppliedDraft = null;
      const shouldClose =
        failedApplied !== null &&
        this.draft !== null &&
        areWallpaperDisplaySettingsEquivalent(this.draft, failedApplied) &&
        areWallpaperDisplaySettingsEquivalent(result.currentBackground, failedApplied);
      if (shouldClose) {
        this.close();
        return { shouldClosePreview: true, stale: false };
      }
      this.emit();
      return { shouldClosePreview: false, stale: false };
    }

    this.emit();
    return { shouldClosePreview: false, stale: false };
  }

  beginRevert(): WallpaperPreviewSessionToken | null {
    if (this.sessionId === null || this.activeOperation !== null) {
      return null;
    }
    this.nextOpId += 1;
    const op = {
      sessionId: this.sessionId,
      opId: this.nextOpId,
      kind: "revert" as const,
      submittedDraft: this.lastFailedAppliedDraft
        ? cloneWallpaperDisplay(this.lastFailedAppliedDraft)
        : null,
    };
    this.activeOperation = op;
    this.emit();
    return {
      sessionId: op.sessionId,
      opId: op.opId,
      kind: "revert",
    };
  }

  finishRevert(
    token: WallpaperPreviewSessionToken,
    persistedBackground: BackgroundSettingsV3,
  ): { draftReset: boolean; stale: boolean } {
    if (
      this.sessionId !== token.sessionId ||
      this.activeOperation === null ||
      this.activeOperation.opId !== token.opId ||
      this.activeOperation.kind !== "revert"
    ) {
      return { draftReset: false, stale: true };
    }
    const failedApplied = this.activeOperation.submittedDraft;
    this.activeOperation = null;
    this.lastFailedAppliedDraft = null;

    // このセッションで適用して失敗した値そのものを編集中だった場合のみ保存済み設定へ戻し、
    // 別の未適用ドラフト編集がある場合はユーザー編集を保護する。
    const shouldResetDraft =
      failedApplied !== null &&
      this.draft !== null &&
      areWallpaperDisplaySettingsEquivalent(this.draft, failedApplied);
    if (shouldResetDraft) {
      this.draft = createWallpaperDraft(persistedBackground);
    }
    this.emit();
    return { draftReset: shouldResetDraft, stale: false };
  }

  abortOperation(token: WallpaperPreviewSessionToken): boolean {
    if (
      this.sessionId !== token.sessionId ||
      this.activeOperation === null ||
      this.activeOperation.opId !== token.opId
    ) {
      return false;
    }
    this.activeOperation = null;
    this.emit();
    return true;
  }

  private emit(): void {
    this.onChange?.(this.getSnapshot());
  }
}

/**
 * 単調増加 seq により古い非同期壁紙応答や遅延イベントを破棄するガード。
 */
export class WallpaperStateGuard {
  private lastAcceptedSeq = 0;

  reset(): void {
    this.lastAcceptedSeq = 0;
  }

  shouldAccept(snapshot: WallpaperStateSnapshot, options?: { force?: boolean }): boolean {
    if (options?.force) {
      if (Number.isFinite(snapshot.seq) && snapshot.seq > this.lastAcceptedSeq) {
        this.lastAcceptedSeq = snapshot.seq;
      }
      return true;
    }
    if (!Number.isFinite(snapshot.seq) || snapshot.seq <= 0) {
      return this.lastAcceptedSeq === 0;
    }
    if (snapshot.seq < this.lastAcceptedSeq) {
      return false;
    }
    this.lastAcceptedSeq = snapshot.seq;
    return true;
  }

  getLastAcceptedSeq(): number {
    return this.lastAcceptedSeq;
  }
}

export interface DrawerTransitionTimerApi {
  setTimeout: (callback: () => void, delayMs: number) => ReturnType<typeof setTimeout>;
  clearTimeout: (handle: ReturnType<typeof setTimeout>) => void;
}

export interface DrawerSurfaceTransitionOptions {
  onPhaseChange: (phase: DrawerSurfacePhase) => void;
  openSettleMs?: number;
  closeSettleMs?: number;
  timers?: DrawerTransitionTimerApi;
}

/**
 * ドロワー開閉中の透過維持と、開閉完了後の確実な不透明確定（取り残し防止）を管理する純粋コントローラ。
 *
 * - transitionend 未発火時でも安全タイマーで必ず open_settled / closed へ収束する。
 * - prefers-reduced-motion: reduce 時は即座に open_settled / closed へ遷移する。
 * - 高速な開閉往復では世代番号で古いタイマー・古い transitionend を無効化する。
 * - 回転・折りたたみ開閉・IME 表示・設定遷移時は forceSettleIfOpen() で即座に open_settled へ確定する。
 */
export class DrawerSurfaceTransitionController {
  private phase: DrawerSurfacePhase = "closed";
  private drawerOpen = false;
  private transitionGen = 0;
  private timerHandle: ReturnType<typeof setTimeout> | null = null;
  private disposed = false;

  private readonly onPhaseChange: (phase: DrawerSurfacePhase) => void;
  private readonly openSettleMs: number;
  private readonly closeSettleMs: number;
  private readonly timers: DrawerTransitionTimerApi;

  constructor(options: DrawerSurfaceTransitionOptions) {
    this.onPhaseChange = options.onPhaseChange;
    this.openSettleMs = options.openSettleMs ?? DRAWER_OPEN_SETTLE_TIMEOUT_MS;
    this.closeSettleMs = options.closeSettleMs ?? DRAWER_CLOSE_SETTLE_TIMEOUT_MS;
    this.timers = options.timers ?? {
      setTimeout: (cb, ms) => globalThis.setTimeout(cb, ms),
      clearTimeout: (id) => globalThis.clearTimeout(id),
    };
  }

  getPhase(): DrawerSurfacePhase {
    return this.phase;
  }

  onDrawerOpenChanged(open: boolean, reducedMotion: boolean): DrawerSurfacePhase {
    if (this.disposed) {
      return this.phase;
    }
    this.drawerOpen = open;
    this.cancelTimer();
    this.transitionGen += 1;
    const gen = this.transitionGen;

    if (open) {
      if (reducedMotion || this.phase === "open_settled") {
        return this.setPhase("open_settled");
      }
      this.setPhase("opening");
      this.timerHandle = this.timers.setTimeout(() => {
        this.timerHandle = null;
        if (!this.disposed && this.transitionGen === gen && this.phase === "opening") {
          this.setPhase("open_settled");
        }
      }, this.openSettleMs);
      return this.phase;
    }

    if (reducedMotion || this.phase === "closed") {
      return this.setPhase("closed");
    }
    this.setPhase("closing");
    this.timerHandle = this.timers.setTimeout(() => {
      this.timerHandle = null;
      if (!this.disposed && this.transitionGen === gen && this.phase === "closing") {
        this.setPhase("closed");
      }
    }, this.closeSettleMs);
    return this.phase;
  }

  onTransitionEnd(propertyName?: string): DrawerSurfacePhase {
    if (this.disposed) {
      return this.phase;
    }
    if (propertyName && propertyName !== "transform") {
      return this.phase;
    }
    if (this.phase === "opening" && this.drawerOpen) {
      this.cancelTimer();
      return this.setPhase("open_settled");
    }
    if (this.phase === "closing" && !this.drawerOpen) {
      this.cancelTimer();
      return this.setPhase("closed");
    }
    return this.phase;
  }

  /**
   * 画面回転・折りたたみ開閉・IME 表示・上位画面（設定／メタデータ）遷移時に呼び出し、
   * 途中の opening / closing 状態が取り残されないよう即座に確定状態へ収束させる。
   */
  forceSettle(): DrawerSurfacePhase {
    if (this.disposed) {
      return this.phase;
    }
    this.cancelTimer();
    this.transitionGen += 1;
    return this.setPhase(this.drawerOpen ? "open_settled" : "closed");
  }

  dispose(): void {
    this.disposed = true;
    this.cancelTimer();
  }

  private cancelTimer(): void {
    if (this.timerHandle !== null) {
      this.timers.clearTimeout(this.timerHandle);
      this.timerHandle = null;
    }
  }

  private setPhase(next: DrawerSurfacePhase): DrawerSurfacePhase {
    if (this.phase === next) {
      return this.phase;
    }
    this.phase = next;
    this.onPhaseChange(next);
    return this.phase;
  }
}

export function formatWallpaperOverlaySummary(
  display: WallpaperDisplaySettings,
  visual: ResolvedWallpaperVisual,
): string {
  if (display.wallpaperOverlayMode === "manual") {
    return `手動 ${visual.overlayOpacityPercent}%`;
  }
  return `自動（現在 ${visual.overlayOpacityPercent}%）`;
}

export function formatBackgroundSummary(
  background: BackgroundSettingsV3,
  wallpaperState: WallpaperStateSnapshot,
  runtimeWallpaperFailed: boolean,
  androidPlatform: boolean,
): string {
  if (background.mode === "solid") {
    return "単色";
  }
  if (!androidPlatform || !wallpaperState.supported || runtimeWallpaperFailed) {
    return "Android壁紙（利用不可のため単色で表示中）";
  }
  const textLabel = WALLPAPER_TEXT_COLOR_LABELS[background.wallpaperTextColor];
  const overlayLabel =
    background.wallpaperOverlayMode === "manual"
      ? `手動 ${background.wallpaperOverlayOpacity}%`
      : "自動";
  return `Android壁紙・文字: ${textLabel}・オーバーレイ: ${overlayLabel}`;
}

export function formatWallpaperUnavailableMessage(
  reason: WallpaperEffectiveFailureReason | null,
  androidPlatform: boolean,
): string {
  if (!androidPlatform || reason === "web_environment") {
    return "この環境は Android ネイティブではないため、Android 壁紙の表示・変更は利用できません（安全な単色背景で表示しています）。";
  }
  if (reason === "native_sync_timeout") {
    return "Android 側の壁紙表示切替がタイムアウトしたため、一時的に不透明な単色背景へ切り替えています。保存済みの背景設定は保持されています。";
  }
  if (reason === "native_sync_failed") {
    return "Android 側との壁紙表示同期に失敗したため、一時的に不透明な単色背景へ切り替えています。保存済みの背景設定は保持されています。";
  }
  if (reason === "window_error") {
    return "壁紙表示用の透過ウィンドウを適用できなかったため、一時的に不透明な単色背景へ切り替えています。保存済みの背景設定は保持されています。";
  }
  if (reason === "service_unavailable") {
    return "端末の壁紙サービスへ接続できないため、一時的に不透明な単色背景で表示しています。保存済みの背景設定は保持されており、次回起動・復帰時に再確認します。";
  }
  return "この端末またはユーザー環境では Android 壁紙が利用できないため、一時的に不透明な単色背景で表示しています。保存済みの背景設定は保持されており、利用可能になった際に自動適用されます。";
}

export function formatWallpaperPreviewFallbackMessage(
  reason: WallpaperEffectiveFailureReason | null,
  androidPlatform: boolean,
): string {
  if (!androidPlatform || reason === "web_environment") {
    return "現在の環境では実際の Android 壁紙を表示できないため、単色背景で表示しています。";
  }
  if (reason === "native_sync_timeout") {
    return "Android 側の壁紙表示切替がタイムアウトしたため、実壁紙を表示できず安全な単色背景へ切り替えています。保存済み設定と編集中の調整内容は保持されています。";
  }
  if (reason === "native_sync_failed") {
    return "Android 側との壁紙表示同期に失敗したため、実壁紙を表示できず安全な単色背景へ切り替えています。保存済み設定と編集中の調整内容は保持されています。";
  }
  if (reason === "window_error") {
    return "透過ウィンドウを適用できなかったため、実壁紙を表示できず安全な単色背景へ切り替えています。保存済み設定と編集中の調整内容は保持されています。";
  }
  if (reason === "service_unavailable") {
    return "端末の壁紙サービスに接続できないため、実壁紙を表示できず安全な単色背景へ切り替えています。保存済み設定と編集中の調整内容は保持されています。";
  }
  return "現在の端末では実壁紙を表示できないため、安全な単色背景へ切り替えています。保存済み設定と編集中の調整内容は保持されています。";
}

export function formatWallpaperDiagnosticStatus(
  wallpaperState: WallpaperStateSnapshot,
  runtimeWallpaperFailed: boolean,
  androidPlatform: boolean,
): string {
  if (!androidPlatform) {
    return "利用対象外 (Web)";
  }
  if (!wallpaperState.supported || runtimeWallpaperFailed) {
    return "利用不可（単色フォールバック中）";
  }
  const kind = WALLPAPER_KIND_LABELS[wallpaperState.wallpaperKind];
  const color = WALLPAPER_COLOR_SOURCE_LABELS[wallpaperState.colorSource];
  return `対応（${kind} / ${color}）`;
}

export function applyDocumentSurface(surface: "solid" | "wallpaper"): void {
  if (typeof document === "undefined") {
    return;
  }
  const root = document.documentElement;
  if (surface === "wallpaper") {
    root.dataset.surface = "wallpaper";
  } else {
    delete root.dataset.surface;
  }
}

export function isPreviewDockCoveringBottomNav(): boolean {
  if (typeof window === "undefined") {
    return true;
  }
  return !(window.innerHeight <= 500 && window.innerWidth >= 600);
}

export function isReducedMotionPreferred(): boolean {
  if (typeof window === "undefined" || typeof window.matchMedia !== "function") {
    return false;
  }
  try {
    return window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  } catch {
    return false;
  }
}
