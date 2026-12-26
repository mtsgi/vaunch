package com.mtsgi.vaunch

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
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
    private const val ANDROID_XML_NS = "http://schemas.android.com/apk/res/android"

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
        val payload: JSObject,
        val metadataStatus: String,
        val entryCount: Int,
        val truncated: Boolean,
        val payloadBytes: Int,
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

    private class AndroidBundleReader(
        private val bundle: Bundle,
    ) : MetadataInspectorCore.BundleReader {
        override fun identityToken(): Any = bundle

        override fun sortedKeys(): List<String> = bundle.keySet().sorted()

        override fun getRawValue(key: String): Any? {
            @Suppress("DEPRECATION")
            return bundle.get(key)
        }
    }

    fun inspectPackageMetadata(
        context: Context,
        packageName: String,
        componentName: String = "",
        onSuccess: (PackageMetadataResult) -> Unit,
        onError: (Exception) -> Unit,
    ) {
        val appContext = context.applicationContext
        worker.execute {
            val startedAt = SystemClock.elapsedRealtime()
            val isWebApk = PerfDiagnostics.isLikelyWebApkPackage(packageName)
            try {
                val packageManager = appContext.packageManager
                val packageInfo = getPackageInfoWithMetadata(packageManager, packageName)
                val appInfo = packageInfo.applicationInfo
                    ?: getApplicationInfoWithMetadata(packageManager, packageName)

                val label = try {
                    packageManager.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() }
                        ?: packageName
                } catch (_: Exception) {
                    packageName
                }
                val isSystemApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val isUpdatedSystemApp = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0

                val versionNameRaw = packageInfo.versionName?.takeIf { it.isNotBlank() }
                val versionNameField = if (versionNameRaw != null) {
                    MetadataInspectorCore.StringField(status = "ok", value = versionNameRaw)
                } else {
                    MetadataInspectorCore.StringField(
                        status = "unavailable",
                        value = null,
                        unavailableReason = "missing",
                    )
                }

                val versionCodeField = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    MetadataInspectorCore.VersionCodeField(
                        status = "ok",
                        value = packageInfo.longVersionCode.toString(),
                        sourceApi = "longVersionCode",
                    )
                } else {
                    @Suppress("DEPRECATION")
                    MetadataInspectorCore.VersionCodeField(
                        status = "ok",
                        value = packageInfo.versionCode.toLong().toString(),
                        sourceApi = "versionCode",
                    )
                }

                val targetSdk = appInfo.targetSdkVersion
                val targetSdkField = if (targetSdk > 0) {
                    MetadataInspectorCore.NumberField(status = "ok", value = targetSdk)
                } else {
                    MetadataInspectorCore.NumberField(
                        status = "unavailable",
                        value = null,
                        unavailableReason = "invalid",
                    )
                }

                // ApplicationInfo.minSdkVersion is public since API 24 (matches minSdkVersion = 24)
                val minSdk = appInfo.minSdkVersion
                val minSdkField = if (minSdk > 0) {
                    MetadataInspectorCore.NumberField(status = "ok", value = minSdk)
                } else {
                    MetadataInspectorCore.NumberField(
                        status = "unavailable",
                        value = null,
                        unavailableReason = "invalid",
                    )
                }

                val firstInstallField = MetadataInspectorCore.buildTimestampField(packageInfo.firstInstallTime)
                val lastUpdateField = MetadataInspectorCore.buildTimestampField(packageInfo.lastUpdateTime)
                val installSource = readInstallSource(packageManager, packageName)

                val basicInfo = MetadataInspectorCore.BasicInfoModel(
                    label = label,
                    packageName = packageName,
                    componentName = componentName,
                    isSystemApp = isSystemApp,
                    isUpdatedSystemApp = isUpdatedSystemApp,
                    isWebApk = isWebApk,
                    versionName = versionNameField,
                    versionCode = versionCodeField,
                    targetSdkVersion = targetSdkField,
                    minSdkVersion = minSdkField,
                    firstInstallTime = firstInstallField,
                    lastUpdateTime = lastUpdateField,
                    installSource = installSource,
                )

                val config = MetadataInspectorCore.ExtractionConfig()
                val metaData: Bundle? = appInfo.metaData
                val (manifestResources, targetResources) = if (metaData != null) {
                    readManifestMetaDataResourceDeclarations(
                        packageManager = packageManager,
                        appInfo = appInfo,
                        maxEvents = config.maxManifestXmlEvents,
                    )
                } else {
                    emptyMap<String, MetadataInspectorCore.ManifestResourceDecl>() to null
                }

                val collection = MetadataInspectorCore.extractMetadataCollection(
                    rootBundle = metaData?.let { AndroidBundleReader(it) },
                    config = config,
                    manifestResources = manifestResources,
                    resourceNameResolver = { resId ->
                        val res = targetResources ?: return@extractMetadataCollection null
                        resolveResourceName(res, resId)
                    },
                    bundleAdapter = { candidate ->
                        if (candidate is Bundle) AndroidBundleReader(candidate) else null
                    },
                )

                val webApkDetail = if (isWebApk) {
                    MetadataInspectorCore.extractWebApkDetail(
                        entries = collection.entries,
                        runtimeHostLabelProvider = { hostPkg ->
                            readVisibleAppLabel(packageManager, hostPkg)
                        },
                    )
                } else {
                    null
                }

                val inspectedAtIso = MetadataInspectorCore.formatEpochMsToUtcIso(System.currentTimeMillis())
                    ?: "1970-01-01T00:00:00.000Z"

                val initialModel = MetadataInspectorCore.InspectionModel(
                    packageName = packageName,
                    componentName = componentName,
                    inspectedAtIso = inspectedAtIso,
                    basicInfo = basicInfo,
                    metadataCollection = collection,
                    webApk = webApkDetail,
                    metadataStatus = collection.status,
                )

                val serialized = MetadataInspectorCore.buildSerializedInspection(initialModel)
                val payload = JSObject(serialized.json)
                val finalCollection = serialized.model.metadataCollection
                val finalWebApk = serialized.model.webApk
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)

                if (isWebApk) {
                    Log.i(
                        PerfTracker.WEBAPK_TAG,
                        PerfDiagnostics.formatWebApkInspectionLog(
                            status = finalCollection.status,
                            entryCount = finalCollection.returnedCount,
                            hasStartUrl = finalWebApk?.startUrl != null,
                            hasScope = finalWebApk?.scope != null,
                            hasThemeColor = finalWebApk?.themeColor != null,
                            elapsedMs = elapsedMs,
                            truncated = finalCollection.truncated,
                        ),
                    )
                }

                onSuccess(
                    PackageMetadataResult(
                        packageName = packageName,
                        isWebApk = isWebApk,
                        payload = payload,
                        metadataStatus = finalCollection.status,
                        entryCount = finalCollection.returnedCount,
                        truncated = finalCollection.truncated,
                        payloadBytes = serialized.utf8Bytes,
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
     * ランチャー一覧からコンポーネントが消失した際、アンインストール確定・可視性制約・無効化・
     * 起動 Activity 変更・ランチャー対象外を正確に区別して返す。
     */
    fun checkPackageAvailability(
        context: Context,
        packageName: String,
        componentName: String,
        observedRemovedEvent: Boolean,
        onSuccess: (MetadataInspectorCore.PackageAvailabilityResult) -> Unit,
    ) {
        val appContext = context.applicationContext
        worker.execute {
            val packageManager = appContext.packageManager
            val launcherApps = appContext.getSystemService(LauncherApps::class.java)
            var packageInfoFound = false
            var packageEnabled: Boolean? = null
            var securityException = false
            var unexpectedError = false
            var launchableComponents: List<String> = emptyList()

            try {
                val info = getPackageInfoBasic(packageManager, packageName)
                packageInfoFound = true
                packageEnabled = info.applicationInfo?.enabled
            } catch (_: PackageManager.NameNotFoundException) {
                packageInfoFound = false
            } catch (_: SecurityException) {
                securityException = true
            } catch (_: Exception) {
                unexpectedError = true
            }

            if (packageInfoFound && packageEnabled != false && launcherApps != null) {
                try {
                    launchableComponents = launcherApps
                        .getActivityList(packageName, Process.myUserHandle())
                        .map { it.componentName.flattenToString() }
                } catch (_: SecurityException) {
                    securityException = true
                } catch (_: Exception) {
                    unexpectedError = true
                }
            }

            val result = MetadataInspectorCore.classifyPackageAvailability(
                apiLevel = Build.VERSION.SDK_INT,
                packageInfoFound = packageInfoFound,
                packageEnabled = packageEnabled,
                securityException = securityException,
                unexpectedError = unexpectedError,
                launchableComponents = launchableComponents,
                inspectedComponentName = componentName,
                observedRemovedEvent = observedRemovedEvent,
            )
            onSuccess(result)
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

    private fun getPackageInfoWithMetadata(
        packageManager: PackageManager,
        packageName: String,
    ): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(
                packageName,
                PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, PackageManager.GET_META_DATA)
        }
    }

    private fun getPackageInfoBasic(
        packageManager: PackageManager,
        packageName: String,
    ): PackageInfo {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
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

    private fun readVisibleAppLabel(
        packageManager: PackageManager,
        packageName: String,
    ): String? {
        return try {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.getApplicationInfo(
                    packageName,
                    PackageManager.ApplicationInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.getApplicationInfo(packageName, 0)
            }
            packageManager.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun readInstallSource(
        packageManager: PackageManager,
        packageName: String,
    ): MetadataInspectorCore.InstallSourceModel {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val info = packageManager.getInstallSourceInfo(packageName)
                val installing = info.installingPackageName?.takeIf { it.isNotBlank() }
                val initiating = info.initiatingPackageName?.takeIf { it.isNotBlank() }
                val originating = info.originatingPackageName?.takeIf { it.isNotBlank() }
                val packageSourceCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    info.packageSource
                } else {
                    null
                }
                val packageSource = packageSourceCode?.let {
                    MetadataInspectorCore.formatPackageSourceCode(it)
                }
                val updateOwner = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    info.updateOwnerPackageName?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
                val hasAnyInfo = installing != null ||
                    initiating != null ||
                    originating != null ||
                    updateOwner != null ||
                    (packageSourceCode != null && packageSourceCode != 0)
                val installingLabel = installing?.let { readVisibleAppLabel(packageManager, it) }

                if (hasAnyInfo) {
                    MetadataInspectorCore.InstallSourceModel(
                        status = "ok",
                        installingPackageName = installing,
                        installingPackageLabel = installingLabel,
                        initiatingPackageName = initiating,
                        originatingPackageName = originating,
                        updateOwnerPackageName = updateOwner,
                        packageSource = packageSource,
                        packageSourceCode = packageSourceCode,
                        sourceApi = "getInstallSourceInfo",
                    )
                } else {
                    MetadataInspectorCore.InstallSourceModel(
                        status = "unavailable",
                        packageSource = packageSource,
                        packageSourceCode = packageSourceCode,
                        sourceApi = "getInstallSourceInfo",
                        unavailableReason = "missing",
                    )
                }
            } else {
                @Suppress("DEPRECATION")
                val installer = packageManager.getInstallerPackageName(packageName)?.takeIf { it.isNotBlank() }
                if (installer != null) {
                    MetadataInspectorCore.InstallSourceModel(
                        status = "ok",
                        installingPackageName = installer,
                        installingPackageLabel = readVisibleAppLabel(packageManager, installer),
                        sourceApi = "getInstallerPackageName",
                    )
                } else {
                    MetadataInspectorCore.InstallSourceModel(
                        status = "unavailable",
                        sourceApi = "getInstallerPackageName",
                        unavailableReason = "missing",
                    )
                }
            }
        } catch (_: SecurityException) {
            MetadataInspectorCore.InstallSourceModel(
                status = "unavailable",
                sourceApi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "getInstallSourceInfo"
                } else {
                    "getInstallerPackageName"
                },
                unavailableReason = "restricted",
            )
        } catch (_: PackageManager.NameNotFoundException) {
            MetadataInspectorCore.InstallSourceModel(
                status = "unavailable",
                sourceApi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "getInstallSourceInfo"
                } else {
                    "getInstallerPackageName"
                },
                unavailableReason = "not_found",
            )
        } catch (_: Exception) {
            MetadataInspectorCore.InstallSourceModel(
                status = "unavailable",
                sourceApi = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    "getInstallSourceInfo"
                } else {
                    "getInstallerPackageName"
                },
                unavailableReason = "error",
            )
        }
    }

    /**
     * 公開 API (PackageManager.getResourcesForApplication + AssetManager.openXmlResourceParser) で
     * ベース APK の AndroidManifest.xml における <application> 直下 <meta-data> の android:resource 宣言のみを取得する。
     * 重複宣言・android:value 共存・split APK 差分・解析失敗時は補足対象から除外し、誤断定を防ぐ。
     */
    private fun readManifestMetaDataResourceDeclarations(
        packageManager: PackageManager,
        appInfo: ApplicationInfo,
        maxEvents: Int,
    ): Pair<Map<String, MetadataInspectorCore.ManifestResourceDecl>, Resources?> {
        val targetResources = try {
            packageManager.getResourcesForApplication(appInfo)
        } catch (_: Exception) {
            return emptyMap<String, MetadataInspectorCore.ManifestResourceDecl>() to null
        }

        val declarations = HashMap<String, MetadataInspectorCore.ManifestResourceDecl>()
        try {
            targetResources.assets.openXmlResourceParser("AndroidManifest.xml").use { parser ->
                var eventType = parser.eventType
                var events = 0
                var inManifest = false
                var inApplication = false

                while (eventType != XmlPullParser.END_DOCUMENT && events < maxEvents) {
                    events += 1
                    when (eventType) {
                        XmlPullParser.START_TAG -> {
                            val depth = parser.depth
                            val tag = parser.name
                            when {
                                depth == 1 && tag == "manifest" -> inManifest = true
                                depth == 2 && inManifest && tag == "application" -> inApplication = true
                                depth == 3 && inApplication && tag == "meta-data" -> {
                                    val nameResId = parser.getAttributeResourceValue(ANDROID_XML_NS, "name", 0)
                                    val name = if (nameResId != 0) {
                                        try {
                                            targetResources.getString(nameResId)
                                        } catch (_: Exception) {
                                            null
                                        }
                                    } else {
                                        parser.getAttributeValue(ANDROID_XML_NS, "name")
                                    }
                                    if (!name.isNullOrEmpty()) {
                                        val resId = parser.getAttributeResourceValue(ANDROID_XML_NS, "resource", 0)
                                        var hasValueAttr = false
                                        for (i in 0 until parser.attributeCount) {
                                            if (
                                                parser.getAttributeNamespace(i) == ANDROID_XML_NS &&
                                                parser.getAttributeName(i) == "value"
                                            ) {
                                                hasValueAttr = true
                                                break
                                            }
                                        }
                                        val existing = declarations[name]
                                        if (existing != null) {
                                            declarations[name] = existing.copy(ambiguous = true)
                                        } else if (resId != 0 && !hasValueAttr) {
                                            declarations[name] = MetadataInspectorCore.ManifestResourceDecl(
                                                resourceId = resId,
                                                ambiguous = false,
                                            )
                                        } else {
                                            declarations[name] = MetadataInspectorCore.ManifestResourceDecl(
                                                resourceId = 0,
                                                ambiguous = true,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        XmlPullParser.END_TAG -> {
                            val depth = parser.depth
                            val tag = parser.name
                            if (depth == 2 && tag == "application") {
                                inApplication = false
                            } else if (depth == 1 && tag == "manifest") {
                                inManifest = false
                            }
                        }
                    }
                    eventType = parser.next()
                }
            }
        } catch (_: Exception) {
            return emptyMap<String, MetadataInspectorCore.ManifestResourceDecl>() to targetResources
        }
        return declarations to targetResources
    }

    private fun resolveResourceName(
        resources: Resources,
        resId: Int,
    ): MetadataInspectorCore.ResolvedResourceName? {
        return try {
            val name = resources.getResourceName(resId)
            val typeName = try {
                resources.getResourceTypeName(resId)
            } catch (_: Exception) {
                null
            }
            val pkgName = try {
                resources.getResourcePackageName(resId)
            } catch (_: Exception) {
                null
            }
            MetadataInspectorCore.ResolvedResourceName(
                name = name,
                typeName = typeName,
                packageName = pkgName,
            )
        } catch (_: Exception) {
            null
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
