export type FetchTrigger = "initial" | "manual" | "auto";

export interface AutoListFetchInput {
  packages?: readonly string[];
  changeSeq?: number;
  fullInvalidation?: boolean;
}

export interface ListRequestToken {
  listGeneration: number;
  forceRefresh: boolean;
  trigger: FetchTrigger;
  changedPackages: readonly string[];
  fullInvalidation: boolean;
  minChangeSeq: number;
}

export interface ListResultDecision {
  shouldApply: boolean;
  effectiveChangedPackages: readonly string[];
  effectiveFullInvalidation: boolean;
  absorbedChangeSeq: number;
  skippedRedundantQueuedAutoSync: boolean;
}

export interface SummaryRequestToken {
  listGeneration: number;
  summaryGeneration: number;
  targetPackages: readonly string[];
  isFullRevalidation: boolean;
}

export interface MetadataRequestToken {
  listGeneration: number;
  metadataGlobalGeneration: number;
  packageName: string;
  requestGeneration: number;
}

function normalizePackages(packages?: Iterable<string>): string[] {
  if (!packages) {
    return [];
  }
  const seen = new Set<string>();
  for (const raw of packages) {
    const pkg = raw.trim();
    if (pkg.length > 0) {
      seen.add(pkg);
    }
  }
  return Array.from(seen);
}

/**
 * アプリ一覧取得・自動同期・WebAPK 概要再検証・個別詳細取得・手動更新の競合を制御し、
 * 古い非同期レスポンスが新しい状態を上書きしないようにする世代管理コーディネータ。
 *
 * - 一覧取得中に新規変更イベントが到着した場合は変更パッケージと changeSeq を累積してキュー化し、
 *   実行中取得の completedChangeSeq が最新イベントに追いついていない場合は旧世代結果を破棄して
 *   後続の自動同期へ繋ぐ（追いついている場合は重複取得を抑止しつつ無効化対象を引き継ぐ）。
 * - 無関係な通常アプリの変更で進行中の WebAPK 概要再検証が破棄されても、未完了の WebAPK ターゲットを
 *   保持して次の一覧完了時に漏れなく再開できるようにする。
 * - 個別メタデータ要求は metadataGlobalGeneration とパッケージ単位世代で追跡し、
 *   他アプリ変更による通常自動同期で閲覧中アプリの進行中メタデータ要求が誤破棄・固着しないようにする。
 */
export class AppsSyncCoordinator {
  private listGeneration = 0;
  private summaryGeneration = 0;
  private metadataGlobalGeneration = 0;
  private readonly metadataGenerationByPackage = new Map<string, number>();
  private activeListRequest: ListRequestToken | null = null;
  private queuedForceRefresh = false;

  private queuedAutoSync = false;
  private readonly queuedAutoPackages = new Set<string>();
  private queuedAutoFullInvalidation = false;
  private queuedAutoMaxChangeSeq = 0;

  // WebAPK 概要再検証が途中破棄された場合に取りこぼさないための未完了ターゲット集合
  private needsFullWebApkRevalidation = false;
  private readonly pendingWebApkPackages = new Set<string>();

  get currentListGeneration(): number {
    return this.listGeneration;
  }

  /**
   * 一覧取得を開始する（初期取得または手動強制更新）。
   * - 既に取得実行中の場合、非強制取得 (forceRefresh=false) は多重実行を抑止して null を返す。
   * - 強制更新 (forceRefresh=true) が飛んできた場合は世代を即座に更新して実行中レスポンスを無効化し、
   *   完了後に強制更新を再実行できるようキューへ積む。
   */
  beginListFetch(forceRefresh: boolean): ListRequestToken | null {
    if (this.activeListRequest !== null) {
      if (forceRefresh) {
        this.listGeneration += 1;
        this.metadataGlobalGeneration += 1;
        this.queuedForceRefresh = true;
        // 手動更新は全件再検証を包含するため、待機中の自動同期を吸収する
        this.clearQueuedAutoSyncState();
      }
      return null;
    }

    this.listGeneration += 1;
    if (forceRefresh) {
      this.metadataGlobalGeneration += 1;
    }
    this.queuedForceRefresh = false;
    this.clearQueuedAutoSyncState();
    const token: ListRequestToken = {
      listGeneration: this.listGeneration,
      forceRefresh,
      trigger: forceRefresh ? "manual" : "initial",
      changedPackages: [],
      fullInvalidation: forceRefresh,
      minChangeSeq: 0,
    };
    this.activeListRequest = token;
    return token;
  }

  /**
   * LauncherApps.Callback を起点とする自動再同期を開始またはキューへ積む。
   * 既に一覧取得が実行中の場合は変更パッケージと changeSeq を累積して後続実行へ集約する。
   */
  beginAutoListFetch(input: AutoListFetchInput = {}): ListRequestToken | null {
    const packages = normalizePackages(input.packages);
    const changeSeq =
      typeof input.changeSeq === "number" && Number.isFinite(input.changeSeq)
        ? Math.max(0, input.changeSeq)
        : 0;
    const fullInvalidation = input.fullInvalidation === true;

    if (this.activeListRequest !== null) {
      if (this.queuedForceRefresh) {
        // 手動更新が待機中であれば一覧取得はそれに統合し、進行中メタデータのみ即時無効化可能にする
        return null;
      }
      this.queuedAutoSync = true;
      for (const pkg of packages) {
        this.queuedAutoPackages.add(pkg);
      }
      if (fullInvalidation) {
        this.queuedAutoFullInvalidation = true;
      }
      if (changeSeq > this.queuedAutoMaxChangeSeq) {
        this.queuedAutoMaxChangeSeq = changeSeq;
      }
      return null;
    }

    this.listGeneration += 1;
    if (fullInvalidation) {
      this.metadataGlobalGeneration += 1;
    }
    const token: ListRequestToken = {
      listGeneration: this.listGeneration,
      forceRefresh: false,
      trigger: "auto",
      changedPackages: packages,
      fullInvalidation,
      minChangeSeq: changeSeq,
    };
    this.activeListRequest = token;
    return token;
  }

  isCurrentListRequest(token: ListRequestToken): boolean {
    return token.listGeneration === this.listGeneration;
  }

  hasQueuedFollowUp(): boolean {
    return this.queuedForceRefresh || this.queuedAutoSync;
  }

  /**
   * 失敗したリクエストの直後に自動同期がキュー待機している場合、
   * 失敗側が持っていた変更パッケージも後続キューへ統合して取りこぼしを防ぐ。
   */
  preserveTokenInQueuedAutoSync(token: ListRequestToken): void {
    if (!this.queuedAutoSync || this.queuedForceRefresh) {
      return;
    }
    for (const pkg of token.changedPackages) {
      this.queuedAutoPackages.add(pkg);
    }
    if (token.fullInvalidation) {
      this.queuedAutoFullInvalidation = true;
    }
    if (token.minChangeSeq > this.queuedAutoMaxChangeSeq) {
      this.queuedAutoMaxChangeSeq = token.minChangeSeq;
    }
  }

  /**
   * 取得完了レスポンスを反映すべきかを判定する。
   * - 手動更新や invalidatePending で世代が進んでいる場合は破棄する。
   * - 取得中に自動同期イベントが到着していた場合:
   *   - completedChangeSeq が未取得または queuedAutoMaxChangeSeq 未満なら旧世代結果とみなして破棄し、
   *     後続の自動同期に現行 token の変更パッケージも引き継ぐ。
   *   - completedChangeSeq >= queuedAutoMaxChangeSeq なら既に最新変更を含むスナップショットのため
   *     そのまま反映し、待機中パッケージの無効化対象を統合して重複取得を抑止する。
   */
  resolveListResult(token: ListRequestToken, completedChangeSeq?: number): ListResultDecision {
    if (!this.isCurrentListRequest(token)) {
      return {
        shouldApply: false,
        effectiveChangedPackages: token.changedPackages,
        effectiveFullInvalidation: token.fullInvalidation,
        absorbedChangeSeq: token.minChangeSeq,
        skippedRedundantQueuedAutoSync: false,
      };
    }

    if (this.queuedAutoSync) {
      const hasFreshSnapshot =
        completedChangeSeq !== undefined &&
        Number.isFinite(completedChangeSeq) &&
        this.queuedAutoMaxChangeSeq > 0 &&
        completedChangeSeq >= this.queuedAutoMaxChangeSeq;

      if (!hasFreshSnapshot) {
        // 現行トークンが運んでいた変更パッケージも失わないよう後続キューへ統合してから破棄する
        for (const pkg of token.changedPackages) {
          this.queuedAutoPackages.add(pkg);
        }
        if (token.fullInvalidation) {
          this.queuedAutoFullInvalidation = true;
        }
        if (token.minChangeSeq > this.queuedAutoMaxChangeSeq) {
          this.queuedAutoMaxChangeSeq = token.minChangeSeq;
        }
        return {
          shouldApply: false,
          effectiveChangedPackages: token.changedPackages,
          effectiveFullInvalidation: token.fullInvalidation,
          absorbedChangeSeq: token.minChangeSeq,
          skippedRedundantQueuedAutoSync: false,
        };
      }

      // 既に最新変更を含む結果なので重複再取得を省きつつ、待機中パッケージの無効化対象を統合する
      const mergedPackages = new Set<string>(token.changedPackages);
      for (const pkg of this.queuedAutoPackages) {
        mergedPackages.add(pkg);
      }
      const mergedFullInvalidation = token.fullInvalidation || this.queuedAutoFullInvalidation;
      const mergedChangeSeq = Math.max(token.minChangeSeq, this.queuedAutoMaxChangeSeq);
      this.clearQueuedAutoSyncState();

      return {
        shouldApply: true,
        effectiveChangedPackages: Array.from(mergedPackages),
        effectiveFullInvalidation: mergedFullInvalidation,
        absorbedChangeSeq: mergedChangeSeq,
        skippedRedundantQueuedAutoSync: true,
      };
    }

    return {
      shouldApply: true,
      effectiveChangedPackages: token.changedPackages,
      effectiveFullInvalidation: token.fullInvalidation,
      absorbedChangeSeq: token.minChangeSeq,
      skippedRedundantQueuedAutoSync: false,
    };
  }

  finishListFetch(token: ListRequestToken): { shouldRunQueuedForceRefresh: boolean } {
    if (this.activeListRequest === token) {
      this.activeListRequest = null;
    }
    if (this.activeListRequest === null && this.queuedForceRefresh) {
      this.queuedForceRefresh = false;
      this.clearQueuedAutoSyncState();
      return { shouldRunQueuedForceRefresh: true };
    }
    return { shouldRunQueuedForceRefresh: false };
  }

  /**
   * finishListFetch の拡張版。手動更新または後続自動同期のいずれを次に実行すべきか返す。
   */
  finishListFetchWithNext(token: ListRequestToken): {
    shouldRunQueuedForceRefresh: boolean;
    nextAutoSync: AutoListFetchInput | null;
  } {
    const base = this.finishListFetch(token);
    if (base.shouldRunQueuedForceRefresh) {
      return { shouldRunQueuedForceRefresh: true, nextAutoSync: null };
    }
    if (this.activeListRequest === null && this.queuedAutoSync) {
      const nextAutoSync: AutoListFetchInput = {
        packages: Array.from(this.queuedAutoPackages),
        changeSeq: this.queuedAutoMaxChangeSeq,
        fullInvalidation: this.queuedAutoFullInvalidation,
      };
      this.clearQueuedAutoSyncState();
      return { shouldRunQueuedForceRefresh: false, nextAutoSync };
    }
    return { shouldRunQueuedForceRefresh: false, nextAutoSync: null };
  }

  /**
   * WebAPK 概要再検証が必要なターゲットを登録する。
   * 進行中の再検証が無関係なアプリ変更で破棄されても未完了ターゲットが残り、次回一覧反映時に再開できる。
   */
  markWebApkRevalidationNeeded(options: { full?: boolean; packages?: Iterable<string> }): void {
    if (options.full) {
      this.needsFullWebApkRevalidation = true;
    }
    if (options.packages) {
      for (const pkg of normalizePackages(options.packages)) {
        this.pendingWebApkPackages.add(pkg);
      }
    }
  }

  /**
   * 現在のインストール済み WebAPK 集合と突き合わせ、再検証すべき対象パッケージ一覧を返す。
   * 削除済みパッケージは自動的に整理し、通常アプリのみの変更で未完了がなければ空配列を返す。
   */
  getPendingWebApkRevalidationTargets(installedWebApkPackages: Iterable<string>): {
    packages: string[];
    isFullRevalidation: boolean;
  } {
    const installedSet = new Set(normalizePackages(installedWebApkPackages));
    for (const pkg of Array.from(this.pendingWebApkPackages)) {
      if (!installedSet.has(pkg)) {
        this.pendingWebApkPackages.delete(pkg);
      }
    }
    if (installedSet.size === 0) {
      this.needsFullWebApkRevalidation = false;
      this.pendingWebApkPackages.clear();
      return { packages: [], isFullRevalidation: false };
    }
    if (this.needsFullWebApkRevalidation) {
      return { packages: Array.from(installedSet), isFullRevalidation: true };
    }
    if (this.pendingWebApkPackages.size === 0) {
      return { packages: [], isFullRevalidation: false };
    }
    return { packages: Array.from(this.pendingWebApkPackages), isFullRevalidation: false };
  }

  beginSummaryRevalidation(
    expectedListGeneration?: number,
    options?: { targetPackages?: readonly string[]; isFullRevalidation?: boolean },
  ): SummaryRequestToken | null {
    if (expectedListGeneration !== undefined && expectedListGeneration !== this.listGeneration) {
      return null;
    }
    this.summaryGeneration += 1;
    return {
      listGeneration: this.listGeneration,
      summaryGeneration: this.summaryGeneration,
      targetPackages: options?.targetPackages ? [...options.targetPackages] : [],
      isFullRevalidation: options?.isFullRevalidation ?? true,
    };
  }

  isCurrentSummaryRequest(token: SummaryRequestToken): boolean {
    return (
      token.listGeneration === this.listGeneration &&
      token.summaryGeneration === this.summaryGeneration
    );
  }

  /**
   * 正常に適用完了した WebAPK 概要再検証のターゲットのみを未完了集合から消去する。
   * 破棄・失敗時には呼ばないため、未完了 WebAPK が次回一覧同期で自動的に再検証される。
   */
  markWebApkRevalidationCompleted(token: SummaryRequestToken): void {
    if (!this.isCurrentSummaryRequest(token)) {
      return;
    }
    if (token.isFullRevalidation) {
      this.needsFullWebApkRevalidation = false;
    }
    for (const pkg of token.targetPackages) {
      this.pendingWebApkPackages.delete(pkg);
    }
  }

  beginMetadataFetch(packageName: string): MetadataRequestToken {
    const nextGen = (this.metadataGenerationByPackage.get(packageName) ?? 0) + 1;
    this.metadataGenerationByPackage.set(packageName, nextGen);
    return {
      listGeneration: this.listGeneration,
      metadataGlobalGeneration: this.metadataGlobalGeneration,
      packageName,
      requestGeneration: nextGen,
    };
  }

  isCurrentMetadataRequest(token: MetadataRequestToken): boolean {
    return (
      token.metadataGlobalGeneration === this.metadataGlobalGeneration &&
      this.metadataGenerationByPackage.get(token.packageName) === token.requestGeneration
    );
  }

  /**
   * 一覧更新や変更通知受信時に対象パッケージの進行中メタデータ要求を無効化し、
   * 遅延レスポンスが画面やキャッシュへ書き込まれるのを防ぐ。
   */
  invalidateMetadataForPackages(packageNames: Iterable<string>): void {
    for (const packageName of packageNames) {
      const trimmed = packageName.trim();
      if (trimmed.length === 0) {
        continue;
      }
      const nextGen = (this.metadataGenerationByPackage.get(trimmed) ?? 0) + 1;
      this.metadataGenerationByPackage.set(trimmed, nextGen);
    }
  }

  /**
   * overflowed 時など、全パッケージの進行中メタデータ要求を無効化する。
   */
  invalidateAllMetadata(): void {
    this.metadataGlobalGeneration += 1;
    for (const [pkg, gen] of this.metadataGenerationByPackage.entries()) {
      this.metadataGenerationByPackage.set(pkg, gen + 1);
    }
  }

  /**
   * コンポーネントのアンマウント時などに、進行中・待機中の全要求を無効化し、
   * キューに積まれた強制更新・自動同期を破棄する。
   */
  invalidatePending(): void {
    this.listGeneration += 1;
    this.summaryGeneration += 1;
    this.metadataGlobalGeneration += 1;
    this.metadataGenerationByPackage.clear();
    this.queuedForceRefresh = false;
    this.clearQueuedAutoSyncState();
    this.needsFullWebApkRevalidation = false;
    this.pendingWebApkPackages.clear();
  }

  private clearQueuedAutoSyncState(): void {
    this.queuedAutoSync = false;
    this.queuedAutoPackages.clear();
    this.queuedAutoFullInvalidation = false;
    this.queuedAutoMaxChangeSeq = 0;
  }
}

export type AppsFetchRequest =
  | boolean
  | {
      trigger: "initial" | "manual";
      forceRefresh?: boolean;
    }
  | {
      trigger: "auto";
      packages?: readonly string[];
      changeSeq?: number;
      fullInvalidation?: boolean;
    };

export interface AppsFetchSuccessContext {
  effectiveChangedPackages: readonly string[];
  effectiveFullInvalidation: boolean;
  absorbedChangeSeq: number;
  skippedRedundantQueuedAutoSync: boolean;
}

export interface AppsFetchRunnerOptions<TResult> {
  coordinator: AppsSyncCoordinator;
  executeFetch: (forceRefresh: boolean, token: ListRequestToken) => Promise<TResult>;
  onSuccess: (
    result: TResult,
    token: ListRequestToken,
    elapsedMs: number,
    context: AppsFetchSuccessContext,
  ) => void;
  onLoadingChange: (isLoading: boolean) => void;
  extractChangeSeq?: (result: TResult) => number | undefined;
  isUnmounted?: () => boolean;
  onAttemptStart?: (token: ListRequestToken) => void;
  onDiscarded?: (token: ListRequestToken, elapsedMs: number) => void;
  onError?: (
    error: unknown,
    token: ListRequestToken,
    isCurrent: boolean,
    elapsedMs: number,
  ) => void;
  now?: () => number;
}

/**
 * アプリ一覧取得の制御フローを実行するランナーを生成する。
 * - 反復ループでキューに積まれた強制更新および自動同期を確実に消化し、早期 return による取りこぼしや
 *   ローディング状態の残留を防ぐ。
 * - 先行リクエストが破棄または失敗した場合でも、キューに積まれた強制更新・自動同期を実行する。
 * - 取得中に複数回の手動更新・自動変更要求が到着した場合は 1 回へ集約する。
 * - 失敗は内部で捕捉して onError へ通知し、未処理 rejection や無限再試行を起こさない。
 * - アンマウント後は新たな取得やコールバックを実行せず、ローディング状態を確実に解除する。
 */
export function createAppsFetchRunner<TResult>(
  options: AppsFetchRunnerOptions<TResult>,
): (request: AppsFetchRequest) => Promise<void> {
  const {
    coordinator,
    executeFetch,
    onSuccess,
    onLoadingChange,
    extractChangeSeq,
    isUnmounted = () => false,
    onAttemptStart,
    onDiscarded,
    onError,
    now = () => performance.now(),
  } = options;

  let activeLoopPromise: Promise<void> | null = null;

  function beginFromRequest(request: AppsFetchRequest): ListRequestToken | null {
    if (typeof request === "boolean") {
      return coordinator.beginListFetch(request);
    }
    if (request.trigger === "auto") {
      return coordinator.beginAutoListFetch({
        packages: request.packages,
        changeSeq: request.changeSeq,
        fullInvalidation: request.fullInvalidation,
      });
    }
    return coordinator.beginListFetch(
      request.trigger === "manual" || request.forceRefresh === true,
    );
  }

  return async function runAppsFetch(request: AppsFetchRequest): Promise<void> {
    if (isUnmounted()) {
      return;
    }

    const initialToken = beginFromRequest(request);
    if (!initialToken) {
      if (activeLoopPromise !== null) {
        await activeLoopPromise;
      }
      return;
    }

    let loopSettled = false;
    const loopPromise = (async () => {
      onLoadingChange(true);
      let currentToken: ListRequestToken | null = initialToken;

      try {
        while (currentToken !== null && !isUnmounted()) {
          const token = currentToken;
          currentToken = null;
          const startedAt = now();
          let nextManual = false;
          let nextAuto: AutoListFetchInput | null = null;

          try {
            onAttemptStart?.(token);
            const result = await executeFetch(token.forceRefresh, token);
            const elapsedMs = Math.round(Math.max(0, now() - startedAt));
            if (!isUnmounted()) {
              const completedChangeSeq = extractChangeSeq?.(result);
              const decision = coordinator.resolveListResult(token, completedChangeSeq);
              if (decision.shouldApply) {
                onSuccess(result, token, elapsedMs, {
                  effectiveChangedPackages: decision.effectiveChangedPackages,
                  effectiveFullInvalidation: decision.effectiveFullInvalidation,
                  absorbedChangeSeq: decision.absorbedChangeSeq,
                  skippedRedundantQueuedAutoSync: decision.skippedRedundantQueuedAutoSync,
                });
              } else {
                onDiscarded?.(token, elapsedMs);
              }
            }
          } catch (error) {
            const elapsedMs = Math.round(Math.max(0, now() - startedAt));
            if (!isUnmounted()) {
              coordinator.preserveTokenInQueuedAutoSync(token);
              const isCurrent =
                coordinator.isCurrentListRequest(token) && !coordinator.hasQueuedFollowUp();
              onError?.(error, token, isCurrent, elapsedMs);
            }
          } finally {
            const finishState = coordinator.finishListFetchWithNext(token);
            nextManual = finishState.shouldRunQueuedForceRefresh;
            nextAuto = finishState.nextAutoSync;
          }

          if (!isUnmounted()) {
            if (nextManual) {
              currentToken = coordinator.beginListFetch(true);
            } else if (nextAuto !== null) {
              currentToken = coordinator.beginAutoListFetch(nextAuto);
            }
          }
        }
      } finally {
        if (currentToken !== null) {
          coordinator.finishListFetchWithNext(currentToken);
        }
        loopSettled = true;
        activeLoopPromise = null;
        onLoadingChange(false);
      }
    })();

    if (!loopSettled) {
      activeLoopPromise = loopPromise;
    }
    await loopPromise;
  };
}
