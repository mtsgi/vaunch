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

    private var activePluginId: Long? = null
    private var selfPackageName: String = ""
    private var callbackInstance: LauncherApps.Callback? = null
    private var pendingFlushRunnable: Runnable? = null

    fun currentChangeSeq(): Long = aggregator.currentChangeSeq()

    fun isMonitoring(): Boolean = registered

    fun allocatePluginId(): Long = aggregator.allocatePluginId()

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
                    outcome.scheduleDelayMs?.let { scheduleDebouncedFlushLocked(it) }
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
        pluginId: Long,
        plugin: LauncherPlugin,
        activityId: String?,
        isActivityStarted: Boolean,
    ) {
        ensureRegistered(context, source = "plugin_load")
        synchronized(monitorLock) {
            activePlugin = plugin
            activePluginId = pluginId
            val action = aggregator.attachPlugin(
                pluginId = pluginId,
                activityId = activityId,
                isStarted = isActivityStarted,
                nowMs = SystemClock.elapsedRealtime(),
            )
            handleForegroundActionLocked(action, trigger = "plugin_attach")
        }
    }

    fun detachPlugin(pluginId: Long, plugin: LauncherPlugin) {
        if (pluginId <= 0L) {
            return
        }
        synchronized(monitorLock) {
            // 現在のアクティブプラグインと参照・ID が一致する場合のみ切断・タイマー停止を行う
            // （新プラグイン接続後に遅れて破棄された旧プラグインは完全 no-op）
            if (activePlugin === plugin && activePluginId == pluginId) {
                activePlugin = null
                activePluginId = null
                if (aggregator.detachPlugin(pluginId)) {
                    cancelScheduledFlushLocked()
                }
            }
        }
    }

    fun onActivityForeground(context: Context, activityId: String) {
        ensureRegistered(context, source = "activity_foreground")
        synchronized(monitorLock) {
            val action = aggregator.syncForegroundState(
                activityId = activityId,
                isStarted = true,
                nowMs = SystemClock.elapsedRealtime(),
            )
            handleForegroundActionLocked(action, trigger = "foreground_flush")
        }
    }

    fun onActivityBackground(activityId: String) {
        synchronized(monitorLock) {
            // 実際に現在のフォアグラウンド Activity がバックグラウンドへ遷移した場合のみタイマーを停止する
            // （新 Activity 開始後に届いた旧 Activity の onStop で新 Activity のデバウンスを止めない）
            if (aggregator.onActivityBackground(activityId)) {
                cancelScheduledFlushLocked()
            }
        }
    }

    fun onActivityDestroyed(activityId: String) {
        synchronized(monitorLock) {
            if (aggregator.onActivityDestroyed(activityId)) {
                cancelScheduledFlushLocked()
            }
        }
    }

    /**
     * JS リスナー登録直後の初期回収（非破壊的）。
     * - ジャーナルの削除は行わず、明示的な ackAppliedSeq() のみで刈り込む。
     * - 旧プラグインからの遅延呼び出しは無視し、新しい接続状態・タイマーへ影響させない。
     * - WebView 復旧後に MainActivity.onStart() が再実行されない場合も、現在の STARTED 状態から監視を復元する。
     */
    fun consumePendingBatch(
        context: Context,
        pluginId: Long,
        plugin: LauncherPlugin,
        activityId: String?,
        isActivityStarted: Boolean,
    ): PackageChangeBatch? {
        if (pluginId <= 0L) {
            return null
        }
        val isCurrentActive = synchronized(monitorLock) {
            activePlugin === plugin && activePluginId == pluginId
        }
        if (!isCurrentActive) {
            return null
        }

        ensureRegistered(context, source = "pending_consume")

        val outcome = synchronized(monitorLock) {
            if (activePlugin !== plugin || activePluginId != pluginId) {
                return null
            }
            val result = aggregator.consumePendingBatchForPlugin(
                pluginId = pluginId,
                activityId = activityId,
                isStarted = isActivityStarted,
                nowMs = SystemClock.elapsedRealtime(),
            )
            if (result.accepted && result.shouldCancelScheduledFlush) {
                cancelScheduledFlushLocked()
            }
            result
        }

        val batch = if (outcome.accepted) outcome.batch else null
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

    fun ackAppliedSeq(pluginId: Long, plugin: LauncherPlugin, appliedSeq: Long): Boolean {
        if (pluginId <= 0L || appliedSeq <= 0L) {
            return false
        }
        synchronized(monitorLock) {
            if (activePlugin !== plugin || activePluginId != pluginId) {
                return false
            }
            return aggregator.ackChangeSeqForPlugin(pluginId, appliedSeq)
        }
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
        val outcome = synchronized(monitorLock) {
            val recorded = aggregator.recordEvent(
                reason = reason,
                packages = filtered,
                replacing = replacing,
                nowMs = nowMs,
            )
            if (recorded.recorded) {
                recorded.scheduleDelayMs?.let { delayMs ->
                    scheduleDebouncedFlushLocked(delayMs)
                }
            }
            recorded
        }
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
    }

    private fun handleForegroundActionLocked(action: ForegroundSyncAction, trigger: String) {
        when (action.kind) {
            ForegroundSyncActionKind.NONE -> Unit
            ForegroundSyncActionKind.FLUSH_NOW -> {
                scheduleDebouncedFlushLocked(0L, trigger = trigger)
            }
            ForegroundSyncActionKind.SCHEDULE_DELAYED -> {
                scheduleDebouncedFlushLocked(action.delayMs, trigger = trigger)
            }
        }
    }

    private fun scheduleDebouncedFlushLocked(delayMs: Long, trigger: String = "debounce") {
        cancelScheduledFlushLocked()
        lateinit var runnable: Runnable
        runnable = Runnable {
            synchronized(monitorLock) {
                if (pendingFlushRunnable === runnable) {
                    pendingFlushRunnable = null
                }
            }
            flushToPluginIfReady(trigger = trigger)
        }
        pendingFlushRunnable = runnable
        val clampedDelay = delayMs.coerceAtLeast(0L)
        if (clampedDelay == 0L) {
            mainHandler.post(runnable)
        } else {
            mainHandler.postDelayed(runnable, clampedDelay)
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
        val (plugin, pluginId, batch) = synchronized(monitorLock) {
            val currentPlugin = activePlugin ?: return
            val currentPluginId = activePluginId ?: return
            val candidateBatch = aggregator.peekPushBatch() ?: return
            Triple(currentPlugin, currentPluginId, candidateBatch)
        }
        val delivered = plugin.dispatchAppsChanged(batch)
        if (delivered) {
            synchronized(monitorLock) {
                // 送出完了時点でも同一アクティブプラグインである場合のみ Push カーソルを進める
                if (activePlugin === plugin && activePluginId == pluginId) {
                    // 連打抑止のため Push カーソルのみ進め、未 Ack ジャーナルは JS からの ackAppliedSeq() まで保持する
                    aggregator.markBatchPushed(batch.seq)
                }
            }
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
