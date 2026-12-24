import type {
  AppIconEntry,
  GetAppIconsOptions,
  GetAppIconsResult,
  IconMaskShape,
} from "../plugins/launcher";
import { extractPackageNameFromComponent } from "./settings";

export type IconPriority = "high" | "normal";
export type IconScope =
  | "home"
  | "drawer"
  | "sheet"
  | "metadata"
  | "favorites_settings"
  | "home_target_current"
  | "home_target_picker";

export interface IconDisplayRef {
  url: string;
  token: number;
}

export type IconDisplayMap = Readonly<Record<string, IconDisplayRef>>;

export type IconRecordStatus =
  | "idle"
  | "loading"
  | "loaded"
  | "not_found"
  | "unavailable"
  | "error";

export interface IconBatchTelemetry {
  priority: IconPriority;
  forceRegenerate: boolean;
  requested: number;
  ok: number;
  notFound: number;
  unavailable: number;
  error: number;
  stale: number;
  discarded: boolean;
  cancelledQueued: number;
  elapsedMs: number;
}

export interface IconLoaderOptions {
  fetchBatch: (options: GetAppIconsOptions) => Promise<GetAppIconsResult>;
  onDisplayMapChange: (nextMap: IconDisplayMap) => void;
  onBatchComplete?: (telemetry: IconBatchTelemetry) => void;
  onBatchError?: (error: unknown, info: { requested: number; elapsedMs: number }) => void;
  maskShape?: IconMaskShape;
  maxBatchSize?: number;
  maxConcurrentBatches?: number;
  batchDelayMs?: number;
  retryCooldownMs?: number;
  maxTransientRetries?: number;
  now?: () => number;
  setTimer?: (callback: () => void, ms: number) => ReturnType<typeof setTimeout>;
  clearTimer?: (id: ReturnType<typeof setTimeout>) => void;
}

interface IconRecord {
  status: IconRecordStatus;
  url: string | null;
  token: number;
  retryCount: number;
  nextRetryAt: number;
  imgRegenerateUsed: boolean;
  needsRevalidation: boolean;
}

interface PendingItem {
  priority: IconPriority;
  forceRegenerate: boolean;
}

interface ScopeDemand {
  priority: IconPriority;
  components: Set<string>;
}

export const DEFAULT_ICON_BATCH_SIZE = 8;
export const DEFAULT_ICON_MAX_CONCURRENT = 2;
export const DEFAULT_ICON_BATCH_DELAY_MS = 16;
export const DEFAULT_ICON_RETRY_COOLDOWN_MS = 30_000;
export const DEFAULT_ICON_MAX_TRANSIENT_RETRIES = 2;

/**
 * 全画面（ホーム・ドロワー・操作シート・メタデータ・お気に入り管理）で共有するアプリアイコン取得スケジューラ。
 *
 * - スコープ別需要管理（参照カウント相当）により、複数箇所からの重複要求を排除しつつ、
 *   1 スコープ（例: ドロワー画面外退場）の解除時に他スコープ（例: ホームお気に入り・操作シート）の要求を誤キャンセルしない。
 * - 世代番号 (generation)・一意なリクエストID (requestId)・クリアバリア (clearingDepth) により、
 *   キャッシュ削除・手動更新・同一世代内の通常取得と強制再生成の競合や、一覧更新後の消失アプリ遅延応答による
 *   書き戻し・in-flight 状態破壊を防ぎ、削除完了後は現在必要なアイコンだけを再取得する。
 * - リクエスト単位トークン (token) により、古い <img> の load / error イベントによる誤上書きを防止する。
 */
export class IconLoader {
  private readonly fetchBatch: (options: GetAppIconsOptions) => Promise<GetAppIconsResult>;
  private readonly onDisplayMapChange: (nextMap: IconDisplayMap) => void;
  private readonly onBatchComplete?: (telemetry: IconBatchTelemetry) => void;
  private readonly onBatchError?: (
    error: unknown,
    info: { requested: number; elapsedMs: number },
  ) => void;
  private maskShape: IconMaskShape;
  private readonly maxBatchSize: number;
  private readonly maxConcurrentBatches: number;
  private readonly batchDelayMs: number;
  private readonly retryCooldownMs: number;
  private readonly maxTransientRetries: number;
  private readonly now: () => number;
  private readonly setTimer: (callback: () => void, ms: number) => ReturnType<typeof setTimeout>;
  private readonly clearTimer: (id: ReturnType<typeof setTimeout>) => void;

  private generation = 0;
  private nextBatchRequestId = 0;
  private nextRequestToken = 0;
  private clearingDepth = 0;
  private disposed = false;

  private readonly records = new Map<string, IconRecord>();
  private displayMap: Record<string, IconDisplayRef> = {};
  private readonly scopeDemands = new Map<IconScope, ScopeDemand>();
  private readonly pendingQueue = new Map<string, PendingItem>();
  private readonly inFlightRequestIdByComponent = new Map<string, number>();
  private readonly latestRequestIdByComponent = new Map<string, number>();
  private authoritativeActiveComponents: Set<string> | null = null;

  private activeBatches = 0;
  private flushTimerId: ReturnType<typeof setTimeout> | null = null;
  private cancelledSinceLastReport = 0;

  constructor(options: IconLoaderOptions) {
    this.fetchBatch = options.fetchBatch;
    this.onDisplayMapChange = options.onDisplayMapChange;
    this.onBatchComplete = options.onBatchComplete;
    this.onBatchError = options.onBatchError;
    this.maskShape = options.maskShape ?? "system";
    this.maxBatchSize = Math.max(1, options.maxBatchSize ?? DEFAULT_ICON_BATCH_SIZE);
    this.maxConcurrentBatches = Math.max(
      1,
      options.maxConcurrentBatches ?? DEFAULT_ICON_MAX_CONCURRENT,
    );
    this.batchDelayMs = Math.max(0, options.batchDelayMs ?? DEFAULT_ICON_BATCH_DELAY_MS);
    this.retryCooldownMs = Math.max(0, options.retryCooldownMs ?? DEFAULT_ICON_RETRY_COOLDOWN_MS);
    this.maxTransientRetries = Math.max(
      0,
      options.maxTransientRetries ?? DEFAULT_ICON_MAX_TRANSIENT_RETRIES,
    );
    this.now = options.now ?? (() => Date.now());
    this.setTimer = options.setTimer ?? ((cb, ms) => setTimeout(cb, ms));
    this.clearTimer = options.clearTimer ?? ((id) => clearTimeout(id));
  }

  getDisplayMap(): IconDisplayMap {
    return this.displayMap;
  }

  getMaskShape(): IconMaskShape {
    return this.maskShape;
  }

  isClearing(): boolean {
    return this.clearingDepth > 0;
  }

  getPendingCount(): number {
    return this.pendingQueue.size;
  }

  getActiveBatchCount(): number {
    return this.activeBatches;
  }

  /**
   * 表示スコープ単位で現在必要な componentName 集合を更新する。
   * - 新規に追加された項目は未取得・再検証必要・クールダウン明けエラーの場合にキューへ投入する。
   * - 対象スコープから外れた項目は、他スコープの需要がなくなった場合のみ未送信キューからキャンセルする。
   */
  setScopeTargets(
    scope: IconScope,
    componentNames: Iterable<string>,
    priority: IconPriority,
  ): void {
    if (this.disposed) {
      return;
    }

    const nextSet = new Set<string>();
    for (const raw of componentNames) {
      const comp = raw.trim();
      if (comp.length > 0 && this.isComponentAllowed(comp)) {
        nextSet.add(comp);
      }
    }

    const prevDemand = this.scopeDemands.get(scope);
    const removedCandidates: string[] = [];
    if (prevDemand) {
      for (const comp of prevDemand.components) {
        if (!nextSet.has(comp)) {
          removedCandidates.push(comp);
        }
      }
    }

    if (nextSet.size === 0) {
      this.scopeDemands.delete(scope);
    } else {
      this.scopeDemands.set(scope, { priority, components: nextSet });
    }

    // 対象スコープから外れた項目は、他スコープ需要を確認してからキャンセルまたは優先度再調整
    for (const comp of removedCandidates) {
      const remainingPriority = this.getEffectivePriority(comp);
      const pending = this.pendingQueue.get(comp);
      if (!pending) {
        continue;
      }
      if (remainingPriority === null && !pending.forceRegenerate) {
        this.pendingQueue.delete(comp);
        this.cancelledSinceLastReport += 1;
      } else if (remainingPriority !== null && !pending.forceRegenerate) {
        pending.priority = remainingPriority;
      }
    }

    if (this.clearingDepth > 0) {
      // キャッシュ削除中は需要だけ記録し、削除完了後にまとめて再取得する
      return;
    }

    let queuedAny = false;
    for (const comp of nextSet) {
      const effectivePriority = this.getEffectivePriority(comp) ?? priority;
      if (this.enqueueIfEligible(comp, effectivePriority, false)) {
        queuedAny = true;
      }
    }

    if (queuedAny) {
      this.scheduleFlush();
    }
  }

  clearScope(scope: IconScope): void {
    this.setScopeTargets(scope, [], "normal");
  }

  /**
   * <img> の @load 通知をリクエスト単位で検証する。
   * 現在有効な (url, token) と一致する場合のみ、次回以降の 1 回再生成枠を回復する。
   */
  reportImageLoad(componentName: string, loadedUrl: string, loadedToken: number): boolean {
    if (this.disposed) {
      return false;
    }
    const currentDisplay = this.displayMap[componentName];
    if (
      !currentDisplay ||
      currentDisplay.token !== loadedToken ||
      currentDisplay.url !== loadedUrl
    ) {
      return false;
    }
    const record = this.records.get(componentName);
    if (record) {
      record.imgRegenerateUsed = false;
    }
    return true;
  }

  /**
   * <img> の @error 通知をリクエスト単位で検証し、現在有効なリクエストのみ処理する。
   * - 古いリクエスト (token/url 不一致) は完全無視する。
   * - 対象アプリにつき 1 回だけ forceRegenerate: true で自動再生成を試行する。
   * - 再生成後も失敗した場合はモノグラムへ確定し、クールダウン付きエラー状態とする。
   */
  reportImageError(componentName: string, failedUrl: string, failedToken: number): boolean {
    if (this.disposed || this.clearingDepth > 0 || !this.isComponentAllowed(componentName)) {
      return false;
    }
    const currentDisplay = this.displayMap[componentName];
    if (
      !currentDisplay ||
      currentDisplay.token !== failedToken ||
      currentDisplay.url !== failedUrl
    ) {
      return false;
    }

    const record = this.getOrCreateRecord(componentName);
    this.removeDisplayEntry(componentName);

    if (!record.imgRegenerateUsed) {
      record.imgRegenerateUsed = true;
      record.status = "idle";
      record.url = null;
      record.needsRevalidation = false;
      this.enqueueForceRegenerate(componentName);
      this.scheduleFlush(true);
      return true;
    }

    record.status = "error";
    record.url = null;
    record.retryCount = this.maxTransientRetries + 1;
    record.nextRetryAt = this.now() + this.retryCooldownMs;
    return true;
  }

  /**
   * 設定画面の「アプリ一覧を手動更新」・起動失敗復旧時に呼び出す。
   * - 世代を進めて進行中バッチの古い応答を破棄する。
   * - 既存 URL は即座には消さず再検証完了時にシームレス更新（未更新アイコンのちらつき防止）。
   * - 現在アクティブなスコープのアイコンのみ再検証キューへ投入する。
   */
  invalidateForRefresh(): void {
    if (this.disposed) {
      return;
    }
    this.generation += 1;
    this.cancelFlushTimer();
    this.pendingQueue.clear();
    this.inFlightRequestIdByComponent.clear();
    this.latestRequestIdByComponent.clear();

    for (const record of this.records.values()) {
      record.needsRevalidation = true;
      record.retryCount = 0;
      record.nextRetryAt = 0;
      record.imgRegenerateUsed = false;
      if (
        record.status === "error" ||
        record.status === "not_found" ||
        record.status === "unavailable" ||
        record.status === "loading"
      ) {
        record.status = record.url ? "loaded" : "idle";
      }
    }

    if (this.clearingDepth === 0) {
      this.enqueueAllActiveDemands();
    }
  }

  /**
   * ネイティブの clearIconCache() 実行と同期するクリアバリア。
   * - 開始時点で世代加算・未送信キュー破棄・進行中応答無効化・表示マップ初期化を行い、
   *   削除完了まで新規 getAppIcons 送信を保留する。
   * - 削除完了後に現在アクティブなスコープで必要なアイコンだけを再取得する。
   */
  async clearWithBarrier<T>(executeClear: () => Promise<T>): Promise<T> {
    this.clearingDepth += 1;
    this.generation += 1;
    this.cancelFlushTimer();
    this.pendingQueue.clear();
    this.inFlightRequestIdByComponent.clear();
    this.latestRequestIdByComponent.clear();
    this.records.clear();

    if (Object.keys(this.displayMap).length > 0) {
      this.displayMap = {};
      if (!this.disposed) {
        this.onDisplayMapChange(this.displayMap);
      }
    }

    try {
      return await executeClear();
    } finally {
      this.clearingDepth = Math.max(0, this.clearingDepth - 1);
      if (this.clearingDepth === 0 && !this.disposed) {
        this.enqueueAllActiveDemands();
      }
    }
  }

  /**
   * 将来の #5 (LauncherApps.Callback) 向けパッケージ単位無効化 API。
   * 対象パッケージに属するコンポーネントのキャッシュ・進行中応答を無効化し、
   * 現在表示中の需要があれば即座に再取得する。
   */
  invalidatePackages(packageNames: Iterable<string>): void {
    if (this.disposed) {
      return;
    }
    const targetPackages = new Set<string>();
    for (const raw of packageNames) {
      const pkg = raw.trim();
      if (pkg.length > 0) {
        targetPackages.add(pkg);
      }
    }
    if (targetPackages.size === 0) {
      return;
    }

    this.generation += 1;
    this.inFlightRequestIdByComponent.clear();
    this.latestRequestIdByComponent.clear();
    let displayChanged = false;
    const nextDisplay = { ...this.displayMap };

    for (const [comp, record] of Array.from(this.records.entries())) {
      if (targetPackages.has(extractPackageNameFromComponent(comp))) {
        this.records.delete(comp);
        this.pendingQueue.delete(comp);
        if (comp in nextDisplay) {
          delete nextDisplay[comp];
          displayChanged = true;
        }
      } else if (record.status === "loading") {
        record.status = record.url ? "loaded" : "idle";
      }
    }

    for (const comp of Array.from(this.pendingQueue.keys())) {
      if (targetPackages.has(extractPackageNameFromComponent(comp))) {
        this.pendingQueue.delete(comp);
      }
    }

    if (displayChanged) {
      this.displayMap = nextDisplay;
      this.onDisplayMapChange(this.displayMap);
    }

    if (this.clearingDepth === 0) {
      this.enqueueAllActiveDemands();
    }
  }

  /**
   * 正常なアプリ一覧反映後に、最新の正規アクティブ一覧を記録し、
   * 一覧から消失したコンポーネントのレコード・キュー・進行中リクエスト・表示状態・スコープ需要を掃除する。
   * これにより、消失アプリの遅延レスポンスがキャッシュや表示状態を復活させることを防止する。
   */
  pruneMissingComponents(activeComponents: ReadonlySet<string>): void {
    if (this.disposed) {
      return;
    }
    const activeSet = new Set<string>();
    for (const raw of activeComponents) {
      const comp = raw.trim();
      if (comp.length > 0) {
        activeSet.add(comp);
      }
    }
    this.authoritativeActiveComponents = activeSet;

    let displayChanged = false;
    const nextDisplay = { ...this.displayMap };

    for (const comp of Array.from(this.records.keys())) {
      if (!activeSet.has(comp)) {
        this.records.delete(comp);
        this.pendingQueue.delete(comp);
        this.inFlightRequestIdByComponent.delete(comp);
        this.latestRequestIdByComponent.set(comp, ++this.nextBatchRequestId);
        if (comp in nextDisplay) {
          delete nextDisplay[comp];
          displayChanged = true;
        }
      }
    }

    for (const comp of Array.from(this.pendingQueue.keys())) {
      if (!activeSet.has(comp)) {
        this.pendingQueue.delete(comp);
      }
    }

    for (const comp of Array.from(this.inFlightRequestIdByComponent.keys())) {
      if (!activeSet.has(comp)) {
        this.inFlightRequestIdByComponent.delete(comp);
        this.latestRequestIdByComponent.set(comp, ++this.nextBatchRequestId);
      }
    }

    for (const comp of Object.keys(nextDisplay)) {
      if (!activeSet.has(comp)) {
        delete nextDisplay[comp];
        displayChanged = true;
      }
    }

    for (const [scope, demand] of Array.from(this.scopeDemands.entries())) {
      for (const comp of Array.from(demand.components)) {
        if (!activeSet.has(comp)) {
          demand.components.delete(comp);
        }
      }
      if (demand.components.size === 0) {
        this.scopeDemands.delete(scope);
      }
    }

    if (displayChanged) {
      this.displayMap = nextDisplay;
      this.onDisplayMapChange(this.displayMap);
    }
  }

  /**
   * 将来の #9 連携向けマスク形状切替フック。
   */
  setMaskShape(nextShape: IconMaskShape): void {
    if (this.maskShape === nextShape || this.disposed) {
      return;
    }
    this.maskShape = nextShape;
    this.invalidateForRefresh();
  }

  dispose(): void {
    this.disposed = true;
    this.generation += 1;
    this.cancelFlushTimer();
    this.pendingQueue.clear();
    this.inFlightRequestIdByComponent.clear();
    this.latestRequestIdByComponent.clear();
    this.scopeDemands.clear();
    this.authoritativeActiveComponents = null;
  }

  private isComponentAllowed(componentName: string): boolean {
    return (
      this.authoritativeActiveComponents === null ||
      this.authoritativeActiveComponents.has(componentName)
    );
  }

  private getOrCreateRecord(componentName: string): IconRecord {
    let record = this.records.get(componentName);
    if (!record) {
      record = {
        status: "idle",
        url: null,
        token: 0,
        retryCount: 0,
        nextRetryAt: 0,
        imgRegenerateUsed: false,
        needsRevalidation: false,
      };
      this.records.set(componentName, record);
    }
    return record;
  }

  private getEffectivePriority(componentName: string): IconPriority | null {
    let foundNormal = false;
    for (const demand of this.scopeDemands.values()) {
      if (demand.components.has(componentName)) {
        if (demand.priority === "high") {
          return "high";
        }
        foundNormal = true;
      }
    }
    return foundNormal ? "normal" : null;
  }

  private enqueueAllActiveDemands(): void {
    const activeEntries = new Map<string, IconPriority>();
    for (const demand of this.scopeDemands.values()) {
      for (const comp of demand.components) {
        const existing = activeEntries.get(comp);
        if (existing !== "high") {
          activeEntries.set(comp, demand.priority);
        }
      }
    }

    let queuedAny = false;
    for (const [comp, priority] of activeEntries) {
      if (this.enqueueIfEligible(comp, priority, false)) {
        queuedAny = true;
      }
    }
    if (queuedAny) {
      this.scheduleFlush();
    }
  }

  private enqueueForceRegenerate(componentName: string): void {
    if (!this.isComponentAllowed(componentName)) {
      return;
    }
    // 同一世代の先行リクエスト（通常取得）を即座に陳腐化し、
    // 並列上限により強制再生成がキュー待機している間でも古い応答で上書きされないようにする
    this.latestRequestIdByComponent.set(componentName, ++this.nextBatchRequestId);
    this.pendingQueue.set(componentName, {
      priority: "high",
      forceRegenerate: true,
    });
  }

  private enqueueIfEligible(
    componentName: string,
    priority: IconPriority,
    forceRegenerate: boolean,
  ): boolean {
    if (!this.isComponentAllowed(componentName)) {
      return false;
    }
    if (!forceRegenerate && this.inFlightRequestIdByComponent.has(componentName)) {
      return false;
    }

    const existingPending = this.pendingQueue.get(componentName);
    if (existingPending) {
      if (priority === "high" && existingPending.priority !== "high") {
        existingPending.priority = "high";
      }
      if (forceRegenerate) {
        existingPending.forceRegenerate = true;
      }
      return true;
    }

    const record = this.records.get(componentName);
    if (!forceRegenerate && record) {
      if (record.status === "not_found" || record.status === "unavailable") {
        return false;
      }
      if (record.status === "loaded" && !record.needsRevalidation && record.url !== null) {
        return false;
      }
      if (record.status === "error") {
        if (record.retryCount > this.maxTransientRetries) {
          return false;
        }
        if (this.now() < record.nextRetryAt) {
          return false;
        }
      }
    }

    this.pendingQueue.set(componentName, {
      priority,
      forceRegenerate,
    });
    return true;
  }

  private scheduleFlush(immediate = false): void {
    if (this.disposed || this.clearingDepth > 0 || this.pendingQueue.size === 0) {
      return;
    }
    if (this.activeBatches >= this.maxConcurrentBatches) {
      return;
    }
    if (immediate || this.batchDelayMs === 0) {
      this.cancelFlushTimer();
      this.drainQueue();
      return;
    }
    if (this.flushTimerId !== null) {
      return;
    }
    this.flushTimerId = this.setTimer(() => {
      this.flushTimerId = null;
      this.drainQueue();
    }, this.batchDelayMs);
  }

  private cancelFlushTimer(): void {
    if (this.flushTimerId !== null) {
      this.clearTimer(this.flushTimerId);
      this.flushTimerId = null;
    }
  }

  private drainQueue(): void {
    if (this.disposed || this.clearingDepth > 0) {
      return;
    }

    while (this.activeBatches < this.maxConcurrentBatches && this.pendingQueue.size > 0) {
      const batch = this.takeNextBatch();
      if (!batch) {
        break;
      }
      this.dispatchBatch(batch.componentNames, batch.priority, batch.forceRegenerate);
    }
  }

  private takeNextBatch(): {
    componentNames: string[];
    priority: IconPriority;
    forceRegenerate: boolean;
  } | null {
    // 1. 強制再生成 (1件単位・高優先) を最優先で払出す
    for (const [comp, item] of this.pendingQueue) {
      if (item.forceRegenerate) {
        this.pendingQueue.delete(comp);
        return {
          componentNames: [comp],
          priority: "high",
          forceRegenerate: true,
        };
      }
    }

    // 2. high 優先キューを優先し、なければ normal キューから最大 maxBatchSize 件を取り出す
    let hasHigh = false;
    for (const item of this.pendingQueue.values()) {
      if (item.priority === "high") {
        hasHigh = true;
        break;
      }
    }
    const targetPriority: IconPriority = hasHigh ? "high" : "normal";
    const selected: string[] = [];
    for (const [comp, item] of this.pendingQueue) {
      if (item.priority !== targetPriority || item.forceRegenerate) {
        continue;
      }
      selected.push(comp);
      this.pendingQueue.delete(comp);
      if (selected.length >= this.maxBatchSize) {
        break;
      }
    }

    if (selected.length === 0) {
      return null;
    }
    return {
      componentNames: selected,
      priority: targetPriority,
      forceRegenerate: false,
    };
  }

  private dispatchBatch(
    componentNames: string[],
    priority: IconPriority,
    forceRegenerate: boolean,
  ): void {
    const requestGeneration = this.generation;
    const requestId = ++this.nextBatchRequestId;
    const requestMaskShape = this.maskShape;
    const startedAt = this.now();
    const cancelledSnapshot = this.cancelledSinceLastReport;
    this.cancelledSinceLastReport = 0;

    this.activeBatches += 1;
    for (const comp of componentNames) {
      this.inFlightRequestIdByComponent.set(comp, requestId);
      this.latestRequestIdByComponent.set(comp, requestId);
      const record = this.getOrCreateRecord(comp);
      if (record.status === "idle" || record.status === "error") {
        record.status = "loading";
      }
    }

    void this.fetchBatch({
      componentNames,
      maskShape: requestMaskShape,
      forceRegenerate,
    })
      .then((result) => {
        const elapsedMs = Math.max(0, Math.round(this.now() - startedAt));
        const isCurrent =
          !this.disposed &&
          this.clearingDepth === 0 &&
          this.generation === requestGeneration &&
          this.maskShape === requestMaskShape;

        if (!isCurrent) {
          this.onBatchComplete?.({
            priority,
            forceRegenerate,
            requested: componentNames.length,
            ok: 0,
            notFound: 0,
            unavailable: 0,
            error: 0,
            stale: 0,
            discarded: true,
            cancelledQueued: cancelledSnapshot,
            elapsedMs,
          });
          return;
        }

        this.applyBatchEntries(
          componentNames,
          result.entries ?? {},
          requestId,
          priority,
          forceRegenerate,
          cancelledSnapshot,
          elapsedMs,
        );
      })
      .catch((error) => {
        const elapsedMs = Math.max(0, Math.round(this.now() - startedAt));
        const isCurrent =
          !this.disposed &&
          this.clearingDepth === 0 &&
          this.generation === requestGeneration &&
          this.maskShape === requestMaskShape;

        if (isCurrent) {
          const retryAt = this.now() + this.retryCooldownMs;
          let appliedErrorCount = 0;
          for (const comp of componentNames) {
            if (
              this.latestRequestIdByComponent.get(comp) !== requestId ||
              !this.isComponentAllowed(comp)
            ) {
              continue;
            }
            appliedErrorCount += 1;
            const record = this.getOrCreateRecord(comp);
            record.needsRevalidation = false;
            record.retryCount += 1;
            record.nextRetryAt = retryAt;
            record.status = record.url ? "loaded" : "error";
          }
          if (appliedErrorCount > 0) {
            this.onBatchError?.(error, {
              requested: appliedErrorCount,
              elapsedMs,
            });
          }
        }
      })
      .finally(() => {
        this.activeBatches = Math.max(0, this.activeBatches - 1);
        for (const comp of componentNames) {
          if (this.inFlightRequestIdByComponent.get(comp) === requestId) {
            this.inFlightRequestIdByComponent.delete(comp);
          }
        }
        if (!this.disposed && this.clearingDepth === 0 && this.pendingQueue.size > 0) {
          this.drainQueue();
        }
      });
  }

  private applyBatchEntries(
    componentNames: string[],
    entries: Record<string, AppIconEntry>,
    requestId: number,
    priority: IconPriority,
    forceRegenerate: boolean,
    cancelledQueued: number,
    elapsedMs: number,
  ): void {
    let ok = 0;
    let notFound = 0;
    let unavailable = 0;
    let error = 0;
    let stale = 0;
    let displayChanged = false;
    const nextDisplay = { ...this.displayMap };
    const staleRequeue: string[] = [];
    const currentNow = this.now();

    for (const comp of componentNames) {
      // 同一世代内で後続リクエスト（強制再生成等）に追い抜かれた応答や、
      // 一覧更新で消失したアプリの遅延応答は一切書き戻さず破棄する
      if (
        this.latestRequestIdByComponent.get(comp) !== requestId ||
        !this.isComponentAllowed(comp)
      ) {
        stale += 1;
        continue;
      }

      const entry = entries[comp];
      const record = this.getOrCreateRecord(comp);
      record.needsRevalidation = false;

      if (!entry) {
        error += 1;
        record.retryCount += 1;
        record.nextRetryAt = currentNow + this.retryCooldownMs;
        if (!record.url) {
          record.status = "error";
        }
        continue;
      }

      if (entry.status === "ok" && typeof entry.url === "string" && entry.url.length > 0) {
        ok += 1;
        record.status = "loaded";
        record.retryCount = 0;
        record.nextRetryAt = 0;

        const existingDisplay = nextDisplay[comp];
        const mustBumpToken =
          forceRegenerate || !existingDisplay || existingDisplay.url !== entry.url;
        if (mustBumpToken) {
          const token = ++this.nextRequestToken;
          record.url = entry.url;
          record.token = token;
          nextDisplay[comp] = { url: entry.url, token };
          displayChanged = true;
        } else {
          record.url = existingDisplay.url;
          record.token = existingDisplay.token;
        }
        continue;
      }

      if (entry.status === "stale") {
        stale += 1;
        record.needsRevalidation = true;
        if (!record.url) {
          record.status = "idle";
        }
        if (this.getEffectivePriority(comp) !== null && this.isComponentAllowed(comp)) {
          staleRequeue.push(comp);
        }
        continue;
      }

      if (entry.status === "not_found") {
        notFound += 1;
        record.status = "not_found";
        record.url = null;
        if (comp in nextDisplay) {
          delete nextDisplay[comp];
          displayChanged = true;
        }
        continue;
      }

      if (entry.status === "unavailable") {
        unavailable += 1;
        record.status = "unavailable";
        record.url = null;
        if (comp in nextDisplay) {
          delete nextDisplay[comp];
          displayChanged = true;
        }
        continue;
      }

      // error または url 欠損
      error += 1;
      record.retryCount += 1;
      record.nextRetryAt = currentNow + this.retryCooldownMs;
      if (!record.url || forceRegenerate) {
        record.status = "error";
        record.url = null;
        if (comp in nextDisplay) {
          delete nextDisplay[comp];
          displayChanged = true;
        }
      }
    }

    if (displayChanged) {
      this.displayMap = nextDisplay;
      this.onDisplayMapChange(this.displayMap);
    }

    this.onBatchComplete?.({
      priority,
      forceRegenerate,
      requested: componentNames.length,
      ok,
      notFound,
      unavailable,
      error,
      stale,
      discarded: false,
      cancelledQueued,
      elapsedMs,
    });

    if (staleRequeue.length > 0 && this.clearingDepth === 0) {
      let requeuedAny = false;
      for (const comp of staleRequeue) {
        if (!this.isComponentAllowed(comp)) {
          continue;
        }
        const existingPending = this.pendingQueue.get(comp);
        if (existingPending?.forceRegenerate) {
          continue;
        }
        const effPriority = this.getEffectivePriority(comp);
        if (effPriority !== null) {
          this.pendingQueue.set(comp, { priority: effPriority, forceRegenerate: false });
          requeuedAny = true;
        }
      }
      if (requeuedAny) {
        this.scheduleFlush();
      }
    }
  }

  private removeDisplayEntry(componentName: string): void {
    if (!(componentName in this.displayMap)) {
      return;
    }
    const nextDisplay = { ...this.displayMap };
    delete nextDisplay[componentName];
    this.displayMap = nextDisplay;
    this.onDisplayMapChange(this.displayMap);
  }
}

export function formatIconCacheSize(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) {
    return "0 KB";
  }
  if (bytes < 1024) {
    return `${Math.round(bytes)} B`;
  }
  const kb = bytes / 1024;
  if (kb < 1024) {
    return `${kb < 10 ? kb.toFixed(1) : Math.round(kb)} KB`;
  }
  const mb = kb / 1024;
  return `${mb.toFixed(2)} MB`;
}
