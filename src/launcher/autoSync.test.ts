import { describe, expect, it } from "vite-plus/test";
import type { AppsChangedPayload } from "../plugins/launcher";
import { AutoSyncRetryController } from "./autoSync";

function makeEvent(overrides: Partial<AppsChangedPayload>): AppsChangedPayload {
  const packages = overrides.packages ?? ["com.example.app"];
  return {
    seq: overrides.seq ?? 1,
    reasons: overrides.reasons ?? ["changed"],
    packages,
    packageCount: overrides.packageCount ?? packages.length,
    eventCount: overrides.eventCount ?? 1,
    webApkAffected: overrides.webApkAffected ?? false,
    overflowed: overrides.overflowed ?? false,
  };
}

describe("AutoSyncRetryController", () => {
  it("preserves different changed packages when Push and consumePendingAppsChanged arrive out of order", () => {
    const controller = new AutoSyncRetryController();

    // 1. Push (seq=2, pkgB) arrives BEFORE delayed consumePendingAppsChanged (seq=1, pkgA)
    const pushDecision = controller.onEventReceived(
      makeEvent({ seq: 2, packages: ["com.example.pkgB"] }),
    );
    expect(pushDecision.shouldSyncList).toBe(true);
    expect(pushDecision.packages).toEqual(["com.example.pkgB"]);
    expect(pushDecision.targetChangeSeq).toBe(2);

    // 2. Delayed consumePendingAppsChanged (seq=1, pkgA) arrives before list sync completes
    const pendingDecision = controller.onEventReceived(
      makeEvent({ seq: 1, packages: ["com.example.pkgA"] }),
    );
    expect(pendingDecision.shouldSyncList).toBe(true);
    // pkgA must NOT be dropped despite seq 1 < received seq 2
    expect(new Set(pendingDecision.packages)).toEqual(
      new Set(["com.example.pkgA", "com.example.pkgB"]),
    );
    expect(pendingDecision.targetChangeSeq).toBe(2);

    // 3. Even if list sync already applied seq=2 with only pkgB invalidated,
    // a late seq=1 event containing pkgC still triggers cache invalidation for pkgC
    const syncOutcome = controller.onSyncSuccess({
      trigger: "auto",
      completedChangeSeq: 2,
      invalidatedPackages: ["com.example.pkgA", "com.example.pkgB"],
      fullInvalidation: false,
    });
    expect(syncOutcome.hasRemainingPending).toBe(false);
    expect(syncOutcome.ackableSeq).toBe(2);

    const lateDecision = controller.onEventReceived(
      makeEvent({ seq: 1, packages: ["com.example.pkgC"] }),
    );
    expect(lateDecision.shouldSyncList).toBe(false);
    expect(lateDecision.shouldInvalidateCachesOnly).toBe(true);
    expect(lateDecision.packages).toEqual(["com.example.pkgC"]);

    controller.markCacheInvalidationOnlyCompleted({
      seq: 1,
      packages: ["com.example.pkgC"],
      fullInvalidation: false,
    });
    expect(controller.hasPendingDirty()).toBe(false);
  });

  it("retains pending packages and caps ackableSeq when onSyncSuccess completes at an older changeSeq", () => {
    const controller = new AutoSyncRetryController();

    controller.onEventReceived(makeEvent({ seq: 1, packages: ["com.example.pkgA"] }));
    controller.onEventReceived(makeEvent({ seq: 3, packages: ["com.example.pkgB"] }));

    // A sync completes at completedChangeSeq=1 (only pkgA is reflected; pkgB at seq=3 is still newer)
    const outcome1 = controller.onSyncSuccess({
      trigger: "auto",
      completedChangeSeq: 1,
      invalidatedPackages: ["com.example.pkgA"],
      fullInvalidation: false,
    });
    expect(outcome1.autoSyncCount).toBe(1);
    expect(outcome1.hasRemainingPending).toBe(true);
    expect(outcome1.remainingPackages).toEqual(["com.example.pkgB"]);
    expect(outcome1.remainingMaxChangeSeq).toBe(3);
    // Must only ack up to completedChangeSeq=1, never seq=3!
    expect(outcome1.ackableSeq).toBe(1);

    // Manual refresh completes at completedChangeSeq=2 (still older than pkgB's seq=3)
    const outcome2 = controller.onSyncSuccess({
      trigger: "manual",
      completedChangeSeq: 2,
      invalidatedPackages: [],
      fullInvalidation: true,
    });
    expect(outcome2.hasRemainingPending).toBe(true);
    expect(outcome2.remainingPackages).toEqual(["com.example.pkgB"]);
    expect(outcome2.ackableSeq).toBe(2);

    // Follow-up auto sync completes at completedChangeSeq=3 with pkgB invalidated
    const outcome3 = controller.onSyncSuccess({
      trigger: "auto",
      completedChangeSeq: 3,
      invalidatedPackages: ["com.example.pkgB"],
      fullInvalidation: false,
    });
    expect(outcome3.autoSyncCount).toBe(2);
    expect(outcome3.hasRemainingPending).toBe(false);
    expect(outcome3.remainingPackages).toEqual([]);
    expect(outcome3.ackableSeq).toBe(3);
  });

  it("retries up to 2 times in foreground with backoff, then surfaces error banner and recovers once on next foreground return", () => {
    const scheduled: Array<{ id: number; delayMs: number; cb: () => void; cleared: boolean }> = [];
    let nextId = 1;
    const controller = new AutoSyncRetryController({
      retryDelaysMs: [1000, 3000],
      setTimer: (cb, ms) => {
        const entry = { id: nextId++, delayMs: ms, cb, cleared: false };
        scheduled.push(entry);
        return entry.id as unknown as ReturnType<typeof setTimeout>;
      },
      clearTimer: (id) => {
        const entry = scheduled.find((item) => item.id === (id as unknown as number));
        if (entry) entry.cleared = true;
      },
    });

    controller.onEventReceived(makeEvent({ seq: 5, packages: ["com.example.fail"] }));
    const retryTriggers: Array<{ packages: string[]; attempt: number; changeSeq: number }> = [];

    // Failure #1 -> schedules retry 1 at 1000ms without error banner
    const f1 = controller.onAutoSyncFailure({
      packages: ["com.example.fail"],
      fullInvalidation: false,
      targetChangeSeq: 5,
      isForeground: true,
      onRetryTrigger: (req) => retryTriggers.push(req),
    });
    expect(f1.scheduledRetryAttempt).toBe(1);
    expect(f1.delayMs).toBe(1000);
    expect(f1.shouldShowErrorBanner).toBe(false);
    expect(scheduled).toHaveLength(1);

    scheduled[0].cb();
    expect(retryTriggers).toEqual([
      { packages: ["com.example.fail"], attempt: 1, changeSeq: 5, fullInvalidation: false },
    ]);

    // Failure #2 -> schedules retry 2 at 3000ms without error banner
    const f2 = controller.onAutoSyncFailure({
      packages: ["com.example.fail"],
      fullInvalidation: false,
      targetChangeSeq: 5,
      isForeground: true,
      onRetryTrigger: (req) => retryTriggers.push(req),
    });
    expect(f2.scheduledRetryAttempt).toBe(2);
    expect(f2.delayMs).toBe(3000);
    expect(f2.shouldShowErrorBanner).toBe(false);

    scheduled[1].cb();
    expect(retryTriggers).toHaveLength(2);

    // Failure #3 (exhausted) -> stops auto retry and requests error banner
    const f3 = controller.onAutoSyncFailure({
      packages: ["com.example.fail"],
      fullInvalidation: false,
      targetChangeSeq: 5,
      isForeground: true,
      onRetryTrigger: (req) => retryTriggers.push(req),
    });
    expect(f3.scheduledRetryAttempt).toBeNull();
    expect(f3.shouldShowErrorBanner).toBe(true);
    expect(controller.hasPendingError()).toBe(true);

    // Next foreground return triggers exactly 1 recovery attempt
    const recovery = controller.onForegroundReturn();
    expect(recovery.shouldRecover).toBe(true);
    expect(recovery.packages).toEqual(["com.example.fail"]);
    expect(recovery.changeSeq).toBe(5);

    // Calling onForegroundReturn again without another failure does not re-trigger
    expect(controller.onForegroundReturn().shouldRecover).toBe(false);

    // Once recovery succeeds, state is clean and normal returns do nothing
    const recovered = controller.onSyncSuccess({
      trigger: "auto",
      completedChangeSeq: 5,
      invalidatedPackages: ["com.example.fail"],
      fullInvalidation: false,
    });
    expect(recovered.hasRemainingPending).toBe(false);
    expect(controller.hasPendingError()).toBe(false);
    expect(controller.onForegroundReturn().shouldRecover).toBe(false);
  });

  it("cancels pending retry timer on background and recovers cleanly on foreground return", () => {
    const scheduled: Array<{ id: number; cleared: boolean; cb: () => void }> = [];
    let nextId = 1;
    const controller = new AutoSyncRetryController({
      setTimer: (cb) => {
        const entry = { id: nextId++, cleared: false, cb };
        scheduled.push(entry);
        return entry.id as unknown as ReturnType<typeof setTimeout>;
      },
      clearTimer: (id) => {
        const entry = scheduled.find((item) => item.id === (id as unknown as number));
        if (entry) entry.cleared = true;
      },
    });

    controller.onEventReceived(makeEvent({ seq: 2, packages: ["com.example.bg"] }));
    controller.onAutoSyncFailure({
      packages: ["com.example.bg"],
      fullInvalidation: false,
      targetChangeSeq: 2,
      isForeground: true,
      onRetryTrigger: () => {},
    });
    expect(scheduled).toHaveLength(1);
    expect(scheduled[0].cleared).toBe(false);

    // Moving to background immediately stops the retry timer and keeps pending dirty state
    controller.onBackground();
    expect(scheduled[0].cleared).toBe(true);
    expect(controller.hasPendingDirty()).toBe(true);
    expect(controller.hasPendingError()).toBe(true);

    // Returning to foreground schedules single recovery
    const recovery = controller.onForegroundReturn();
    expect(recovery.shouldRecover).toBe(true);
    expect(recovery.packages).toEqual(["com.example.bg"]);
    expect(recovery.changeSeq).toBe(2);
  });

  it("recovers unacked changed packages without premature Ack when initial getApps finishes before pending recovery", () => {
    const controller = new AutoSyncRetryController();

    // 1. 初期一覧取得 (trigger="initial") がリスナー登録・consumePendingAppsChanged() より先に changeSeq=2 で完了する
    //    一覧自体は最新だが、初期取得は変更パッケージのキャッシュ無効化を行っていないため Ack してはならない
    const initialOutcome = controller.onSyncSuccess({
      trigger: "initial",
      completedChangeSeq: 2,
      invalidatedPackages: [],
      fullInvalidation: false,
    });
    expect(initialOutcome.appliedListChangeSeq).toBe(2);
    expect(controller.getAppliedListChangeSeq()).toBe(2);
    expect(controller.getSafeAckableSeq()).toBe(0);
    expect(initialOutcome.ackableSeq).toBeNull();
    expect(controller.consumeAckableSeq()).toBeNull();

    // 2. 直後に非破壊的な consumePendingAppsChanged() で seq=2 の未 Ack 変更バッチを回収する
    //    一覧再取得は不要だが、対象パッケージのキャッシュ無効化は必ず要求される
    const recoveredDecision = controller.onEventReceived(
      makeEvent({
        seq: 2,
        packages: ["com.example.premountA", "com.example.premountB"],
      }),
    );
    expect(recoveredDecision.shouldSyncList).toBe(false);
    expect(recoveredDecision.shouldInvalidateCachesOnly).toBe(true);
    expect(recoveredDecision.packages).toEqual(["com.example.premountA", "com.example.premountB"]);
    expect(recoveredDecision.targetChangeSeq).toBe(2);

    // キャッシュ無効化完了前は合流バッチ内の旧 seq (seq=1) すら早期 Ack できない
    expect(controller.getSafeAckableSeq()).toBe(0);
    expect(controller.consumeAckableSeq()).toBeNull();
    expect(controller.hasPendingDirty()).toBe(true);

    // 3. 対象パッケージのキャッシュ無効化完了後、初めて明示的な Ack シーケンス 2 が発行可能になる
    const ackAfterInvalidation = controller.markCacheInvalidationOnlyCompleted({
      seq: 2,
      packages: recoveredDecision.packages,
      fullInvalidation: false,
    });
    expect(ackAfterInvalidation).toBe(2);
    expect(controller.getSafeAckableSeq()).toBe(2);
    expect(controller.hasPendingDirty()).toBe(false);
  });

  it("keeps safe Ack below seq until missing package cache invalidations complete even when list is already applied", () => {
    const controller = new AutoSyncRetryController();

    // seq=1 (pkgA) を自動同期で反映・キャッシュ無効化済み
    controller.onEventReceived(makeEvent({ seq: 1, packages: ["com.example.pkgA"] }));
    const firstSync = controller.onSyncSuccess({
      trigger: "auto",
      completedChangeSeq: 1,
      invalidatedPackages: ["com.example.pkgA"],
      fullInvalidation: false,
    });
    expect(firstSync.ackableSeq).toBe(1);

    // その後、一覧自体は changeSeq=3 まで反映されたが pkgB のキャッシュ無効化はまだ完了していない状態
    // （例: 初期取得や部分無効化済み同期が changeSeq=3 を返した直後）
    const listOnlySync = controller.onSyncSuccess({
      trigger: "auto",
      completedChangeSeq: 3,
      invalidatedPackages: ["com.example.pkgA"],
      fullInvalidation: false,
    });
    expect(listOnlySync.appliedListChangeSeq).toBe(3);
    // seq=2..3 のイベントをまだ受信・無効化していないため safeAckSeq は 1 のまま
    expect(controller.getSafeAckableSeq()).toBe(1);
    expect(listOnlySync.ackableSeq).toBeNull();

    // seq=3 のバッチに pkgA（既に seq=3 で無効化済み）と pkgB（未無効化）が含まれて回収される
    const decision = controller.onEventReceived(
      makeEvent({ seq: 3, packages: ["com.example.pkgA", "com.example.pkgB"] }),
    );
    expect(decision.shouldSyncList).toBe(false);
    expect(decision.shouldInvalidateCachesOnly).toBe(true);
    expect(decision.packages).toEqual(["com.example.pkgB"]);
    expect(decision.targetChangeSeq).toBe(3);

    // pkgB のキャッシュ無効化が完了する前は seq=3 を Ack できない
    expect(controller.getSafeAckableSeq()).toBeLessThan(3);
    expect(controller.hasPendingDirty()).toBe(true);

    // pkgB のキャッシュ無効化が完了して初めて seq=3 を安全に Ack できる
    const ackSeq = controller.markCacheInvalidationOnlyCompleted({
      seq: 3,
      packages: decision.packages,
      fullInvalidation: false,
    });
    expect(ackSeq).toBe(3);
    expect(controller.getSafeAckableSeq()).toBe(3);
    expect(controller.hasPendingDirty()).toBe(false);
  });
});
