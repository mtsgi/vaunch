import { describe, expect, it } from "vitest";
import { IconLoader, formatIconCacheSize, type IconDisplayMap } from "./iconLoader";
import type { GetAppIconsOptions, GetAppIconsResult } from "../plugins/launcher";

interface Deferred<T> {
  promise: Promise<T>;
  resolve: (value: T) => void;
  reject: (reason?: unknown) => void;
}

function createDeferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

async function flushMicrotasks(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await Promise.resolve();
}

describe("IconLoader", () => {
  it("prioritizes high-priority home favorites over normal drawer batches and respects concurrency/batch caps", async () => {
    const calls: GetAppIconsOptions[] = [];
    const deferreds: Deferred<GetAppIconsResult>[] = [];
    let latestMap: IconDisplayMap = {};

    const loader = new IconLoader({
      fetchBatch: (opts) => {
        calls.push(opts);
        const d = createDeferred<GetAppIconsResult>();
        deferreds.push(d);
        return d.promise;
      },
      onDisplayMapChange: (next) => {
        latestMap = next;
      },
      batchDelayMs: 0,
      maxBatchSize: 4,
      maxConcurrentBatches: 2,
    });

    // 同時投入で high (home) が先、normal (drawer) が後に払出され、最大 2 並列・1 バッチ最大 4 件に制限される
    const drawerItems = [
      "com.d1/.Main",
      "com.d2/.Main",
      "com.d3/.Main",
      "com.d4/.Main",
      "com.d5/.Main",
    ];
    const homeItems = ["com.h1/.Main", "com.h2/.Main"];

    // clearWithBarrier を使って同一タイミングで両スコープの需要を揃えてから払出す
    const barrier = createDeferred<void>();
    const clearPromise = loader.clearWithBarrier(() => barrier.promise);
    loader.setScopeTargets("drawer", drawerItems, "normal");
    loader.setScopeTargets("home", homeItems, "high");
    expect(calls).toHaveLength(0);

    barrier.resolve();
    await clearPromise;

    // 1本目は high (home 2件)、2本目は normal (drawer 先頭4件)、残り1件は並列上限2のため待機
    expect(calls).toHaveLength(2);
    expect(calls[0].componentNames).toEqual(homeItems);
    expect(calls[1].componentNames).toEqual(drawerItems.slice(0, 4));
    expect(loader.getPendingCount()).toBe(1);

    deferreds[0].resolve({
      entries: {
        "com.h1/.Main": { status: "ok", url: "/_vaunch_icon_/111.webp?g=1&r=1" },
        "com.h2/.Main": { status: "ok", url: "/_vaunch_icon_/222.webp?g=1&r=2" },
      },
    });
    await flushMicrotasks();

    // 空きスロットで残り drawer 1 件が自動送信される
    expect(calls).toHaveLength(3);
    expect(calls[2].componentNames).toEqual(["com.d5/.Main"]);
    expect(latestMap["com.h1/.Main"]?.url).toBe("/_vaunch_icon_/111.webp?g=1&r=1");

    loader.dispose();
  });

  it("deduplicates requests across multiple scopes and preserves pending requests while another scope still needs the icon", async () => {
    const calls: GetAppIconsOptions[] = [];
    let scheduledFlush: (() => void) | null = null;
    const loader = new IconLoader({
      fetchBatch: async (opts) => {
        calls.push(opts);
        const entries: GetAppIconsResult["entries"] = {};
        for (const comp of opts.componentNames) {
          entries[comp] = { status: "ok", url: `/_vaunch_icon_/${comp}.webp?g=1&r=1` };
        }
        return { entries };
      },
      onDisplayMapChange: () => {},
      batchDelayMs: 16,
      setTimer: (cb) => {
        scheduledFlush = cb;
        return 1 as unknown as ReturnType<typeof setTimeout>;
      },
      clearTimer: () => {
        scheduledFlush = null;
      },
    });

    // shared は home (high) と drawer (normal) の両方から要求、onlyDrawer は drawer のみから要求
    loader.setScopeTargets("drawer", ["com.shared/.Main", "com.onlyDrawer/.Main"], "normal");
    loader.setScopeTargets("home", ["com.shared/.Main"], "high");
    loader.setScopeTargets("sheet", ["com.shared/.Main"], "high");

    // 送信前にドロワーを閉じる -> onlyDrawer だけキャンセルされ、home/sheet が要求中の shared は維持される
    loader.clearScope("drawer");
    expect(scheduledFlush).not.toBeNull();
    scheduledFlush!();
    await flushMicrotasks();

    expect(calls).toHaveLength(1);
    expect(calls[0].componentNames).toEqual(["com.shared/.Main"]);

    // 既に取得済みの shared を再度ドロワーやメタデータ画面が要求しても重複送信しない
    loader.setScopeTargets("metadata", ["com.shared/.Main"], "high");
    loader.setScopeTargets("drawer", ["com.shared/.Main"], "normal");
    expect(calls).toHaveLength(1);

    loader.dispose();
  });

  it("handles cache clear race: discards in-flight batch from before clear, pauses scheduling during clear, and refetches only active needs after clear", async () => {
    const calls: GetAppIconsOptions[] = [];
    const deferreds: Deferred<GetAppIconsResult>[] = [];
    let latestMap: IconDisplayMap = {};

    const loader = new IconLoader({
      fetchBatch: (opts) => {
        calls.push(opts);
        const d = createDeferred<GetAppIconsResult>();
        deferreds.push(d);
        return d.promise;
      },
      onDisplayMapChange: (next) => {
        latestMap = next;
      },
      batchDelayMs: 0,
    });

    loader.setScopeTargets("home", ["com.fav/.Main"], "high");
    loader.setScopeTargets("drawer", ["com.drawerOnly/.Main"], "normal");
    expect(calls).toHaveLength(2);

    // クリア開始中にドロワーは閉じられる（ホームお気に入りだけが必要な状態に変化）
    const clearDeferred = createDeferred<{ clearedFiles: number }>();
    const clearTask = loader.clearWithBarrier(() => clearDeferred.promise);
    expect(loader.isClearing()).toBe(true);
    loader.clearScope("drawer");

    // クリア中に、クリア前バッチの結果が遅延到着しても書き戻されない
    deferreds[0].resolve({
      entries: {
        "com.fav/.Main": { status: "ok", url: "/_vaunch_icon_/old_fav.webp?g=1&r=1" },
      },
    });
    deferreds[1].resolve({
      entries: {
        "com.drawerOnly/.Main": { status: "ok", url: "/_vaunch_icon_/old_drawer.webp?g=1&r=1" },
      },
    });
    await flushMicrotasks();

    expect(Object.keys(latestMap)).toHaveLength(0);
    // クリア完了前には新規リクエストを出さない
    expect(calls).toHaveLength(2);

    // クリア完了 -> 現在必要な home の com.fav/.Main だけを再取得（閉じた drawerOnly は再取得しない）
    clearDeferred.resolve({ clearedFiles: 2 });
    await clearTask;
    await flushMicrotasks();

    expect(loader.isClearing()).toBe(false);
    expect(calls).toHaveLength(3);
    expect(calls[2].componentNames).toEqual(["com.fav/.Main"]);

    deferreds[2].resolve({
      entries: {
        "com.fav/.Main": { status: "ok", url: "/_vaunch_icon_/fresh_fav.webp?g=2&r=3" },
      },
    });
    await flushMicrotasks();

    expect(latestMap["com.fav/.Main"]?.url).toBe("/_vaunch_icon_/fresh_fav.webp?g=2&r=3");
    expect(latestMap["com.drawerOnly/.Main"]).toBeUndefined();

    loader.dispose();
  });

  it("discards stale generation responses on manual refresh and updates URL without flickering unchanged icons", async () => {
    const calls: GetAppIconsOptions[] = [];
    const deferreds: Deferred<GetAppIconsResult>[] = [];
    let latestMap: IconDisplayMap = {};

    const loader = new IconLoader({
      fetchBatch: (opts) => {
        calls.push(opts);
        const d = createDeferred<GetAppIconsResult>();
        deferreds.push(d);
        return d.promise;
      },
      onDisplayMapChange: (next) => {
        latestMap = next;
      },
      batchDelayMs: 0,
    });

    loader.setScopeTargets("home", ["com.a/.Main", "com.b/.Main"], "high");
    expect(calls).toHaveLength(1);
    deferreds[0].resolve({
      entries: {
        "com.a/.Main": { status: "ok", url: "/_vaunch_icon_/aaa.webp?g=1&r=1" },
        "com.b/.Main": { status: "ok", url: "/_vaunch_icon_/bbb.webp?g=1&r=2" },
      },
    });
    await flushMicrotasks();
    const initialTokenA = latestMap["com.a/.Main"]!.token;

    // 2回目の手動更新中に 1回目の更新バッチを陳腐化させる
    loader.invalidateForRefresh();
    expect(calls).toHaveLength(2);
    // 再検証中も既存表示 URL を維持しちらつかせない
    expect(latestMap["com.a/.Main"]?.url).toBe("/_vaunch_icon_/aaa.webp?g=1&r=1");

    loader.invalidateForRefresh();
    expect(calls).toHaveLength(3);

    // 古い世代 (calls[1]) の応答が遅延到着しても破棄される
    deferreds[1].resolve({
      entries: {
        "com.a/.Main": { status: "ok", url: "/_vaunch_icon_/stale.webp?g=1&r=99" },
        "com.b/.Main": { status: "ok", url: "/_vaunch_icon_/stale_b.webp?g=1&r=99" },
      },
    });
    await flushMicrotasks();
    expect(latestMap["com.a/.Main"]?.url).toBe("/_vaunch_icon_/aaa.webp?g=1&r=1");

    // 最新世代 (calls[2]) では com.a は同一 URL（token 不変）、com.b はアプリ更新で新 URL（token 更新）
    deferreds[2].resolve({
      entries: {
        "com.a/.Main": { status: "ok", url: "/_vaunch_icon_/aaa.webp?g=1&r=1" },
        "com.b/.Main": { status: "ok", url: "/_vaunch_icon_/bbb_v2.webp?g=1&r=5" },
      },
    });
    await flushMicrotasks();

    expect(latestMap["com.a/.Main"]?.token).toBe(initialTokenA);
    expect(latestMap["com.b/.Main"]?.url).toBe("/_vaunch_icon_/bbb_v2.webp?g=1&r=5");

    loader.dispose();
  });

  it("retries once with forceRegenerate on current image error, updates URL/token, and ignores stale load/error events", async () => {
    const calls: GetAppIconsOptions[] = [];
    let latestMap: IconDisplayMap = {};
    let attempt = 0;

    const loader = new IconLoader({
      fetchBatch: async (opts) => {
        calls.push(opts);
        attempt += 1;
        return {
          entries: {
            "com.app/.Main": {
              status: "ok",
              url: `/_vaunch_icon_/hash.webp?g=1&r=${attempt}`,
            },
          },
        };
      },
      onDisplayMapChange: (next) => {
        latestMap = next;
      },
      batchDelayMs: 0,
    });

    loader.setScopeTargets("home", ["com.app/.Main"], "high");
    await flushMicrotasks();

    const firstRef = latestMap["com.app/.Main"]!;
    expect(firstRef.url).toBe("/_vaunch_icon_/hash.webp?g=1&r=1");

    // 1 回目の画像エラー -> forceRegenerate: true で自動再生成し、URL と token の両方を更新
    const accepted = loader.reportImageError("com.app/.Main", firstRef.url, firstRef.token);
    expect(accepted).toBe(true);
    await flushMicrotasks();

    expect(calls).toHaveLength(2);
    expect(calls[1].forceRegenerate).toBe(true);
    const secondRef = latestMap["com.app/.Main"]!;
    expect(secondRef.url).toBe("/_vaunch_icon_/hash.webp?g=1&r=2");
    expect(secondRef.token).toBeGreaterThan(firstRef.token);

    // 古いリクエスト (firstRef) の遅延 error / load イベントは無視され、現在の secondRef を壊さない
    expect(loader.reportImageError("com.app/.Main", firstRef.url, firstRef.token)).toBe(false);
    expect(loader.reportImageLoad("com.app/.Main", firstRef.url, firstRef.token)).toBe(false);
    expect(latestMap["com.app/.Main"]).toEqual(secondRef);
    expect(calls).toHaveLength(2);

    // 2 回目の現行画像エラー（再生成枠消費済み）-> 無限ループせずモノグラムへ確定
    expect(loader.reportImageError("com.app/.Main", secondRef.url, secondRef.token)).toBe(true);
    await flushMicrotasks();
    expect(latestMap["com.app/.Main"]).toBeUndefined();
    expect(calls).toHaveLength(2);

    loader.dispose();
  });

  it("applies 30s cooldown bounded retries for transient errors, never auto-retries not_found, and supports package invalidation and uninstall pruning", async () => {
    let clock = 1_000;
    const calls: GetAppIconsOptions[] = [];
    let latestMap: IconDisplayMap = {};
    let transientStatus: "error" | "ok" = "error";

    const loader = new IconLoader({
      fetchBatch: async (opts) => {
        calls.push(opts);
        const entries: GetAppIconsResult["entries"] = {};
        for (const comp of opts.componentNames) {
          if (comp === "com.missing/.Main") {
            entries[comp] = { status: "not_found" };
          } else if (comp === "com.flaky/.Main") {
            entries[comp] =
              transientStatus === "ok"
                ? { status: "ok", url: "/_vaunch_icon_/flaky.webp?g=1&r=2" }
                : { status: "error" };
          } else {
            entries[comp] = { status: "ok", url: `/_vaunch_icon_/${comp}.webp?g=1&r=1` };
          }
        }
        return { entries };
      },
      onDisplayMapChange: (next) => {
        latestMap = next;
      },
      batchDelayMs: 0,
      retryCooldownMs: 30_000,
      maxTransientRetries: 2,
      now: () => clock,
    });

    loader.setScopeTargets(
      "drawer",
      ["com.missing/.Main", "com.flaky/.Main", "com.ok/.Main"],
      "normal",
    );
    await flushMicrotasks();
    expect(calls).toHaveLength(1);
    expect(latestMap["com.ok/.Main"]?.url).toBe("/_vaunch_icon_/com.ok/.Main.webp?g=1&r=1");
    expect(latestMap["com.missing/.Main"]).toBeUndefined();
    expect(latestMap["com.flaky/.Main"]).toBeUndefined();

    // クールダウン前 (10秒後) に再表示しても再試行しない
    clock += 10_000;
    loader.clearScope("drawer");
    loader.setScopeTargets("drawer", ["com.missing/.Main", "com.flaky/.Main"], "normal");
    await flushMicrotasks();
    expect(calls).toHaveLength(1);

    // 30秒経過後の再表示 -> flaky のみ再試行し、not_found の missing は再試行しない
    clock += 25_000;
    transientStatus = "ok";
    loader.clearScope("drawer");
    loader.setScopeTargets("drawer", ["com.missing/.Main", "com.flaky/.Main"], "normal");
    await flushMicrotasks();
    expect(calls).toHaveLength(2);
    expect(calls[1].componentNames).toEqual(["com.flaky/.Main"]);
    expect(latestMap["com.flaky/.Main"]?.url).toBe("/_vaunch_icon_/flaky.webp?g=1&r=2");

    // #5 向け invalidatePackages で特定パッケージのみ無効化・再取得
    loader.invalidatePackages(["com.ok"]);
    await flushMicrotasks();
    expect(latestMap["com.ok/.Main"]).toBeUndefined();

    // アンインストール後の pruneMissingComponents で消失アプリのみ削除
    loader.pruneMissingComponents(new Set(["com.ok/.Main"]));
    expect(latestMap["com.flaky/.Main"]).toBeUndefined();

    expect(formatIconCacheSize(0)).toBe("0 KB");
    expect(formatIconCacheSize(512)).toBe("512 B");
    expect(formatIconCacheSize(2048)).toBe("2.0 KB");
    expect(formatIconCacheSize(2 * 1024 * 1024)).toBe("2.00 MB");

    loader.dispose();
  });
});
