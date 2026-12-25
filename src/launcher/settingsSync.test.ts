import { describe, expect, it, vi } from "vite-plus/test";
import {
  addFavorite,
  createDefaultAppearanceSettings,
  createDefaultBackgroundSettings,
  createDefaultHomeLaunchTarget,
  createDefaultSettings,
  DEFAULT_ACCENT_COLOR,
  moveFavorite,
  moveFavoriteByComponent,
  removeFavorite,
  resetAppearanceSettings,
  serializeSettings,
  setAccentColor,
  setClockLaunchTarget,
  setDateLaunchTarget,
  setFavoritesAlign,
  setHomeBackgroundMode,
  setHomeItemSize,
  setIconShape,
  setThemePreference,
  setWallpaperDisplaySettings,
  SETTINGS_MIRROR_STORAGE_KEY,
  SETTINGS_SCHEMA_VERSION,
  type VaunchSettings,
} from "./settings";
import {
  createSettingsPersistenceController,
  type SettingsPersistenceSnapshot,
} from "./settingsSync";

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (error: unknown) => void;
}

function createDeferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (error: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function createMockStorage(options?: {
  initial?: Record<string, string>;
  throwOnSet?: () => boolean;
}): { storage: Storage; data: Map<string, string>; setItemCalls: string[] } {
  const data = new Map<string, string>(Object.entries(options?.initial ?? {}));
  const setItemCalls: string[] = [];
  const storage: Storage = {
    get length() {
      return data.size;
    },
    clear() {
      data.clear();
    },
    getItem(key: string) {
      return data.has(key) ? data.get(key)! : null;
    },
    key(index: number) {
      return Array.from(data.keys())[index] ?? null;
    },
    removeItem(key: string) {
      data.delete(key);
    },
    setItem(key: string, value: string) {
      setItemCalls.push(value);
      if (options?.throwOnSet?.()) {
        throw new Error("QuotaExceededError");
      }
      data.set(key, value);
    },
  };
  return { storage, data, setItemCalls };
}

function makeSettings(
  favorites: string[],
  align: "top" | "center" | "bottom" = "bottom",
): VaunchSettings {
  return {
    schemaVersion: SETTINGS_SCHEMA_VERSION,
    home: {
      favorites: favorites.map((componentName) => ({ componentName, label: componentName })),
      favoritesAlign: align,
      clockLaunchTarget: createDefaultHomeLaunchTarget(),
      dateLaunchTarget: createDefaultHomeLaunchTarget(),
    },
    appearance: createDefaultAppearanceSettings(),
    background: createDefaultBackgroundSettings(),
  };
}

describe("SettingsPersistenceController concurrency, protection, and recovery", () => {
  it("bootstraps from stale mirror, does not write before native load, and replays early sequential mutations onto fresher native truth", async () => {
    // ミラーは古く [A] / bottom、ネイティブ正本はより新しく [A, B] / center
    const staleMirror = makeSettings(["com.a/.Main"], "bottom");
    const fresherNative = makeSettings(["com.a/.Main", "com.b/.Main"], "center");

    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });

    const loadDeferred = createDeferred<string | null>();
    const savedPayloads: string[] = [];
    const saveRaw = vi.fn(async (raw: string) => {
      savedPayloads.push(raw);
    });

    let latestSnapshot!: SettingsPersistenceSnapshot;
    const controller = createSettingsPersistenceController({
      loadRaw: () => loadDeferred.promise,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: (snap) => {
        latestSnapshot = snap;
      },
    });

    // 初回描画は古いミラーから即座に取得できる
    expect(controller.getSnapshot().settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.a/.Main",
    ]);
    expect(controller.getSnapshot().hydrationPhase).toBe("pending");

    const hydratePromise = controller.hydrate();

    // 初期ネイティブ読込完了前に連続して変更を行う（C 追加 → bottom 変更 → A 削除）
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.c/.Main", label: "com.c/.Main" }),
    );
    await controller.mutate((s) => setFavoritesAlign(s, "bottom"));
    await controller.mutate((s) => removeFavorite(s, "com.a/.Main"));

    // 正本確定前はネイティブ書き込みを一切行わない
    expect(saveRaw).not.toHaveBeenCalled();
    expect(latestSnapshot.pendingEarlyOpCount).toBe(3);

    // ネイティブ正本（[A, B] / center）が到着
    loadDeferred.resolve(serializeSettings(fresherNative));
    await hydratePromise;

    // 正本 [A, B]/center に 3 操作が順番に再適用され、[B, C]/bottom が保存される（B が失われない）
    expect(saveRaw).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(savedPayloads[0]) as VaunchSettings;
    expect(saved.home.favorites.map((f) => f.componentName)).toEqual([
      "com.b/.Main",
      "com.c/.Main",
    ]);
    expect(saved.home.favoritesAlign).toBe("bottom");

    // メモリ・確定正本・ミラーがすべて一致する
    expect(latestSnapshot.hydrationPhase).toBe("ready");
    expect(latestSnapshot.pendingEarlyOpCount).toBe(0);
    expect(latestSnapshot.hasUnsavedChanges).toBe(false);
    expect(latestSnapshot.settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.b/.Main",
      "com.c/.Main",
    ]);
    expect(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)).toBe(savedPayloads[0]);
  });

  it("refreshes stale mirror from native truth without unnecessary native write when no early mutations occurred", async () => {
    const staleMirror = makeSettings(["com.old/.Main"], "top");
    const nativeTruth = makeSettings(["com.new/.Main"], "bottom");
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });
    const saveRaw = vi.fn(async () => {});

    const controller = createSettingsPersistenceController({
      loadRaw: async () => serializeSettings(nativeTruth),
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();

    expect(saveRaw).not.toHaveBeenCalled();
    expect(controller.getSnapshot().settings).toEqual(nativeTruth);
    expect(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)).toBe(serializeSettings(nativeTruth));
  });

  it("does not overwrite native storage when initial native load fails, and replays pending ops after retryLoad succeeds", async () => {
    const nativeTruth = makeSettings(["com.existing/.Main"], "center");
    let shouldFailLoad = true;
    const savedPayloads: string[] = [];
    const saveRaw = vi.fn(async (raw: string) => {
      savedPayloads.push(raw);
    });
    const mockMirror = createMockStorage();

    const controller = createSettingsPersistenceController({
      loadRaw: async () => {
        if (shouldFailLoad) {
          throw new Error("IO_READ_ERROR");
        }
        return serializeSettings(nativeTruth);
      },
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();
    expect(controller.getSnapshot().hydrationPhase).toBe("load_failed");
    expect(controller.getSnapshot().loadError).toContain("IO_READ_ERROR");

    // 読込失敗中に変更しても既存正本を上書きしない
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.added/.Main", label: "Added" }),
    );
    expect(saveRaw).not.toHaveBeenCalled();
    expect(controller.getSnapshot().pendingEarlyOpCount).toBe(1);

    // 再読込が成功すると正本 [existing] に [added] が再適用されて保存される
    shouldFailLoad = false;
    await controller.retryLoad();

    expect(controller.getSnapshot().hydrationPhase).toBe("ready");
    expect(controller.getSnapshot().loadError).toBeNull();
    expect(saveRaw).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(savedPayloads[0]) as VaunchSettings;
    expect(saved.home.favorites.map((f) => f.componentName)).toEqual([
      "com.existing/.Main",
      "com.added/.Main",
    ]);
    expect(saved.home.favoritesAlign).toBe("center");
  });

  it("protects unknown future schemaVersion from normal edits and only initializes on explicit reset", async () => {
    const futureVersion = SETTINGS_SCHEMA_VERSION + 1;
    const futureRaw = JSON.stringify({
      schemaVersion: futureVersion,
      home: { favorites: [{ componentName: "com.v3/.Main" }], favoritesAlign: "top" },
      appearance: { theme: "dark" },
    });
    let nativeRaw = futureRaw;
    const saveRaw = vi.fn(async (raw: string) => {
      nativeRaw = raw;
    });
    const mockMirror = createMockStorage();

    const controller = createSettingsPersistenceController({
      loadRaw: async () => nativeRaw,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    const loadDeferred = createDeferred<string | null>();
    const protectedController = createSettingsPersistenceController({
      loadRaw: () => loadDeferred.promise,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    // 初期読込前の変更があっても、未来スキーマ検知時は上書きしない
    const hydratePromise = protectedController.hydrate();
    await protectedController.mutate((s) =>
      addFavorite(s, { componentName: "com.early/.Main", label: "Early" }),
    );
    loadDeferred.resolve(futureRaw);
    await hydratePromise;

    const snap = protectedController.getSnapshot();
    expect(snap.hydrationPhase).toBe("unsupported_version");
    expect(snap.detectedSchemaVersion).toBe(futureVersion);
    expect(snap.settings).toEqual(createDefaultSettings());
    expect(saveRaw).not.toHaveBeenCalled();
    expect(nativeRaw).toBe(futureRaw);

    // 通常の変更（お気に入り・外観・外観リセット）を試みても未来スキーマデータを自動上書きしない
    await protectedController.mutate((s) => setFavoritesAlign(s, "top"));
    await protectedController.mutate((s) => setThemePreference(s, "dark"));
    await protectedController.mutate((s) => resetAppearanceSettings(s));
    await protectedController.mutate((s) =>
      addFavorite(s, { componentName: "com.normal/.Main", label: "Normal" }),
    );
    expect(saveRaw).not.toHaveBeenCalled();
    expect(nativeRaw).toBe(futureRaw);
    expect(protectedController.getSnapshot().hydrationPhase).toBe("unsupported_version");

    // 明示的なリセットを実行した場合のみ初期値で上書きして ready へ復帰する
    await protectedController.resetUnsupportedVersionSettings();
    expect(saveRaw).toHaveBeenCalledTimes(1);
    expect(JSON.parse(nativeRaw)).toEqual(createDefaultSettings());
    expect(protectedController.getSnapshot().hydrationPhase).toBe("ready");
    expect(protectedController.getSnapshot().detectedSchemaVersion).toBe(SETTINGS_SCHEMA_VERSION);

    // リセット後は通常の保存が可能になる
    await protectedController.mutate((s) =>
      addFavorite(s, { componentName: "com.after/.Main", label: "After Reset" }),
    );
    expect(saveRaw).toHaveBeenCalledTimes(2);
    expect(
      JSON.parse(nativeRaw).home.favorites.map((f: { componentName: string }) => f.componentName),
    ).toEqual(["com.after/.Main"]);

    controller.dispose();
  });

  it("keeps unsupported_version protection if explicit reset write fails", async () => {
    const futureRaw = JSON.stringify({
      schemaVersion: SETTINGS_SCHEMA_VERSION + 2,
      home: { favorites: [] },
    });
    const saveRaw = vi.fn(async () => {
      throw new Error("DISK_FULL");
    });

    const controller = createSettingsPersistenceController({
      loadRaw: async () => futureRaw,
      saveRaw,
      mirrorStorage: null,
      onStateChange: () => {},
    });

    await controller.hydrate();
    expect(controller.getSnapshot().hydrationPhase).toBe("unsupported_version");

    await controller.resetUnsupportedVersionSettings();
    expect(controller.getSnapshot().hydrationPhase).toBe("unsupported_version");
    expect(controller.getSnapshot().resetError).toContain("DISK_FULL");
  });

  it("coalesces rapid edits into single-flight writes without stale completion rolling back newer state", async () => {
    let nativeRaw = serializeSettings(makeSettings(["com.a/.Main", "com.b/.Main", "com.c/.Main"]));
    const saveDeferreds: Deferred<void>[] = [];
    const writtenSnapshots: string[] = [];

    const controller = createSettingsPersistenceController({
      loadRaw: async () => nativeRaw,
      saveRaw: async (raw) => {
        writtenSnapshots.push(raw);
        const d = createDeferred<void>();
        saveDeferreds.push(d);
        await d.promise;
        nativeRaw = raw;
      },
      mirrorStorage: createMockStorage().storage,
      onStateChange: () => {},
    });

    await controller.hydrate();

    // 1 回目の変更が保存進行中に、さらに 2 回連続変更する
    const p1 = controller.mutate((s) => moveFavorite(s, 2, "up")); // [A, C, B]
    const p2 = controller.mutate((s) => moveFavorite(s, 1, "up")); // [C, A, B]
    const p3 = controller.mutate((s) => setFavoritesAlign(s, "top")); // [C, A, B] + top

    // 並列書き込みは起きず 1 件目のみ進行中
    expect(writtenSnapshots).toHaveLength(1);
    expect(
      (JSON.parse(writtenSnapshots[0]) as VaunchSettings).home.favorites.map(
        (f) => f.componentName,
      ),
    ).toEqual(["com.a/.Main", "com.c/.Main", "com.b/.Main"]);

    // 1 件目が完了しても最新メモリ状態 [C, A, B] + top が巻き戻らない
    saveDeferreds[0].resolve();
    await Promise.resolve();
    await Promise.resolve();

    expect(controller.getSnapshot().settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.c/.Main",
      "com.a/.Main",
      "com.b/.Main",
    ]);
    expect(controller.getSnapshot().settings.home.favoritesAlign).toBe("top");

    // 2 回目の書き込みで最新状態が集約保存される
    expect(writtenSnapshots).toHaveLength(2);
    saveDeferreds[1].resolve();
    await Promise.all([p1, p2, p3]);

    expect(JSON.parse(nativeRaw)).toEqual(controller.getSnapshot().settings);
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(false);
  });

  it("converges native, mirror, and memory when revertToPersisted is called during an in-flight save (both when in-flight succeeds and when it fails)", async () => {
    // ケース 1: 進行中の保存 S1 が最終的に成功した場合 → 自動的に S0 へ書き戻して整合
    const initialS0 = makeSettings(["com.a/.Main"], "bottom");
    let nativeRaw = serializeSettings(initialS0);
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: nativeRaw },
    });
    const saveDeferreds: Deferred<void>[] = [];
    const written: string[] = [];

    const controller = createSettingsPersistenceController({
      loadRaw: async () => nativeRaw,
      saveRaw: async (raw) => {
        written.push(raw);
        const d = createDeferred<void>();
        saveDeferreds.push(d);
        await d.promise;
        nativeRaw = raw;
      },
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();

    const mutatePromise = controller.mutate((s) =>
      addFavorite(s, { componentName: "com.b/.Main", label: "B" }),
    );
    expect(written).toHaveLength(1);

    // S1 の保存完了前に「元に戻す」を実行
    const revertPromise = controller.revertToPersisted();
    expect(controller.getSnapshot().settings).toEqual(initialS0);

    // 先行保存 S1 が成功してしまってもメモリは S0 のまま維持され、直後に S0 書き戻しが走る
    saveDeferreds[0].resolve();
    await Promise.resolve();
    await Promise.resolve();
    expect(controller.getSnapshot().settings).toEqual(initialS0);
    expect(written).toHaveLength(2);
    expect(JSON.parse(written[1])).toEqual(initialS0);

    saveDeferreds[1].resolve();
    await Promise.all([mutatePromise, revertPromise]);

    expect(JSON.parse(nativeRaw)).toEqual(initialS0);
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(initialS0);
    expect(controller.getSnapshot().settings).toEqual(initialS0);
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(false);

    // ケース 2: 進行中の保存 S1 が commit() 失敗（内部メモリのみ S1 へ汚染）した場合
    // → nativeStateUncertain により明示的な S0 書き戻しが実行され、正本メモリ・ディスク・ミラー・JS が S0 へ収束する
    let dirtyMemoryRaw = serializeSettings(initialS0);
    let diskRaw = serializeSettings(initialS0);
    const dFail = createDeferred<void>();
    const writtenCase2: string[] = [];
    let callCount = 0;
    const failSaveRaw = vi.fn(async (raw: string) => {
      callCount += 1;
      writtenCase2.push(raw);
      if (callCount === 1) {
        // SharedPreferences.commit() 失敗時と同様に内部メモリだけ S1 へ変更された後に失敗する
        dirtyMemoryRaw = raw;
        await dFail.promise;
        return;
      }
      dirtyMemoryRaw = raw;
      diskRaw = raw;
    });
    const mockMirror2 = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(initialS0) },
    });
    const controller2 = createSettingsPersistenceController({
      loadRaw: async () => dirtyMemoryRaw,
      saveRaw: failSaveRaw,
      mirrorStorage: mockMirror2.storage,
      onStateChange: () => {},
    });
    await controller2.hydrate();

    const m2 = controller2.mutate((s) => setFavoritesAlign(s, "top"));
    const r2 = controller2.revertToPersisted();
    dFail.reject(new Error("WRITE_FAIL"));
    await Promise.all([m2, r2]);

    expect(failSaveRaw).toHaveBeenCalledTimes(2);
    expect(JSON.parse(writtenCase2[1])).toEqual(initialS0);
    expect(JSON.parse(dirtyMemoryRaw)).toEqual(initialS0);
    expect(JSON.parse(diskRaw)).toEqual(initialS0);
    expect(JSON.parse(mockMirror2.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(initialS0);
    expect(controller2.getSnapshot().settings).toEqual(initialS0);
    expect(controller2.getSnapshot().nativeStateUncertain).toBe(false);
    expect(controller2.getSnapshot().saveError).toBeNull();
    expect(controller2.getSnapshot().hasUnsavedChanges).toBe(false);
  });

  it("keeps optimistic state on save failure, avoids updating mirror, and recovers via retrySave", async () => {
    const initialS0 = makeSettings([], "bottom");
    let nativeRaw = serializeSettings(initialS0);
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: nativeRaw },
    });
    let shouldFailSave = true;

    const controller = createSettingsPersistenceController({
      loadRaw: async () => nativeRaw,
      saveRaw: async (raw) => {
        if (shouldFailSave) {
          throw new Error("SETTINGS_WRITE_FAILED");
        }
        nativeRaw = raw;
      },
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.retry/.Main", label: "RetryApp" }),
    );

    // 楽観的表示は維持、正本失敗エラーあり、ミラーは未保存値で上書きしない
    const failedSnap = controller.getSnapshot();
    expect(failedSnap.settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.retry/.Main",
    ]);
    expect(failedSnap.saveError).toContain("SETTINGS_WRITE_FAILED");
    expect(failedSnap.hasUnsavedChanges).toBe(true);
    expect(failedSnap.nativeStateUncertain).toBe(true);
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(initialS0);

    // 再試行が成功すれば正本・ミラー・メモリすべて更新されエラー解消
    shouldFailSave = false;
    await controller.retrySave();

    const recoveredSnap = controller.getSnapshot();
    expect(recoveredSnap.saveError).toBeNull();
    expect(recoveredSnap.hasUnsavedChanges).toBe(false);
    expect(recoveredSnap.nativeStateUncertain).toBe(false);
    expect(
      JSON.parse(nativeRaw).home.favorites.map((f: { componentName: string }) => f.componentName),
    ).toEqual(["com.retry/.Main"]);
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(
      recoveredSnap.settings,
    );
  });

  it("distinguishes mirror update failure after native save success from primary save failure", async () => {
    let nativeRaw = serializeSettings(createDefaultSettings());
    let failMirrorWrite = false;
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: nativeRaw },
      throwOnSet: () => failMirrorWrite,
    });
    const onMirrorWriteFailed = vi.fn();

    const controller = createSettingsPersistenceController({
      loadRaw: async () => nativeRaw,
      saveRaw: async (raw) => {
        nativeRaw = raw;
      },
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
      onMirrorWriteFailed,
    });

    await controller.hydrate();

    // ネイティブ保存は成功するが localStorage ミラー更新だけ失敗する状況
    failMirrorWrite = true;
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.saved/.Main", label: "SavedApp" }),
    );

    const snap = controller.getSnapshot();
    // 正本保存は成功扱い（saveError=null, hasUnsavedChanges=false, lastConfirmedSettings更新済み）
    expect(snap.saveError).toBeNull();
    expect(snap.hasUnsavedChanges).toBe(false);
    expect(snap.lastConfirmedSettings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.saved/.Main",
    ]);
    expect(
      JSON.parse(nativeRaw).home.favorites.map((f: { componentName: string }) => f.componentName),
    ).toEqual(["com.saved/.Main"]);
    // ミラー更新失敗は別ステータスとして記録される
    expect(snap.mirrorSyncState).toBe("write_failed");
    expect(onMirrorWriteFailed).toHaveBeenCalledTimes(1);
  });

  it("handles retrySave racing with concurrent new edits and revertToPersisted without rollback", async () => {
    const initialS0 = makeSettings(["com.a/.Main"], "bottom");
    let nativeRaw = serializeSettings(initialS0);
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: nativeRaw },
    });

    let failFirst = true;
    const retryDeferreds: Deferred<void>[] = [];
    const written: string[] = [];

    const controller = createSettingsPersistenceController({
      loadRaw: async () => nativeRaw,
      saveRaw: async (raw) => {
        written.push(raw);
        if (failFirst) {
          failFirst = false;
          throw new Error("TRANSIENT_IO_ERROR");
        }
        const d = createDeferred<void>();
        retryDeferreds.push(d);
        await d.promise;
        nativeRaw = raw;
      },
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();

    // S1 保存失敗
    await controller.mutate((s) => addFavorite(s, { componentName: "com.b/.Main", label: "B" }));
    expect(controller.getSnapshot().saveError).toContain("TRANSIENT_IO_ERROR");

    // retrySave を開始した直後に、さらに S2（C 追加）を変更する
    const retryPromise = controller.retrySave();
    const editPromise = controller.mutate((s) =>
      addFavorite(s, { componentName: "com.c/.Main", label: "C" }),
    );

    // retrySave で走った S1 の書き込みが失敗しても古いエラーで止まらず S2 の保存へ進む
    expect(retryDeferreds).toHaveLength(1);
    retryDeferreds[0].reject(new Error("STALE_RETRY_FAILURE"));
    await Promise.resolve();
    await Promise.resolve();

    expect(retryDeferreds).toHaveLength(2);
    expect(
      (JSON.parse(written[written.length - 1]) as VaunchSettings).home.favorites.map(
        (f) => f.componentName,
      ),
    ).toEqual(["com.a/.Main", "com.b/.Main", "com.c/.Main"]);

    retryDeferreds[1].resolve();
    await Promise.all([retryPromise, editPromise]);

    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(false);
    expect(JSON.parse(nativeRaw)).toEqual(controller.getSnapshot().settings);
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(
      controller.getSnapshot().settings,
    );
  });

  it("replays componentName-based reorder accurately when stale mirror and native truth differ in order and count", async () => {
    // ケース 1: ミラー [A, B, C] (3件) に対し、正本は [X, C, A, B, Y] (5件・順序も異なる)
    const staleMirror = makeSettings(["com.a/.Main", "com.b/.Main", "com.c/.Main"], "bottom");
    const nativeTruth = makeSettings(
      ["com.x/.Main", "com.c/.Main", "com.a/.Main", "com.b/.Main", "com.y/.Main"],
      "bottom",
    );
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });
    const loadDeferred = createDeferred<string | null>();
    const saved: string[] = [];

    const controller = createSettingsPersistenceController({
      loadRaw: () => loadDeferred.promise,
      saveRaw: async (raw) => {
        saved.push(raw);
      },
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    const hydratePromise = controller.hydrate();

    // 初期読込完了前に B（ミラー上は index 1）を上へ移動する
    await controller.mutate((s) => moveFavoriteByComponent(s, "com.b/.Main", "up"));
    expect(saved).toHaveLength(0);

    loadDeferred.resolve(serializeSettings(nativeTruth));
    await hydratePromise;

    // 正本上で B（index 3）が A（index 2）と入れ替わる（古い index=1 の C が誤移動しない）
    expect(saved).toHaveLength(1);
    expect(
      (JSON.parse(saved[0]) as VaunchSettings).home.favorites.map((f) => f.componentName),
    ).toEqual(["com.x/.Main", "com.c/.Main", "com.b/.Main", "com.a/.Main", "com.y/.Main"]);

    // ケース 2: ミラーに存在したが正本では既に削除済みの項目・既に先頭にある項目の移動は安全に no-op（書き込みなし）
    const staleMirror2 = makeSettings(["com.a/.Main", "com.gone/.Main", "com.b/.Main"], "bottom");
    const nativeTruth2 = makeSettings(["com.b/.Main", "com.a/.Main"], "bottom");
    const loadDeferred2 = createDeferred<string | null>();
    const saveRaw2 = vi.fn(async () => {});

    const controller2 = createSettingsPersistenceController({
      loadRaw: () => loadDeferred2.promise,
      saveRaw: saveRaw2,
      mirrorStorage: createMockStorage({
        initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror2) },
      }).storage,
      onStateChange: () => {},
    });

    const hydratePromise2 = controller2.hydrate();
    await controller2.mutate((s) => moveFavoriteByComponent(s, "com.gone/.Main", "up"));
    await controller2.mutate((s) => moveFavoriteByComponent(s, "com.b/.Main", "up"));
    loadDeferred2.resolve(serializeSettings(nativeTruth2));
    await hydratePromise2;

    expect(saveRaw2).not.toHaveBeenCalled();
    expect(controller2.getSnapshot().settings.home.favorites.map((f) => f.componentName)).toEqual([
      "com.b/.Main",
      "com.a/.Main",
    ]);
  });

  it("explicitly rewrites native backend after commit() failure dirties in-memory SharedPreferences, including failed revert retry and concurrent edits", async () => {
    // SharedPreferencesImpl.commit() が false を返しても内部メモリ値だけ更新される挙動を模擬
    const initialS0 = makeSettings(["com.a/.Main"], "bottom");
    let memoryRaw = serializeSettings(initialS0);
    let diskRaw = serializeSettings(initialS0);
    let failNextWrites = 0;

    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: memoryRaw },
    });

    const saveRaw = vi.fn(async (raw: string) => {
      // Android SharedPreferences と同様に、commit 失敗時でも内部メモリは更新される
      memoryRaw = raw;
      if (failNextWrites > 0) {
        failNextWrites -= 1;
        throw new Error("SETTINGS_WRITE_FAILED");
      }
      diskRaw = raw;
    });

    const controller = createSettingsPersistenceController({
      loadRaw: async () => memoryRaw,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();

    // 1. S1 の保存失敗（memoryRaw が S1 へ汚染されるが diskRaw は S0）
    failNextWrites = 1;
    await controller.mutate((s) => addFavorite(s, { componentName: "com.b/.Main", label: "B" }));
    expect(JSON.parse(memoryRaw).home.favorites).toHaveLength(2);
    expect(JSON.parse(diskRaw)).toEqual(initialS0);
    expect(controller.getSnapshot().nativeStateUncertain).toBe(true);
    expect(controller.getSnapshot().saveError).toContain("SETTINGS_WRITE_FAILED");

    // 2. 進行中書き込みが無い状態で revertToPersisted() → 復元書き込み自体も失敗させる
    failNextWrites = 1;
    await controller.revertToPersisted();
    // 復元保存が失敗したのでエラーを保持し、再試行可能な状態を維持する
    expect(controller.getSnapshot().settings).toEqual(initialS0);
    expect(controller.getSnapshot().saveError).toContain("SETTINGS_WRITE_FAILED");
    expect(controller.getSnapshot().nativeStateUncertain).toBe(true);
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(true);

    // 3. retrySave() で S0 を明示的に再書き込み → 正本メモリ・ディスク・ミラー・JS すべて S0 へ収束
    await controller.retrySave();
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().nativeStateUncertain).toBe(false);
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(false);
    expect(JSON.parse(memoryRaw)).toEqual(initialS0);
    expect(JSON.parse(diskRaw)).toEqual(initialS0);
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(initialS0);

    // 4. 保存失敗後に revert ではなく手動で元の値（S0）へ戻した場合も明示的に再書き込みして汚染を解消する
    failNextWrites = 1;
    await controller.mutate((s) => setFavoritesAlign(s, "top"));
    expect((JSON.parse(memoryRaw) as VaunchSettings).home.favoritesAlign).toBe("top");
    expect(controller.getSnapshot().nativeStateUncertain).toBe(true);

    await controller.mutate((s) => setFavoritesAlign(s, "bottom"));
    expect(controller.getSnapshot().nativeStateUncertain).toBe(false);
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(JSON.parse(memoryRaw)).toEqual(initialS0);
    expect(JSON.parse(diskRaw)).toEqual(initialS0);

    // 5. 復元書き込み進行中に連続変更（S2 → S3）が競合しても最終状態 S3 へ収束する
    failNextWrites = 1;
    await controller.mutate((s) => addFavorite(s, { componentName: "com.temp/.Main", label: "T" }));
    expect(controller.getSnapshot().nativeStateUncertain).toBe(true);

    const revertDeferred = createDeferred<void>();
    const finalDeferred = createDeferred<void>();
    let interceptStage = 0;
    const racingController = createSettingsPersistenceController({
      loadRaw: async () => memoryRaw,
      saveRaw: async (raw) => {
        memoryRaw = raw;
        if (interceptStage === 0) {
          interceptStage = 1;
          throw new Error("INITIAL_COMMIT_FAIL");
        }
        if (interceptStage === 1) {
          interceptStage = 2;
          await revertDeferred.promise;
          diskRaw = raw;
          return;
        }
        await finalDeferred.promise;
        diskRaw = raw;
      },
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    // racingController を S0 で初期化
    memoryRaw = serializeSettings(initialS0);
    diskRaw = serializeSettings(initialS0);
    await racingController.hydrate();

    // 失敗で nativeStateUncertain=true になる
    await racingController.mutate((s) =>
      addFavorite(s, { componentName: "com.fail/.Main", label: "Fail" }),
    );
    expect(racingController.getSnapshot().nativeStateUncertain).toBe(true);

    // 復元書き込みを開始し、その完了前に連続変更（C 追加 + center 変更）を投入
    const revertP = racingController.revertToPersisted();
    const edit1P = racingController.mutate((s) =>
      addFavorite(s, { componentName: "com.c/.Main", label: "com.c/.Main" }),
    );
    const edit2P = racingController.mutate((s) => setFavoritesAlign(s, "center"));

    revertDeferred.resolve();
    await Promise.resolve();
    await Promise.resolve();
    finalDeferred.resolve();
    await Promise.all([revertP, edit1P, edit2P]);

    const expectedFinal = makeSettings(["com.a/.Main", "com.c/.Main"], "center");
    expect(racingController.getSnapshot().settings).toEqual(expectedFinal);
    expect(racingController.getSnapshot().nativeStateUncertain).toBe(false);
    expect(racingController.getSnapshot().saveError).toBeNull();
    expect(JSON.parse(memoryRaw)).toEqual(expectedFinal);
    expect(JSON.parse(diskRaw)).toEqual(expectedFinal);
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(expectedFinal);
  });

  it("handles load failure edge cases: edits during load_failed replayed onto different native truth, discard before retryLoad, and future schema discarding pending ops", async () => {
    // ケース A: 古いミラー [A, B]/bottom で起動 → 読込失敗 → 失敗中に編集（C 追加 + B 上移動）
    // → 再読込でミラーと異なる正本 [X, A, B]/top を取得 → 正本へ順序通り再適用される
    const staleMirror = makeSettings(["com.a/.Main", "com.b/.Main"], "bottom");
    const differentNative = makeSettings(["com.x/.Main", "com.a/.Main", "com.b/.Main"], "top");
    const mockMirrorA = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });
    let failLoadA = true;
    const savedA: string[] = [];

    const controllerA = createSettingsPersistenceController({
      loadRaw: async () => {
        if (failLoadA) {
          throw new Error("NATIVE_READ_FAIL");
        }
        return serializeSettings(differentNative);
      },
      saveRaw: async (raw) => {
        savedA.push(raw);
      },
      mirrorStorage: mockMirrorA.storage,
      onStateChange: () => {},
    });

    await controllerA.hydrate();
    expect(controllerA.getSnapshot().hydrationPhase).toBe("load_failed");

    await controllerA.mutate((s) => addFavorite(s, { componentName: "com.c/.Main", label: "C" }));
    await controllerA.mutate((s) => moveFavoriteByComponent(s, "com.b/.Main", "up"));
    expect(savedA).toHaveLength(0);
    expect(controllerA.getSnapshot().pendingEarlyOpCount).toBe(2);

    failLoadA = false;
    await controllerA.retryLoad();

    expect(controllerA.getSnapshot().hydrationPhase).toBe("ready");
    expect(savedA).toHaveLength(1);
    const savedObjA = JSON.parse(savedA[0]) as VaunchSettings;
    expect(savedObjA.home.favorites.map((f) => f.componentName)).toEqual([
      "com.x/.Main",
      "com.b/.Main",
      "com.a/.Main",
      "com.c/.Main",
    ]);
    expect(savedObjA.home.favoritesAlign).toBe("top");

    // ケース B: 読込失敗中に編集 → revertToPersisted（変更破棄）→ 再読込成功
    // → 破棄した編集は再適用されず、正本をそのまま反映（ネイティブ書き込み 0 回）
    const nativeB = makeSettings(["com.n1/.Main", "com.n2/.Main"], "center");
    let failLoadB = true;
    const saveRawB = vi.fn(async () => {});
    const mockMirrorB = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });

    const controllerB = createSettingsPersistenceController({
      loadRaw: async () => {
        if (failLoadB) {
          throw new Error("NATIVE_READ_FAIL");
        }
        return serializeSettings(nativeB);
      },
      saveRaw: saveRawB,
      mirrorStorage: mockMirrorB.storage,
      onStateChange: () => {},
    });

    await controllerB.hydrate();
    await controllerB.mutate((s) =>
      addFavorite(s, { componentName: "com.discarded/.Main", label: "Discarded" }),
    );
    expect(controllerB.getSnapshot().pendingEarlyOpCount).toBe(1);

    await controllerB.revertToPersisted();
    expect(controllerB.getSnapshot().pendingEarlyOpCount).toBe(0);
    expect(saveRawB).not.toHaveBeenCalled();

    failLoadB = false;
    await controllerB.retryLoad();

    expect(saveRawB).not.toHaveBeenCalled();
    expect(controllerB.getSnapshot().hydrationPhase).toBe("ready");
    expect(controllerB.getSnapshot().settings).toEqual(nativeB);
    expect(JSON.parse(mockMirrorB.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(nativeB);

    // ケース C: 読込失敗中に早期編集を積んだ後、再読込で未来スキーマ (v3) を検出
    // → 早期操作はすべて破棄され、未来スキーマデータは一切上書きされない
    const futureVersionC = SETTINGS_SCHEMA_VERSION + 1;
    const futureRawC = JSON.stringify({
      schemaVersion: futureVersionC,
      home: { favorites: [{ componentName: "com.v3/.Main" }], favoritesAlign: "top" },
    });
    let failLoadC = true;
    const saveRawC = vi.fn(async () => {});
    const mockMirrorC = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });

    const controllerC = createSettingsPersistenceController({
      loadRaw: async () => {
        if (failLoadC) {
          throw new Error("NATIVE_READ_FAIL");
        }
        return futureRawC;
      },
      saveRaw: saveRawC,
      mirrorStorage: mockMirrorC.storage,
      onStateChange: () => {},
    });

    await controllerC.hydrate();
    await controllerC.mutate((s) =>
      addFavorite(s, { componentName: "com.early/.Main", label: "Early" }),
    );
    await controllerC.mutate((s) => setFavoritesAlign(s, "top"));
    expect(controllerC.getSnapshot().pendingEarlyOpCount).toBe(2);

    failLoadC = false;
    await controllerC.retryLoad();

    expect(saveRawC).not.toHaveBeenCalled();
    expect(controllerC.getSnapshot().hydrationPhase).toBe("unsupported_version");
    expect(controllerC.getSnapshot().detectedSchemaVersion).toBe(futureVersionC);
    expect(controllerC.getSnapshot().pendingEarlyOpCount).toBe(0);
    expect(controllerC.getSnapshot().settings).toEqual(createDefaultSettings());
  });

  it("migrates v1 native/mirror settings to v2 without unnecessary native writes and reverts failed appearance saves", async () => {
    const v1Raw = JSON.stringify({
      schemaVersion: 1,
      home: {
        favorites: [{ componentName: "com.fav/.Main", label: "Fav" }],
        favoritesAlign: "center",
      },
    });
    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: v1Raw },
    });

    let failSave = false;
    let persistedRaw = v1Raw;
    const saveRaw = vi.fn(async (raw: string) => {
      if (failSave) {
        throw new Error("DISK_WRITE_FAILED");
      }
      persistedRaw = raw;
    });

    const controller = createSettingsPersistenceController({
      loadRaw: async () => persistedRaw,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();
    // 読込だけで不要なネイティブ書き込みはせず、ミラーは最新 v2 へ更新される
    expect(saveRaw).not.toHaveBeenCalled();
    expect(controller.getSnapshot().detectedSchemaVersion).toBe(1);
    expect(controller.getSnapshot().settings.schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
    expect(controller.getSnapshot().settings.home.favoritesAlign).toBe("center");
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!).schemaVersion).toBe(
      SETTINGS_SCHEMA_VERSION,
    );

    // 外観変更が保存失敗した場合、画面上は変更を保持しつつ revertToPersisted で確実に元へ戻せる
    failSave = true;
    await controller.mutate((s) => setThemePreference(s, "dark"));
    await controller.mutate((s) => setAccentColor(s, "#3B82F6"));
    await controller.mutate((s) => setIconShape(s, "circle"));
    expect(controller.getSnapshot().saveError).toContain("DISK_WRITE_FAILED");
    expect(controller.getSnapshot().settings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#3B82F6");
    expect(controller.getSnapshot().settings.appearance.iconShape).toBe("circle");

    failSave = false;
    await controller.revertToPersisted();
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().settings.appearance).toEqual(createDefaultAppearanceSettings());
    expect(controller.getSnapshot().settings.home.favoritesAlign).toBe("center");
    expect(JSON.parse(persistedRaw).schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
  });

  it("preserves initialNativeAppearance across load_failed and unrelated early ops when localStorage mirror disagrees, then replays onto native truth on retryLoad", async () => {
    const staleMirror: VaunchSettings = {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites: [{ componentName: "com.old/.Main", label: "Old" }],
        favoritesAlign: "top",
        clockLaunchTarget: createDefaultHomeLaunchTarget(),
        dateLaunchTarget: createDefaultHomeLaunchTarget(),
      },
      appearance: {
        theme: "light",
        homeItemSize: "small",
        drawerItemSize: "large",
        iconShape: "circle",
        accentColor: "#E11D48",
      },
      background: createDefaultBackgroundSettings(),
    };
    const nativeTruth: VaunchSettings = {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites: [{ componentName: "com.native/.Main", label: "Native" }],
        favoritesAlign: "center",
        clockLaunchTarget: createDefaultHomeLaunchTarget(),
        dateLaunchTarget: createDefaultHomeLaunchTarget(),
      },
      appearance: {
        theme: "dark",
        homeItemSize: "large",
        drawerItemSize: "small",
        iconShape: "rounded",
        accentColor: "#3B82F6",
      },
      background: {
        mode: "wallpaper",
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 40,
      },
    };

    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });

    let failLoad = true;
    const savedPayloads: string[] = [];
    const saveRaw = vi.fn(async (raw: string) => {
      savedPayloads.push(raw);
    });

    const controller = createSettingsPersistenceController({
      loadRaw: async () => {
        if (failLoad) {
          throw new Error("NATIVE_READ_FAILED");
        }
        return serializeSettings(nativeTruth);
      },
      saveRaw,
      mirrorStorage: mockMirror.storage,
      initialNativeAppearance: {
        theme: "dark",
        accentColor: "#3B82F6",
        background: {
          mode: "wallpaper",
          wallpaperTextColor: "black",
          wallpaperOverlayMode: "manual",
          wallpaperOverlayOpacity: 40,
        },
      },
      onStateChange: () => {},
    });

    // 初期表示状態は古いミラーの light/#E11D48/solid ではなくネイティブ初期外観・背景を保持する
    expect(controller.getSnapshot().hydrationPhase).toBe("pending");
    expect(controller.getSnapshot().settings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#3B82F6");
    expect(controller.getSnapshot().settings.background).toEqual(nativeTruth.background);
    expect(controller.getSnapshot().lastConfirmedSettings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().lastConfirmedSettings.appearance.accentColor).toBe("#3B82F6");
    expect(controller.getSnapshot().lastConfirmedSettings.background).toEqual(
      nativeTruth.background,
    );

    // ハイドレーション失敗（load_failed）後も古いミラーで上書きされない
    await controller.hydrate();
    expect(controller.getSnapshot().hydrationPhase).toBe("load_failed");
    expect(controller.getSnapshot().settings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#3B82F6");
    expect(controller.getSnapshot().settings.background).toEqual(nativeTruth.background);
    expect(saveRaw).not.toHaveBeenCalled();

    // 外観テーマ・アクセント・背景と無関係な早期操作でもネイティブ初期状態が古いミラーへ巻き戻らない
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.early/.Main", label: "Early" }),
    );
    await controller.mutate((s) => setFavoritesAlign(s, "bottom"));
    await controller.mutate((s) => setHomeItemSize(s, "medium"));

    expect(saveRaw).not.toHaveBeenCalled();
    expect(controller.getSnapshot().pendingEarlyOpCount).toBe(3);
    expect(controller.getSnapshot().settings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#3B82F6");
    expect(controller.getSnapshot().settings.appearance.homeItemSize).toBe("medium");
    expect(controller.getSnapshot().settings.background).toEqual(nativeTruth.background);

    // 再読込が成功すると正本へ早期操作が順番に再適用され、ミラーも正本で修復される
    failLoad = false;
    await controller.retryLoad();

    expect(controller.getSnapshot().hydrationPhase).toBe("ready");
    expect(controller.getSnapshot().pendingEarlyOpCount).toBe(0);
    expect(saveRaw).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(savedPayloads[0]) as VaunchSettings;
    expect(saved.home.favorites.map((f) => f.componentName)).toEqual([
      "com.native/.Main",
      "com.early/.Main",
    ]);
    expect(saved.home.favoritesAlign).toBe("bottom");
    expect(saved.appearance).toEqual({
      theme: "dark",
      homeItemSize: "medium",
      drawerItemSize: "small",
      iconShape: "rounded",
      accentColor: "#3B82F6",
    });
    expect(saved.background).toEqual(nativeTruth.background);
    expect(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)).toBe(savedPayloads[0]);
  });

  it("applies only explicit early appearance changes over initialNativeAppearance, reverts to initialNativeAppearance, and replays onto native truth on retryLoad", async () => {
    const staleMirror: VaunchSettings = {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites: [],
        favoritesAlign: "bottom",
        clockLaunchTarget: createDefaultHomeLaunchTarget(),
        dateLaunchTarget: createDefaultHomeLaunchTarget(),
      },
      appearance: {
        theme: "light",
        homeItemSize: "small",
        drawerItemSize: "small",
        iconShape: "system",
        accentColor: "#E11D48",
      },
      background: createDefaultBackgroundSettings(),
    };
    const nativeTruth: VaunchSettings = {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites: [{ componentName: "com.native/.Main", label: "Native" }],
        favoritesAlign: "top",
        clockLaunchTarget: createDefaultHomeLaunchTarget(),
        dateLaunchTarget: createDefaultHomeLaunchTarget(),
      },
      appearance: {
        theme: "dark",
        homeItemSize: "large",
        drawerItemSize: "medium",
        iconShape: "rounded",
        accentColor: "#3B82F6",
      },
      background: createDefaultBackgroundSettings(),
    };

    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleMirror) },
    });

    let failLoad = true;
    const savedPayloads: string[] = [];
    const saveRaw = vi.fn(async (raw: string) => {
      savedPayloads.push(raw);
    });

    const controller = createSettingsPersistenceController({
      loadRaw: async () => {
        if (failLoad) {
          throw new Error("TEMP_IO_FAIL");
        }
        return serializeSettings(nativeTruth);
      },
      saveRaw,
      mirrorStorage: mockMirror.storage,
      initialNativeAppearance: {
        theme: "dark",
        accentColor: "#3b82f6",
      },
      onStateChange: () => {},
    });

    await controller.hydrate();
    expect(controller.getSnapshot().hydrationPhase).toBe("load_failed");

    // 明示的にアクセントカラーのみ変更すると、ネイティブ初期テーマ dark を保ったまま #0D9488 が反映される
    await controller.mutate((s) => setAccentColor(s, "#0D9488"));
    expect(controller.getSnapshot().settings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#0D9488");
    expect(saveRaw).not.toHaveBeenCalled();

    // 正本未確定中に元に戻すと古いミラー (#E11D48) ではなくネイティブ初期外観 (#3B82F6) へ戻る
    await controller.revertToPersisted();
    expect(controller.getSnapshot().pendingEarlyOpCount).toBe(0);
    expect(controller.getSnapshot().settings.appearance.theme).toBe("dark");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#3B82F6");

    // 明示的にテーマのみ light へ変更（＋お気に入り追加）した状態で再読込が成功する
    await controller.mutate((s) => setThemePreference(s, "light"));
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.early/.Main", label: "Early" }),
    );
    expect(controller.getSnapshot().settings.appearance.theme).toBe("light");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe("#3B82F6");

    failLoad = false;
    await controller.retryLoad();

    expect(controller.getSnapshot().hydrationPhase).toBe("ready");
    expect(saveRaw).toHaveBeenCalledTimes(1);
    const saved = JSON.parse(savedPayloads[0]) as VaunchSettings;
    expect(saved.home.favorites.map((f) => f.componentName)).toEqual([
      "com.native/.Main",
      "com.early/.Main",
    ]);
    expect(saved.home.favoritesAlign).toBe("top");
    expect(saved.appearance).toEqual({
      theme: "light",
      homeItemSize: "large",
      drawerItemSize: "medium",
      iconShape: "rounded",
      accentColor: "#3B82F6",
    });
  });

  it("keeps native system/default boot appearance over stale dark mirror during load_failed and preserves future schema v4 protection on retryLoad", async () => {
    const staleDarkMirror: VaunchSettings = {
      schemaVersion: SETTINGS_SCHEMA_VERSION,
      home: {
        favorites: [],
        favoritesAlign: "bottom",
        clockLaunchTarget: createDefaultHomeLaunchTarget(),
        dateLaunchTarget: createDefaultHomeLaunchTarget(),
      },
      appearance: {
        theme: "dark",
        homeItemSize: "medium",
        drawerItemSize: "medium",
        iconShape: "system",
        accentColor: "#E11D48",
      },
      background: createDefaultBackgroundSettings(),
    };
    const futureV4Raw = JSON.stringify({
      schemaVersion: SETTINGS_SCHEMA_VERSION + 1,
      home: { favorites: [{ componentName: "com.v4/.Main" }], favoritesAlign: "top" },
      appearance: { theme: "dark", accentColor: "#3B82F6" },
      background: { mode: "wallpaper" },
    });

    const mockMirror = createMockStorage({
      initial: { [SETTINGS_MIRROR_STORAGE_KEY]: serializeSettings(staleDarkMirror) },
    });

    let failLoad = true;
    const saveRaw = vi.fn(async () => {});

    const controller = createSettingsPersistenceController({
      loadRaw: async () => {
        if (failLoad) {
          throw new Error("TEMP_IO_FAIL");
        }
        return futureV4Raw;
      },
      saveRaw,
      mirrorStorage: mockMirror.storage,
      initialNativeAppearance: {
        theme: "system",
        accentColor: null,
      },
      onStateChange: () => {},
    });

    // ネイティブ初期外観 system / null（既定色）が古いダークミラーより優先される
    expect(controller.getSnapshot().settings.appearance.theme).toBe("system");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe(DEFAULT_ACCENT_COLOR);

    await controller.hydrate();
    expect(controller.getSnapshot().hydrationPhase).toBe("load_failed");
    expect(controller.getSnapshot().settings.appearance.theme).toBe("system");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe(DEFAULT_ACCENT_COLOR);

    // 外観以外の早期操作でも古いダークミラーへ戻らない
    await controller.mutate((s) =>
      addFavorite(s, { componentName: "com.early/.Main", label: "Early" }),
    );
    expect(controller.getSnapshot().settings.appearance.theme).toBe("system");
    expect(controller.getSnapshot().settings.appearance.accentColor).toBe(DEFAULT_ACCENT_COLOR);

    // 再読込で未来スキーマ v4 を検知した場合は早期操作を破棄して保護する
    failLoad = false;
    await controller.retryLoad();
    expect(controller.getSnapshot().hydrationPhase).toBe("unsupported_version");
    expect(controller.getSnapshot().detectedSchemaVersion).toBe(SETTINGS_SCHEMA_VERSION + 1);
    expect(controller.getSnapshot().pendingEarlyOpCount).toBe(0);
    expect(controller.getSnapshot().settings).toEqual(createDefaultSettings());
    expect(saveRaw).not.toHaveBeenCalled();
  });

  it("persists background-only changes reliably and recovers via retry/revert when save fails", async () => {
    const initial = createDefaultSettings();
    let storedRaw = serializeSettings(initial);
    let failSave = false;
    const saveRaw = vi.fn(async (raw: string) => {
      if (failSave) {
        throw new Error("SETTINGS_WRITE_FAILED");
      }
      storedRaw = raw;
    });
    const mockMirror = createMockStorage();

    const controller = createSettingsPersistenceController({
      loadRaw: async () => storedRaw,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    await controller.hydrate();
    expect(saveRaw).not.toHaveBeenCalled();

    // 1. Background mode change only -> MUST trigger persistence and mirror update
    await controller.mutate((s) => setHomeBackgroundMode(s, "wallpaper"));
    expect(saveRaw).toHaveBeenCalledTimes(1);
    const afterMode = JSON.parse(storedRaw) as VaunchSettings;
    expect(afterMode.schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
    expect(afterMode.background.mode).toBe("wallpaper");
    expect(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)).toBe(storedRaw);

    // 2. Wallpaper display settings only -> MUST persist without changing mode or appearance
    await controller.mutate((s) =>
      setWallpaperDisplaySettings(s, {
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 64,
      }),
    );
    expect(saveRaw).toHaveBeenCalledTimes(2);
    const afterDisplay = JSON.parse(storedRaw) as VaunchSettings;
    expect(afterDisplay.background).toEqual({
      mode: "wallpaper",
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 64,
    });
    expect(afterDisplay.appearance).toEqual(initial.appearance);

    // 3. Save failure on background-only change -> supports revertToPersisted (re-syncs confirmed state) and retrySave
    failSave = true;
    await controller.mutate((s) =>
      setWallpaperDisplaySettings(s, {
        wallpaperTextColor: "white",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 15,
      }),
    );
    expect(controller.getSnapshot().saveError).toContain("SETTINGS_WRITE_FAILED");
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(true);
    expect(controller.getSnapshot().settings.background.wallpaperOverlayOpacity).toBe(15);

    // Revert returns to last confirmed background state (black / manual 64%) and re-persists cleanly once storage recovers
    failSave = false;
    await controller.revertToPersisted();
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(false);
    expect(controller.getSnapshot().settings.background).toEqual(afterDisplay.background);

    // Retry path succeeds once storage recovers
    failSave = true;
    await controller.mutate((s) => setHomeBackgroundMode(s, "solid"));
    expect(controller.getSnapshot().saveError).toContain("SETTINGS_WRITE_FAILED");
    failSave = false;
    await controller.retrySave();
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().hasUnsavedChanges).toBe(false);
    const afterRetry = JSON.parse(storedRaw) as VaunchSettings;
    expect(afterRetry.background).toEqual({
      mode: "solid",
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 64,
    });
  });

  it("keeps lastConfirmedSettings.background separate from failed saves and restores full updated boot background across same-Activity reload even when loadSettings fails", async () => {
    const mirror = createMockStorage().storage;
    let storedRaw = serializeSettings(createDefaultSettings());
    let failSave = false;

    const firstController = createSettingsPersistenceController({
      loadRaw: async () => storedRaw,
      saveRaw: async (raw) => {
        if (failSave) {
          throw new Error("SETTINGS_WRITE_FAILED");
        }
        storedRaw = raw;
      },
      mirrorStorage: mirror,
      onStateChange: () => {},
    });

    await firstController.hydrate();
    await firstController.mutate((s) =>
      setWallpaperDisplaySettings(setHomeBackgroundMode(s, "wallpaper"), {
        wallpaperTextColor: "black",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 68,
      }),
    );

    const confirmedAfterSave = firstController.getSnapshot().lastConfirmedSettings.background;
    expect(confirmedAfterSave).toEqual({
      mode: "wallpaper",
      wallpaperTextColor: "black",
      wallpaperOverlayMode: "manual",
      wallpaperOverlayOpacity: 68,
    });

    // A subsequent failed save MUST NOT mutate lastConfirmedSettings.background
    failSave = true;
    await firstController.mutate((s) =>
      setWallpaperDisplaySettings(s, {
        wallpaperTextColor: "white",
        wallpaperOverlayMode: "manual",
        wallpaperOverlayOpacity: 12,
      }),
    );
    expect(firstController.getSnapshot().saveError).toContain("SETTINGS_WRITE_FAILED");
    expect(firstController.getSnapshot().settings.background.wallpaperOverlayOpacity).toBe(12);
    expect(firstController.getSnapshot().lastConfirmedSettings.background).toEqual(
      confirmedAfterSave,
    );

    // Reverting after failed save restores settings.background back to confirmedAfterSave
    failSave = false;
    await firstController.revertToPersisted();
    expect(firstController.getSnapshot().settings.background).toEqual(confirmedAfterSave);
    expect(firstController.getSnapshot().lastConfirmedSettings.background).toEqual(
      confirmedAfterSave,
    );

    // Simulate same-Activity WebView reload where DOCUMENT_START_SCRIPT injects the updated persisted
    // background (black/manual/68%) while mirror is wiped AND initial loadSettings() fails!
    const emptyMirror = createMockStorage().storage;
    const reloadedController = createSettingsPersistenceController({
      loadRaw: async () => {
        throw new Error("SETTINGS_LOAD_FAILED");
      },
      saveRaw: async (raw) => {
        storedRaw = raw;
      },
      mirrorStorage: emptyMirror,
      initialNativeAppearance: {
        theme: "system",
        accentColor: "#42B883",
        background: confirmedAfterSave,
      },
      onStateChange: () => {},
    });

    await reloadedController.hydrate();
    expect(reloadedController.getSnapshot().hydrationPhase).toBe("load_failed");
    expect(reloadedController.getSnapshot().settings.background).toEqual(confirmedAfterSave);
    expect(reloadedController.getSnapshot().lastConfirmedSettings.background).toEqual(
      confirmedAfterSave,
    );

    // Early edit during load_failed followed by revert MUST still restore confirmedAfterSave (not stale auto/30)
    await reloadedController.mutate((s) => setHomeBackgroundMode(s, "solid"));
    expect(reloadedController.getSnapshot().settings.background.mode).toBe("solid");
    await reloadedController.revertToPersisted();
    expect(reloadedController.getSnapshot().settings.background).toEqual(confirmedAfterSave);
  });

  it("persists clock/date launch targets independently, replays early edits, and reverts/retries cleanly on save failure", async () => {
    const v3Raw = JSON.stringify({
      schemaVersion: 3,
      home: {
        favorites: [{ componentName: "com.fav/.Main", label: "Fav" }],
        favoritesAlign: "center",
      },
      appearance: createDefaultAppearanceSettings(),
      background: createDefaultBackgroundSettings(),
    });
    const loadDeferred = createDeferred<string | null>();
    let failSave = false;
    let persistedRaw = v3Raw;
    const saveRaw = vi.fn(async (raw: string) => {
      if (failSave) {
        throw new Error("TARGET_SAVE_FAILED");
      }
      persistedRaw = raw;
    });
    const mockMirror = createMockStorage();

    const controller = createSettingsPersistenceController({
      loadRaw: () => loadDeferred.promise,
      saveRaw,
      mirrorStorage: mockMirror.storage,
      onStateChange: () => {},
    });

    const hydratePromise = controller.hydrate();
    // Early edit before hydration completes
    await controller.mutate((s) =>
      setClockLaunchTarget(s, {
        mode: "app",
        componentName: "com.example.clock/.Main",
        label: "Clock",
      }),
    );
    expect(saveRaw).not.toHaveBeenCalled();

    loadDeferred.resolve(v3Raw);
    await hydratePromise;

    expect(controller.getSnapshot().hydrationPhase).toBe("ready");
    expect(saveRaw).toHaveBeenCalledTimes(1);
    const savedAfterHydrate = JSON.parse(persistedRaw) as VaunchSettings;
    expect(savedAfterHydrate.schemaVersion).toBe(SETTINGS_SCHEMA_VERSION);
    expect(savedAfterHydrate.home.favorites.map((f) => f.componentName)).toEqual(["com.fav/.Main"]);
    expect(savedAfterHydrate.home.clockLaunchTarget).toEqual({
      mode: "app",
      componentName: "com.example.clock/.Main",
      label: "Clock",
    });
    expect(savedAfterHydrate.home.dateLaunchTarget).toEqual({ mode: "auto" });

    // Save failure on date target -> revert restores confirmed state, retry persists cleanly
    failSave = true;
    await controller.mutate((s) => setDateLaunchTarget(s, { mode: "disabled" }));
    expect(controller.getSnapshot().saveError).toContain("TARGET_SAVE_FAILED");
    expect(controller.getSnapshot().settings.home.dateLaunchTarget).toEqual({ mode: "disabled" });
    expect(controller.getSnapshot().lastConfirmedSettings.home.dateLaunchTarget).toEqual({
      mode: "auto",
    });

    failSave = false;
    await controller.revertToPersisted();
    expect(controller.getSnapshot().saveError).toBeNull();
    expect(controller.getSnapshot().settings.home.dateLaunchTarget).toEqual({ mode: "auto" });

    failSave = true;
    await controller.mutate((s) =>
      setDateLaunchTarget(s, {
        mode: "app",
        componentName: "org.chromium.webapk.cal/.Main",
        label: "Web Calendar",
        isWebApk: true,
      }),
    );
    expect(controller.getSnapshot().saveError).toContain("TARGET_SAVE_FAILED");

    failSave = false;
    await controller.retrySave();
    expect(controller.getSnapshot().saveError).toBeNull();
    const afterRetry = JSON.parse(persistedRaw) as VaunchSettings;
    expect(afterRetry.home.dateLaunchTarget).toEqual({
      mode: "app",
      componentName: "org.chromium.webapk.cal/.Main",
      label: "Web Calendar",
      isWebApk: true,
    });
    expect(afterRetry.home.clockLaunchTarget).toEqual({
      mode: "app",
      componentName: "com.example.clock/.Main",
      label: "Clock",
    });
  });
});
