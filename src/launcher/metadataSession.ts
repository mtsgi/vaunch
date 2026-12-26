import type {
  AppMetadataResult,
  LauncherApp,
  MetadataErrorInfo,
  PackageAvailabilityState,
} from "../plugins/launcher";
import {
  reconcileMetadataTab,
  type MetadataTabId,
  type MetadataTypeFilter,
} from "./metadataInspector";
import type { MetadataRequestToken } from "./sync";

export type MetadataSessionStatus =
  | "closed"
  | "idle"
  | "loading"
  | "ready"
  | "unavailable"
  | "failed"
  | "removed";

export interface MetadataSessionSnapshot {
  sessionId: number;
  targetApp: LauncherApp | null;
  status: MetadataSessionStatus;
  isLoading: boolean;
  detail: AppMetadataResult | null;
  errorInfo: MetadataErrorInfo | null;
  removalState: PackageAvailabilityState | null;
  replacementComponentName: string | null;
  activeTab: MetadataTabId;
  searchQuery: string;
  selectedType: MetadataTypeFilter;
  expandedKeys: ReadonlySet<string>;
}

export interface MetadataLoadHandle {
  sessionId: number;
  requestId: number;
  token: MetadataRequestToken;
}

/**
 * 単一アクティブ閲覧セッションの状態機械。
 *
 * - 画面を閉じる・HOME・対象アプリ切替時に取得結果と UI 状態（検索・型フィルター・展開）を即座に解放し、
 *   セッションを跨ぐメモリ保持や永続キャッシュを行わない（Q10）。
 * - 対象アプリ更新や手動再取得時は選択タブ（対象に存在する場合）・検索語・型フィルター・個別展開状態を維持する。
 * - 手動全更新失敗や世代無効化後に後続再取得が開始されないケースでも、activeRequestId 管理と
 *   invalidateInFlight / settleRequest によりローディング状態が絶対に固着しないことを保証する。
 * - 対象アプリ削除・無効化・Activity 変更・可視性制約への遷移時は旧データを即座にクリアし、
 *   遅延応答による上書きを遮断する。
 */
export class MetadataSessionController {
  private sessionId = 0;
  private requestCounter = 0;
  private targetApp: LauncherApp | null = null;
  private status: MetadataSessionStatus = "closed";
  private isLoading = false;
  private activeRequestId: number | null = null;
  private activeToken: MetadataRequestToken | null = null;
  private detail: AppMetadataResult | null = null;
  private errorInfo: MetadataErrorInfo | null = null;
  private removalState: PackageAvailabilityState | null = null;
  private replacementComponentName: string | null = null;
  private activeTab: MetadataTabId = "basic";
  private searchQuery = "";
  private selectedType: MetadataTypeFilter = "all";
  private expandedKeys = new Set<string>();
  private readonly onChange?: (snapshot: MetadataSessionSnapshot) => void;

  constructor(options?: { onChange?: (snapshot: MetadataSessionSnapshot) => void }) {
    this.onChange = options?.onChange;
  }

  getSnapshot(): MetadataSessionSnapshot {
    return {
      sessionId: this.sessionId,
      targetApp: this.targetApp,
      status: this.status,
      isLoading: this.isLoading,
      detail: this.detail,
      errorInfo: this.errorInfo,
      removalState: this.removalState,
      replacementComponentName: this.replacementComponentName,
      activeTab: this.activeTab,
      searchQuery: this.searchQuery,
      selectedType: this.selectedType,
      expandedKeys: new Set(this.expandedKeys),
    };
  }

  isOpen(): boolean {
    return this.status !== "closed" && this.targetApp !== null;
  }

  getCurrentSessionId(): number {
    return this.sessionId;
  }

  getTargetApp(): LauncherApp | null {
    return this.targetApp;
  }

  /**
   * 対象アプリの閲覧セッションを新規開始（または別対象へ切替）する。
   * 初期タブは常に基本情報 ("basic") とし、前セッションの取得結果・検索・フィルター・展開状態を解放する。
   */
  open(app: LauncherApp): number {
    this.sessionId += 1;
    this.targetApp = app;
    this.status = "idle";
    this.isLoading = false;
    this.activeRequestId = null;
    this.activeToken = null;
    this.detail = null;
    this.errorInfo = null;
    this.removalState = null;
    this.replacementComponentName = null;
    this.activeTab = "basic";
    this.searchQuery = "";
    this.selectedType = "all";
    this.expandedKeys.clear();
    this.emit();
    return this.sessionId;
  }

  /**
   * 閉じる・Back・HOME・アンマウント時にセッションを終了し、取得結果と関連状態を全解放する。
   */
  close(): void {
    if (this.status === "closed" && this.targetApp === null) {
      return;
    }
    this.sessionId += 1;
    this.targetApp = null;
    this.status = "closed";
    this.isLoading = false;
    this.activeRequestId = null;
    this.activeToken = null;
    this.detail = null;
    this.errorInfo = null;
    this.removalState = null;
    this.replacementComponentName = null;
    this.activeTab = "basic";
    this.searchQuery = "";
    this.selectedType = "all";
    this.expandedKeys.clear();
    this.emit();
  }

  /**
   * 対象アプリの軽量スナップショット（ラベル・WebAPK 判定等）を最新一覧から同期する。
   * 再取得でも選択タブ（対象に存在する場合）・検索条件・型フィルターを維持する。
   */
  syncTargetApp(updatedApp: LauncherApp): void {
    if (!this.isOpen() || this.status === "removed") {
      return;
    }
    if (this.targetApp?.componentName !== updatedApp.componentName) {
      return;
    }
    this.targetApp = updatedApp;
    this.activeTab = reconcileMetadataTab(this.activeTab, updatedApp.isWebApk);
    this.emit();
  }

  beginLoad(token: MetadataRequestToken): MetadataLoadHandle | null {
    if (!this.isOpen() || this.status === "removed" || !this.targetApp) {
      return null;
    }
    if (this.targetApp.packageName !== token.packageName) {
      return null;
    }
    this.requestCounter += 1;
    const requestId = this.requestCounter;
    this.activeRequestId = requestId;
    this.activeToken = token;
    this.isLoading = true;
    this.errorInfo = null;
    if (this.status !== "ready") {
      this.status = "loading";
    }
    this.emit();
    return {
      sessionId: this.sessionId,
      requestId,
      token,
    };
  }

  /**
   * 手動全更新開始時やパッケージ変更による無効化時に、進行中リクエストのローディング状態を解除する。
   * これにより、手動更新が失敗して後続の再取得が開始されなくてもローディングが固着しない。
   */
  invalidateInFlight(options?: { clearCachedDetail?: boolean }): void {
    if (!this.isOpen() || this.status === "removed") {
      return;
    }
    const hadChanges =
      this.isLoading ||
      this.activeRequestId !== null ||
      (options?.clearCachedDetail === true && (this.detail !== null || this.errorInfo !== null));
    if (!hadChanges) {
      return;
    }
    this.activeRequestId = null;
    this.activeToken = null;
    this.isLoading = false;
    if (options?.clearCachedDetail) {
      this.detail = null;
      this.errorInfo = null;
    }
    this.status = this.deriveRestStatus();
    this.emit();
  }

  isHandleActive(handle: MetadataLoadHandle, isTokenCurrent: boolean): boolean {
    return (
      isTokenCurrent &&
      this.isOpen() &&
      this.status !== "removed" &&
      this.sessionId === handle.sessionId &&
      this.activeRequestId === handle.requestId &&
      this.activeToken === handle.token
    );
  }

  completeLoad(
    handle: MetadataLoadHandle,
    detail: AppMetadataResult,
    isTokenCurrent: boolean,
  ): boolean {
    if (!this.isHandleActive(handle, isTokenCurrent)) {
      this.releaseStaleLoadingIfNeeded(handle);
      return false;
    }
    this.detail = detail;
    this.errorInfo = null;
    this.isLoading = false;
    this.activeRequestId = null;
    this.activeToken = null;
    this.status = "ready";
    if (this.targetApp) {
      this.activeTab = reconcileMetadataTab(this.activeTab, this.targetApp.isWebApk);
    }
    this.emit();
    return true;
  }

  failLoad(
    handle: MetadataLoadHandle,
    errorInfo: MetadataErrorInfo,
    isTokenCurrent: boolean,
  ): boolean {
    if (!this.isHandleActive(handle, isTokenCurrent)) {
      this.releaseStaleLoadingIfNeeded(handle);
      return false;
    }
    this.errorInfo = errorInfo;
    this.isLoading = false;
    this.activeRequestId = null;
    this.activeToken = null;
    this.status = errorInfo.kind === "unavailable" ? "unavailable" : "failed";
    this.emit();
    return true;
  }

  /**
   * finally ブロック用ガード: トークン無効化後に後続再取得が開始されなかった場合でも
   * ローディング状態を確実に解除する。
   */
  settleLoad(handle: MetadataLoadHandle): void {
    this.releaseStaleLoadingIfNeeded(handle);
  }

  /**
   * 正規一覧からの対象消失＋ネイティブ利用可否確認後に、削除・無効化・Activity変更・可視性制約状態へ遷移する。
   * 旧データを即座にクリアし、コピー・再取得を無効化する。
   * check_failed や available では削除状態へ遷移しない。
   */
  markUnavailable(
    expectedSessionId: number,
    state: PackageAvailabilityState,
    replacementComponentName: string | null = null,
  ): boolean {
    if (
      !this.isOpen() ||
      this.sessionId !== expectedSessionId ||
      state === "available" ||
      state === "check_failed"
    ) {
      return false;
    }
    this.status = "removed";
    this.removalState = state;
    this.replacementComponentName = replacementComponentName;
    this.detail = null;
    this.errorInfo = null;
    this.isLoading = false;
    this.activeRequestId = null;
    this.activeToken = null;
    this.expandedKeys.clear();
    this.emit();
    return true;
  }

  setActiveTab(tab: MetadataTabId): void {
    if (!this.isOpen() || this.status === "removed" || !this.targetApp) {
      return;
    }
    const next = reconcileMetadataTab(tab, this.targetApp.isWebApk);
    if (this.activeTab === next) {
      return;
    }
    this.activeTab = next;
    this.emit();
  }

  setSearchQuery(query: string): void {
    if (!this.isOpen() || this.status === "removed") {
      return;
    }
    if (this.searchQuery === query) {
      return;
    }
    this.searchQuery = query;
    this.emit();
  }

  setSelectedType(type: MetadataTypeFilter): void {
    if (!this.isOpen() || this.status === "removed") {
      return;
    }
    if (this.selectedType === type) {
      return;
    }
    this.selectedType = type;
    this.emit();
  }

  resetFilters(): void {
    if (!this.isOpen() || this.status === "removed") {
      return;
    }
    if (this.searchQuery === "" && this.selectedType === "all") {
      return;
    }
    this.searchQuery = "";
    this.selectedType = "all";
    this.emit();
  }

  toggleExpandedKey(key: string): void {
    if (!this.isOpen() || this.status === "removed") {
      return;
    }
    if (this.expandedKeys.has(key)) {
      this.expandedKeys.delete(key);
    } else {
      this.expandedKeys.add(key);
    }
    this.emit();
  }

  private releaseStaleLoadingIfNeeded(handle: MetadataLoadHandle): void {
    if (
      this.isOpen() &&
      this.sessionId === handle.sessionId &&
      this.activeRequestId === handle.requestId
    ) {
      this.activeRequestId = null;
      this.activeToken = null;
      this.isLoading = false;
      this.status = this.deriveRestStatus();
      this.emit();
    }
  }

  private deriveRestStatus(): MetadataSessionStatus {
    if (this.status === "removed") {
      return "removed";
    }
    if (this.detail !== null) {
      return "ready";
    }
    if (this.errorInfo !== null) {
      return this.errorInfo.kind === "unavailable" ? "unavailable" : "failed";
    }
    return "idle";
  }

  private emit(): void {
    this.onChange?.(this.getSnapshot());
  }
}
