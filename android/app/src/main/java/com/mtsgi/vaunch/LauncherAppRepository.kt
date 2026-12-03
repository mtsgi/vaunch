package com.mtsgi.vaunch

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * アプリ一覧取得のワーカー共有・onCreate 先読み (prefetch)・オンデマンドメタデータ取得を担当する。
 *
 * - getApps() では LauncherApps.getActivityList() のみを行い、全件に対する PackageManager.GET_META_DATA
 *   IPC を排除して起動時間とメモリ/ブリッジ転送量を削減する。
 * - MainActivity.onCreate() から WebView 初期化と並列で prefetch() を開始し、初回 getApps() の待ち時間を短縮する。
 * - 通常復帰 (onResume/onNewIntent) では prefetch を実行しない。
 */
object LauncherAppRepository {
    private const val PREFETCH_FRESH_WINDOW_MS = 5_000L
    private const val META_KEY_START_URL = "org.chromium.webapk.shell_apk.startUrl"
    private const val META_KEY_SCOPE = "org.chromium.webapk.shell_apk.scope"
    private const val META_KEY_THEME_COLOR = "org.chromium.webapk.shell_apk.themeColor"
    private const val MAX_METADATA_VALUE_LENGTH = 512

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "vaunch-launcher-worker").apply { isDaemon = true }
    }

    private val lock = Any()
    private var inFlightPrefetch: Future<AppListSnapshot>? = null
    private var latestPrefetchSnapshot: AppListSnapshot? = null
    private var latestPrefetchConsumed: Boolean = false

    data class AppSummary(
        val packageName: String,
        val componentName: String,
        val label: String,
        val isWebApk: Boolean,
        val isSystemApp: Boolean,
        val targetSdkVersion: Int,
    )

    data class AppListSnapshot(
        val apps: List<AppSummary>,
        val webApkCount: Int,
        val queryElapsedMs: Long,
        val completedAtElapsedMs: Long,
    )

    data class AppListOutcome(
        val snapshot: AppListSnapshot,
        val source: String,
        val waitElapsedMs: Long,
    )

    data class PackageMetadataResult(
        val packageName: String,
        val isWebApk: Boolean,
        val metadata: JSObject,
        val webApk: JSObject?,
        val entryCount: Int,
        val elapsedMs: Long,
    )

    data class WebApkSummariesOutcome(
        val summaries: JSObject,
        val requestedCount: Int,
        val resolvedCount: Int,
        val elapsedMs: Long,
    )

    fun executeBackground(task: () -> Unit) {
        worker.execute(task)
    }

    /**
     * MainActivity.onCreate() から呼び出し、WebView 初期化と並列でアプリ一覧を先読みする。
     */
    fun prefetchOnCreate(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val current = inFlightPrefetch
            if (current != null && !current.isDone) {
                return
            }
            latestPrefetchConsumed = false
            PerfTracker.log("native.prefetchStart")
            inFlightPrefetch = worker.submit(
                Callable {
                    try {
                        val snapshot = queryLaunchableApps(appContext)
                        synchronized(lock) {
                            latestPrefetchSnapshot = snapshot
                            latestPrefetchConsumed = false
                        }
                        PerfTracker.log(
                            "native.prefetchDone",
                            fields = arrayOf(
                                "count" to snapshot.apps.size,
                                "webApkCount" to snapshot.webApkCount,
                                "elapsedMs" to snapshot.queryElapsedMs,
                            ),
                        )
                        snapshot
                    } catch (e: Exception) {
                        PerfTracker.log(
                            "native.prefetchFailed",
                            fields = arrayOf("error" to e.javaClass.simpleName),
                        )
                        throw e
                    } finally {
                        synchronized(lock) {
                            inFlightPrefetch = null
                        }
                    }
                },
            )
        }
    }

    fun getApps(
        context: Context,
        forceRefresh: Boolean,
        onSuccess: (AppListOutcome) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        val callStartedAt = SystemClock.elapsedRealtime()

        if (!forceRefresh) {
            val pendingFuture: Future<AppListSnapshot>?
            val cachedSnapshot: AppListSnapshot?
            synchronized(lock) {
                pendingFuture = inFlightPrefetch
                val candidate = latestPrefetchSnapshot
                val isFresh = candidate != null &&
                    !latestPrefetchConsumed &&
                    (callStartedAt - candidate.completedAtElapsedMs) <= PREFETCH_FRESH_WINDOW_MS
                if (isFresh) {
                    cachedSnapshot = candidate
                    latestPrefetchConsumed = true
                } else {
                    cachedSnapshot = null
                }
            }

            if (cachedSnapshot != null) {
                val waitMs = (SystemClock.elapsedRealtime() - callStartedAt).coerceAtLeast(0L)
                onSuccess(AppListOutcome(cachedSnapshot, source = "prefetch_hit", waitElapsedMs = waitMs))
                return
            }

            if (pendingFuture != null) {
                worker.execute {
                    try {
                        val snapshot = pendingFuture.get()
                        synchronized(lock) {
                            if (latestPrefetchSnapshot === snapshot) {
                                latestPrefetchConsumed = true
                            }
                        }
                        val waitMs = (SystemClock.elapsedRealtime() - callStartedAt).coerceAtLeast(0L)
                        onSuccess(AppListOutcome(snapshot, source = "prefetch_inflight", waitElapsedMs = waitMs))
                    } catch (e: Exception) {
                        val cause = (e.cause as? Exception) ?: e
                        onError(cause)
                    }
                }
                return
            }
        }

        worker.execute {
            try {
                val snapshot = queryLaunchableApps(appContext)
                synchronized(lock) {
                    latestPrefetchSnapshot = snapshot
                    latestPrefetchConsumed = true
                }
                val waitMs = (SystemClock.elapsedRealtime() - callStartedAt).coerceAtLeast(0L)
                val source = if (forceRefresh) "manual_refresh" else "fresh"
                onSuccess(AppListOutcome(snapshot, source = source, waitElapsedMs = waitMs))
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    fun toJSArray(apps: List<AppSummary>): JSArray {
        val array = JSArray()
        for (app in apps) {
            val obj = JSObject().apply {
                put("packageName", app.packageName)
                put("componentName", app.componentName)
                put("label", app.label)
                // 本 PoC ではアイコン抽出・表示を省略する
                put("icon", JSONObject.NULL)
                put("isWebApk", app.isWebApk)
                put("isSystemApp", app.isSystemApp)
                put("targetSdkVersion", app.targetSdkVersion)
            }
            array.put(obj)
        }
        return array
    }

    fun inspectPackageMetadata(
        context: Context,
        packageName: String,
        onSuccess: (PackageMetadataResult) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        worker.execute {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val packageManager = appContext.packageManager
                val isWebApk = PerfDiagnostics.isLikelyWebApkPackage(packageName)
                val metadataObj = JSObject()
                val webApkObj = if (isWebApk) JSObject() else null
                var entryCount = 0

                val appInfo = getApplicationInfoWithMetadata(packageManager, packageName)
                val metaData: Bundle? = appInfo.metaData
                if (metaData == null || metaData.isEmpty) {
                    if (isWebApk) {
                        Log.i(PerfTracker.WEBAPK_TAG, "package=$packageName metadata=empty")
                        webApkObj?.put("metadata", metadataObj)
                    }
                } else {
                    val keySummaries = if (isWebApk) mutableListOf<String>() else null
                    for (key in metaData.keySet().sorted()) {
                        @Suppress("DEPRECATION")
                        val rawValue = metaData.get(key)
                        val typeName = rawValue?.javaClass?.simpleName ?: "null"
                        val rawStr = rawValue?.toString() ?: "null"
                        val valueStr = if (rawStr.length > MAX_METADATA_VALUE_LENGTH) {
                            rawStr.take(MAX_METADATA_VALUE_LENGTH) + "..."
                        } else {
                            rawStr
                        }

                        val entryObj = JSObject().apply {
                            put("type", typeName)
                            put("value", valueStr)
                        }
                        metadataObj.put(key, entryObj)
                        entryCount += 1
                        keySummaries?.add("$key($typeName)=$valueStr")
                    }

                    if (isWebApk && webApkObj != null) {
                        val startUrl = readMetadataString(metaData, META_KEY_START_URL)
                        val scope = readMetadataString(metaData, META_KEY_SCOPE)
                        val themeColor = readMetadataString(metaData, META_KEY_THEME_COLOR)

                        if (startUrl != null) {
                            webApkObj.put("startUrl", startUrl)
                        }
                        if (scope != null) {
                            webApkObj.put("scope", scope)
                        }
                        if (themeColor != null) {
                            webApkObj.put("themeColor", themeColor)
                        }
                        webApkObj.put("metadata", metadataObj)

                        Log.i(
                            PerfTracker.WEBAPK_TAG,
                            "package=$packageName count=${keySummaries?.size ?: 0} startUrl=$startUrl scope=$scope themeColor=$themeColor entries=[${keySummaries?.joinToString("; ") ?: ""}]",
                        )
                    }
                }

                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                onSuccess(
                    PackageMetadataResult(
                        packageName = packageName,
                        isWebApk = isWebApk,
                        metadata = metadataObj,
                        webApk = webApkObj,
                        entryCount = entryCount,
                        elapsedMs = elapsedMs,
                    ),
                )
            } catch (e: Exception) {
                if (PerfDiagnostics.isLikelyWebApkPackage(packageName)) {
                    Log.w(PerfTracker.WEBAPK_TAG, "package=$packageName metadata_error=${e.javaClass.simpleName}: ${e.message}")
                }
                onError(e)
            }
        }
    }

    /**
     * WebAPK パッケージのみを対象に startUrl / scope / themeColor の軽量サマリを遅延取得する。
     */
    fun getWebApkSummaries(
        context: Context,
        packageNames: List<String>,
        onSuccess: (WebApkSummariesOutcome) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        val targets = packageNames
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && PerfDiagnostics.isLikelyWebApkPackage(it) }
            .distinct()
            .toList()

        worker.execute {
            val startedAt = SystemClock.elapsedRealtime()
            try {
                val packageManager = appContext.packageManager
                val summariesObj = JSObject()
                var resolvedCount = 0

                for (pkg in targets) {
                    try {
                        val appInfo = getApplicationInfoWithMetadata(packageManager, pkg)
                        val metaData = appInfo.metaData ?: continue
                        val startUrl = readMetadataString(metaData, META_KEY_START_URL)
                        val scope = readMetadataString(metaData, META_KEY_SCOPE)
                        val themeColor = readMetadataString(metaData, META_KEY_THEME_COLOR)

                        if (startUrl != null || scope != null || themeColor != null) {
                            val summary = JSObject().apply {
                                if (startUrl != null) put("startUrl", startUrl)
                                if (scope != null) put("scope", scope)
                                if (themeColor != null) put("themeColor", themeColor)
                            }
                            summariesObj.put(pkg, summary)
                            resolvedCount += 1
                        }
                    } catch (_: Exception) {
                        // 個別パッケージの失敗で全体取得を止めない
                    }
                }

                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                onSuccess(
                    WebApkSummariesOutcome(
                        summaries = summariesObj,
                        requestedCount = targets.size,
                        resolvedCount = resolvedCount,
                        elapsedMs = elapsedMs,
                    ),
                )
            } catch (e: Exception) {
                onError(e)
            }
        }
    }

    private fun queryLaunchableApps(context: Context): AppListSnapshot {
        val startedAt = SystemClock.elapsedRealtime()
        val launcherApps = context.getSystemService(LauncherApps::class.java)
            ?: throw IllegalStateException("LauncherApps service is unavailable.")

        val selfPackage = context.packageName
        val userHandle = Process.myUserHandle()
        val activityList = launcherApps.getActivityList(null, userHandle)

        val apps = ArrayList<AppSummary>(activityList.size)
        var webApkCount = 0

        for (info in activityList) {
            val pkg = info.applicationInfo.packageName
            if (pkg == selfPackage) {
                continue
            }

            val componentName = info.componentName.flattenToString()
            val label = info.label?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            val isWebApk = PerfDiagnostics.isLikelyWebApkPackage(pkg)
            val isSystemApp = (info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val targetSdkVersion = info.applicationInfo.targetSdkVersion

            if (isWebApk) {
                webApkCount += 1
            }

            apps.add(
                AppSummary(
                    packageName = pkg,
                    componentName = componentName,
                    label = label,
                    isWebApk = isWebApk,
                    isSystemApp = isSystemApp,
                    targetSdkVersion = targetSdkVersion,
                ),
            )
        }

        val completedAt = SystemClock.elapsedRealtime()
        return AppListSnapshot(
            apps = apps,
            webApkCount = webApkCount,
            queryElapsedMs = (completedAt - startedAt).coerceAtLeast(0L),
            completedAtElapsedMs = completedAt,
        )
    }

    private fun getApplicationInfoWithMetadata(
        packageManager: PackageManager,
        packageName: String,
    ): ApplicationInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getApplicationInfo(
                packageName,
                PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getApplicationInfo(packageName, PackageManager.GET_META_DATA)
        }
    }

    private fun readMetadataString(bundle: Bundle, key: String): String? {
        if (!bundle.containsKey(key)) {
            return null
        }
        @Suppress("DEPRECATION")
        val value = bundle.get(key) ?: return null
        return value.toString().takeIf { it.isNotBlank() }
    }
}
