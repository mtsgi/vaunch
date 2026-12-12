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
import java.util.concurrent.atomic.AtomicLong

/**
 * アプリ一覧取得のワーカー共有・onCreate 先読み (prefetch)・オンデマンドメタデータ取得を担当する。
 *
 * - getApps() では LauncherApps.getActivityList() のみを行い、全件に対する PackageManager.GET_META_DATA
 *   IPC を排除して起動時間とメモリ/ブリッジ転送量を削減する。
 * - MainActivity.onCreate() から WebView 初期化と並列で prefetch() を開始し、初回 getApps() の待ち時間を短縮する。
 * - 通常復帰 (onResume/onNewIntent) では prefetch を実行しない。
 * - パッケージ変更検知時は invalidatePrefetch() で古い先読みを即時破棄し、各スナップショットに開始時点の
 *   baseChangeSeq と queryOrderSeq を付与して競合・巻き戻りを防ぐ。
 * - 診断ログ (VaunchPerf / VaunchWebApk) には機微なパッケージ名・URL・メタデータ値・例外メッセージを出力しない。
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

    private val queryOrderCounter = AtomicLong(0L)
    private val lock = Any()
    private var prefetchGeneration: Long = 0L
    private var inFlightPrefetch: Future<AppListSnapshot>? = null
    private var inFlightPrefetchGeneration: Long = 0L
    private var latestPrefetchSnapshot: AppListSnapshot? = null
    private var latestPrefetchGeneration: Long = 0L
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
        val baseChangeSeq: Long,
        val queryOrderSeq: Long,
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
        val metadataStatus: String,
        val webApk: JSObject?,
        val entryCount: Int,
        val elapsedMs: Long,
    )

    data class WebApkSummariesOutcome(
        val entries: JSObject,
        val requestedCount: Int,
        val okCount: Int,
        val notFoundCount: Int,
        val errorCount: Int,
        val elapsedMs: Long,
    )

    fun executeBackground(task: () -> Unit) {
        worker.execute(task)
    }

    /**
     * パッケージ変更イベント検知時に先読みキャッシュを即時無効化し、
     * 完了済み／進行中の古い prefetch スナップショットが次回 getApps() で再利用されないようにする。
     */
    fun invalidatePrefetch() {
        synchronized(lock) {
            prefetchGeneration += 1L
            latestPrefetchSnapshot = null
            latestPrefetchConsumed = true
            inFlightPrefetch = null
        }
    }

    /**
     * MainActivity.onCreate() から呼び出し、WebView 初期化と並列でアプリ一覧を先読みする。
     */
    fun prefetchOnCreate(context: Context) {
        val appContext = context.applicationContext
        synchronized(lock) {
            val current = inFlightPrefetch
            if (current != null && !current.isDone && inFlightPrefetchGeneration == prefetchGeneration) {
                return
            }
            val startGen = prefetchGeneration
            latestPrefetchConsumed = false
            inFlightPrefetchGeneration = startGen
            PerfTracker.log("native.prefetchStart")
            inFlightPrefetch = worker.submit(
                Callable {
                    try {
                        val snapshot = queryLaunchableApps(appContext)
                        synchronized(lock) {
                            if (prefetchGeneration == startGen) {
                                latestPrefetchSnapshot = snapshot
                                latestPrefetchGeneration = startGen
                                latestPrefetchConsumed = false
                            }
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
                            if (inFlightPrefetchGeneration == startGen) {
                                inFlightPrefetch = null
                            }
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
            val pendingGen: Long
            val cachedSnapshot: AppListSnapshot?
            synchronized(lock) {
                val activeGen = prefetchGeneration
                pendingFuture = if (inFlightPrefetchGeneration == activeGen) inFlightPrefetch else null
                pendingGen = activeGen
                val candidate = latestPrefetchSnapshot
                val isFresh = candidate != null &&
                    !latestPrefetchConsumed &&
                    latestPrefetchGeneration == activeGen &&
                    candidate.baseChangeSeq >= PackageChangeMonitor.currentChangeSeq() &&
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
                        val stillValid = synchronized(lock) {
                            val valid = prefetchGeneration == pendingGen &&
                                snapshot.baseChangeSeq >= PackageChangeMonitor.currentChangeSeq()
                            if (valid && latestPrefetchSnapshot === snapshot) {
                                latestPrefetchConsumed = true
                            }
                            valid
                        }
                        if (stillValid) {
                            val waitMs = (SystemClock.elapsedRealtime() - callStartedAt).coerceAtLeast(0L)
                            onSuccess(AppListOutcome(snapshot, source = "prefetch_inflight", waitElapsedMs = waitMs))
                        } else {
                            // 待機中にパッケージ変更が発生したため、古い先読みは捨てて最新一覧を取得する
                            val freshSnapshot = queryLaunchableApps(appContext)
                            val waitMs = (SystemClock.elapsedRealtime() - callStartedAt).coerceAtLeast(0L)
                            onSuccess(AppListOutcome(freshSnapshot, source = "fresh", waitElapsedMs = waitMs))
                        }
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
                    latestPrefetchGeneration = prefetchGeneration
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
            val isWebApk = PerfDiagnostics.isLikelyWebApkPackage(packageName)
            try {
                val packageManager = appContext.packageManager
                val metadataObj = JSObject()
                val webApkObj = if (isWebApk) JSObject() else null
                var entryCount = 0
                var hasStartUrl = false
                var hasScope = false
                var hasThemeColor = false

                val appInfo = getApplicationInfoWithMetadata(packageManager, packageName)
                val metaData: Bundle? = appInfo.metaData
                val status: String
                if (metaData == null || metaData.isEmpty) {
                    status = "empty"
                    if (isWebApk) {
                        webApkObj?.put("metadata", metadataObj)
                    }
                } else {
                    status = "ok"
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
                    }

                    if (isWebApk && webApkObj != null) {
                        val startUrl = readMetadataString(metaData, META_KEY_START_URL)
                        val scope = readMetadataString(metaData, META_KEY_SCOPE)
                        val themeColor = readMetadataString(metaData, META_KEY_THEME_COLOR)

                        hasStartUrl = startUrl != null
                        hasScope = scope != null
                        hasThemeColor = themeColor != null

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
                    }
                }

                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                if (isWebApk) {
                    Log.i(
                        PerfTracker.WEBAPK_TAG,
                        PerfDiagnostics.formatWebApkInspectionLog(
                            status = status,
                            entryCount = entryCount,
                            hasStartUrl = hasStartUrl,
                            hasScope = hasScope,
                            hasThemeColor = hasThemeColor,
                            elapsedMs = elapsedMs,
                        ),
                    )
                }

                onSuccess(
                    PackageMetadataResult(
                        packageName = packageName,
                        isWebApk = isWebApk,
                        metadata = metadataObj,
                        metadataStatus = status,
                        webApk = webApkObj,
                        entryCount = entryCount,
                        elapsedMs = elapsedMs,
                    ),
                )
            } catch (e: Exception) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                if (isWebApk) {
                    Log.w(
                        PerfTracker.WEBAPK_TAG,
                        PerfDiagnostics.formatWebApkInspectionLog(
                            status = "error",
                            entryCount = 0,
                            hasStartUrl = false,
                            hasScope = false,
                            hasThemeColor = false,
                            elapsedMs = elapsedMs,
                            errorType = e.javaClass.simpleName,
                        ),
                    )
                }
                onError(e)
            }
        }
    }

    /**
     * WebAPK パッケージのみを対象に startUrl / scope / themeColor の軽量サマリを遅延再検証する。
     * 一時エラー (status=error) と正常な空メタデータ (status=ok, summary={})、パッケージ不在 (status=not_found) を
     * 明確に区別して返す。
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
                val entriesObj = JSObject()
                var okCount = 0
                var notFoundCount = 0
                var errorCount = 0

                for (pkg in targets) {
                    try {
                        val appInfo = getApplicationInfoWithMetadata(packageManager, pkg)
                        val metaData = appInfo.metaData
                        val summary = JSObject()
                        if (metaData != null) {
                            readMetadataString(metaData, META_KEY_START_URL)?.let { summary.put("startUrl", it) }
                            readMetadataString(metaData, META_KEY_SCOPE)?.let { summary.put("scope", it) }
                            readMetadataString(metaData, META_KEY_THEME_COLOR)?.let { summary.put("themeColor", it) }
                        }
                        entriesObj.put(
                            pkg,
                            JSObject().apply {
                                put("status", "ok")
                                put("summary", summary)
                            },
                        )
                        okCount += 1
                    } catch (_: PackageManager.NameNotFoundException) {
                        entriesObj.put(
                            pkg,
                            JSObject().apply {
                                put("status", "not_found")
                            },
                        )
                        notFoundCount += 1
                    } catch (_: Exception) {
                        entriesObj.put(
                            pkg,
                            JSObject().apply {
                                put("status", "error")
                            },
                        )
                        errorCount += 1
                    }
                }

                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                onSuccess(
                    WebApkSummariesOutcome(
                        entries = entriesObj,
                        requestedCount = targets.size,
                        okCount = okCount,
                        notFoundCount = notFoundCount,
                        errorCount = errorCount,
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

        val queryOrderSeq = queryOrderCounter.incrementAndGet()
        val baseChangeSeq = PackageChangeMonitor.currentChangeSeq()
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
            baseChangeSeq = baseChangeSeq,
            queryOrderSeq = queryOrderSeq,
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
