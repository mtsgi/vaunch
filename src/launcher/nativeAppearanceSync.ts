import type { ApplyNativeAppearanceResult } from "../plugins/launcher";
import type { HomeBackgroundMode, ThemePreference } from "./settings";
import type { SettingsHydrationPhase } from "./settingsSync";

export interface NativeAppearanceTarget {
  theme: ThemePreference;
  accentColor: string;
  surfaceMode?: "solid" | "wallpaper";
  showWallpaperFlag?: boolean;
  windowFormatTranslucent?: boolean;
  lightStatusBarIcons?: boolean | null;
  lightNavigationBarIcons?: boolean | null;
  enforceNavigationBarContrast?: boolean | null;
  bootBackgroundMode?: HomeBackgroundMode;
}

export interface NormalizedNativeAppearanceTarget {
  theme: ThemePreference;
  accentColor: string;
  surfaceMode: "solid" | "wallpaper";
  showWallpaperFlag: boolean;
  windowFormatTranslucent: boolean;
  lightStatusBarIcons: boolean | null;
  lightNavigationBarIcons: boolean | null;
  enforceNavigationBarContrast: boolean | null;
  bootBackgroundMode: HomeBackgroundMode;
}

export interface NativeAppearanceSyncGateInput {
  hydrationPhase: SettingsHydrationPhase;
  currentTarget: NativeAppearanceTarget;
  initialTargetKey: string;
  hasSyncedNativeBefore: boolean;
}

export interface NativeAppearanceSyncSnapshot {
  desiredKey: string | null;
  confirmedKey: string | null;
  inFlight: boolean;
  needsRetry: boolean;
  nativeStateUncertain: boolean;
  desiredRevision: number;
}

export interface NativeAppearanceSyncControllerOptions {
  apply: (target: NormalizedNativeAppearanceTarget) => Promise<ApplyNativeAppearanceResult | void>;
  onApplied?: (
    result: ApplyNativeAppearanceResult,
    target: NormalizedNativeAppearanceTarget,
  ) => void;
  onError?: (error: unknown, target: NormalizedNativeAppearanceTarget) => void;
  onRecovered?: (target: NormalizedNativeAppearanceTarget) => void;
}

export interface NativeAppearanceSyncController {
  requestSync(target: NativeAppearanceTarget): Promise<void>;
  retryIfNeeded(): Promise<void>;
  getSnapshot(): NativeAppearanceSyncSnapshot;
  dispose(): void;
}

export function cloneNativeAppearanceTarget(
  target: NativeAppearanceTarget,
): NormalizedNativeAppearanceTarget {
  const surfaceMode = target.surfaceMode === "wallpaper" ? "wallpaper" : "solid";
  return {
    theme: target.theme,
    accentColor: target.accentColor,
    surfaceMode,
    showWallpaperFlag: target.showWallpaperFlag ?? surfaceMode === "wallpaper",
    windowFormatTranslucent: target.windowFormatTranslucent ?? surfaceMode === "wallpaper",
    lightStatusBarIcons:
      typeof target.lightStatusBarIcons === "boolean" ? target.lightStatusBarIcons : null,
    lightNavigationBarIcons:
      typeof target.lightNavigationBarIcons === "boolean" ? target.lightNavigationBarIcons : null,
    enforceNavigationBarContrast:
      typeof target.enforceNavigationBarContrast === "boolean"
        ? target.enforceNavigationBarContrast
        : null,
    bootBackgroundMode: target.bootBackgroundMode === "wallpaper" ? "wallpaper" : "solid",
  };
}

function formatNullableBool(value: boolean | null): string {
  if (value === true) {
    return "1";
  }
  if (value === false) {
    return "0";
  }
  return "n";
}

export function serializeNativeAppearanceKey(target: NativeAppearanceTarget): string {
  const normalized = cloneNativeAppearanceTarget(target);
  return [
    normalized.theme,
    normalized.accentColor,
    normalized.surfaceMode,
    normalized.showWallpaperFlag ? "1" : "0",
    normalized.windowFormatTranslucent ? "1" : "0",
    formatNullableBool(normalized.lightStatusBarIcons),
    formatNullableBool(normalized.lightNavigationBarIcons),
    formatNullableBool(normalized.enforceNavigationBarContrast),
    normalized.bootBackgroundMode,
  ].join("|");
}

/**
 * 現在の設定スナップショットで Android ネイティブ側へ外観同期を実行すべきか判定する。
 * - 正本確定後（ready / unsupported_version）は常に同期する。
 * - 正本未確定（pending / load_failed）の間は、読込失敗や外観以外の早期操作で
 *   ネイティブ起動背景を上書きしないよう、明示的な外観・背景・画面状態変更（またはその取消）が
 *   発生した場合にのみ同期する。
 */
export function shouldSyncNativeAppearance(input: NativeAppearanceSyncGateInput): boolean {
  if (input.hydrationPhase === "ready" || input.hydrationPhase === "unsupported_version") {
    return true;
  }
  const currentKey = serializeNativeAppearanceKey(input.currentTarget);
  return currentKey !== input.initialTargetKey || input.hasSyncedNativeBefore;
}

/**
 * Android ネイティブ外観（ウィンドウ背景・WebView 背景・FLAG_SHOW_WALLPAPER・PixelFormat・
 * システムバー・フォールバック配色）の同期を単一フライト直列ループで制御するコントローラ。
 *
 * 保証する不変条件:
 * 1. confirmedKey は applyNativeAppearance が UI スレッド適用完了後に resolve したときのみ更新する。
 * 2. 高速連続切替・応答遅延・一時失敗・元に戻す操作でも、単一フライト＋世代番号（desiredRevision）で
 *    必ず最新の外観・壁紙ターゲットへ収束させる。
 * 3. 一時失敗時は needsRetry=true・nativeStateUncertain=true として保持し、
 *    通常復帰時（retryIfNeeded）や元に戻す操作で確実に再同期できる。
 * 4. ネイティブ側が壁紙描画失敗により SOLID へ実効フォールバックした場合は、最新リビジョンに限り
 *    onApplied 経由で Web 側へ実効状態を通知する。
 */
export function createNativeAppearanceSyncController(
  options: NativeAppearanceSyncControllerOptions,
): NativeAppearanceSyncController {
  const { apply, onApplied, onError, onRecovered } = options;

  let desiredTarget: NormalizedNativeAppearanceTarget | null = null;
  let desiredRevision = 0;
  let confirmedKey: string | null = null;
  let needsRetry = false;
  let nativeStateUncertain = false;
  let activeLoopPromise: Promise<void> | null = null;
  let disposed = false;

  function ensureSyncLoop(): Promise<void> {
    if (disposed || desiredTarget === null) {
      return Promise.resolve();
    }
    if (activeLoopPromise !== null) {
      return activeLoopPromise;
    }

    const loopPromise = (async () => {
      try {
        while (!disposed && desiredTarget !== null) {
          const target = cloneNativeAppearanceTarget(desiredTarget);
          const targetKey = serializeNativeAppearanceKey(target);
          const targetRevision = desiredRevision;

          if (!nativeStateUncertain && !needsRetry && confirmedKey === targetKey) {
            break;
          }

          const wasRetrying = needsRetry;
          if (confirmedKey !== targetKey) {
            nativeStateUncertain = true;
          }

          try {
            const appliedResult = await apply(target);
            if (disposed) {
              break;
            }
            confirmedKey = targetKey;
            nativeStateUncertain = false;
            needsRetry = false;
            if (wasRetrying) {
              onRecovered?.(target);
            }
            if (
              appliedResult &&
              typeof appliedResult === "object" &&
              desiredRevision === targetRevision
            ) {
              onApplied?.(appliedResult, target);
            }
          } catch (error) {
            if (disposed) {
              break;
            }
            confirmedKey = null;
            nativeStateUncertain = true;

            if (desiredRevision !== targetRevision) {
              needsRetry = false;
              continue;
            }

            needsRetry = true;
            onError?.(error, target);
            if (!disposed && desiredRevision !== targetRevision) {
              needsRetry = false;
              continue;
            }
            break;
          }
        }
      } finally {
        activeLoopPromise = null;
      }
    })();

    activeLoopPromise = loopPromise;
    return loopPromise;
  }

  function requestSync(target: NativeAppearanceTarget): Promise<void> {
    if (disposed) {
      return Promise.resolve();
    }
    const normalized = cloneNativeAppearanceTarget(target);
    const nextKey = serializeNativeAppearanceKey(normalized);
    const prevKey = desiredTarget ? serializeNativeAppearanceKey(desiredTarget) : null;

    if (prevKey === nextKey) {
      if (activeLoopPromise !== null) {
        return activeLoopPromise;
      }
      return Promise.resolve();
    }

    desiredTarget = normalized;
    desiredRevision += 1;

    if (
      activeLoopPromise === null &&
      !nativeStateUncertain &&
      !needsRetry &&
      confirmedKey === nextKey
    ) {
      return Promise.resolve();
    }

    needsRetry = false;
    return ensureSyncLoop();
  }

  function retryIfNeeded(): Promise<void> {
    if (disposed || desiredTarget === null) {
      return Promise.resolve();
    }
    const desiredKey = serializeNativeAppearanceKey(desiredTarget);
    if (!needsRetry && !nativeStateUncertain && confirmedKey === desiredKey) {
      return Promise.resolve();
    }
    if (activeLoopPromise !== null) {
      return activeLoopPromise;
    }
    return ensureSyncLoop();
  }

  function getSnapshot(): NativeAppearanceSyncSnapshot {
    return {
      desiredKey: desiredTarget ? serializeNativeAppearanceKey(desiredTarget) : null,
      confirmedKey,
      inFlight: activeLoopPromise !== null,
      needsRetry,
      nativeStateUncertain,
      desiredRevision,
    };
  }

  function dispose(): void {
    disposed = true;
  }

  return {
    requestSync,
    retryIfNeeded,
    getSnapshot,
    dispose,
  };
}
