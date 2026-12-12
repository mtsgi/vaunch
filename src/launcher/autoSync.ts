import type { AppsChangedPayload } from "../plugins/launcher";
import type { FetchTrigger } from "./sync";

export const DEFAULT_AUTO_SYNC_RETRY_DELAYS_MS: readonly number[] = [1_000, 3_000];

export interface AutoSyncControllerOptions {
  retryDelaysMs?: readonly number[];
  setTimer?: (callback: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

export interface AutoSyncEventDecision {
  shouldSyncList: boolean;
  shouldInvalidateCachesOnly: boolean;
  packages: string[];
  fullInvalidation: boolean;
  targetChangeSeq: number;
  skipReason: "none" | "already_applied" | "invalid_seq";
}

export interface AutoSyncSuccessInput {
  trigger: FetchTrigger;
  completedChangeSeq?: number;
  invalidatedPackages: readonly string[];
  fullInvalidation: boolean;
}

export interface AutoSyncSuccessOutcome {
  autoSyncCount: number;
  appliedListChangeSeq: number;
  ackableSeq: number | null;
  hasRemainingPending: boolean;
  remainingPackages: string[];
  remainingFullInvalidation: boolean;
  remainingMaxChangeSeq: number;
  hasPendingError: boolean;
}

export interface AutoSyncFailureInput {
  packages: readonly string[];
  fullInvalidation: boolean;
  targetChangeSeq: number;
  isForeground: boolean;
  onRetryTrigger: (retryRequest: {
    packages: string[];
    fullInvalidation: boolean;
    changeSeq: number;
    attempt: number;
  }) => void;
}

export interface AutoSyncFailureOutcome {
  scheduledRetryAttempt: number | null;
  delayMs: number | null;
  shouldShowErrorBanner: boolean;
  attemptsUsed: number;
  hasPendingError: boolean;
}

export interface ForegroundRecoveryDecision {
  shouldRecover: boolean;
  packages: string[];
  fullInvalidation: boolean;
  changeSeq: number;
}

/**
 * 自動同期（LauncherApps.Callback 起点）のシーケンス追跡・未反映保持・失敗リトライを調停する。
 *
 * 設計上の不変条件:
 * - JS 受信済み (receivedChangeSeq)・一覧反映済み (appliedListChangeSeq)・
 *   パッケージ別キャッシュ無効化済み (invalidatedSeqByPackage / lastFullInvalidationSeq) を分離管理する。
 * - Push と consumePendingAppsChanged() が順序逆転し異なる変更パッケージを含んでいても、
 *   未反映・未無効化パッケージを絶対に落とさず pendingPackagesBySeq へ統合する。
 * - onSyncSuccess() では completedChangeSeq 以下の反映・無効化済みパッケージのみ消去し、
 *   それ以降に到着した未反映イベント・パッケージは保持して後続同期へ引き継ぐ。
 * - 失敗時はフォアグラウンド中のみ回数制限付きバックオフ（既定 1s -> 3s）で再試行し、
 *   バックグラウンド遷移時は即タイマーを停止して未反映状態のみ保持、次回フォアグラウンド復帰時に 1 回回復する。
 */
export class AutoSyncRetryController {
  private readonly retryDelaysMs: readonly number[];
  private readonly setTimer: (callback: () => void, ms: number) => ReturnType<typeof setTimeout>;
  private readonly clearTimer: (id: ReturnType<typeof setTimeout>) => void;

  private receivedChangeSeq = 0;
  private appliedListChangeSeq = 0;
  private lastFullInvalidationSeq = 0;
  private lastAckedSeq = 0;
  private autoSyncCount = 0;

  private readonly invalidatedSeqByPackage = new Map<string, number>();
  private readonly pendingPackagesBySeq = new Map<string, number>();
  private pendingFullInvalidationSeq = 0;
  private pendingMaxChangeSeq = 0;

  private retryAttempt = 0;
  private retryTimerId: ReturnType<typeof setTimeout> | null = null;
  private hasExhaustedError = false;
  private needsForegroundRecovery = false;
  private disposed = false;

  constructor(options: AutoSyncControllerOptions = {}) {
    this.retryDelaysMs = options.retryDelaysMs ?? DEFAULT_AUTO_SYNC_RETRY_DELAYS_MS;
    this.setTimer = options.setTimer ?? ((cb, ms) => setTimeout(cb, ms));
    this.clearTimer = options.clearTimer ?? ((id) => clearTimeout(id));
  }

  getAutoSyncCount(): number {
    return this.autoSyncCount;
  }

  getAppliedListChangeSeq(): number {
    return this.appliedListChangeSeq;
  }

  getReceivedChangeSeq(): number {
    return this.receivedChangeSeq;
  }

  hasPendingDirty(): boolean {
    return (
      this.pendingPackagesBySeq.size > 0 ||
      this.pendingFullInvalidationSeq > 0 ||
      this.pendingMaxChangeSeq > this.appliedListChangeSeq
    );
  }

  hasPendingError(): boolean {
    return this.hasExhaustedError || this.needsForegroundRecovery;
  }

  /**
   * Native からの Push または consumePendingAppsChanged() で受信した変更バッチを取り込む。
   * 順序逆転した古い seq であっても、未無効化の変更パッケージが含まれていれば落とさずに反映対象へ加える。
   */
  onEventReceived(payload: AppsChangedPayload): AutoSyncEventDecision {
    if (this.disposed || !Number.isFinite(payload.seq) || payload.seq <= 0) {
      return {
        shouldSyncList: false,
        shouldInvalidateCachesOnly: false,
        packages: [],
        fullInvalidation: false,
        targetChangeSeq: 0,
        skipReason: "invalid_seq",
      };
    }

    const seq = Math.floor(payload.seq);
    if (seq > this.receivedChangeSeq) {
      this.receivedChangeSeq = seq;
    }

    const uninvalidatedPackages: string[] = [];
    for (const raw of payload.packages ?? []) {
      const pkg = raw.trim();
      if (pkg.length === 0) {
        continue;
      }
      const alreadyInvalidatedSeq = Math.max(
        this.lastFullInvalidationSeq,
        this.invalidatedSeqByPackage.get(pkg) ?? 0,
      );
      if (seq > alreadyInvalidatedSeq) {
        uninvalidatedPackages.push(pkg);
        const prevPending = this.pendingPackagesBySeq.get(pkg) ?? 0;
        if (seq > prevPending) {
          this.pendingPackagesBySeq.set(pkg, seq);
        }
      }
    }

    const needsFullInvalidation = payload.overflowed && seq > this.lastFullInvalidationSeq;
    if (needsFullInvalidation && seq > this.pendingFullInvalidationSeq) {
      this.pendingFullInvalidationSeq = seq;
    }

    const needsListSync =
      seq > this.appliedListChangeSeq || this.pendingMaxChangeSeq > this.appliedListChangeSeq;
    if (seq > this.pendingMaxChangeSeq) {
      this.pendingMaxChangeSeq = seq;
    }

    if (!needsListSync && uninvalidatedPackages.length === 0 && !needsFullInvalidation) {
      return {
        shouldSyncList: false,
        shouldInvalidateCachesOnly: false,
        packages: [],
        fullInvalidation: false,
        targetChangeSeq: seq,
        skipReason: "already_applied",
      };
    }

    // 新規イベント到着時は既存の待機リトライタイマーを打ち切り、新しい試行予算で即時同期する
    this.cancelRetryTimer();
    this.retryAttempt = 0;
    this.needsForegroundRecovery = false;

    const mergedPackages = Array.from(this.pendingPackagesBySeq.keys());
    const mergedFull = this.pendingFullInvalidationSeq > 0;
    const targetSeq = Math.max(seq, this.pendingMaxChangeSeq);

    if (needsListSync) {
      return {
        shouldSyncList: true,
        shouldInvalidateCachesOnly: false,
        packages: mergedPackages,
        fullInvalidation: mergedFull,
        targetChangeSeq: targetSeq,
        skipReason: "none",
      };
    }

    // 一覧自体は既に seq 以上を反映済みだが、順序逆転バッチに未無効化パッケージが含まれていたケース
    return {
      shouldSyncList: false,
      shouldInvalidateCachesOnly: true,
      packages: uninvalidatedPackages,
      fullInvalidation: needsFullInvalidation,
      targetChangeSeq: seq,
      skipReason: "none",
    };
  }

  /**
   * 順序逆転バッチにより一覧再取得なしでキャッシュ無効化のみ完了した場合に呼ぶ。
   */
  markCacheInvalidationOnlyCompleted(options: {
    seq: number;
    packages: readonly string[];
    fullInvalidation: boolean;
  }): number | null {
    const seq = Math.max(0, Math.floor(options.seq));
    if (options.fullInvalidation) {
      this.lastFullInvalidationSeq = Math.max(this.lastFullInvalidationSeq, seq);
      if (this.pendingFullInvalidationSeq <= seq) {
        this.pendingFullInvalidationSeq = 0;
      }
    }
    for (const raw of options.packages) {
      const pkg = raw.trim();
      if (pkg.length === 0) continue;
      this.invalidatedSeqByPackage.set(
        pkg,
        Math.max(this.invalidatedSeqByPackage.get(pkg) ?? 0, seq),
      );
      const pendingSeq = this.pendingPackagesBySeq.get(pkg);
      if (pendingSeq !== undefined && pendingSeq <= seq) {
        this.pendingPackagesBySeq.delete(pkg);
      }
    }
    return this.computeAckableSeq();
  }

  /**
   * 一覧取得＋UI反映＋キャッシュ無効化が正常完了した際に呼ぶ。
   * completedChangeSeq 以下の反映済み・無効化済み変更のみを消去し、それより新しい未反映イベントは保持する。
   */
  onSyncSuccess(input: AutoSyncSuccessInput): AutoSyncSuccessOutcome {
    const completedSeq =
      input.completedChangeSeq !== undefined &&
      Number.isFinite(input.completedChangeSeq) &&
      input.completedChangeSeq >= 0
        ? Math.floor(input.completedChangeSeq)
        : this.appliedListChangeSeq;

    if (completedSeq > this.appliedListChangeSeq) {
      this.appliedListChangeSeq = completedSeq;
    }

    const isFull =
      input.fullInvalidation || input.trigger === "manual" || input.trigger === "initial";
    if (isFull && completedSeq > this.lastFullInvalidationSeq) {
      this.lastFullInvalidationSeq = completedSeq;
    }

    const invalidatedSet = new Set<string>();
    for (const raw of input.invalidatedPackages) {
      const pkg = raw.trim();
      if (pkg.length > 0) {
        invalidatedSet.add(pkg);
        this.invalidatedSeqByPackage.set(
          pkg,
          Math.max(this.invalidatedSeqByPackage.get(pkg) ?? 0, completedSeq),
        );
      }
    }

    // completedSeq 以下の反映済みかつキャッシュ無効化済みパッケージのみを消去する
    for (const [pkg, pkgSeq] of Array.from(this.pendingPackagesBySeq.entries())) {
      const cacheCovered = isFull || invalidatedSet.has(pkg);
      if (pkgSeq <= completedSeq && cacheCovered) {
        this.pendingPackagesBySeq.delete(pkg);
      }
    }

    if (
      this.pendingFullInvalidationSeq > 0 &&
      this.pendingFullInvalidationSeq <= completedSeq &&
      isFull
    ) {
      this.pendingFullInvalidationSeq = 0;
    }

    if (input.trigger === "auto") {
      this.autoSyncCount += 1;
    }

    this.cancelRetryTimer();
    this.retryAttempt = 0;
    this.hasExhaustedError = false;
    this.needsForegroundRecovery = false;

    const remainingPackages = Array.from(this.pendingPackagesBySeq.keys());
    const remainingFullInvalidation = this.pendingFullInvalidationSeq > 0;
    const remainingMaxChangeSeq = this.computeRemainingMaxSeq();
    const hasRemainingPending =
      remainingPackages.length > 0 ||
      remainingFullInvalidation ||
      this.pendingMaxChangeSeq > this.appliedListChangeSeq;

    const ackableSeq = this.computeAckableSeq();

    return {
      autoSyncCount: this.autoSyncCount,
      appliedListChangeSeq: this.appliedListChangeSeq,
      ackableSeq,
      hasRemainingPending,
      remainingPackages,
      remainingFullInvalidation,
      remainingMaxChangeSeq,
      hasPendingError: this.hasPendingError(),
    };
  }

  /**
   * 自動同期失敗時の処理。
   * - 失敗対象の変更パッケージ・changeSeq は未反映状態に保持し続ける。
   * - フォアグラウンド中かつリトライ枠（既定最大 2 回）が残っていればバックオフタイマーを予約し、
   *   まだエラーバナーは表示しない。
   * - バックグラウンド遷移中ならタイマーを起動せず、次回フォアグラウンド復帰時の 1 回回復に委ねる。
   * - 全リトライ失敗時のみエラーバナー表示を通知し、次回復帰時の 1 回回復フラグを残す。
   */
  onAutoSyncFailure(input: AutoSyncFailureInput): AutoSyncFailureOutcome {
    if (this.disposed) {
      return {
        scheduledRetryAttempt: null,
        delayMs: null,
        shouldShowErrorBanner: false,
        attemptsUsed: this.retryAttempt,
        hasPendingError: false,
      };
    }

    const seq = Math.max(0, Math.floor(input.targetChangeSeq));
    for (const raw of input.packages) {
      const pkg = raw.trim();
      if (pkg.length === 0) continue;
      const prev = this.pendingPackagesBySeq.get(pkg) ?? 0;
      if (seq > prev || prev === 0) {
        this.pendingPackagesBySeq.set(pkg, Math.max(prev, seq));
      }
    }
    if (input.fullInvalidation) {
      this.pendingFullInvalidationSeq = Math.max(this.pendingFullInvalidationSeq, seq || 1);
    }
    if (seq > this.pendingMaxChangeSeq) {
      this.pendingMaxChangeSeq = seq;
    }

    this.cancelRetryTimer();

    if (!input.isForeground) {
      this.needsForegroundRecovery = true;
      return {
        scheduledRetryAttempt: null,
        delayMs: null,
        shouldShowErrorBanner: false,
        attemptsUsed: this.retryAttempt,
        hasPendingError: this.hasPendingError(),
      };
    }

    if (this.retryAttempt < this.retryDelaysMs.length) {
      const delayMs = this.retryDelaysMs[this.retryAttempt];
      const nextAttempt = this.retryAttempt + 1;
      this.retryAttempt = nextAttempt;
      this.retryTimerId = this.setTimer(() => {
        this.retryTimerId = null;
        if (this.disposed) {
          return;
        }
        input.onRetryTrigger({
          packages: Array.from(this.pendingPackagesBySeq.keys()),
          fullInvalidation: this.pendingFullInvalidationSeq > 0,
          changeSeq: this.computeRemainingMaxSeq(),
          attempt: nextAttempt,
        });
      }, delayMs);

      return {
        scheduledRetryAttempt: nextAttempt,
        delayMs,
        shouldShowErrorBanner: false,
        attemptsUsed: nextAttempt,
        hasPendingError: this.hasPendingError(),
      };
    }

    this.hasExhaustedError = true;
    this.needsForegroundRecovery = true;
    return {
      scheduledRetryAttempt: null,
      delayMs: null,
      shouldShowErrorBanner: true,
      attemptsUsed: this.retryAttempt,
      hasPendingError: this.hasPendingError(),
    };
  }

  /**
   * バックグラウンド遷移時は進行中のリトライタイマーを即停止し、未反映状態だけを保持する。
   */
  onBackground(): void {
    if (this.retryTimerId !== null) {
      this.cancelRetryTimer();
      this.needsForegroundRecovery = true;
    }
  }

  /**
   * フォアグラウンド復帰時に、前回の失敗またはバックグラウンド中断で未反映が残っている場合のみ
   * 1 回回復トリガーを返す（変更なし・正常完了済みの通常 HOME 復帰では shouldRecover=false）。
   */
  onForegroundReturn(): ForegroundRecoveryDecision {
    if (this.disposed || !this.needsForegroundRecovery || !this.hasPendingDirty()) {
      return {
        shouldRecover: false,
        packages: [],
        fullInvalidation: false,
        changeSeq: 0,
      };
    }
    this.cancelRetryTimer();
    this.needsForegroundRecovery = false;
    this.retryAttempt = 0;
    return {
      shouldRecover: true,
      packages: Array.from(this.pendingPackagesBySeq.keys()),
      fullInvalidation: this.pendingFullInvalidationSeq > 0,
      changeSeq: this.computeRemainingMaxSeq(),
    };
  }

  dispose(): void {
    this.disposed = true;
    this.cancelRetryTimer();
  }

  private cancelRetryTimer(): void {
    if (this.retryTimerId !== null) {
      this.clearTimer(this.retryTimerId);
      this.retryTimerId = null;
    }
  }

  private computeRemainingMaxSeq(): number {
    let maxSeq = this.pendingMaxChangeSeq;
    for (const seq of this.pendingPackagesBySeq.values()) {
      if (seq > maxSeq) {
        maxSeq = seq;
      }
    }
    if (this.pendingFullInvalidationSeq > maxSeq) {
      maxSeq = this.pendingFullInvalidationSeq;
    }
    return maxSeq;
  }

  /**
   * ネイティブ側へ安全に Ack 可能な最大シーケンスを算出する。
   * 未反映パッケージが残っている場合は、それらの最小シーケンス未満までしか Ack しないことで
   * WebView 再生成時に未反映パッケージがネイティブ側ジャーナルから消えるのを防ぐ。
   */
  private computeAckableSeq(): number | null {
    let safeSeq = this.appliedListChangeSeq;
    if (this.pendingFullInvalidationSeq > 0) {
      safeSeq = Math.min(safeSeq, this.pendingFullInvalidationSeq - 1);
    }
    for (const pkgSeq of this.pendingPackagesBySeq.values()) {
      safeSeq = Math.min(safeSeq, pkgSeq - 1);
    }
    if (safeSeq > this.lastAckedSeq && safeSeq > 0) {
      this.lastAckedSeq = safeSeq;
      return safeSeq;
    }
    return null;
  }
}
