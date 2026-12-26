import { describe, expect, it } from "vite-plus/test";
import type { LauncherApp } from "../plugins/launcher";
import { applyWebApkSummaryRevalidation } from "./cache";
import { AppsSyncCoordinator, createAppsFetchRunner, type ListRequestToken } from "./sync";

function makeWebApk(pkg: string, startUrl?: string): LauncherApp {
  return {
    packageName: pkg,
    componentName: `${pkg}/.Main`,
    label: "WebApp",
    icon: null,
    isWebApk: true,
    ...(startUrl ? { webApk: { startUrl } } : {}),
  };
}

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

describe("AppsSyncCoordinator race-condition guards", () => {
  it("prevents stale WebAPK summary responses from overwriting newer manual refresh state", () => {
    const coordinator = new AppsSyncCoordinator();

    // 1. Initial boot fetch completes on generation 1
    const bootToken = coordinator.beginListFetch(false);
    expect(bootToken).not.toBeNull();
    expect(coordinator.finishListFetch(bootToken!).shouldRunQueuedForceRefresh).toBe(false);

    // 2. Startup WebAPK summary revalidation starts on generation 1
    const staleSummaryToken = coordinator.beginSummaryRevalidation(bootToken!.listGeneration);
    expect(staleSummaryToken).not.toBeNull();

    // 3. Before startup summary returns, user triggers manual refresh -> generation 2
    const manualToken = coordinator.beginListFetch(true);
    expect(manualToken).not.toBeNull();
    expect(coordinator.isCurrentSummaryRequest(staleSummaryToken!)).toBe(false);

    let apps: LauncherApp[] = [makeWebApk("org.chromium.webapk.a", "https://new.example.com/")];
    expect(coordinator.finishListFetch(manualToken!).shouldRunQueuedForceRefresh).toBe(false);

    // 4. Stale generation-1 summary response arrives late with old URL -> must be ignored
    if (coordinator.isCurrentSummaryRequest(staleSummaryToken!)) {
      apps = applyWebApkSummaryRevalidation(apps, {
        "org.chromium.webapk.a": {
          status: "ok",
          summary: { startUrl: "https://stale.example.com/" },
        },
      });
    }
    expect(apps[0].webApk?.startUrl).toBe("https://new.example.com/");

    // 5. Fresh generation-2 summary revalidation applies cleanly
    const freshSummaryToken = coordinator.beginSummaryRevalidation(manualToken!.listGeneration);
    expect(freshSummaryToken).not.toBeNull();
    expect(coordinator.isCurrentSummaryRequest(freshSummaryToken!)).toBe(true);
  });

  it("invalidates in-flight startup fetch and queues manual refresh when manual refresh arrives mid-flight", () => {
    const coordinator = new AppsSyncCoordinator();

    // Initial non-force fetch starts
    const bootToken = coordinator.beginListFetch(false);
    expect(bootToken).not.toBeNull();
    expect(coordinator.isCurrentListRequest(bootToken!)).toBe(true);

    // Duplicate non-force fetch is ignored without invalidating bootToken
    expect(coordinator.beginListFetch(false)).toBeNull();
    expect(coordinator.isCurrentListRequest(bootToken!)).toBe(true);

    // Manual force refresh arrives while bootToken is still in flight
    expect(coordinator.beginListFetch(true)).toBeNull();
    // bootToken is now stale so its response will be discarded
    expect(coordinator.isCurrentListRequest(bootToken!)).toBe(false);
    // Any summary scheduled for bootToken's generation is refused immediately
    expect(coordinator.beginSummaryRevalidation(bootToken!.listGeneration)).toBeNull();

    // When bootToken completes, coordinator signals that queued force refresh must run
    expect(coordinator.finishListFetch(bootToken!)).toEqual({
      shouldRunQueuedForceRefresh: true,
    });

    // Queued manual refresh starts and completes cleanly
    const queuedManualToken = coordinator.beginListFetch(true);
    expect(queuedManualToken).not.toBeNull();
    expect(coordinator.isCurrentListRequest(queuedManualToken!)).toBe(true);
    expect(coordinator.finishListFetch(queuedManualToken!)).toEqual({
      shouldRunQueuedForceRefresh: false,
    });
  });

  it("prevents stale per-package getAppMetadata responses from overwriting after manual refresh or newer retry", () => {
    const coordinator = new AppsSyncCoordinator();

    const bootToken = coordinator.beginListFetch(false)!;
    coordinator.finishListFetch(bootToken);

    const metaReq1 = coordinator.beginMetadataFetch("org.chromium.webapk.a");
    expect(coordinator.isCurrentMetadataRequest(metaReq1)).toBe(true);

    // Second metadata request for same package invalidates first
    const metaReq2 = coordinator.beginMetadataFetch("org.chromium.webapk.a");
    expect(coordinator.isCurrentMetadataRequest(metaReq1)).toBe(false);
    expect(coordinator.isCurrentMetadataRequest(metaReq2)).toBe(true);

    // Different package request does not disturb metaReq2
    const otherPkgReq = coordinator.beginMetadataFetch("com.android.settings");
    expect(coordinator.isCurrentMetadataRequest(metaReq2)).toBe(true);
    expect(coordinator.isCurrentMetadataRequest(otherPkgReq)).toBe(true);

    // Manual refresh invalidates all earlier metadata requests
    const manualToken = coordinator.beginListFetch(true)!;
    expect(coordinator.isCurrentMetadataRequest(metaReq2)).toBe(false);
    expect(coordinator.isCurrentMetadataRequest(otherPkgReq)).toBe(false);
    coordinator.finishListFetch(manualToken);
  });

  it("invalidates in-flight metadata requests for packages removed during a normal initial list fetch", () => {
    const coordinator = new AppsSyncCoordinator();
    const bootToken = coordinator.beginListFetch(false)!;

    // While initial getApps(false) is still in flight, user opens metadata for cached apps
    const removedMetaReq = coordinator.beginMetadataFetch("com.example.gone");
    const survivingMetaReq = coordinator.beginMetadataFetch("com.android.chrome");
    expect(coordinator.isCurrentMetadataRequest(removedMetaReq)).toBe(true);
    expect(coordinator.isCurrentMetadataRequest(survivingMetaReq)).toBe(true);

    // Initial getApps(false) resolves and detects com.example.gone is no longer installed
    coordinator.invalidateMetadataForPackages(["com.example.gone"]);
    coordinator.finishListFetch(bootToken);

    expect(coordinator.isCurrentMetadataRequest(removedMetaReq)).toBe(false);
    expect(coordinator.isCurrentMetadataRequest(survivingMetaReq)).toBe(true);
  });

  it("keeps in-flight metadata request valid when an unrelated app triggers auto-sync", () => {
    const coordinator = new AppsSyncCoordinator();
    const bootToken = coordinator.beginListFetch(false)!;
    coordinator.finishListFetch(bootToken);

    const activeMetaReq = coordinator.beginMetadataFetch("com.example.active");
    expect(coordinator.isCurrentMetadataRequest(activeMetaReq)).toBe(true);

    // Unrelated app B updates via auto-sync -> increments listGeneration, NOT metadataGlobalGeneration
    const unrelatedAuto = coordinator.beginAutoListFetch({
      packages: ["com.example.other"],
      changeSeq: 2,
      fullInvalidation: false,
    })!;
    expect(coordinator.isCurrentMetadataRequest(activeMetaReq)).toBe(true);
    coordinator.finishListFetchWithNext(unrelatedAuto);
    expect(coordinator.isCurrentMetadataRequest(activeMetaReq)).toBe(true);

    // Overflowed fullInvalidation auto-sync DOES invalidate active metadata request
    const fullAuto = coordinator.beginAutoListFetch({
      packages: [],
      changeSeq: 3,
      fullInvalidation: true,
    })!;
    expect(coordinator.isCurrentMetadataRequest(activeMetaReq)).toBe(false);
    coordinator.finishListFetchWithNext(fullAuto);
  });

  it("discards older overlapping WebAPK summary revalidation when a newer summary starts in same list generation", () => {
    const coordinator = new AppsSyncCoordinator();
    const listToken = coordinator.beginListFetch(false)!;
    coordinator.finishListFetch(listToken);

    const summary1 = coordinator.beginSummaryRevalidation(listToken.listGeneration)!;
    const summary2 = coordinator.beginSummaryRevalidation(listToken.listGeneration)!;

    expect(coordinator.isCurrentSummaryRequest(summary1)).toBe(false);
    expect(coordinator.isCurrentSummaryRequest(summary2)).toBe(true);
  });

  it("invalidatePending cancels queued force refreshes and invalidates active tokens", () => {
    const coordinator = new AppsSyncCoordinator();
    const bootToken = coordinator.beginListFetch(false)!;
    const summaryToken = coordinator.beginSummaryRevalidation(bootToken.listGeneration)!;
    const metaToken = coordinator.beginMetadataFetch("org.chromium.webapk.a");
    coordinator.beginListFetch(true);

    coordinator.invalidatePending();

    expect(coordinator.isCurrentListRequest(bootToken)).toBe(false);
    expect(coordinator.isCurrentSummaryRequest(summaryToken)).toBe(false);
    expect(coordinator.isCurrentMetadataRequest(metaToken)).toBe(false);
    expect(coordinator.finishListFetch(bootToken)).toEqual({
      shouldRunQueuedForceRefresh: false,
    });
  });
});

describe("createAppsFetchRunner control flow", () => {
  it("completes a normal fetch, updates state, and releases loading", async () => {
    const coordinator = new AppsSyncCoordinator();
    const deferred = createDeferred<LauncherApp[]>();
    const fetchCalls: boolean[] = [];
    const loadingTransitions: boolean[] = [];
    let isLoading = false;
    let apps: LauncherApp[] = [];

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      executeFetch: (forceRefresh) => {
        fetchCalls.push(forceRefresh);
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
        loadingTransitions.push(loading);
      },
      onSuccess: (result) => {
        apps = result;
      },
    });

    const p1 = runFetch(false);
    // Overlapping non-force fetch is coalesced without starting another request
    const p2 = runFetch(false);

    expect(isLoading).toBe(true);
    expect(fetchCalls).toEqual([false]);

    const freshApps = [makeWebApk("org.chromium.webapk.a", "https://a.example.com/")];
    deferred.resolve(freshApps);
    await Promise.all([p1, p2]);

    expect(apps).toEqual(freshApps);
    expect(isLoading).toBe(false);
    expect(loadingTransitions).toEqual([true, false]);
    expect(fetchCalls).toEqual([false]);
  });

  it("executes queued force refresh after discarding a stale startup response and clears loading", async () => {
    const coordinator = new AppsSyncCoordinator();
    const pendingRequests: Array<{ forceRefresh: boolean; deferred: Deferred<LauncherApp[]> }> = [];
    const discardedTokens: ListRequestToken[] = [];
    const appliedResults: Array<{ forceRefresh: boolean; apps: LauncherApp[] }> = [];
    const loadingTransitions: boolean[] = [];
    let isLoading = false;
    let apps: LauncherApp[] = [makeWebApk("org.chromium.webapk.cached", "https://cached.example/")];

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      executeFetch: (forceRefresh) => {
        const deferred = createDeferred<LauncherApp[]>();
        pendingRequests.push({ forceRefresh, deferred });
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
        loadingTransitions.push(loading);
      },
      onSuccess: (result, token) => {
        apps = result;
        appliedResults.push({ forceRefresh: token.forceRefresh, apps: result });
      },
      onDiscarded: (token) => {
        discardedTokens.push(token);
      },
    });

    // 1. Startup fetch starts
    const bootPromise = runFetch(false);
    expect(isLoading).toBe(true);
    expect(pendingRequests).toHaveLength(1);
    expect(pendingRequests[0].forceRefresh).toBe(false);

    // 2. Manual refresh arrives before startup fetch resolves
    const manualPromise = runFetch(true);
    expect(pendingRequests).toHaveLength(1);
    expect(isLoading).toBe(true);

    // 3. Startup fetch resolves with stale payload -> must be discarded and trigger queued force refresh
    const staleApps = [makeWebApk("org.chromium.webapk.stale", "https://stale.example/")];
    pendingRequests[0].deferred.resolve(staleApps);

    // Flush microtasks so the runner discards staleApps and starts queued force refresh
    await Promise.resolve();
    await Promise.resolve();

    expect(discardedTokens).toHaveLength(1);
    expect(discardedTokens[0].forceRefresh).toBe(false);
    // Stale payload must not overwrite state
    expect(appliedResults).toHaveLength(0);
    expect(apps[0].packageName).toBe("org.chromium.webapk.cached");
    // Queued force refresh must have started while keeping loading active
    expect(pendingRequests).toHaveLength(2);
    expect(pendingRequests[1].forceRefresh).toBe(true);
    expect(isLoading).toBe(true);

    // 4. Queued force refresh resolves -> state updated and loading cleared
    const freshApps = [makeWebApk("org.chromium.webapk.fresh", "https://fresh.example/")];
    pendingRequests[1].deferred.resolve(freshApps);
    await Promise.all([bootPromise, manualPromise]);

    expect(apps).toEqual(freshApps);
    expect(appliedResults).toHaveLength(1);
    expect(appliedResults[0].forceRefresh).toBe(true);
    expect(isLoading).toBe(false);
    expect(loadingTransitions).toEqual([true, false]);
  });

  it("coalesces multiple manual refreshes during an in-flight fetch and handles chained manual refreshes", async () => {
    const coordinator = new AppsSyncCoordinator();
    const pendingRequests: Array<{ forceRefresh: boolean; deferred: Deferred<LauncherApp[]> }> = [];
    const discardedCount = { value: 0 };
    const loadingTransitions: boolean[] = [];
    let isLoading = false;
    let apps: LauncherApp[] = [];

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      executeFetch: (forceRefresh) => {
        const deferred = createDeferred<LauncherApp[]>();
        pendingRequests.push({ forceRefresh, deferred });
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
        loadingTransitions.push(loading);
      },
      onSuccess: (result) => {
        apps = result;
      },
      onDiscarded: () => {
        discardedCount.value += 1;
      },
    });

    // Start boot fetch and fire 3 manual refreshes while it is in flight
    const pBoot = runFetch(false);
    const pManual1 = runFetch(true);
    const pManual2 = runFetch(true);
    const pManual3 = runFetch(true);

    expect(pendingRequests).toHaveLength(1);

    // Resolve boot fetch -> coalesced into a single queued force refresh
    pendingRequests[0].deferred.resolve([makeWebApk("org.chromium.webapk.v1")]);
    await Promise.resolve();
    await Promise.resolve();

    expect(pendingRequests).toHaveLength(2);
    expect(pendingRequests[1].forceRefresh).toBe(true);

    // While the first queued force refresh is running, fire 2 more manual refreshes
    const pManual4 = runFetch(true);
    const pManual5 = runFetch(true);

    // Resolve first queued force refresh -> discarded and coalesced into one more force refresh
    pendingRequests[1].deferred.resolve([makeWebApk("org.chromium.webapk.v2")]);
    await Promise.resolve();
    await Promise.resolve();

    expect(pendingRequests).toHaveLength(3);
    expect(pendingRequests[2].forceRefresh).toBe(true);
    expect(discardedCount.value).toBe(2);
    expect(apps).toEqual([]);
    expect(isLoading).toBe(true);

    // Resolve final force refresh
    const finalApps = [makeWebApk("org.chromium.webapk.v3")];
    pendingRequests[2].deferred.resolve(finalApps);
    await Promise.all([pBoot, pManual1, pManual2, pManual3, pManual4, pManual5]);

    expect(pendingRequests.map((req) => req.forceRefresh)).toEqual([false, true, true]);
    expect(apps).toEqual(finalApps);
    expect(isLoading).toBe(false);
    expect(loadingTransitions).toEqual([true, false]);
  });

  it("still executes queued force refresh when the prior in-flight request fails and suppresses stale error UI", async () => {
    const coordinator = new AppsSyncCoordinator();
    const pendingRequests: Array<{ forceRefresh: boolean; deferred: Deferred<LauncherApp[]> }> = [];
    const errorEvents: Array<{ forceRefresh: boolean; isCurrent: boolean }> = [];
    let errorMessage: string | null = null;
    let isLoading = false;
    let apps: LauncherApp[] = [];

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      executeFetch: (forceRefresh) => {
        const deferred = createDeferred<LauncherApp[]>();
        pendingRequests.push({ forceRefresh, deferred });
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
      },
      onAttemptStart: () => {
        errorMessage = null;
      },
      onSuccess: (result) => {
        apps = result;
      },
      onError: (error, token, isCurrent) => {
        errorEvents.push({ forceRefresh: token.forceRefresh, isCurrent });
        if (isCurrent) {
          errorMessage = String(error);
        }
      },
    });

    const pBoot = runFetch(false);
    const pManual = runFetch(true);

    // Prior startup fetch fails while manual refresh is queued
    pendingRequests[0].deferred.reject(new Error("QUERY_FAILED"));
    await Promise.resolve();
    await Promise.resolve();

    expect(errorEvents).toEqual([{ forceRefresh: false, isCurrent: false }]);
    expect(errorMessage).toBeNull();
    expect(pendingRequests).toHaveLength(2);
    expect(pendingRequests[1].forceRefresh).toBe(true);
    expect(isLoading).toBe(true);

    const recoveredApps = [makeWebApk("org.chromium.webapk.recovered")];
    pendingRequests[1].deferred.resolve(recoveredApps);
    await Promise.all([pBoot, pManual]);

    expect(apps).toEqual(recoveredApps);
    expect(errorMessage).toBeNull();
    expect(isLoading).toBe(false);
  });

  it("releases loading without infinite retries or unhandled rejections when the final request fails or throws synchronously", async () => {
    const coordinator = new AppsSyncCoordinator();
    const pendingRequests: Array<{ forceRefresh: boolean; deferred: Deferred<LauncherApp[]> }> = [];
    const errorEvents: Array<{ forceRefresh: boolean; isCurrent: boolean }> = [];
    let isLoading = false;

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      executeFetch: (forceRefresh) => {
        const deferred = createDeferred<LauncherApp[]>();
        pendingRequests.push({ forceRefresh, deferred });
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
      },
      onSuccess: () => {},
      onError: (_error, token, isCurrent) => {
        errorEvents.push({ forceRefresh: token.forceRefresh, isCurrent });
      },
    });

    const pBoot = runFetch(false);
    const pManual = runFetch(true);

    pendingRequests[0].deferred.reject(new Error("FIRST_FAIL"));
    await Promise.resolve();
    await Promise.resolve();
    expect(pendingRequests).toHaveLength(2);

    // Queued force refresh also fails -> must stop without retrying and release loading
    pendingRequests[1].deferred.reject(new Error("SECOND_FAIL"));
    await Promise.all([pBoot, pManual]);

    expect(pendingRequests).toHaveLength(2);
    expect(errorEvents).toEqual([
      { forceRefresh: false, isCurrent: false },
      { forceRefresh: true, isCurrent: true },
    ]);
    expect(isLoading).toBe(false);

    // Verify synchronous throw inside executeFetch also releases loading and allows subsequent fetches
    let syncErrorCount = 0;
    const syncCoordinator = new AppsSyncCoordinator();
    let shouldThrowSync = true;
    let syncLoading = false;
    let syncSuccessCount = 0;
    const syncRunner = createAppsFetchRunner<LauncherApp[]>({
      coordinator: syncCoordinator,
      executeFetch: () => {
        if (shouldThrowSync) {
          throw new Error("SYNC_THROW");
        }
        return Promise.resolve([makeWebApk("org.chromium.webapk.ok")]);
      },
      onLoadingChange: (loading) => {
        syncLoading = loading;
      },
      onSuccess: () => {
        syncSuccessCount += 1;
      },
      onError: () => {
        syncErrorCount += 1;
      },
    });

    await syncRunner(true);
    expect(syncErrorCount).toBe(1);
    expect(syncLoading).toBe(false);

    shouldThrowSync = false;
    await syncRunner(true);
    expect(syncSuccessCount).toBe(1);
    expect(syncLoading).toBe(false);
  });

  it("aborts queued force refresh and ignores callbacks when unmounted mid-flight", async () => {
    const coordinator = new AppsSyncCoordinator();
    const pendingRequests: Array<{ forceRefresh: boolean; deferred: Deferred<LauncherApp[]> }> = [];
    let unmounted = false;
    let isLoading = false;
    let successCount = 0;
    let discardedCount = 0;
    let errorCount = 0;

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      isUnmounted: () => unmounted,
      executeFetch: (forceRefresh) => {
        const deferred = createDeferred<LauncherApp[]>();
        pendingRequests.push({ forceRefresh, deferred });
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
      },
      onSuccess: () => {
        successCount += 1;
      },
      onDiscarded: () => {
        discardedCount += 1;
      },
      onError: () => {
        errorCount += 1;
      },
    });

    const pBoot = runFetch(false);
    const pManual = runFetch(true);
    expect(isLoading).toBe(true);
    expect(pendingRequests).toHaveLength(1);

    // Simulate component unmount while startup request is still pending and force refresh is queued
    unmounted = true;
    coordinator.invalidatePending();

    // New fetch requests after unmount must be ignored immediately
    await runFetch(true);
    expect(pendingRequests).toHaveLength(1);

    // When the in-flight promise eventually resolves, no callbacks or queued fetch may run
    pendingRequests[0].deferred.resolve([makeWebApk("org.chromium.webapk.late")]);
    await Promise.all([pBoot, pManual]);

    expect(pendingRequests).toHaveLength(1);
    expect(successCount).toBe(0);
    expect(discardedCount).toBe(0);
    expect(errorCount).toBe(0);
    expect(isLoading).toBe(false);
  });

  it("aborts queued force refresh on unmount even if invalidatePending was not called and the in-flight request rejects", async () => {
    const coordinator = new AppsSyncCoordinator();
    const pendingRequests: Array<{ forceRefresh: boolean; deferred: Deferred<LauncherApp[]> }> = [];
    let unmounted = false;
    let isLoading = false;
    let errorCount = 0;

    const runFetch = createAppsFetchRunner<LauncherApp[]>({
      coordinator,
      isUnmounted: () => unmounted,
      executeFetch: (forceRefresh) => {
        const deferred = createDeferred<LauncherApp[]>();
        pendingRequests.push({ forceRefresh, deferred });
        return deferred.promise;
      },
      onLoadingChange: (loading) => {
        isLoading = loading;
      },
      onSuccess: () => {},
      onError: () => {
        errorCount += 1;
      },
    });

    const pBoot = runFetch(false);
    const pManual = runFetch(true);

    unmounted = true;
    pendingRequests[0].deferred.reject(new Error("LATE_FAILURE"));
    await Promise.all([pBoot, pManual]);

    expect(pendingRequests).toHaveLength(1);
    expect(errorCount).toBe(0);
    expect(isLoading).toBe(false);
  });

  it("discards older-generation fetch when a new auto-sync event arrives mid-flight and runs follow-up with merged packages", async () => {
    const coordinator = new AppsSyncCoordinator();
    interface FetchRes {
      apps: LauncherApp[];
      changeSeq: number;
    }
    const pendingRequests: Array<{ deferred: Deferred<FetchRes> }> = [];
    const discardedTriggers: string[] = [];
    const appliedHistory: Array<{
      apps: LauncherApp[];
      packages: readonly string[];
      changeSeq: number;
    }> = [];

    const runFetch = createAppsFetchRunner<FetchRes>({
      coordinator,
      extractChangeSeq: (res) => res.changeSeq,
      executeFetch: () => {
        const deferred = createDeferred<FetchRes>();
        pendingRequests.push({ deferred });
        return deferred.promise;
      },
      onLoadingChange: () => {},
      onSuccess: (result, _token, _elapsed, ctx) => {
        appliedHistory.push({
          apps: result.apps,
          packages: ctx.effectiveChangedPackages,
          changeSeq: result.changeSeq,
        });
      },
      onDiscarded: (token) => {
        discardedTriggers.push(token.trigger);
      },
    });

    // 1. Auto sync #1 starts for pkgA (seq=1)
    const p1 = runFetch({ trigger: "auto", packages: ["com.example.pkgA"], changeSeq: 1 });
    expect(pendingRequests).toHaveLength(1);

    // 2. While #1 is still in flight, new event arrives for pkgB (seq=2)
    const p2 = runFetch({ trigger: "auto", packages: ["com.example.pkgB"], changeSeq: 2 });
    expect(pendingRequests).toHaveLength(1);

    // 3. Old generation #1 resolves with changeSeq=1 (< 2) -> must be discarded!
    pendingRequests[0].deferred.resolve({
      apps: [makeWebApk("org.chromium.webapk.old")],
      changeSeq: 1,
    });
    await Promise.resolve();
    await Promise.resolve();

    expect(discardedTriggers).toEqual(["auto"]);
    expect(appliedHistory).toHaveLength(0);
    expect(pendingRequests).toHaveLength(2);

    // 4. Follow-up auto sync #2 resolves with changeSeq=2 -> applied with BOTH pkgA and pkgB
    const freshApps = [makeWebApk("org.chromium.webapk.new")];
    pendingRequests[1].deferred.resolve({ apps: freshApps, changeSeq: 2 });
    await Promise.all([p1, p2]);

    expect(appliedHistory).toHaveLength(1);
    expect(appliedHistory[0].apps).toEqual(freshApps);
    expect(appliedHistory[0].changeSeq).toBe(2);
    expect(new Set(appliedHistory[0].packages)).toEqual(
      new Set(["com.example.pkgA", "com.example.pkgB"]),
    );
  });

  it("skips redundant follow-up auto-sync when in-flight fetch already captured >= queued changeSeq while preserving package invalidation", async () => {
    const coordinator = new AppsSyncCoordinator();
    interface FetchRes {
      apps: LauncherApp[];
      changeSeq: number;
    }
    const pendingRequests: Array<{ deferred: Deferred<FetchRes> }> = [];
    const appliedPackages: string[][] = [];

    const runFetch = createAppsFetchRunner<FetchRes>({
      coordinator,
      extractChangeSeq: (res) => res.changeSeq,
      executeFetch: () => {
        const deferred = createDeferred<FetchRes>();
        pendingRequests.push({ deferred });
        return deferred.promise;
      },
      onLoadingChange: () => {},
      onSuccess: (_result, _token, _elapsed, ctx) => {
        appliedPackages.push([...ctx.effectiveChangedPackages]);
      },
    });

    const pInitial = runFetch(false);
    const pQueuedAuto = runFetch({
      trigger: "auto",
      packages: ["com.example.alreadyIncluded"],
      changeSeq: 2,
    });

    // Initial fetch started at baseChangeSeq=2 (already includes changeSeq=2)
    pendingRequests[0].deferred.resolve({ apps: [], changeSeq: 2 });
    await Promise.all([pInitial, pQueuedAuto]);

    expect(pendingRequests).toHaveLength(1);
    expect(appliedPackages).toEqual([["com.example.alreadyIncluded"]]);
  });

  it("resumes interrupted WebAPK summary revalidation when an unrelated normal app updates mid-flight, and skips WebAPK IPC once settled", () => {
    const coordinator = new AppsSyncCoordinator();

    // 1. Initial list fetch completes on generation 1 and marks full WebAPK revalidation needed
    const bootToken = coordinator.beginListFetch(false)!;
    coordinator.finishListFetchWithNext(bootToken);
    coordinator.markWebApkRevalidationNeeded({ full: true });

    const initialTargets = coordinator.getPendingWebApkRevalidationTargets([
      "org.chromium.webapk.a",
      "org.chromium.webapk.b",
    ]);
    expect(initialTargets.isFullRevalidation).toBe(true);
    expect(new Set(initialTargets.packages)).toEqual(
      new Set(["org.chromium.webapk.a", "org.chromium.webapk.b"]),
    );

    const inFlightSummaryToken = coordinator.beginSummaryRevalidation(bootToken.listGeneration, {
      targetPackages: initialTargets.packages,
      isFullRevalidation: initialTargets.isFullRevalidation,
    })!;

    // 2. While WebAPK summary revalidation is in flight, an UNRELATED normal app updates -> generation 2
    const normalAutoToken = coordinator.beginAutoListFetch({
      packages: ["com.example.calculator"],
      changeSeq: 1,
    })!;
    expect(coordinator.isCurrentSummaryRequest(inFlightSummaryToken)).toBe(false);
    coordinator.finishListFetchWithNext(normalAutoToken);

    // Stale summary returns and is discarded (markWebApkRevalidationCompleted is NOT called)
    coordinator.markWebApkRevalidationCompleted(inFlightSummaryToken);

    // Because initial WebAPK revalidation was discarded, targets MUST remain pending and resume on gen 2!
    const resumedTargets = coordinator.getPendingWebApkRevalidationTargets([
      "org.chromium.webapk.a",
      "org.chromium.webapk.b",
    ]);
    expect(resumedTargets.isFullRevalidation).toBe(true);
    expect(new Set(resumedTargets.packages)).toEqual(
      new Set(["org.chromium.webapk.a", "org.chromium.webapk.b"]),
    );

    // 3. Resumed WebAPK summary revalidation completes cleanly on generation 2
    const gen2SummaryToken = coordinator.beginSummaryRevalidation(normalAutoToken.listGeneration, {
      targetPackages: resumedTargets.packages,
      isFullRevalidation: resumedTargets.isFullRevalidation,
    })!;
    coordinator.markWebApkRevalidationCompleted(gen2SummaryToken);

    // 4. Subsequent unrelated normal app update on generation 3 must NOT re-fetch WebAPK summaries!
    const normalAutoToken2 = coordinator.beginAutoListFetch({
      packages: ["com.example.notes"],
      changeSeq: 2,
    })!;
    coordinator.finishListFetchWithNext(normalAutoToken2);
    const nextTargets = coordinator.getPendingWebApkRevalidationTargets([
      "org.chromium.webapk.a",
      "org.chromium.webapk.b",
    ]);
    expect(nextTargets.packages).toEqual([]);
    expect(nextTargets.isFullRevalidation).toBe(false);
  });

  it("preserves packages from a failed auto-sync into a queued follow-up auto-sync", async () => {
    const coordinator = new AppsSyncCoordinator();
    interface FetchRes {
      apps: LauncherApp[];
      changeSeq: number;
    }
    const pendingRequests: Array<{ deferred: Deferred<FetchRes> }> = [];
    const currentErrors: boolean[] = [];
    const appliedPackages: string[][] = [];

    const runFetch = createAppsFetchRunner<FetchRes>({
      coordinator,
      extractChangeSeq: (res) => res.changeSeq,
      executeFetch: () => {
        const deferred = createDeferred<FetchRes>();
        pendingRequests.push({ deferred });
        return deferred.promise;
      },
      onLoadingChange: () => {},
      onSuccess: (_res, _token, _elapsed, ctx) => {
        appliedPackages.push([...ctx.effectiveChangedPackages]);
      },
      onError: (_err, _token, isCurrent) => {
        currentErrors.push(isCurrent);
      },
    });

    const p1 = runFetch({ trigger: "auto", packages: ["com.example.pkg1"], changeSeq: 1 });
    const p2 = runFetch({ trigger: "auto", packages: ["com.example.pkg2"], changeSeq: 2 });

    // First auto-sync rejects while second is already queued -> error is non-current and pkg1 merges into #2
    pendingRequests[0].deferred.reject(new Error("TEMP_FAIL"));
    await Promise.resolve();
    await Promise.resolve();

    expect(currentErrors).toEqual([false]);
    expect(pendingRequests).toHaveLength(2);

    pendingRequests[1].deferred.resolve({ apps: [], changeSeq: 2 });
    await Promise.all([p1, p2]);

    expect(appliedPackages).toHaveLength(1);
    expect(new Set(appliedPackages[0])).toEqual(new Set(["com.example.pkg1", "com.example.pkg2"]));
  });
});
