export interface ListRequestToken {
  listGeneration: number;
  forceRefresh: boolean;
}

export interface SummaryRequestToken {
  listGeneration: number;
  summaryGeneration: number;
}

export interface MetadataRequestToken {
  listGeneration: number;
  packageName: string;
  requestGeneration: number;
}

/**
 * アプリ一覧取得・WebAPK 概要再検証・個別詳細取得・手動更新の競合を制御し、
 * 古い非同期レスポンスが新しい状態を上書きしないようにする世代管理コーディネータ。
 */
export class AppsSyncCoordinator {
  private listGeneration = 0;
  private summaryGeneration = 0;
  private readonly metadataGenerationByPackage = new Map<string, number>();
  private activeListRequest: ListRequestToken | null = null;
  private queuedForceRefresh = false;

  get currentListGeneration(): number {
    return this.listGeneration;
  }

  /**
   * 一覧取得を開始する。
   * - 既に取得実行中の場合、非強制取得 (forceRefresh=false) は多重実行を抑止して null を返す。
   * - 強制更新 (forceRefresh=true) が飛んできた場合は世代を即座に更新して実行中レスポンスを無効化し、
   *   完了後に強制更新を再実行できるようキューへ積む。
   */
  beginListFetch(forceRefresh: boolean): ListRequestToken | null {
    if (this.activeListRequest !== null) {
      if (forceRefresh) {
        this.listGeneration += 1;
        this.queuedForceRefresh = true;
      }
      return null;
    }

    this.listGeneration += 1;
    this.queuedForceRefresh = false;
    const token: ListRequestToken = {
      listGeneration: this.listGeneration,
      forceRefresh,
    };
    this.activeListRequest = token;
    return token;
  }

  isCurrentListRequest(token: ListRequestToken): boolean {
    return token.listGeneration === this.listGeneration;
  }

  finishListFetch(token: ListRequestToken): { shouldRunQueuedForceRefresh: boolean } {
    if (this.activeListRequest === token) {
      this.activeListRequest = null;
    }
    if (this.activeListRequest === null && this.queuedForceRefresh) {
      this.queuedForceRefresh = false;
      return { shouldRunQueuedForceRefresh: true };
    }
    return { shouldRunQueuedForceRefresh: false };
  }

  beginSummaryRevalidation(expectedListGeneration?: number): SummaryRequestToken | null {
    if (expectedListGeneration !== undefined && expectedListGeneration !== this.listGeneration) {
      return null;
    }
    this.summaryGeneration += 1;
    return {
      listGeneration: this.listGeneration,
      summaryGeneration: this.summaryGeneration,
    };
  }

  isCurrentSummaryRequest(token: SummaryRequestToken): boolean {
    return (
      token.listGeneration === this.listGeneration &&
      token.summaryGeneration === this.summaryGeneration
    );
  }

  beginMetadataFetch(packageName: string): MetadataRequestToken {
    const nextGen = (this.metadataGenerationByPackage.get(packageName) ?? 0) + 1;
    this.metadataGenerationByPackage.set(packageName, nextGen);
    return {
      listGeneration: this.listGeneration,
      packageName,
      requestGeneration: nextGen,
    };
  }

  isCurrentMetadataRequest(token: MetadataRequestToken): boolean {
    return (
      token.listGeneration === this.listGeneration &&
      this.metadataGenerationByPackage.get(token.packageName) === token.requestGeneration
    );
  }

  /**
   * 一覧更新によって消失したパッケージの進行中メタデータ要求を無効化し、
   * 遅延レスポンスが画面やキャッシュへ書き込まれるのを防ぐ。
   */
  invalidateMetadataForPackages(packageNames: Iterable<string>): void {
    for (const packageName of packageNames) {
      const nextGen = (this.metadataGenerationByPackage.get(packageName) ?? 0) + 1;
      this.metadataGenerationByPackage.set(packageName, nextGen);
    }
  }

  /**
   * コンポーネントのアンマウント時などに、進行中・待機中の全要求を無効化し、
   * キューに積まれた強制更新を破棄する。
   */
  invalidatePending(): void {
    this.listGeneration += 1;
    this.summaryGeneration += 1;
    this.metadataGenerationByPackage.clear();
    this.queuedForceRefresh = false;
  }
}

export interface AppsFetchRunnerOptions<TResult> {
  coordinator: AppsSyncCoordinator;
  executeFetch: (forceRefresh: boolean) => Promise<TResult>;
  onSuccess: (result: TResult, token: ListRequestToken, elapsedMs: number) => void;
  onLoadingChange: (isLoading: boolean) => void;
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
 * - 反復ループでキューに積まれた強制更新を確実に消化し、早期 return による取りこぼしや
 *   ローディング状態の残留を防ぐ。
 * - 先行リクエストが破棄または失敗した場合でも、キューに積まれた強制更新を実行する。
 * - 取得中に複数回の手動更新要求が到着した場合は 1 回の強制更新へ集約する。
 * - 失敗は内部で捕捉して onError へ通知し、未処理 rejection や無限再試行を起こさない。
 * - アンマウント後は新たな取得やコールバックを実行せず、ローディング状態を確実に解除する。
 */
export function createAppsFetchRunner<TResult>(
  options: AppsFetchRunnerOptions<TResult>,
): (forceRefresh: boolean) => Promise<void> {
  const {
    coordinator,
    executeFetch,
    onSuccess,
    onLoadingChange,
    isUnmounted = () => false,
    onAttemptStart,
    onDiscarded,
    onError,
    now = () => performance.now(),
  } = options;

  let activeLoopPromise: Promise<void> | null = null;

  return async function runAppsFetch(forceRefresh: boolean): Promise<void> {
    if (isUnmounted()) {
      return;
    }

    const initialToken = coordinator.beginListFetch(forceRefresh);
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
          let shouldRunQueuedForceRefresh = false;

          try {
            onAttemptStart?.(token);
            const result = await executeFetch(token.forceRefresh);
            const elapsedMs = Math.round(Math.max(0, now() - startedAt));
            if (!isUnmounted()) {
              if (coordinator.isCurrentListRequest(token)) {
                onSuccess(result, token, elapsedMs);
              } else {
                onDiscarded?.(token, elapsedMs);
              }
            }
          } catch (error) {
            const elapsedMs = Math.round(Math.max(0, now() - startedAt));
            if (!isUnmounted()) {
              onError?.(error, token, coordinator.isCurrentListRequest(token), elapsedMs);
            }
          } finally {
            const finishState = coordinator.finishListFetch(token);
            shouldRunQueuedForceRefresh = finishState.shouldRunQueuedForceRefresh;
          }

          if (shouldRunQueuedForceRefresh && !isUnmounted()) {
            currentToken = coordinator.beginListFetch(true);
          }
        }
      } finally {
        if (currentToken !== null) {
          coordinator.finishListFetch(currentToken);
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
