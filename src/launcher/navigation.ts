export type ActiveLayer = "home" | "drawer" | "settings" | "metadata" | "sheet";

export type MetadataReturnTarget = "home" | "drawer";

export type BackOutcome =
  | "closed_sheet"
  | "closed_metadata"
  | "closed_settings"
  | "closed_drawer"
  | "noop_home";

export interface LauncherNavigationState {
  drawerOpen: boolean;
  settingsOpen: boolean;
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

/**
 * 現在操作可能であるべき最前面レイヤーを 1 つに特定する。
 * 背面レイヤーへのタッチ・フォーカス・支援技術操作の抑止 (inert / aria-hidden) に使用する。
 */
export function getActiveLayer(state: LauncherNavigationState): ActiveLayer {
  if (state.actionSheetComponent !== null) {
    return "sheet";
  }
  if (state.metadataComponent !== null) {
    return "metadata";
  }
  if (state.settingsOpen) {
    return "settings";
  }
  if (state.drawerOpen) {
    return "drawer";
  }
  return "home";
}

export function isAtHomeScreen(state: LauncherNavigationState): boolean {
  return getActiveLayer(state) === "home";
}

export function openDrawerState(state: LauncherNavigationState): LauncherNavigationState {
  if (
    state.drawerOpen &&
    !state.settingsOpen &&
    state.actionSheetComponent === null &&
    state.metadataComponent === null
  ) {
    return state;
  }
  return {
    ...state,
    drawerOpen: true,
    settingsOpen: false,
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
    state.actionSheetComponent === null &&
    state.metadataComponent === null
  ) {
    return state;
  }
  return {
    ...state,
    settingsOpen: true,
    actionSheetComponent: null,
    metadataComponent: null,
    userNavigationSeq: state.userNavigationSeq + 1,
  };
}

export function closeSettingsState(state: LauncherNavigationState): LauncherNavigationState {
  if (!state.settingsOpen) {
    return state;
  }
  return {
    ...state,
    settingsOpen: false,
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
 * 操作シート → メタデータ画面 → 設定画面 → ドロワー → ホーム無動作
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
    state.actionSheetComponent !== null ||
    state.metadataComponent !== null ||
    state.query.length > 0;

  return {
    next: {
      ...state,
      drawerOpen: false,
      settingsOpen: false,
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
