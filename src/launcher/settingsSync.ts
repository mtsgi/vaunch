import {
  areSettingsEquivalent,
  cloneBackgroundSettings,
  cloneSettings,
  createDefaultSettings,
  DEFAULT_ACCENT_COLOR,
  loadSettingsMirror,
  normalizeStoredHexColor,
  parseAndMigrateSettings,
  saveSettingsMirror,
  serializeSettings,
  SETTINGS_SCHEMA_VERSION,
  type BackgroundSettingsV3,
  type MirrorLoadStatus,
  type SettingsParseStatus,
  type ThemePreference,
  type VaunchSettings,
} from "./settings";

export type SettingsMutationOp = (current: VaunchSettings) => VaunchSettings;

export type SettingsHydrationPhase = "pending" | "ready" | "load_failed" | "unsupported_version";

export type SettingsMirrorSyncState = "idle" | "synced" | "write_failed" | "unavailable";

export interface InitialNativeAppearanceSeed {
  theme: ThemePreference;
  accentColor: string | null;
  background?: BackgroundSettingsV3 | null;
}

export interface SettingsPersistenceSnapshot {
  settings: VaunchSettings;
  lastConfirmedSettings: VaunchSettings;
  hydrationPhase: SettingsHydrationPhase;
  nativeLoadStatus: SettingsParseStatus | "pending" | "load_error";
  detectedSchemaVersion: number | null;
  mirrorLoadStatus: MirrorLoadStatus;
  mirrorSyncState: SettingsMirrorSyncState;
  nativeStateUncertain: boolean;
  isLoading: boolean;
  isSaving: boolean;
  isResettingUnsupported: boolean;
  hasUnsavedChanges: boolean;
  pendingEarlyOpCount: number;
  loadError: string | null;
  saveError: string | null;
  resetError: string | null;
}

export interface SettingsPersistenceControllerOptions {
  loadRaw: () => Promise<string | null>;
  saveRaw: (raw: string) => Promise<void>;
  /** Android ネイティブ時の初回描画用 localStorage ミラー。非 Android 等でミラー不要なら null。 */
  mirrorStorage: Storage | null;
  /**
   * Android ネイティブ (DOCUMENT_START_SCRIPT) が SharedPreferences 正本から直接注入した初期外観。
   * localStorage ミラーの欠損・破損・不一致時でも、正本確定前（pending / load_failed や
   * 外観以外の早期操作・元に戻す操作を含む）の初期表示状態でネイティブ側のテーマ・アクセント・背景を保持する。
   */
  initialNativeAppearance?: InitialNativeAppearanceSeed | null;
  onStateChange: (snapshot: SettingsPersistenceSnapshot) => void;
  formatError?: (error: unknown) => string;
  onMirrorWriteFailed?: (error: unknown) => void;
  onLoadComplete?: (info: {
    status: SettingsParseStatus | "load_error";
    detectedVersion: number | null;
    replayedOps: number;
    elapsedMs: number;
  }) => void;
  onSaveComplete?: (info: {
    ok: boolean;
    bytes: number;
    elapsedMs: number;
    error?: unknown;
  }) => void;
  now?: () => number;
}

export interface SettingsPersistenceController {
  getSnapshot(): SettingsPersistenceSnapshot;
  hydrate(): Promise<void>;
  retryLoad(): Promise<void>;
  mutate(op: SettingsMutationOp): Promise<void>;
  retrySave(): Promise<void>;
  revertToPersisted(): Promise<void>;
  resetUnsupportedVersionSettings(): Promise<void>;
  dispose(): void;
}

function defaultFormatError(error: unknown): string {
  if (error instanceof Error && error.message.length > 0) {
    return error.message;
  }
  return "不明なエラーが発生しました。";
}

function applyInitialNativeAppearance(
  base: VaunchSettings,
  seed: InitialNativeAppearanceSeed | null | undefined,
): VaunchSettings {
  const cloned = cloneSettings(base);
  if (!seed) {
    return cloned;
  }
  const theme: ThemePreference =
    seed.theme === "system" || seed.theme === "light" || seed.theme === "dark"
      ? seed.theme
      : "system";
  const accentColor =
    seed.accentColor !== null
      ? (normalizeStoredHexColor(seed.accentColor) ?? DEFAULT_ACCENT_COLOR)
      : DEFAULT_ACCENT_COLOR;
  const background = seed.background ? cloneBackgroundSettings(seed.background) : cloned.background;
  return {
    ...cloned,
    appearance: {
      ...cloned.appearance,
      theme,
      accentColor,
    },
    background,
  };
}

/**
 * 共通設定のハイドレーション・直列書き込み・競合制御・エラー復旧を担うコントローラ。
 *
 * 保証する不変条件:
 * 1. 初期ネイティブ読込完了前（hydrationPhase !== "ready"）は、ミラーの hit/miss に関わらず
 *    ネイティブ正本へ一切書き込まない。早期変更は操作単位（SettingsMutationOp）で保持し、
 *    正本読込完了後に正本へ順番に再適用してから必要時のみ書き込む。
 * 2. ネイティブ初期外観（initialNativeAppearance）が渡された場合、正本確定前は
 *    load_failed や外観以外の早期操作・元に戻す操作でも古い localStorage ミラーで
 *    テーマ・アクセントを上書きせず、明示的な外観変更のみを反映する。
 * 3. 正本読込に失敗した場合（load_failed）も既存正本を自動上書きしない（再読込で復旧）。
 * 4. 未知の未来スキーマ（unsupported_version）では表示上初期値へフォールバックしつつ
 *    元の永続化データを保護し、通常変更では上書きしない。明示的なリセット操作のみで初期化する。
 * 5. ネイティブ書き込みは単一ループで直列化し、進行中の変更や revertToPersisted によって
 *    古い保存完了が最新状態や復元状態を巻き戻さないよう世代番号（desiredRevision）で収束させる。
 * 6. ネイティブ保存成功後の localStorage ミラー更新失敗は mirrorSyncState="write_failed" として
 *    正本の保存失敗（saveError）と明確に分離する。
 */
export function createSettingsPersistenceController(
  options: SettingsPersistenceControllerOptions,
): SettingsPersistenceController {
  const {
    loadRaw,
    saveRaw,
    mirrorStorage,
    initialNativeAppearance = null,
    onStateChange,
    formatError = defaultFormatError,
    onMirrorWriteFailed,
    onLoadComplete,
    onSaveComplete,
    now = () => performance.now(),
  } = options;

  const mirrorInit =
    mirrorStorage !== null
      ? loadSettingsMirror(mirrorStorage)
      : {
          status: "storage_error" as MirrorLoadStatus,
          settings: createDefaultSettings(),
          detectedVersion: null,
        };

  let desiredSettings: VaunchSettings = applyInitialNativeAppearance(
    mirrorInit.settings,
    initialNativeAppearance,
  );
  let lastConfirmedSettings: VaunchSettings = applyInitialNativeAppearance(
    mirrorInit.settings,
    initialNativeAppearance,
  );
  let hydrationPhase: SettingsHydrationPhase = "pending";
  let nativeLoadStatus: SettingsParseStatus | "pending" | "load_error" = "pending";
  let detectedSchemaVersion: number | null = mirrorInit.detectedVersion;
  let mirrorSyncState: SettingsMirrorSyncState = mirrorStorage === null ? "unavailable" : "idle";

  let isLoading = false;
  let isSaving = false;
  let isResettingUnsupported = false;
  // SharedPreferences.commit() は false を返しても内部メモリ値が更新されている可能性があるため、
  // 一度でも書き込み失敗が起きた後は次の保存成功までネイティブ状態を不確定とみなす。
  let nativeStateUncertain = false;
  let loadError: string | null = null;
  let saveError: string | null = null;
  let resetError: string | null = null;

  let desiredRevision = 0;
  let pendingEarlyOps: SettingsMutationOp[] = [];
  let activeLoadPromise: Promise<void> | null = null;
  let activeWritePromise: Promise<void> | null = null;
  let activeResetPromise: Promise<void> | null = null;
  let disposed = false;

  function buildSnapshot(): SettingsPersistenceSnapshot {
    const hasUnsavedChanges =
      hydrationPhase === "ready"
        ? nativeStateUncertain || !areSettingsEquivalent(desiredSettings, lastConfirmedSettings)
        : hydrationPhase === "pending" || hydrationPhase === "load_failed"
          ? pendingEarlyOps.length > 0
          : false;

    return {
      settings: cloneSettings(desiredSettings),
      lastConfirmedSettings: cloneSettings(lastConfirmedSettings),
      hydrationPhase,
      nativeLoadStatus,
      detectedSchemaVersion,
      mirrorLoadStatus: mirrorInit.status,
      mirrorSyncState,
      nativeStateUncertain,
      isLoading,
      isSaving,
      isResettingUnsupported,
      hasUnsavedChanges,
      pendingEarlyOpCount: pendingEarlyOps.length,
      loadError,
      saveError,
      resetError,
    };
  }

  function emit(): void {
    if (disposed) {
      return;
    }
    onStateChange(buildSnapshot());
  }

  function syncMirror(confirmed: VaunchSettings): void {
    if (mirrorStorage === null) {
      mirrorSyncState = "unavailable";
      return;
    }
    const result = saveSettingsMirror(mirrorStorage, confirmed);
    if (result.ok) {
      mirrorSyncState = "synced";
    } else {
      mirrorSyncState = "write_failed";
      onMirrorWriteFailed?.(result.error);
    }
  }

  function ensureWriteLoop(): Promise<void> {
    if (disposed || hydrationPhase !== "ready") {
      return Promise.resolve();
    }
    if (activeWritePromise !== null) {
      return activeWritePromise;
    }

    const loopPromise = (async () => {
      try {
        while (!disposed && hydrationPhase === "ready") {
          if (
            !nativeStateUncertain &&
            areSettingsEquivalent(desiredSettings, lastConfirmedSettings)
          ) {
            saveError = null;
            break;
          }

          const targetRevision = desiredRevision;
          const targetSnapshot = cloneSettings(desiredSettings);
          const raw = serializeSettings(targetSnapshot);
          const bytes = new TextEncoder().encode(raw).length;

          isSaving = true;
          emit();

          const startedAt = now();
          try {
            await saveRaw(raw);
            const elapsedMs = Math.round(Math.max(0, now() - startedAt));
            if (disposed) {
              break;
            }

            // ネイティブ正本の書き込みが確定。
            // desiredSettings は決して巻き戻さず、lastConfirmedSettings のみを更新する。
            lastConfirmedSettings = targetSnapshot;
            nativeStateUncertain = false;
            syncMirror(targetSnapshot);
            onSaveComplete?.({ ok: true, bytes, elapsedMs });

            if (desiredRevision === targetRevision) {
              saveError = null;
            }
            // desiredRevision !== targetRevision（保存中に新規変更や復元が入った）の場合は
            // 次のループ反復で最新の desiredSettings をネイティブへ収束させる。
          } catch (error) {
            const elapsedMs = Math.round(Math.max(0, now() - startedAt));
            if (disposed) {
              break;
            }
            // commit() 失敗時もネイティブ側メモリが更新済みである可能性があるため不確定フラグを立てる
            nativeStateUncertain = true;
            onSaveComplete?.({ ok: false, bytes, elapsedMs, error });

            // 保存失敗したリビジョンより新しい変更または復元がすでに入っている場合、
            // 古いエラーで停止せず最新状態の収束へ進む（nativeStateUncertain=true により
            // desired === lastConfirmed でも明示的な書き戻しが行われる）。
            if (desiredRevision !== targetRevision) {
              continue;
            }

            saveError = formatError(error);
            break;
          }
        }
      } finally {
        isSaving = false;
        activeWritePromise = null;
        emit();
      }
    })();

    activeWritePromise = loopPromise;
    return loopPromise;
  }

  async function runHydrate(): Promise<void> {
    if (disposed) {
      return;
    }
    if (hydrationPhase === "ready" || hydrationPhase === "unsupported_version") {
      return;
    }
    if (activeLoadPromise !== null) {
      return activeLoadPromise;
    }

    const loadPromise = (async () => {
      isLoading = true;
      loadError = null;
      emit();

      const startedAt = now();
      try {
        const raw = await loadRaw();
        const elapsedMs = Math.round(Math.max(0, now() - startedAt));
        if (disposed) {
          return;
        }

        const parsed = parseAndMigrateSettings(raw);
        isLoading = false;
        nativeLoadStatus = parsed.status;
        detectedSchemaVersion = parsed.detectedVersion;

        if (parsed.status === "unsupported_version") {
          // 未来スキーマの元データを保護するため、早期変更は再適用・書き込みしない
          hydrationPhase = "unsupported_version";
          pendingEarlyOps = [];
          lastConfirmedSettings = createDefaultSettings();
          desiredSettings = createDefaultSettings();
          desiredRevision += 1;
          saveError = null;
          loadError = null;
          resetError = null;
          onLoadComplete?.({
            status: parsed.status,
            detectedVersion: parsed.detectedVersion,
            replayedOps: 0,
            elapsedMs,
          });
          emit();
          return;
        }

        hydrationPhase = "ready";
        lastConfirmedSettings = cloneSettings(parsed.settings);
        loadError = null;
        resetError = null;

        // 初期読込完了前に積まれたユーザー操作を、読み込んだネイティブ正本へ順番に再適用する
        const opsToReplay = pendingEarlyOps;
        pendingEarlyOps = [];
        let replayed = cloneSettings(lastConfirmedSettings);
        for (const op of opsToReplay) {
          replayed = op(replayed);
        }

        desiredSettings = replayed;
        desiredRevision += 1;

        // ミラーがすでに最新スキーマかつ正本と一致している場合は不要な localStorage 書き込みを省略し、
        // 古いミラー・旧スキーマ版・欠損・破損時のみ正本でミラーを同期する
        if (
          mirrorStorage !== null &&
          mirrorInit.status === "ok" &&
          mirrorInit.detectedVersion === SETTINGS_SCHEMA_VERSION &&
          areSettingsEquivalent(mirrorInit.settings, lastConfirmedSettings)
        ) {
          mirrorSyncState = "synced";
        } else {
          syncMirror(lastConfirmedSettings);
        }

        onLoadComplete?.({
          status: parsed.status,
          detectedVersion: parsed.detectedVersion,
          replayedOps: opsToReplay.length,
          elapsedMs,
        });
        emit();

        if (!areSettingsEquivalent(desiredSettings, lastConfirmedSettings)) {
          await ensureWriteLoop();
        }
      } catch (error) {
        const elapsedMs = Math.round(Math.max(0, now() - startedAt));
        if (disposed) {
          return;
        }
        isLoading = false;
        hydrationPhase = "load_failed";
        nativeLoadStatus = "load_error";
        loadError = formatError(error);
        onLoadComplete?.({
          status: "load_error",
          detectedVersion: detectedSchemaVersion,
          replayedOps: 0,
          elapsedMs,
        });
        emit();
      } finally {
        activeLoadPromise = null;
      }
    })();

    activeLoadPromise = loadPromise;
    return loadPromise;
  }

  async function mutate(op: SettingsMutationOp): Promise<void> {
    if (disposed) {
      return;
    }

    if (hydrationPhase === "unsupported_version") {
      // 未来スキーマ保護中は通常変更による自動上書きを行わない
      emit();
      return;
    }

    if (hydrationPhase === "pending" || hydrationPhase === "load_failed") {
      // ミラーが古くても正本へ再適用できるよう、操作関数をそのまま記録し
      // 正本確定前にはネイティブ書き込みを行わない
      pendingEarlyOps.push(op);
      desiredSettings = op(desiredSettings);
      desiredRevision += 1;
      emit();
      return;
    }

    const next = op(desiredSettings);
    if (areSettingsEquivalent(next, desiredSettings)) {
      return;
    }

    desiredSettings = next;
    desiredRevision += 1;
    saveError = null;
    emit();

    await ensureWriteLoop();
  }

  async function retrySave(): Promise<void> {
    if (disposed) {
      return;
    }
    if (hydrationPhase === "load_failed") {
      await runHydrate();
      return;
    }
    if (hydrationPhase !== "ready") {
      return;
    }
    saveError = null;
    emit();
    await ensureWriteLoop();
  }

  async function revertToPersisted(): Promise<void> {
    if (disposed) {
      return;
    }
    if (hydrationPhase === "unsupported_version") {
      return;
    }

    if (hydrationPhase === "pending" || hydrationPhase === "load_failed") {
      pendingEarlyOps = [];
      desiredSettings = cloneSettings(lastConfirmedSettings);
      desiredRevision += 1;
      saveError = null;
      emit();
      return;
    }

    const rollbackTarget = cloneSettings(lastConfirmedSettings);
    const hadInFlightWrite = activeWritePromise !== null;
    const differsFromDesired = !areSettingsEquivalent(desiredSettings, rollbackTarget);

    if (!differsFromDesired && !hadInFlightWrite && !nativeStateUncertain && saveError === null) {
      return;
    }

    // 進行中の保存完了や直前の commit() 失敗によるネイティブ内部メモリのズレを確実に解消するため、
    // desiredRevision を進めて必要に応じて lastConfirmedSettings の明示的な書き戻しを実行する。
    desiredSettings = rollbackTarget;
    desiredRevision += 1;
    saveError = null;
    emit();

    if (hadInFlightWrite || nativeStateUncertain) {
      await ensureWriteLoop();
    }
  }

  async function resetUnsupportedVersionSettings(): Promise<void> {
    if (disposed || hydrationPhase !== "unsupported_version") {
      return;
    }
    if (activeResetPromise !== null) {
      return activeResetPromise;
    }

    const resetPromise = (async () => {
      isResettingUnsupported = true;
      resetError = null;
      emit();

      const defaults = createDefaultSettings();
      const raw = serializeSettings(defaults);
      const bytes = new TextEncoder().encode(raw).length;
      const startedAt = now();

      try {
        await saveRaw(raw);
        const elapsedMs = Math.round(Math.max(0, now() - startedAt));
        if (disposed) {
          return;
        }
        hydrationPhase = "ready";
        nativeLoadStatus = "ok";
        detectedSchemaVersion = SETTINGS_SCHEMA_VERSION;
        lastConfirmedSettings = cloneSettings(defaults);
        desiredSettings = cloneSettings(defaults);
        desiredRevision += 1;
        pendingEarlyOps = [];
        nativeStateUncertain = false;
        saveError = null;
        loadError = null;
        resetError = null;
        syncMirror(lastConfirmedSettings);
        onSaveComplete?.({ ok: true, bytes, elapsedMs });
      } catch (error) {
        const elapsedMs = Math.round(Math.max(0, now() - startedAt));
        if (disposed) {
          return;
        }
        // リセット保存自体が失敗した場合は未来スキーマ保護状態を維持する
        resetError = formatError(error);
        onSaveComplete?.({ ok: false, bytes, elapsedMs, error });
      } finally {
        isResettingUnsupported = false;
        activeResetPromise = null;
        emit();
      }
    })();

    activeResetPromise = resetPromise;
    return resetPromise;
  }

  return {
    getSnapshot: buildSnapshot,
    hydrate: runHydrate,
    retryLoad: runHydrate,
    mutate,
    retrySave,
    revertToPersisted,
    resetUnsupportedVersionSettings,
    dispose: () => {
      disposed = true;
    },
  };
}
