import type { ApplyNativeAppearanceResult } from "../plugins/launcher";
import {
  cloneBackgroundSettings,
  type BackgroundSettingsV3,
  type ThemePreference,
} from "./settings";
import type { SettingsHydrationPhase } from "./settingsSync";

export const DEFAULT_NATIVE_APPEARANCE_TIMEOUT_MS = 4000;

export class NativeAppearanceSyncTimeoutError extends Error {
  readonly code = "NATIVE_SYNC_TIMEOUT";

  constructor(timeoutMs: number) {
    super(`applyNativeAppearance timed out after ${timeoutMs}ms.`);
    this.name = "NativeAppearanceSyncTimeoutError";
  }
}

export function isNativeAppearanceSyncTimeoutError(error: unknown): boolean {
  if (error instanceof NativeAppearanceSyncTimeoutError) {
    return true;
  }
  return (
    typeof error === "object" &&
    error !== null &&
    "code" in error &&
    (error as { code?: unknown }).code === "NATIVE_SYNC_TIMEOUT"
  );
}

export interface NativeAppearanceTarget {
  theme: ThemePreference;
  accentColor: string;
  surfaceMode?: "solid" | "wallpaper";
  showWallpaperFlag?: boolean;
  windowFormatTranslucent?: boolean;
  lightStatusBarIcons?: boolean | null;
  lightNavigationBarIcons?: boolean | null;
  enforceNavigationBarContrast?: boolean | null;
  /**
   * 永続化確定済みの背景設定全体。
   * 未確定（pending / load_failed / unsupported_version）のときは null を渡し、
   * ネイティブ側が SharedPreferences 正本から読み込んだ起動用背景を上書きしない。
   */
  bootBackground?: BackgroundSettingsV3 | null;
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
  bootBackground: BackgroundSettingsV3 | null;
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

export interface NativeAppearanceSyncTimers {
  setTimeout: (callback: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimeout: (handle: ReturnType<typeof setTimeout>) => void;
}

export interface NativeAppearanceSyncControllerOptions {
  apply: (target: NormalizedNativeAppearanceTarget) => Promise<ApplyNativeAppearanceResult | void>;
  onApplied?: (
    result: ApplyNativeAppearanceResult,
    target: NormalizedNativeAppearanceTarget,
  ) => void;
  onError?: (error: unknown, target: NormalizedNativeAppearanceTarget) => void;
  onRecovered?: (target: NormalizedNativeAppearanceTarget) => void;
  /** 1 回の applyNativeAppearance 呼び出しのタイムアウト（ms）。0 以下で無効。 */
  timeoutMs?: number;
  timers?: NativeAppearanceSyncTimers;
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
    bootBackground: target.bootBackground ? cloneBackgroundSettings(target.bootBackground) : null,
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

function serializeBootBackgroundKey(bg: BackgroundSettingsV3 | null): string {
  if (!bg) {
    return "none";
  }
  return `${bg.mode}:${bg.wallpaperTextColor}:${bg.wallpaperOverlayMode}:${bg.wallpaperOverlayOpacity}`;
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
    serializeBootBackgroundKey(normalized.bootBackground),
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
 * システムバー・フォールバック配色・起動用背景設定）の同期を単一フライト直列ループで制御するコントローラ。
 *
 * 保証する不変条件:
 * 1. confirmedKey は applyNativeAppearance が UI スレッド適用完了後に resolve したときのみ更新する。
 * 2. 高速連続切替・応答遅延・タイムアウト・一時失敗・元に戻す操作でも、単一フライト＋世代番号
 *    （desiredRevision）で必ず最新の外観・壁紙ターゲットへ収束させ、遅延完了を破棄する。
 * 3. 一時失敗・タイムアウト時は needsRetry=true・nativeStateUncertain=true として保持し、
 *    最新ターゲットに対してのみ onError を通知する。
 * 4. 復旧時（onRecovered）および実効結果通知（onApplied）は最新リビジョンに一致する場合のみ発火する。
 */
export function createNativeAppearanceSyncController(
  options: NativeAppearanceSyncControllerOptions,
): NativeAppearanceSyncController {
  const {
    apply,
    onApplied,
    onError,
    onRecovered,
    timeoutMs = DEFAULT_NATIVE_APPEARANCE_TIMEOUT_MS,
    timers = {
      setTimeout: (cb, ms) => globalThis.setTimeout(cb, ms),
      clearTimeout: (handle) => globalThis.clearTimeout(handle),
    },
  } = options;

  let desiredTarget: NormalizedNativeAppearanceTarget | null = null;
  let desiredRevision = 0;
  let confirmedKey: string | null = null;
  let needsRetry = false;
  let hadSyncError = false;
  let nativeStateUncertain = false;
  let activeLoopPromise: Promise<void> | null = null;
  let activeTimeoutHandle: ReturnType<typeof setTimeout> | null = null;
  let disposed = false;

  function clearActiveTimeout(): void {
    if (activeTimeoutHandle !== null) {
      timers.clearTimeout(activeTimeoutHandle);
      activeTimeoutHandle = null;
    }
  }

  function applyWithTimeout(
    target: NormalizedNativeAppearanceTarget,
  ): Promise<ApplyNativeAppearanceResult | void> {
    if (timeoutMs <= 0) {
      return apply(target);
    }
    return new Promise<ApplyNativeAppearanceResult | void>((resolve, reject) => {
      let settled = false;
      const handle = timers.setTimeout(() => {
        if (settled) {
          return;
        }
        settled = true;
        if (activeTimeoutHandle === handle) {
          activeTimeoutHandle = null;
        }
        reject(new NativeAppearanceSyncTimeoutError(timeoutMs));
      }, timeoutMs);
      activeTimeoutHandle = handle;

      let callPromise: Promise<ApplyNativeAppearanceResult | void>;
      try {
        callPromise = apply(target);
      } catch (syncError) {
        settled = true;
        timers.clearTimeout(handle);
        if (activeTimeoutHandle === handle) {
          activeTimeoutHandle = null;
        }
        reject(syncError);
        return;
      }

      Promise.resolve(callPromise).then(
        (result) => {
          if (settled) {
            return;
          }
          settled = true;
          timers.clearTimeout(handle);
          if (activeTimeoutHandle === handle) {
            activeTimeoutHandle = null;
          }
          resolve(result);
        },
        (error) => {
          if (settled) {
            return;
          }
          settled = true;
          timers.clearTimeout(handle);
          if (activeTimeoutHandle === handle) {
            activeTimeoutHandle = null;
          }
          reject(error);
        },
      );
    });
  }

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

          const wasRetrying = needsRetry || hadSyncError;
          if (confirmedKey !== targetKey) {
            nativeStateUncertain = true;
          }

          try {
            const appliedResult = await applyWithTimeout(target);
            if (disposed) {
              break;
            }
            confirmedKey = targetKey;
            nativeStateUncertain = false;
            needsRetry = false;
            if (desiredRevision === targetRevision) {
              if (wasRetrying) {
                hadSyncError = false;
                onRecovered?.(target);
              }
              if (appliedResult && typeof appliedResult === "object") {
                onApplied?.(appliedResult, target);
              }
            }
          } catch (error) {
            if (disposed) {
              break;
            }
            confirmedKey = null;
            nativeStateUncertain = true;
            hadSyncError = true;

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
        clearActiveTimeout();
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
    clearActiveTimeout();
  }

  return {
    requestSync,
    retryIfNeeded,
    getSnapshot,
    dispose,
  };
}
