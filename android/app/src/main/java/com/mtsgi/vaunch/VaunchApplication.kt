package com.mtsgi.vaunch

import android.app.ActivityManager
import android.app.Application
import android.os.Build

/**
 * プロセス起動・前回終了理由 (ApplicationExitInfo)・メモリ逼迫 (onTrimMemory) を観測する。
 */
class VaunchApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PerfTracker.initCrashStore(applicationContext)
        PerfTracker.onProcessCreate()
        SettingsRepository.warmup(applicationContext)
        PackageChangeMonitor.ensureRegistered(applicationContext, source = "process_create")
        scheduleHistoricalExitLog()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        IconCacheManager.onTrimMemory(level)
        PerfTracker.log(
            "process.onTrimMemory",
            fields = arrayOf(
                "level" to PerfDiagnostics.formatTrimMemoryLevel(level),
                "levelCode" to level,
            ),
        )
    }

    @Deprecated("Deprecated in Android API 34; kept for older API diagnostics")
    override fun onLowMemory() {
        @Suppress("DEPRECATION")
        super.onLowMemory()
        IconCacheManager.onLowMemory()
        PerfTracker.log("process.onLowMemory")
    }

    private fun scheduleHistoricalExitLog() {
        val appContext = applicationContext
        LauncherAppRepository.executeBackground {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                PerfTracker.log(
                    "process.exitHistory",
                    activityId = "-",
                    webViewId = "-",
                    "supported" to false,
                    "api" to Build.VERSION.SDK_INT,
                )
                return@executeBackground
            }

            try {
                val activityManager = appContext.getSystemService(ActivityManager::class.java)
                if (activityManager == null) {
                    PerfTracker.log(
                        "process.exitHistory",
                        activityId = "-",
                        webViewId = "-",
                        "supported" to false,
                        "error" to "activity_manager_null",
                    )
                    return@executeBackground
                }

                val lmkReportSupported = ActivityManager.isLowMemoryKillReportSupported()
                val reasons = activityManager.getHistoricalProcessExitReasons(appContext.packageName, 0, MAX_EXIT_RECORDS)
                if (reasons.isEmpty()) {
                    PerfTracker.log(
                        "process.exitHistory",
                        activityId = "-",
                        webViewId = "-",
                        "count" to 0,
                        "lmkReport" to lmkReportSupported,
                    )
                    return@executeBackground
                }

                val nowWallMs = System.currentTimeMillis()
                for ((index, info) in reasons.withIndex()) {
                    val exitAgeMs = (nowWallMs - info.timestamp).coerceAtLeast(0L)
                    PerfTracker.log(
                        "process.exitHistory",
                        activityId = "-",
                        webViewId = "-",
                        "idx" to index,
                        "prevPid" to info.pid,
                        "reason" to PerfDiagnostics.formatExitReason(info.reason),
                        "reasonCode" to info.reason,
                        "status" to info.status,
                        "importance" to info.importance,
                        "pssKb" to info.pss,
                        "rssKb" to info.rss,
                        "exitAgeMs" to exitAgeMs,
                        "lmkReport" to lmkReportSupported,
                    )
                }
            } catch (e: Exception) {
                PerfTracker.log(
                    "process.exitHistory",
                    activityId = "-",
                    webViewId = "-",
                    "error" to e.javaClass.simpleName,
                )
            }
        }
    }

    companion object {
        private const val MAX_EXIT_RECORDS = 3
    }
}
