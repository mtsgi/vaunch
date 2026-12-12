package com.mtsgi.vaunch

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.SystemClock
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class IconBatchOutcome(
    val entries: Map<String, IconResolveResult>,
    val requestedCount: Int,
    val memHits: Int,
    val diskHits: Int,
    val renderedCount: Int,
    val notFoundCount: Int,
    val unavailableCount: Int,
    val errorCount: Int,
    val staleCount: Int,
    val elapsedMs: Long,
)

/**
 * プロセス内で共有するアプリアイコンの 2 層キャッシュ・専用スレッドプールマネージャ。
 * - 専用 2 スレッドプール (vaunch-icon-worker) を用い、getApps() / メタデータ / 設定 I/O をブロックしない。
 * - L1 (2MB WebP ByteArray LRU) + L2 (cacheDir/vaunch_icons 8MB / 500 件 + 永続インデックス index.v1)。
 * - WebView レンダラー終了・Activity 再生成後もプロセス内キャッシュを安全に維持し、新 WebView から即配信可能。
 */
object IconCacheManager {
    private const val L1_MAX_BYTES = 2 * 1024 * 1024
    private const val CACHE_DIR_NAME = "vaunch_icons"
    private const val WORKER_THREAD_COUNT = 2
    const val MAX_BATCH_SIZE = 32

    private val threadSeq = AtomicInteger(0)
    private val workerPool: ExecutorService = Executors.newFixedThreadPool(WORKER_THREAD_COUNT) { runnable ->
        Thread(runnable, "vaunch-icon-worker-${threadSeq.incrementAndGet()}").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private val initLock = Any()

    @Volatile
    private var coordinatorInstance: IconCacheCoordinator? = null

    private fun getCoordinator(context: Context): IconCacheCoordinator {
        val existing = coordinatorInstance
        if (existing != null) {
            return existing
        }
        return synchronized(initLock) {
            coordinatorInstance ?: createCoordinator(context.applicationContext).also {
                coordinatorInstance = it
            }
        }
    }

    private fun createCoordinator(appContext: Context): IconCacheCoordinator {
        val cacheDir = File(appContext.cacheDir, CACHE_DIR_NAME)
        val diskStore = IconDiskCacheStore(directory = cacheDir)
        val memoryCache = ByteArrayLruCache(maxSizeBytes = L1_MAX_BYTES)
        return IconCacheCoordinator(
            diskStore = diskStore,
            memoryCache = memoryCache,
            versionProvider = { pkg -> IconRenderer.lookupPackageVersion(appContext, pkg) },
            iconRenderer = { componentName, maskShape ->
                IconRenderer.renderIcon(appContext, componentName, maskShape)
            },
        )
    }

    fun currentClearSeq(): Long {
        return coordinatorInstance?.currentClearSeq() ?: 0L
    }

    fun invalidateVersionCacheIfInitialized() {
        coordinatorInstance?.invalidateVersionCache()
    }

    fun resolveBatchAsync(
        context: Context,
        componentNames: List<String>,
        maskShape: IconMaskShape,
        forceRegenerate: Boolean,
        onSuccess: (IconBatchOutcome) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        val targets = componentNames
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(MAX_BATCH_SIZE)
            .toList()

        // ワーカーキューへ投入する「受付時点」の世代スナップショットをバッチ全体で共有する
        val coordinator = getCoordinator(appContext)
        val batchSnapshot = coordinator.captureBatchSnapshot(targets)

        workerPool.execute {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val results = coordinator.resolveBatch(
                    componentNames = targets,
                    maskShape = maskShape,
                    forceRegenerate = forceRegenerate,
                    batchSnapshot = batchSnapshot,
                )
                var memHits = 0
                var diskHits = 0
                var rendered = 0
                var notFound = 0
                var unavailable = 0
                var errors = 0
                var stale = 0

                for (outcome in results.values) {
                    when (outcome.status) {
                        IconResolveStatus.OK -> when (outcome.source) {
                            IconResolveSource.MEMORY_HIT -> memHits += 1
                            IconResolveSource.DISK_HIT -> diskHits += 1
                            IconResolveSource.RENDERED -> rendered += 1
                            IconResolveSource.NONE -> Unit
                        }
                        IconResolveStatus.NOT_FOUND -> notFound += 1
                        IconResolveStatus.UNAVAILABLE -> unavailable += 1
                        IconResolveStatus.ERROR -> errors += 1
                        IconResolveStatus.STALE -> stale += 1
                    }
                }

                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                onSuccess(
                    IconBatchOutcome(
                        entries = results,
                        requestedCount = targets.size,
                        memHits = memHits,
                        diskHits = diskHits,
                        renderedCount = rendered,
                        notFoundCount = notFound,
                        unavailableCount = unavailable,
                        errorCount = errors,
                        staleCount = stale,
                        elapsedMs = elapsedMs,
                    ),
                )
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    /**
     * WebView IO スレッドから直接呼び出し、URL 内の g (epoch) と r (revision) が一致する検証済み WebP を返す。
     */
    fun openVerifiedIconBytes(
        context: Context,
        hash: String,
        expectedEpoch: Long,
        expectedRevision: Long,
    ): ByteArray? {
        return try {
            getCoordinator(context).openVerifiedIconBytes(
                hash = hash,
                expectedEpoch = expectedEpoch,
                expectedRevision = expectedRevision,
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 手動更新 (forceRefresh) 開始時にセッション内バージョンキャッシュを無効化する。
     */
    fun invalidateVersionCache(context: Context) {
        getCoordinator(context).invalidateVersionCache()
    }

    /**
     * #5 (LauncherApps.Callback) 向け 2 段階パッケージ単位無効化 API。
     * - Phase 1（同期・ディスク I/O なし）: 世代加算・minValidPackageGen 更新・versionCache/L1 削除を即時実行し、
     *   L2 削除完了前の旧 L2 再利用や進行中バッチによる復活を遮断する。
     * - Phase 2（非同期ワーカー）: 旧世代 L2 ファイルのみ安全に削除する（先行生成された最新世代は保護）。
     */
    fun invalidatePackagesImmediateThenDiskAsync(context: Context, packageNames: Collection<String>) {
        if (packageNames.isEmpty()) {
            return
        }
        val appContext = context.applicationContext
        val targets = packageNames.toList()
        val coordinator = getCoordinator(appContext)
        val token = coordinator.beginInvalidatePackages(targets)
        if (token.isEmpty()) {
            return
        }
        workerPool.execute {
            try {
                val removed = coordinator.completeInvalidatePackagesDisk(token)
                PerfTracker.log(
                    "native.iconCacheInvalidate",
                    fields = arrayOf(
                        "packages" to targets.size,
                        "removed" to removed,
                    ),
                )
            } catch (_: Exception) {
                // 無効化失敗で本体動作を妨げない
            }
        }
    }

    /**
     * 互換ラッパ: 2 段階パッケージ無効化へ委譲する。
     */
    fun invalidatePackagesAsync(context: Context, packageNames: Collection<String>) {
        invalidatePackagesImmediateThenDiskAsync(context, packageNames)
    }

    /**
     * 正常な getApps() 完了直後（JS 返却前）にディスク I/O なしで最新の正規アクティブ一覧を記録する。
     * snapshotChangeSeq / snapshotQueryOrderSeq / currentChangeSeq により古い一覧結果による巻き戻しを防ぐ。
     */
    fun recordAuthoritativeAppList(
        context: Context,
        activeComponents: List<String>,
        expectedClearSeq: Long,
        snapshotChangeSeq: Long? = null,
        snapshotQueryOrderSeq: Long? = null,
        currentChangeSeq: Long? = null,
    ): Long? {
        return getCoordinator(context).recordAuthoritativeAppList(
            activeComponents = activeComponents,
            expectedClearSeq = expectedClearSeq,
            snapshotChangeSeq = snapshotChangeSeq,
            snapshotQueryOrderSeq = snapshotQueryOrderSeq,
            currentChangeSeq = currentChangeSeq,
        )
    }

    /**
     * 正常な getApps() 完了後にのみ呼び出し、一覧から消失したアプリの孤立ディスクキャッシュを安全に掃除する。
     */
    fun pruneDiskOrphansAsync(
        context: Context,
        activeComponents: List<String>,
        expectedActiveListEpoch: Long,
        expectedClearSeq: Long,
        snapshotChangeSeq: Long? = null,
        currentChangeSeqProvider: (() -> Long)? = null,
    ) {
        val appContext = context.applicationContext
        workerPool.execute {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val result = getCoordinator(appContext).pruneDiskOrphans(
                    activeComponents = activeComponents,
                    expectedActiveListEpoch = expectedActiveListEpoch,
                    expectedClearSeq = expectedClearSeq,
                    snapshotChangeSeq = snapshotChangeSeq,
                    currentChangeSeq = currentChangeSeqProvider?.invoke(),
                )
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                if (result.prunedFiles > 0 || result.skippedDueToEpochChange) {
                    PerfTracker.log(
                        "native.iconCachePrune",
                        fields = arrayOf(
                            "prunedFiles" to result.prunedFiles,
                            "prunedBytes" to result.prunedBytes,
                            "remainingFiles" to result.remainingFiles,
                            "remainingBytes" to result.remainingBytes,
                            "skippedEpoch" to result.skippedDueToEpochChange,
                            "elapsedMs" to elapsedMs,
                        ),
                    )
                }
            } catch (e: Exception) {
                PerfTracker.log(
                    "native.iconCachePruneFailed",
                    fields = arrayOf("error" to e.javaClass.simpleName),
                )
            }
        }
    }

    fun clearAllAsync(
        context: Context,
        onSuccess: (IconCacheClearResult) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        val coordinator = getCoordinator(appContext)
        // キュー待機中および処理中バッチをディスク I/O なしで即座に STALE 化する
        coordinator.beginClear()
        try {
            workerPool.execute {
                try {
                    val result = coordinator.completeClear()
                    onSuccess(result)
                } catch (e: Exception) {
                    onError(e)
                }
            }
        } catch (e: Exception) {
            coordinator.abortBeginClear()
            onError(e)
        }
    }

    fun getStatsAsync(
        context: Context,
        onSuccess: (IconCacheStats) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        workerPool.execute {
            try {
                val stats = getCoordinator(appContext).stats()
                onSuccess(stats)
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        val coordinator = coordinatorInstance ?: return
        val result = when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> {
                coordinator.evictAllMemory()
            }
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> {
                coordinator.trimMemoryToHalf()
            }
            else -> return
        }
        if (result.evictedBytes > 0L) {
            PerfTracker.log(
                "native.iconCacheTrim",
                fields = arrayOf(
                    "level" to PerfDiagnostics.formatTrimMemoryLevel(level),
                    "evictedBytes" to result.evictedBytes,
                    "remainingBytes" to result.remainingBytes,
                    "remainingEntries" to result.remainingEntries,
                ),
            )
        }
    }

    fun onLowMemory() {
        val coordinator = coordinatorInstance ?: return
        val result = coordinator.evictAllMemory()
        if (result.evictedBytes > 0L) {
            PerfTracker.log(
                "native.iconCacheTrim",
                fields = arrayOf(
                    "level" to "ON_LOW_MEMORY",
                    "evictedBytes" to result.evictedBytes,
                    "remainingBytes" to result.remainingBytes,
                    "remainingEntries" to result.remainingEntries,
                ),
            )
        }
    }
}
