import {
  getPluginErrorCode,
  getPluginErrorMessage,
  type HomeTargetKind,
  type LauncherApp,
} from "../plugins/launcher";
import type { ActiveLayer } from "./navigation";
import {
  areHomeLaunchTargetsEquivalent,
  extractPackageNameFromComponent,
  type HomeLaunchTarget,
  type HomeLaunchTargetMode,
} from "./settings";
import type { SettingsHydrationPhase } from "./settingsSync";

export type ResolvedHomeTargetStatus =
  | "auto"
  | "disabled"
  | "available"
  | "unavailable"
  | "unknown";

export interface ResolvedHomeLaunchTarget {
  mode: HomeLaunchTargetMode;
  status: ResolvedHomeTargetStatus;
  app: LauncherApp | null;
  componentName: string | null;
  displayLabel: string | null;
  packageName: string | null;
  isWebApk: boolean;
}

export interface HomeTargetErrorBannerState {
  kind: HomeTargetKind;
  message: string;
}

export interface FormattedHomeTargetLaunchError {
  message: string;
  shouldRefreshApps: boolean;
}

export type LaunchSourceKind = "app" | HomeTargetKind;

export interface LaunchAttemptToken {
  readonly id: number;
  readonly kind: LaunchSourceKind;
  readonly navSeq: number;
  readonly activeLayer: ActiveLayer;
}

export interface AppLaunchCoordinatorOptions {
  cooldownMs?: number;
  now?: () => number;
}

export interface AppLaunchCoordinator {
  tryBegin(context: {
    kind: LaunchSourceKind;
    navSeq: number;
    activeLayer: ActiveLayer;
  }): LaunchAttemptToken | null;
  finish(token: LaunchAttemptToken, succeeded: boolean): boolean;
  /**
   * 進行中の時計／日付起動をキャンセル済みとしてマークし、ネイティブ側へ通知すべき requestId を返す。
   * 単一フライト制御 (inFlightToken) はネイティブ応答の finish() まで維持する。
   */
  cancelInFlightHomeTarget(): number | null;
  isInFlight(): boolean;
  isBusy(): boolean;
  /**
   * Activity 復帰時に成功後クールダウンのみを解除する。
   * 未完了の起動処理 (inFlightToken) は絶対に解除せず、復帰時の二重起動を防止する。
   */
  onActivityResume(): void;
  /**
   * 非同期起動の完了時に、画面リセットやエラー表示を行ってよいか判定する。
   * 開始後にキャンセル・ユーザー画面遷移（userNavigationSeq 変化）・レイヤー変更・アンマウントが
   * 起きていた場合は遅延応答による意図しない画面操作を防ぐ。
   */
  shouldApplyOutcome(
    token: LaunchAttemptToken,
    current: {
      isUnmounted: boolean;
      navSeq: number;
      activeLayer: ActiveLayer;
    },
  ): boolean;
  dispose(): void;
}

export const DEFAULT_LAUNCH_COOLDOWN_MS = 600;

export function getHomeTargetKindLabel(kind: HomeTargetKind): string {
  return kind === "clock" ? "時計" : "日付";
}

export function getHomeTargetDefaultAppLabel(kind: HomeTargetKind): string {
  return kind === "clock" ? "時計アプリ" : "カレンダーアプリ";
}

/**
 * 時計・日付の起動先設定と現在のアプリ一覧を突き合わせて表示用状態を解決する。
 * - hasAuthoritativeAppList が false（キャッシュ未確定／初回 getApps 未完了・失敗／Web）の場合は、
 *   キャッシュの欠落のみで "unavailable" と断定せず "unknown" を返す。
 * - 手動指定の実際の起動可否は常にネイティブ側 LauncherApps を最終正本とする。
 */
export function resolveHomeLaunchTarget(
  target: HomeLaunchTarget,
  appByComponent: ReadonlyMap<string, LauncherApp>,
  hasAuthoritativeAppList: boolean,
): ResolvedHomeLaunchTarget {
  if (target.mode === "auto") {
    return {
      mode: "auto",
      status: "auto",
      app: null,
      componentName: null,
      displayLabel: null,
      packageName: null,
      isWebApk: false,
    };
  }
  if (target.mode === "disabled") {
    return {
      mode: "disabled",
      status: "disabled",
      app: null,
      componentName: null,
      displayLabel: null,
      packageName: null,
      isWebApk: false,
    };
  }

  const app = appByComponent.get(target.componentName) ?? null;
  if (app) {
    return {
      mode: "app",
      status: "available",
      app,
      componentName: app.componentName,
      displayLabel: app.label,
      packageName: app.packageName,
      isWebApk: app.isWebApk,
    };
  }

  const fallbackPackage = extractPackageNameFromComponent(target.componentName);
  return {
    mode: "app",
    status: hasAuthoritativeAppList ? "unavailable" : "unknown",
    app: null,
    componentName: target.componentName,
    displayLabel: target.label ?? fallbackPackage,
    packageName: fallbackPackage,
    isWebApk: target.isWebApk === true,
  };
}

export function formatHomeTargetSummary(
  kind: HomeTargetKind,
  resolved: ResolvedHomeLaunchTarget,
): string {
  if (resolved.mode === "disabled") {
    return "無効";
  }
  if (resolved.mode === "auto") {
    return `自動（${getHomeTargetDefaultAppLabel(kind)}）`;
  }
  const label = resolved.displayLabel ?? resolved.packageName ?? "指定アプリ";
  if (resolved.status === "unavailable") {
    return `${label}（利用不可・自動にフォールバック中）`;
  }
  return label;
}

export function formatHomeTargetAriaLabel(
  kind: HomeTargetKind,
  displayText: string,
  resolved: ResolvedHomeLaunchTarget,
): string {
  const defaultAppLabel = getHomeTargetDefaultAppLabel(kind);
  if (resolved.mode === "app" && resolved.status === "available" && resolved.displayLabel) {
    return `${displayText}、${resolved.displayLabel}を起動`;
  }
  if (resolved.mode === "app" && resolved.status === "unavailable") {
    return `${displayText}、${defaultAppLabel}を自動選択で起動`;
  }
  return `${displayText}、${defaultAppLabel}を起動`;
}

/**
 * 時計・日付の起動失敗をインラインバナー向けに整形する。
 * ホスト Activity のフォーカス喪失・非アクティブによる抑止 (ACTIVITY_NOT_FOREGROUND) や
 * ユーザー操作による明示キャンセル (LAUNCH_CANCELLED) は不要なエラー表示を行わないため null を返す。
 */
export function formatHomeTargetLaunchError(
  kind: HomeTargetKind,
  error: unknown,
  options: {
    androidPlatform: boolean;
    manualLabel?: string | null;
  },
): FormattedHomeTargetLaunchError | null {
  const code = getPluginErrorCode(error);
  if (code === "ACTIVITY_NOT_FOREGROUND" || code === "LAUNCH_CANCELLED") {
    return null;
  }

  const defaultAppLabel = getHomeTargetDefaultAppLabel(kind);
  if (!options.androidPlatform || code === "UNAVAILABLE") {
    return {
      message: `${defaultAppLabel}の起動は Android 実機で利用できます。設定からタップ動作を確認・変更できます。`,
      shouldRefreshApps: false,
    };
  }

  if (code === "NO_CANDIDATE") {
    return {
      message: `起動できる${defaultAppLabel}が見つかりませんでした。設定から起動するアプリを手動で指定できます。`,
      shouldRefreshApps: false,
    };
  }

  if (code === "APP_NOT_FOUND") {
    const targetName = options.manualLabel ? `「${options.manualLabel}」` : defaultAppLabel;
    return {
      message: `${targetName}を起動できませんでした。設定から起動するアプリを変更できます。`,
      shouldRefreshApps: true,
    };
  }

  const detail = getPluginErrorMessage(error);
  const targetName = options.manualLabel ? `「${options.manualLabel}」` : defaultAppLabel;
  return {
    message: `${targetName}を起動できませんでした（${detail}）。設定から起動するアプリを変更できます。`,
    shouldRefreshApps: false,
  };
}

/**
 * 時計・日付タップと通常アプリ起動（お気に入り・ドロワー・検索結果）を横断する単一フライト制御。
 */
export function createAppLaunchCoordinator(
  options: AppLaunchCoordinatorOptions = {},
): AppLaunchCoordinator {
  const cooldownMs = options.cooldownMs ?? DEFAULT_LAUNCH_COOLDOWN_MS;
  const now = options.now ?? (() => Date.now());

  let nextId = 0;
  let inFlightToken: LaunchAttemptToken | null = null;
  let cooldownUntilMs: number | null = null;
  const cancelledTokenIds = new Set<number>();

  return {
    tryBegin(context) {
      if (inFlightToken !== null) {
        return null;
      }
      if (cooldownUntilMs !== null) {
        if (now() < cooldownUntilMs) {
          return null;
        }
        cooldownUntilMs = null;
      }
      nextId += 1;
      if (cancelledTokenIds.size > 16) {
        const pruneBefore = nextId - 8;
        for (const id of cancelledTokenIds) {
          if (id < pruneBefore) {
            cancelledTokenIds.delete(id);
          }
        }
      }
      const token: LaunchAttemptToken = {
        id: nextId,
        kind: context.kind,
        navSeq: context.navSeq,
        activeLayer: context.activeLayer,
      };
      inFlightToken = token;
      return token;
    },

    finish(token, succeeded) {
      if (inFlightToken === null || inFlightToken.id !== token.id) {
        return false;
      }
      inFlightToken = null;
      const wasCancelled = cancelledTokenIds.has(token.id);
      cooldownUntilMs = succeeded && !wasCancelled && cooldownMs > 0 ? now() + cooldownMs : null;
      return true;
    },

    cancelInFlightHomeTarget() {
      if (
        inFlightToken === null ||
        (inFlightToken.kind !== "clock" && inFlightToken.kind !== "date")
      ) {
        return null;
      }
      if (cancelledTokenIds.has(inFlightToken.id)) {
        return null;
      }
      cancelledTokenIds.add(inFlightToken.id);
      return inFlightToken.id;
    },

    isInFlight() {
      return inFlightToken !== null;
    },

    isBusy() {
      if (inFlightToken !== null) {
        return true;
      }
      if (cooldownUntilMs !== null) {
        if (now() < cooldownUntilMs) {
          return true;
        }
        cooldownUntilMs = null;
      }
      return false;
    },

    onActivityResume() {
      // 未完了起動 (inFlightToken) は絶対に解除せず、成功後クールダウンのみ解除する
      cooldownUntilMs = null;
    },

    shouldApplyOutcome(token, current) {
      if (current.isUnmounted || cancelledTokenIds.has(token.id)) {
        return false;
      }
      return current.navSeq === token.navSeq && current.activeLayer === token.activeLayer;
    },

    dispose() {
      inFlightToken = null;
      cooldownUntilMs = null;
      cancelledTokenIds.clear();
    },
  };
}

/**
 * 設定子画面の「アプリ指定」タブ選択途中状態（永続化前の UI ドラフト）を
 * 正本設定の変化（元に戻す・初期非同期復元・未来バージョン保護）と整合させる。
 */
export function reconcileTargetPickerDraft(input: {
  isSelectingApp: boolean;
  prevTarget: HomeLaunchTarget;
  nextTarget: HomeLaunchTarget;
  hydrationPhase: SettingsHydrationPhase;
}): boolean {
  if (input.hydrationPhase === "unsupported_version") {
    return false;
  }
  if (input.nextTarget.mode === "app") {
    return false;
  }
  if (!areHomeLaunchTargetsEquivalent(input.prevTarget, input.nextTarget)) {
    return false;
  }
  return input.isSelectingApp;
}
