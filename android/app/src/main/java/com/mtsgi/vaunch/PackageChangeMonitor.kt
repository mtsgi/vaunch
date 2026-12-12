package com.mtsgi.vaunch

import android.content.Context
import android.content.pm.LauncherApps
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle

/**
 * プロセス単位シングルトンとして LauncherApps.Callback を購読し、
 * 現在のユーザープロファイルにおけるアプリ追加・削除・更新・利用可能状態変化を監視する。
 *
 * - 常駐サービスや定期ポーリングは導入せず、プロセス生存中の標準インプロセスコールバックのみを使用する。
 * - 監視登録に失敗した場合は限定的なライフサイクル境界（VaunchApplication / MainActivity / consumePending）でのみ再試行する。
 * - コールバック受信直後に先読みキャッシュ無効化および #7 アイコンキャッシュ 2 段階無効化を先行実行し、
 *   フォアグラウンド中のみデバウンス後に Capacitor Push 送出、バックグラウンド中・未接続時は未 Ack ジャーナルへ集約保留する。
 * - 診断ログ (VaunchPerf) には機微情報（パッケージ名・アプリ名・URL・例外メッセージ）を一切出力しない。
 */
object PackageChangeMonitor {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val aggregator = PackageChangeAggregator()
    private val monitorLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var registered: Boolean = false

    @Volatile
    private var hadRegistrationFailure: Boolean = false

    @Volatile
    private var activePlugin: LauncherPlugin? = null

    private var selfPackageName: String = ""
    private var callbackInstance: LauncherApps.Callback? = null
    private var pendingFlushRunnable: Runnable? = null

    fun currentChangeSeq(): Long = aggregator.currentChangeSeq()

    fun isMonitoring(): Boolean = registered

    /**
     * LauncherApps.Callback をプロセスにつき 1 回登録する。
     * 初回失敗時のみ、限定的なライフサイクル境界（onCreate / onStart / consumePendingAppsChanged）から再試行する。
     */
    fun ensureRegistered(context: Context, source: String): Boolean {
        val applicationContext = context.applicationContext
        if (registered) {
            return true
        }

        synchronized(monitorLock) {
            if (registered) {
                return true
            }
            appContext = applicationContext
            selfPackageName = applicationContext.packageName

            val launcherApps = applicationContext.getSystemService(LauncherApps::class.java)
            if (launcherApps == null) {
                hadRegistrationFailure = true
                PerfTracker.log(
                    "native.pkgMonitorInit",
                    fields = arrayOf(
                        "registered" to false,
                        "source" to source,
                        "error" to "ServiceUnavailable",
                    ),
                )
                return false
            }

            val callback = createCallback(applicationContext)
            return try {
                launcherApps.registerCallback(callback, mainHandler)
                callbackInstance = callback
                registered = true
                val recoveredFromFailure = hadRegistrationFailure
                hadRegistrationFailure = false
                PerfTracker.log(
                    "native.pkgMonitorInit",
                    fields = arrayOf(
                        "registered" to true,
                        "source" to source,
                        "recovered" to recoveredFromFailure,
                    ),
                )
                if (recoveredFromFailure) {
                    // 未監視期間の取りこぼしを安全に回収するため、合成フル再同期を 1 件積む
                    val outcome = aggregator.recordSyntheticFullResync(SystemClock.elapsedRealtime())
                    LauncherAppRepository.invalidatePrefetch()
                    IconCacheManager.invalidateVersionCacheIfInitialized()
                    outcome.scheduleDelayMs?.let { scheduleDebouncedFlush(it) }
                }
                true
            } catch (e: Exception) {
                hadRegistrationFailure = true
                PerfTracker.log(
                    "native.pkgMonitorInit",
                    fields = arrayOf(
                        "registered" to false,
                        "source" to source,
                        "error" to e.javaClass.simpleName,
                    ),
                )
                false
            }
        }
    }

    fun attachPlugin(
        context: Context,
        plugin: LauncherPlugin,
        activityId: String?,
        isActivityStarted: Boolean,
    ) {
        ensureRegistered(context, source = "plugin_load")
        synchronized(monitorLock) {
            activePlugin = plugin
        }
        val action = aggregator.syncForegroundState(
            activityId = activityId,
            isStarted = isActivityStarted,
            nowMs = SystemClock.elapsedRealtime(),
            resetPushCursor = true,
        )
        handleForegroundAction(action, trigger = "plugin_attach")
    }

    fun detachPlugin(plugin: LauncherPlugin) {
        synchronized(monitorLock) {
            if (activePlugin === plugin) {
                activePlugin = null
                cancelScheduledFlushLocked()
            }
        }
        aggregator.onPluginDetached()
    }

    fun onActivityForeground(context: Context, activityId: String) {
        ensureRegistered(context, source = "activity_foreground")
        val action = aggregator.syncForegroundState(
            activityId = activityId,
            isStarted = true,
            nowMs = SystemClock.elapsedRealtime(),
        )
        handleForegroundAction(action, trigger = "foreground_flush")
    }

    fun onActivityBackground(activityId: String) {
        aggregator.onActivityBackground(activityId)
        synchronized(monitorLock) {
            cancelScheduledFlushLocked()
        }
    }

    fun onActivityDestroyed(activityId: String) {
        aggregator.onActivityDestroyed(activityId)
        synchronized(monitorLock) {
            if (!aggregator.isForeground()) {
                cancelScheduledFlushLocked()
            }
        }
    }

    /**
     * JS リスナー登録直後の初期回収。
     * WebView 復旧後に MainActivity.onStart() が再実行されない場合も、現在の STARTED 状態から監視を復元する。
     */
    fun consumePendingBatch(
        context: Context,
        plugin: LauncherPlugin,
        appliedSeq: Long?,
        activityId: String?,
        isActivityStarted: Boolean,
    ): PackageChangeBatch? {
        ensureRegistered(context, source = "pending_consume")
        synchronized(monitorLock) {
            if (activePlugin == null) {
                activePlugin = plugin
            }
            cancelScheduledFlushLocked()
        }
        aggregator.syncForegroundState(
            activityId = activityId,
            isStarted = isActivityStarted,
            nowMs = SystemClock.elapsedRealtime(),
        )
        val batch = aggregator.consumePendingBatch(appliedSeq)
        if (batch != null) {
            PerfTracker.log(
                "native.pkgBatchDispatch",
                fields = arrayOf(
                    "seq" to batch.seq,
                    "reasons" to batch.reasons.joinToString("|"),
                    "pkgCount" to batch.packageCount,
                    "eventCount" to batch.eventCount,
                    "webApk" to batch.webApkAffected,
                    "overflowed" to batch.overflowed,
                    "delivered" to true,
                    "trigger" to "pending_consume",
                ),
            )
        }
        return batch
    }

    fun ackAppliedSeq(appliedSeq: Long): Boolean {
        return aggregator.ackChangeSeq(appliedSeq)
    }

    private fun createCallback(applicationContext: Context): LauncherApps.Callback {
        val myUser = Process.myUserHandle()
        return object : LauncherApps.Callback() {
            override fun onPackageAdded(packageName: String, user: UserHandle) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.ADDED, listOf(packageName), replacing = false)
            }

            override fun onPackageRemoved(packageName: String, user: UserHandle) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.REMOVED, listOf(packageName), replacing = false)
            }

            override fun onPackageChanged(packageName: String, user: UserHandle) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.CHANGED, listOf(packageName), replacing = false)
            }

            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.AVAILABLE, packageNames.asList(), replacing = replacing)
            }

            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.UNAVAILABLE, packageNames.asList(), replacing = replacing)
            }

            override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.SUSPENDED, packageNames.asList(), replacing = false)
            }

            override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) {
                handleCallbackEvent(applicationContext, myUser, user, AppChangeReason.UNSUSPENDED, packageNames.asList(), replacing = false)
            }
        }
    }

    private fun handleCallbackEvent(
        applicationContext: Context,
        expectedUser: UserHandle,
        eventUser: UserHandle,
        reason: AppChangeReason,
        rawPackages: Collection<String>,
        replacing: Boolean,
    ) {
        // 仕事用プロファイル等は今回の対象外（現在のユーザープロファイルのみ処理）
        if (eventUser != expectedUser) {
            return
        }

        val filtered = ArrayList<String>(rawPackages.size)
        for (raw in rawPackages) {
            val pkg = raw.trim()
            if (pkg.isNotEmpty() && pkg != selfPackageName) {
                filtered.add(pkg)
            }
        }
        if (filtered.isEmpty()) {
            return
        }

        // 先読みスナップショットと #7 アイコンキャッシュを即座に整合させる（ディスク I/O は非同期）
        LauncherAppRepository.invalidatePrefetch()
        if (filtered.size > PackageChangeAggregator.DEFAULT_MAX_TRACKED_PACKAGES) {
            IconCacheManager.invalidateVersionCacheIfInitialized()
        } else {
            IconCacheManager.invalidatePackagesImmediateThenDiskAsync(applicationContext, filtered)
        }

        val nowMs = SystemClock.elapsedRealtime()
        val outcome = aggregator.recordEvent(
            reason = reason,
            packages = filtered,
            replacing = replacing,
            nowMs = nowMs,
        )
        if (!outcome.recorded) {
            return
        }

        PerfTracker.log(
            "native.pkgEvent",
            fields = arrayOf(
                "seq" to outcome.seq,
                "reason" to reason.wireValue,
                "pkgCount" to outcome.acceptedPackageCount,
                "replacing" to replacing,
                "webApk" to outcome.webApkAffected,
                "fg" to outcome.isForeground,
                "pendingEvents" to outcome.pendingEventCount,
                "overflowed" to outcome.overflowedNow,
            ),
        )

        outcome.scheduleDelayMs?.let { delayMs ->
            scheduleDebouncedFlush(delayMs)
        }
    }

    private fun handleForegroundAction(action: ForegroundSyncAction, trigger: String) {
        when (action.kind) {
            ForegroundSyncActionKind.NONE -> Unit
            ForegroundSyncActionKind.FLUSH_NOW -> {
                synchronized(monitorLock) {
                    cancelScheduledFlushLocked()
                }
                mainHandler.post {
                    flushToPluginIfReady(trigger = trigger)
                }
            }
            ForegroundSyncActionKind.SCHEDULE_DELAYED -> {
                scheduleDebouncedFlush(action.delayMs, trigger = trigger)
            }
        }
    }

    private fun scheduleDebouncedFlush(delayMs: Long, trigger: String = "debounce") {
        synchronized(monitorLock) {
            cancelScheduledFlushLocked()
            val runnable = Runnable {
                synchronized(monitorLock) {
                    pendingFlushRunnable = null
                }
                flushToPluginIfReady(trigger = trigger)
            }
            pendingFlushRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
        }
    }

    private fun cancelScheduledFlushLocked() {
        val existing = pendingFlushRunnable
        if (existing != null) {
            mainHandler.removeCallbacks(existing)
            pendingFlushRunnable = null
        }
    }

    private fun flushToPluginIfReady(trigger: String) {
        val batch = aggregator.peekPushBatch() ?: return
        val plugin = synchronized(monitorLock) { activePlugin }
        val delivered = plugin?.dispatchAppsChanged(batch) == true
        if (delivered) {
            // 連打抑止のため Push カーソルのみ進め、未 Ack ジャーナルは JS からの ackAppliedSeq() まで保持する
            aggregator.markBatchPushed(batch.seq)
        }
        PerfTracker.log(
            "native.pkgBatchDispatch",
            fields = arrayOf(
                "seq" to batch.seq,
                "reasons" to batch.reasons.joinToString("|"),
                "pkgCount" to batch.packageCount,
                "eventCount" to batch.eventCount,
                "webApk" to batch.webApkAffected,
                "overflowed" to batch.overflowed,
                "delivered" to delivered,
                "trigger" to trigger,
            ),
        )
    }
}
