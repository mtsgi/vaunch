export type ActiveLayer =
  | "home"
  | "drawer"
  | "settings"
  | "settings_subpage"
  | "wallpaper_preview"
  | "metadata"
  | "sheet";

export type SettingsSubpage =
  | "favorites"
  | "appearance"
  | "background"
  | "background_preview"
  | "clock_target"
  | "date_target";

export type MetadataReturnTarget = "home" | "drawer";

export type BackOutcome =
  | "closed_sheet"
  | "closed_metadata"
  | "closed_wallpaper_preview"
  | "closed_settings_subpage"
  | "closed_settings"
  | "closed_drawer"
  | "noop_home";

export interface LauncherNavigationState {
  drawerOpen: boolean;
  settingsOpen: boolean;
  settingsSubpage: SettingsSubpage | null;
  actionSheetComponent: string | null;
  actionSheetOrigin: MetadataReturnTarget;
  metadataComponent: string | null;
  metadataReturnTarget: MetadataReturnTarget;
  query: string;
  drawerScrollResetSeq: number;
  lastHandledHomeIntentSeq: number;
  userNavigationSeq: number;
}

export function createInitialNavigationState(): LauncherNavigationState {
  return {
    drawerOpen: false,
    settingsOpen: false,
    settingsSubpage: null,
    actionSheetComponent: null,
    actionSheetOrigin: "drawer",
    metadataComponent: null,
    metadataReturnTarget: "drawer",
    query: "",
    drawerScrollResetSeq: 0,
    lastHandledHomeIntentSeq: 0,
    userNavigationSeq: 0,
  };
}

export interface ActiveLayerAvailability {
  hasActionSheetApp?: boolean;
  hasMetadataApp?: boolean;
}

/**
 * 現在操作可能であるべき最前面レイヤーを 1 つに特定する。
 * 背面レイヤーへのタッチ・フォーカス・支援技術操作の抑止 (inert / aria-hidden) に使用する。
 * 対象アプリが解決できない場合は存在しない画面を最前面とみなさず、背面画面が inert 固定になるのを防ぐ。
 */
export function getActiveLayer(
  state: LauncherNavigationState,
  availability?: ActiveLayerAvailability,
): ActiveLayer {
  if (state.actionSheetComponent !== null && availability?.hasActionSheetApp !== false) {
    return "sheet";
  }
  if (state.metadataComponent !== null && availability?.hasMetadataApp !== false) {
    return "metadata";
  }
  if (state.settingsOpen && state.settingsSubpage === "background_preview") {
    return "wallpaper_preview";
  }
  if (state.settingsOpen && state.settingsSubpage !== null) {
    return "settings_subpage";
  }
  if (state.settingsOpen) {
    return "settings";
  }
  if (state.drawerOpen) {
    return "drawer";
  }
  return "home";
}

export function isAtHomeScreen(
  state: LauncherNavigationState,
  availability?: ActiveLayerAvailability,
): boolean {
  return getActiveLayer(state, availability) === "home";
}

export interface WallpaperPreviewRenderPolicy {
  showBackgroundSettings: boolean;
  showWallpaperPreview: boolean;
  hideUnderlyingScreens: boolean;
}

/**
 * 壁紙プレビュー表示中かどうかに応じて、背景設定画面のマウント可否と
 * 背面レイヤー（Home / Drawer / Settings）の明示的な非描画制御を解決する。
 */
export function resolveWallpaperPreviewRenderPolicy(
  state: LauncherNavigationState,
  options?: ActiveLayerAvailability & { hasPreviewDraft?: boolean },
): WallpaperPreviewRenderPolicy {
  const hasPreviewDraft = options?.hasPreviewDraft !== false;
  const showWallpaperPreview =
    state.settingsOpen && state.settingsSubpage === "background_preview" && hasPreviewDraft;
  const hideUnderlyingScreens =
    getActiveLayer(state, options) === "wallpaper_preview" && showWallpaperPreview;
  return {
    showBackgroundSettings: state.settingsOpen && state.settingsSubpage === "background",
    showWallpaperPreview,
    hideUnderlyingScreens,
  };
}

export function openDrawerState(state: LauncherNavigationState): LauncherNavigationState {
  if (
    state.drawerOpen &&
    !state.settingsOpen &&
    state.settingsSubpage === null &&
    state.actionSheetComponent === null &&
    state.metadataComponent === null
  ) {
    return state;
  }
  return {
    ...state,
    drawerOpen: true,
    settingsOpen: false,
    settingsSubpage: null,
    actionSheetComponent: null,
    metadataComponent: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function closeDrawerState(
  state: LauncherNavigationState,
  options?: { resetSearch?: boolean },
): LauncherNavigationState {
  const resetSearch = options?.resetSearch ?? true;
  if (!state.drawerOpen && (!resetSearch || state.query.length === 0)) {
    return state;
  }
  return {
    ...state,
    drawerOpen: false,
    actionSheetComponent: null,
    query: resetSearch ? "" : state.query,
    drawerScrollResetSeq: resetSearch ? state.drawerScrollResetSeq + 1 : state.drawerScrollResetSeq,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function openSettingsState(state: LauncherNavigationState): LauncherNavigationState {
  if (
    state.settingsOpen &&
    state.settingsSubpage === null &&
    state.actionSheetComponent === null &&
    state.metadataComponent === null
  ) {
    return state;
  }
  return {
    ...state,
    settingsOpen: true,
    settingsSubpage: null,
    actionSheetComponent: null,
    metadataComponent: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function closeSettingsState(state: LauncherNavigationState): LauncherNavigationState {
  if (!state.settingsOpen && state.settingsSubpage === null) {
    return state;
  }
  return {
    ...state,
    settingsOpen: false,
    settingsSubpage: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function openSettingsSubpageState(
  state: LauncherNavigationState,
  subpage: SettingsSubpage,
): LauncherNavigationState {
  if (
    state.settingsOpen &&
    state.settingsSubpage === subpage &&
    state.actionSheetComponent === null &&
    state.metadataComponent === null
  ) {
    return state;
  }
  return {
    ...state,
    settingsOpen: true,
    settingsSubpage: subpage,
    actionSheetComponent: null,
    metadataComponent: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function closeSettingsSubpageState(state: LauncherNavigationState): LauncherNavigationState {
  if (state.settingsSubpage === null) {
    return state;
  }
  if (state.settingsSubpage === "background_preview") {
    return {
      ...state,
      settingsSubpage: "background",
      userNavigationSeq: state.userNavigationSeq + 1,
    };
  }
  return {
    ...state,
    settingsSubpage: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function openActionSheetState(
  state: LauncherNavigationState,
  componentName: string,
  origin: MetadataReturnTarget,
): LauncherNavigationState {
  return {
    ...state,
    actionSheetComponent: componentName,
    actionSheetOrigin: origin,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function closeActionSheetState(state: LauncherNavigationState): LauncherNavigationState {
  if (state.actionSheetComponent === null) {
    return state;
  }
  return {
    ...state,
    actionSheetComponent: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function openMetadataFromSheetState(
  state: LauncherNavigationState,
  componentName?: string,
): LauncherNavigationState {
  const targetComponent = componentName ?? state.actionSheetComponent;
  if (!targetComponent) {
    return state;
  }
  return {
    ...state,
    actionSheetComponent: null,
    metadataComponent: targetComponent,
    metadataReturnTarget: state.actionSheetOrigin,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function closeMetadataState(state: LauncherNavigationState): LauncherNavigationState {
  if (state.metadataComponent === null) {
    return state;
  }
  return {
    ...state,
    metadataComponent: null,
    // メタデータ画面を開いた元画面（ドロワーまたはホーム）へ戻る。
    // ドロワーから開いていた場合は検索クエリ・スクロール位置をそのまま維持する。
    drawerOpen: state.metadataReturnTarget === "drawer" ? true : state.drawerOpen,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function setSearchQueryState(
  state: LauncherNavigationState,
  query: string,
): LauncherNavigationState {
  if (state.query === query) {
    return state;
  }
  return {
    ...state,
    query,
  };
}

/**
 * Android Back 操作（IME 処理後）を優先順位に従って解決する。
 * 操作シート → メタデータ画面 → 壁紙プレビュー → 設定子画面 → 設定画面 → ドロワー → ホーム無動作
 */
export function resolveBackAction(state: LauncherNavigationState): {
  next: LauncherNavigationState;
  outcome: BackOutcome;
} {
  if (state.actionSheetComponent !== null) {
    return { next: closeActionSheetState(state), outcome: "closed_sheet" };
  }
  if (state.metadataComponent !== null) {
    return { next: closeMetadataState(state), outcome: "closed_metadata" };
  }
  if (state.settingsOpen && state.settingsSubpage === "background_preview") {
    return { next: closeSettingsSubpageState(state), outcome: "closed_wallpaper_preview" };
  }
  if (state.settingsOpen && state.settingsSubpage !== null) {
    return { next: closeSettingsSubpageState(state), outcome: "closed_settings_subpage" };
  }
  if (state.settingsOpen) {
    return { next: closeSettingsState(state), outcome: "closed_settings" };
  }
  if (state.drawerOpen) {
    return { next: closeDrawerState(state, { resetSearch: true }), outcome: "closed_drawer" };
  }
  return { next: state, outcome: "noop_home" };
}

/**
 * 外部アプリ起動成功後のホーム復帰＋検索・ドロワーリセット。
 */
export function applyLaunchSuccessReset(state: LauncherNavigationState): LauncherNavigationState {
  return {
    ...state,
    drawerOpen: false,
    settingsOpen: false,
    settingsSubpage: null,
    actionSheetComponent: null,
    metadataComponent: null,
    query: "",
    drawerScrollResetSeq: state.drawerScrollResetSeq + 1,
  };
}

export interface HomeIntentEventInput {
  seq: number;
  /** 初期同期 (consumePendingHomeIntent) 経由で遅延到着したイベントか */
  fromPendingSync?: boolean;
  /** 同期開始時点で既にユーザーが画面遷移を行っていた場合のガード用 */
  expectedUserNavigationSeq?: number;
}

/**
 * 明示的な Android HOME Intent (onNewIntent with CATEGORY_HOME) を適用する。
 * - 重複 / 逆順シーケンス (seq <= lastHandledHomeIntentSeq) は無視する。
 * - 起動直後の保留同期 (fromPendingSync=true) について、同期完了前にすでにユーザーが
 *   ドロワーや設定へ能動遷移していた場合は古い保留イベントによる不要リセットを防ぐ。
 */
export function applyExplicitHomeIntent(
  state: LauncherNavigationState,
  event: HomeIntentEventInput,
): { next: LauncherNavigationState; applied: boolean; reason: string } {
  if (!Number.isFinite(event.seq) || event.seq <= 0) {
    return { next: state, applied: false, reason: "invalid_seq" };
  }
  if (event.seq <= state.lastHandledHomeIntentSeq) {
    return { next: state, applied: false, reason: "duplicate_or_stale_seq" };
  }
  if (
    event.fromPendingSync &&
    event.expectedUserNavigationSeq !== undefined &&
    state.userNavigationSeq !== event.expectedUserNavigationSeq
  ) {
    return {
      next: {
        ...state,
        lastHandledHomeIntentSeq: event.seq,
      },
      applied: false,
      reason: "superseded_by_user_navigation",
    };
  }

  const needsReset =
    state.drawerOpen ||
    state.settingsOpen ||
    state.settingsSubpage !== null ||
    state.actionSheetComponent !== null ||
    state.metadataComponent !== null ||
    state.query.length > 0;

  return {
    next: {
      ...state,
      drawerOpen: false,
      settingsOpen: false,
      settingsSubpage: null,
      actionSheetComponent: null,
      metadataComponent: null,
      query: "",
      drawerScrollResetSeq: needsReset
        ? state.drawerScrollResetSeq + 1
        : state.drawerScrollResetSeq,
      lastHandledHomeIntentSeq: event.seq,
    },
    applied: needsReset,
    reason: needsReset ? "reset_to_home" : "already_home",
  };
}

export interface ReconcileNavigationResult {
  next: LauncherNavigationState;
  closedSheet: boolean;
  closedMetadata: boolean;
  metadataTargetMissing: boolean;
}

export interface ReconcileNavigationOptions {
  /** true の場合、メタデータ画面対象が一覧から消失しても自動クローズせず専用状態遷移へ委ねる（Issue #12 Q10） */
  keepMetadataOpenOnMissing?: boolean;
}

/**
 * 正常なアプリ一覧の反映後に、表示中の操作シート・メタデータ画面の対象アプリが存在するか整合確認する。
 * 操作シートは対象消失時に安全に閉じ、メタデータ画面は keepMetadataOpenOnMissing=true のとき
 * 専用削除・利用不可画面を表示できるよう開いたまま metadataTargetMissing=true を返す。
 */
export function reconcileNavigationWithApps(
  state: LauncherNavigationState,
  availableComponents: ReadonlySet<string>,
  options?: ReconcileNavigationOptions,
): ReconcileNavigationResult {
  let next = state;
  let closedSheet = false;
  let closedMetadata = false;
  let metadataTargetMissing = false;

  if (next.actionSheetComponent !== null && !availableComponents.has(next.actionSheetComponent)) {
    next = closeActionSheetState(next);
    closedSheet = true;
  }

  if (next.metadataComponent !== null && !availableComponents.has(next.metadataComponent)) {
    metadataTargetMissing = true;
    if (!options?.keepMetadataOpenOnMissing) {
      next = closeMetadataState(next);
      closedMetadata = true;
    }
  }

  return { next, closedSheet, closedMetadata, metadataTargetMissing };
}
