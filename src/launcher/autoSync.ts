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

interface PendingPackageEntry {
  maxSeq: number;
  minPossibleSeq: number;
}

/**
 * 自動同期（LauncherApps.Callback 起点）のシーケンス追跡・未反映保持・失敗リトライを調停する。
 *
 * 設計上の不変条件:
 * - JS 受信済み (receivedChangeSeq)・一覧反映済み (appliedListChangeSeq)・
 *   パッケージ別キャッシュ無効化済み (invalidatedSeqByPackage / lastFullInvalidationSeq)・
 *   ネイティブへ安全に Ack 可能な上限 (getSafeAckableSeq) を厳密に分離管理する。
 * - 初期一覧取得 (trigger="initial") はキャッシュ全無効化を伴わないため、
 *   一覧反映済みシーケンスのみを進め、未受信・未無効化の変更シーケンスを勝手に Ack しない。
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
  private readonly pendingPackagesBySeq = new Map<string, PendingPackageEntry>();
  private pendingFullInvalidationSeq = 0;
  private pendingFullInvalidationMinSeq = 0;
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

  /**
   * 一覧反映とキャッシュ無効化の双方が完了している、ネイティブへ安全に Ack 可能な最大シーケンスを返す（非破壊的）。
   * 一覧反映済みシーケンス (appliedListChangeSeq) とは厳密に区別する。
   */
  getSafeAckableSeq(): number {
    // キャッシュ無効化まで確認できている上限シーケンス:
    // - fullInvalidation（手動更新 / overflowed）で全キャッシュ無効化済みなら lastFullInvalidationSeq まで安全
    // - パッケージ単位無効化の場合は、実際にイベントを受信して変更パッケージを把握済みの receivedChangeSeq までが上限
    const cacheKnownCeiling = Math.max(this.lastFullInvalidationSeq, this.receivedChangeSeq);
    let safeSeq = Math.min(this.appliedListChangeSeq, cacheKnownCeiling);
    if (this.pendingFullInvalidationSeq > 0) {
      const effectiveMin = Math.max(
        this.pendingFullInvalidationMinSeq > 0 ? this.pendingFullInvalidationMinSeq : 1,
        this.lastFullInvalidationSeq + 1,
      );
      safeSeq = Math.min(safeSeq, effectiveMin - 1);
    }
    for (const entry of this.pendingPackagesBySeq.values()) {
      const effectiveMin = Math.max(entry.minPossibleSeq, this.lastFullInvalidationSeq + 1);
      safeSeq = Math.min(safeSeq, effectiveMin - 1);
    }
    return Math.max(0, safeSeq);
  }

  /**
   * 未送信の安全な Ack シーケンスがあれば lastAckedSeq を進めて返す。
   */
  consumeAckableSeq(): number | null {
    return this.computeAckableSeq();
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
    const prevReceivedSeq = this.receivedChangeSeq;
    if (seq > this.receivedChangeSeq) {
      this.receivedChangeSeq = seq;
    }

    const baseFloor =
      seq > prevReceivedSeq
        ? Math.max(this.lastAckedSeq, this.lastFullInvalidationSeq, prevReceivedSeq)
        : Math.max(this.lastAckedSeq, this.lastFullInvalidationSeq);
    const batchMinPossibleSeq = Math.max(1, Math.min(seq, baseFloor + 1));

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
        const prevPending = this.pendingPackagesBySeq.get(pkg);
        if (prevPending) {
          this.pendingPackagesBySeq.set(pkg, {
            maxSeq: Math.max(prevPending.maxSeq, seq),
            minPossibleSeq: Math.min(prevPending.minPossibleSeq, batchMinPossibleSeq),
          });
        } else {
          this.pendingPackagesBySeq.set(pkg, {
            maxSeq: seq,
            minPossibleSeq: batchMinPossibleSeq,
          });
        }
      }
    }

    const needsFullInvalidation = payload.overflowed && seq > this.lastFullInvalidationSeq;
    if (needsFullInvalidation) {
      if (this.pendingFullInvalidationSeq === 0) {
        this.pendingFullInvalidationSeq = seq;
        this.pendingFullInvalidationMinSeq = batchMinPossibleSeq;
      } else {
        this.pendingFullInvalidationSeq = Math.max(this.pendingFullInvalidationSeq, seq);
        this.pendingFullInvalidationMinSeq = Math.min(
          this.pendingFullInvalidationMinSeq,
          batchMinPossibleSeq,
        );
      }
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

    // 一覧自体は既に seq 以上を反映済みだが、初期回収や順序逆転バッチに未無効化パッケージが含まれていたケース
    return {
      shouldSyncList: false,
      shouldInvalidateCachesOnly: true,
      packages: mergedPackages,
      fullInvalidation: mergedFull,
      targetChangeSeq: targetSeq,
      skipReason: "none",
    };
  }

  /**
   * 初期回収・順序逆転バッチにより一覧再取得なしでキャッシュ無効化のみ完了した場合に呼ぶ。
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
        this.pendingFullInvalidationMinSeq = 0;
      }
      for (const [pkg, entry] of Array.from(this.pendingPackagesBySeq.entries())) {
        if (entry.maxSeq <= seq) {
          this.pendingPackagesBySeq.delete(pkg);
        }
      }
    }
    for (const raw of options.packages) {
      const pkg = raw.trim();
      if (pkg.length === 0) continue;
      this.invalidatedSeqByPackage.set(
        pkg,
        Math.max(this.invalidatedSeqByPackage.get(pkg) ?? 0, seq),
      );
      const pendingEntry = this.pendingPackagesBySeq.get(pkg);
      if (pendingEntry !== undefined && pendingEntry.maxSeq <= seq) {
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

    // 初期取得 (trigger="initial") は一覧反映のみであり全キャッシュ無効化ではないため、
    // fullInvalidation が明示された場合または手動更新 (trigger="manual") のみ全無効化済みとして記録する
    const isFull = input.fullInvalidation || input.trigger === "manual";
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
    for (const [pkg, entry] of Array.from(this.pendingPackagesBySeq.entries())) {
      const cacheCovered = isFull || invalidatedSet.has(pkg);
      if (entry.maxSeq <= completedSeq && cacheCovered) {
        this.pendingPackagesBySeq.delete(pkg);
      }
    }

    if (
      this.pendingFullInvalidationSeq > 0 &&
      this.pendingFullInvalidationSeq <= completedSeq &&
      isFull
    ) {
      this.pendingFullInvalidationSeq = 0;
      this.pendingFullInvalidationMinSeq = 0;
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
    const fallbackMinSeq = Math.max(
      1,
      Math.min(seq > 0 ? seq : 1, Math.max(this.lastAckedSeq, this.lastFullInvalidationSeq) + 1),
    );
    for (const raw of input.packages) {
      const pkg = raw.trim();
      if (pkg.length === 0) continue;
      const prev = this.pendingPackagesBySeq.get(pkg);
      if (prev) {
        this.pendingPackagesBySeq.set(pkg, {
          maxSeq: Math.max(prev.maxSeq, seq),
          minPossibleSeq: prev.minPossibleSeq,
        });
      } else {
        this.pendingPackagesBySeq.set(pkg, {
          maxSeq: seq,
          minPossibleSeq: fallbackMinSeq,
        });
      }
    }
    if (input.fullInvalidation) {
      const nextFullSeq = Math.max(this.pendingFullInvalidationSeq, seq || 1);
      if (this.pendingFullInvalidationSeq === 0) {
        this.pendingFullInvalidationMinSeq = fallbackMinSeq;
      }
      this.pendingFullInvalidationSeq = nextFullSeq;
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
    for (const entry of this.pendingPackagesBySeq.values()) {
      if (entry.maxSeq > maxSeq) {
        maxSeq = entry.maxSeq;
      }
    }
    if (this.pendingFullInvalidationSeq > maxSeq) {
      maxSeq = this.pendingFullInvalidationSeq;
    }
    return maxSeq;
  }

  /**
   * ネイティブ側へ安全に Ack 可能な最大シーケンスを算出し、未送信分があれば lastAckedSeq を進めて返す。
   */
  private computeAckableSeq(): number | null {
    const safeSeq = this.getSafeAckableSeq();
    if (safeSeq > this.lastAckedSeq && safeSeq > 0) {
      this.lastAckedSeq = safeSeq;
      return safeSeq;
    }
    return null;
  }
}
