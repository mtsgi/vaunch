import { describe, expect, it, vi } from "vite-plus/test";
import {
  addFavorite,
  createDefaultSettings,
  moveFavorite,
  removeFavorite,
  serializeSettings,
  setFavoritesAlign,
  SETTINGS_MIRROR_STORAGE_KEY,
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
    schemaVersion: 1,
    home: {
      favorites: favorites.map((componentName) => ({ componentName, label: componentName })),
      favoritesAlign: align,
    },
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
    const futureRaw = JSON.stringify({
      schemaVersion: 2,
      home: { favorites: [{ componentName: "com.v2/.Main" }], favoritesAlign: "top" },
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
    expect(snap.detectedSchemaVersion).toBe(2);
    expect(snap.settings).toEqual(createDefaultSettings());
    expect(saveRaw).not.toHaveBeenCalled();
    expect(nativeRaw).toBe(futureRaw);

    // 通常の変更を試みても未来スキーマデータを自動上書きしない
    await protectedController.mutate((s) => setFavoritesAlign(s, "top"));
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
    expect(protectedController.getSnapshot().detectedSchemaVersion).toBe(1);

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
    const futureRaw = JSON.stringify({ schemaVersion: 3, home: { favorites: [] } });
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

    // ケース 2: 進行中の保存 S1 が失敗した場合 → 追加書き込み不要で S0 に収束しエラーも残らない
    const dFail = createDeferred<void>();
    const failSaveRaw = vi.fn(async () => {
      await dFail.promise;
    });
    const controller2 = createSettingsPersistenceController({
      loadRaw: async () => serializeSettings(initialS0),
      saveRaw: failSaveRaw,
      mirrorStorage: createMockStorage().storage,
      onStateChange: () => {},
    });
    await controller2.hydrate();

    const m2 = controller2.mutate((s) => setFavoritesAlign(s, "top"));
    const r2 = controller2.revertToPersisted();
    dFail.reject(new Error("WRITE_FAIL"));
    await Promise.all([m2, r2]);

    expect(failSaveRaw).toHaveBeenCalledTimes(1);
    expect(controller2.getSnapshot().settings).toEqual(initialS0);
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
    expect(JSON.parse(mockMirror.data.get(SETTINGS_MIRROR_STORAGE_KEY)!)).toEqual(initialS0);

    // 再試行が成功すれば正本・ミラー・メモリすべて更新されエラー解消
    shouldFailSave = false;
    await controller.retrySave();

    const recoveredSnap = controller.getSnapshot();
    expect(recoveredSnap.saveError).toBeNull();
    expect(recoveredSnap.hasUnsavedChanges).toBe(false);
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
});
