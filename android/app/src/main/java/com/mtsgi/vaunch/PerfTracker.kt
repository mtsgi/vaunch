package com.mtsgi.vaunch

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

private class SharedPrefsCrashTimestampStore(context: Context) : CrashTimestampStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun loadTimestamps(): List<Long> {
        return PerfDiagnostics.decodeCrashTimestamps(prefs.getString(KEY_CRASH_TIMESTAMPS, null))
    }

    override fun saveTimestamps(timestamps: List<Long>) {
        // クラッシュ直後のプロセス終了でも履歴が残るよう同期 commit を行う（クラッシュ発生時のみ呼ばれる）
        prefs.edit().putString(KEY_CRASH_TIMESTAMPS, PerfDiagnostics.encodeCrashTimestamps(timestamps)).commit()
    }

    override fun clear() {
        prefs.edit().remove(KEY_CRASH_TIMESTAMPS).commit()
    }

    companion object {
        private const val PREFS_NAME = "vaunch_renderer_recovery"
        private const val KEY_CRASH_TIMESTAMPS = "renderer_crash_elapsed_ms"
    }
}

/**
 * プロセス・Activity・WebView・JS/Vue を横断して単一タグ (VaunchPerf) に構造化ログを集約する。
 * アプリ名・パッケージ名・URL などの機微情報は出力しない。
 */
object PerfTracker {
    const val PERF_TAG = "VaunchPerf"
    const val WEBAPK_TAG = "VaunchWebApk"

    val pid: Int = Process.myPid()
    val processBootId: String = UUID.randomUUID().toString().replace("-", "").take(6)
    val processStartElapsedMs: Long = SystemClock.elapsedRealtime()

    private val activitySeq = AtomicInteger(0)
    private val activeActivities = AtomicInteger(0)
    private val webViewSeq = AtomicInteger(0)

    private val crashGuardLock = Any()

    @Volatile
    private var rendererRecoveryGuard: RendererRecoveryGuard = RendererRecoveryGuard()

    private val homeIntentTracker = HomeIntentTracker()

    @Volatile
    private var crashStoreInitialized: Boolean = false

    @Volatile
    var currentActivityId: String = "-"
        private set

    @Volatile
    var currentWebViewId: String = "-"
        private set

    @Volatile
    private var currentActivityCreateElapsedMs: Long = 0L

    @Volatile
    private var lastDestroyFinishing: Boolean? = null

    @Volatile
    private var lastDestroyConfigChange: Boolean? = null

    @Volatile
    private var lastDestroyElapsedMs: Long = 0L

    @Volatile
    private var pendingRecoveryReason: String? = null

    @Volatile
    private var pendingRecoveryMarkedElapsedMs: Long = 0L

    data class ActivityCreationMeta(
        val activitySeq: Int,
        val activityId: String,
        val startKind: String,
        val activeActivitiesNow: Int,
        val recoveryReason: String,
        val recoveryAgeMs: Long?,
        val lastDestroyFinishing: Boolean?,
        val lastDestroyConfigChange: Boolean?,
        val lastDestroyAgeMs: Long?,
    )

    fun initCrashStore(context: Context) {
        if (crashStoreInitialized) {
            return
        }
        synchronized(crashGuardLock) {
            if (crashStoreInitialized) {
                return
            }
            rendererRecoveryGuard = RendererRecoveryGuard(
                store = SharedPrefsCrashTimestampStore(context.applicationContext),
            )
            crashStoreInitialized = true
        }
    }

    fun onProcessCreate() {
        log("process.onCreate", activityId = "-", webViewId = "-")
    }

    fun registerActivityCreated(activityIdentityHash: Int, nowMs: Long): ActivityCreationMeta {
        val seq = activitySeq.incrementAndGet()
        val activeBefore = activeActivities.getAndIncrement()
        val actId = "a${seq}@${Integer.toHexString(activityIdentityHash)}"
        val startKind = PerfDiagnostics.classifyActivityStartKind(seq, activeBefore)

        val recovery = pendingRecoveryReason
        val recoveryAge = if (recovery != null && pendingRecoveryMarkedElapsedMs > 0L) {
            (nowMs - pendingRecoveryMarkedElapsedMs).coerceAtLeast(0L)
        } else {
            null
        }
        pendingRecoveryReason = null
        pendingRecoveryMarkedElapsedMs = 0L

        val destroyAge = if (lastDestroyElapsedMs > 0L) {
            (nowMs - lastDestroyElapsedMs).coerceAtLeast(0L)
        } else {
            null
        }

        currentActivityId = actId
        currentWebViewId = "-"
        currentActivityCreateElapsedMs = nowMs

        return ActivityCreationMeta(
            activitySeq = seq,
            activityId = actId,
            startKind = startKind,
            activeActivitiesNow = activeBefore + 1,
            recoveryReason = recovery ?: "none",
            recoveryAgeMs = recoveryAge,
            lastDestroyFinishing = lastDestroyFinishing,
            lastDestroyConfigChange = lastDestroyConfigChange,
            lastDestroyAgeMs = destroyAge,
        )
    }

    fun registerWebView(webView: WebView?): String {
        if (webView == null) {
            return "-"
        }
        val seq = webViewSeq.incrementAndGet()
        val wvId = "w${seq}@${Integer.toHexString(System.identityHashCode(webView))}"
        currentWebViewId = wvId
        return wvId
    }

    fun setActiveContext(activityId: String, webViewId: String, createdAtMs: Long) {
        currentActivityId = activityId
        currentWebViewId = webViewId
        currentActivityCreateElapsedMs = createdAtMs
    }

    fun registerActivityDestroyed(
        activityId: String,
        isFinishing: Boolean,
        isChangingConfigs: Boolean,
        nowMs: Long,
    ): Int {
        lastDestroyFinishing = isFinishing
        lastDestroyConfigChange = isChangingConfigs
        lastDestroyElapsedMs = nowMs

        val remaining = activeActivities.decrementAndGet().coerceAtLeast(0)
        if (currentActivityId == activityId) {
            currentActivityId = "-"
            currentWebViewId = "-"
        }
        return remaining
    }

    fun recordRendererGoneAndDecide(didCrash: Boolean, nowMs: Long): RendererRecoveryDecision {
        return rendererRecoveryGuard.recordAndDecide(didCrash, nowMs)
    }

    fun isRendererCrashLoopLocked(nowMs: Long): Boolean {
        return rendererRecoveryGuard.isCrashLoopLocked(nowMs)
    }

    fun recentRendererCrashCount(nowMs: Long): Int {
        return rendererRecoveryGuard.recentCrashCount(nowMs)
    }

    fun clearRendererCrashHistory() {
        rendererRecoveryGuard.clearHistory()
    }

    fun resetHomeIntentForActivity(activityId: String) {
        homeIntentTracker.resetForActivity(activityId)
    }

    fun recordHomeIntent(activityId: String, nowMs: Long = SystemClock.elapsedRealtime()): Long {
        return homeIntentTracker.recordHomeIntent(activityId, nowMs)
    }

    fun markHomeIntentDelivered(seq: Long) {
        homeIntentTracker.markDelivered(seq)
    }

    fun consumePendingHomeIntent(nowMs: Long = SystemClock.elapsedRealtime()): Long? {
        return homeIntentTracker.consumePending(currentActivityId, nowMs)
    }

    fun markPendingRecovery(reason: String, nowMs: Long) {
        pendingRecoveryReason = PerfDiagnostics.sanitizeToken(reason)
        pendingRecoveryMarkedElapsedMs = nowMs
    }

    fun sinceCurrentActivityCreateMs(nowMs: Long = SystemClock.elapsedRealtime()): Long? {
        val created = currentActivityCreateElapsedMs
        return if (created > 0L) (nowMs - created).coerceAtLeast(0L) else null
    }

    fun log(
        event: String,
        activityId: String = currentActivityId,
        webViewId: String = currentWebViewId,
        vararg fields: Pair<String, Any?>,
    ) {
        val nowMs = SystemClock.elapsedRealtime()
        val upMs = (nowMs - processStartElapsedMs).coerceAtLeast(0L)
        val sb = StringBuilder(160)
        sb.append("event=").append(PerfDiagnostics.sanitizeToken(event))
        sb.append(" pid=").append(pid)
        sb.append(" proc=").append(processBootId)
        sb.append(" act=").append(activityId)
        sb.append(" wv=").append(webViewId)
        sb.append(" upMs=").append(upMs)
        sb.append(" ts=").append(nowMs)

        for ((key, value) in fields) {
            if (value == null) {
                continue
            }
            sb.append(' ')
            sb.append(PerfDiagnostics.sanitizeToken(key, maxLength = 32))
            sb.append('=')
            when (value) {
                is Number, is Boolean -> sb.append(value)
                else -> sb.append(PerfDiagnostics.sanitizeToken(value.toString(), maxLength = 64))
            }
        }

        Log.i(PERF_TAG, sb.toString())
    }
}
