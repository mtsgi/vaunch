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
}
