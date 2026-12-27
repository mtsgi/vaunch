package com.mtsgi.vaunch

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.result.ActivityResult
import androidx.lifecycle.Lifecycle
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import org.json.JSONObject
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

@CapacitorPlugin(name = "Launcher")
class LauncherPlugin : Plugin() {
    private var pluginConnectionId: Long = 0L
    private var ownerActivityId: String? = null
    private val homeTargetCancelGate = HomeTargetLaunchCancelGate()
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun resolveOwnerActivityId(): String? {
        val resolved = (activity as? MainActivity)
            ?.getActivityInstanceId()
            ?.takeIf { it.isNotBlank() && it != "-" }
        if (resolved != null) {
            ownerActivityId = resolved
            return resolved
        }
        return ownerActivityId
    }

    override fun load() {
        super.load()
        pluginConnectionId = PackageChangeMonitor.allocatePluginId()
        val isStarted = activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
        PackageChangeMonitor.attachPlugin(
            context = context,
            pluginId = pluginConnectionId,
            plugin = this,
            activityId = resolveOwnerActivityId(),
            isActivityStarted = isStarted,
        )
    }

    override fun handleOnDestroy() {
        homeTargetCancelGate.cancelAll()
        PackageChangeMonitor.detachPlugin(pluginConnectionId, this)
        super.handleOnDestroy()
    }

    @PluginMethod
    fun getApps(call: PluginCall) {
        val forceRefresh = call.getBoolean("forceRefresh", false) ?: false
        val startedAt = SystemClock.elapsedRealtime()
        val clearSeqAtStart = IconCacheManager.currentClearSeq()
        if (forceRefresh) {
            IconCacheManager.invalidateVersionCacheIfInitialized()
        }
        LauncherAppRepository.getApps(
            context = context,
            forceRefresh = forceRefresh,
            onSuccess = { outcome ->
                val appsArray = LauncherAppRepository.toJSArray(outcome.snapshot.apps)
                PerfTracker.log(
                    "native.getApps",
                    fields = arrayOf(
                        "source" to outcome.source,
                        "forceRefresh" to forceRefresh,
                        "count" to appsArray.length(),
                        "webApkCount" to outcome.snapshot.webApkCount,
                        "changeSeq" to outcome.snapshot.baseChangeSeq,
                        "queryMs" to outcome.snapshot.queryElapsedMs,
                        "waitMs" to outcome.waitElapsedMs,
                    ),
                )

                val activeComponents = outcome.snapshot.apps.map { it.componentName }
                // JS 返却前にディスク I/O なしで正規アクティブ一覧を即時記録し、
                // 消失アプリの進行中／遅延取得による復活、新規アプリの誤拒否、古い一覧結果による巻き戻しを防ぐ
                val recordedListEpoch = IconCacheManager.recordAuthoritativeAppList(
                    context = context,
                    activeComponents = activeComponents,
                    expectedClearSeq = clearSeqAtStart,
                    snapshotChangeSeq = outcome.snapshot.baseChangeSeq,
                    snapshotQueryOrderSeq = outcome.snapshot.queryOrderSeq,
                    currentChangeSeq = PackageChangeMonitor.currentChangeSeq(),
                )

                val result = JSObject().apply {
                    put("apps", appsArray)
                    put("source", outcome.source)
                    put("nativeElapsedMs", outcome.snapshot.queryElapsedMs)
                    put("changeSeq", outcome.snapshot.baseChangeSeq)
                }
                call.resolve(result)

                // 正常な最新アプリ一覧取得後にのみ消失アプリの孤立ディスクキャッシュをバックグラウンド掃除する
                // （一覧取得失敗時・クリア競合時・古い一覧結果・新規変更到着時は削除しない）
                if (recordedListEpoch != null) {
                    IconCacheManager.pruneDiskOrphansAsync(
                        context = context,
                        activeComponents = activeComponents,
                        expectedActiveListEpoch = recordedListEpoch,
                        expectedClearSeq = clearSeqAtStart,
                        snapshotChangeSeq = outcome.snapshot.baseChangeSeq,
                        currentChangeSeqProvider = { PackageChangeMonitor.currentChangeSeq() },
                    )
                }
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.getAppsFailed",
                    fields = arrayOf(
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                // Capacitor PluginCall.reject(msg, code, ex) は ex の詳細を Logcat へ出力するため、
                // 機微情報保護のため例外クラス名のみを返却する
                call.reject(
                    "Failed to enumerate launchable apps (${e.javaClass.simpleName}).",
                    "QUERY_FAILED",
                )
            },
        )
    }

    @PluginMethod
    fun getAppIcons(call: PluginCall) {
        val rawArray = call.getArray("componentNames")
        val componentNames = mutableListOf<String>()
        if (rawArray != null) {
            for (i in 0 until rawArray.length()) {
                val comp = rawArray.optString(i, "").trim()
                if (comp.isNotEmpty()) {
                    componentNames.add(comp)
                }
            }
        }
        val maskShape = IconMaskShape.fromId(call.getString("maskShape"))
        val forceRegenerate = call.getBoolean("forceRegenerate", false) ?: false

        val startedAt = SystemClock.elapsedRealtime()
        IconCacheManager.resolveBatchAsync(
            context = context,
            componentNames = componentNames,
            maskShape = maskShape,
            forceRegenerate = forceRegenerate,
            onSuccess = { outcome ->
                val entriesObj = JSObject()
                for ((componentName, res) in outcome.entries) {
                    val entryObj = JSObject().apply {
                        put("status", res.status.wireValue)
                        if (res.url != null) {
                            put("url", res.url)
                        }
                    }
                    entriesObj.put(componentName, entryObj)
                }

                PerfTracker.log(
                    "native.iconBatch",
                    fields = arrayOf(
                        "requested" to outcome.requestedCount,
                        "memHits" to outcome.memHits,
                        "diskHits" to outcome.diskHits,
                        "rendered" to outcome.renderedCount,
                        "notFound" to outcome.notFoundCount,
                        "unavailable" to outcome.unavailableCount,
                        "errors" to outcome.errorCount,
                        "stale" to outcome.staleCount,
                        "force" to forceRegenerate,
                        "elapsedMs" to outcome.elapsedMs,
                    ),
                )

                val result = JSObject().apply {
                    put("entries", entriesObj)
                }
                call.resolve(result)
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.iconBatchFailed",
                    fields = arrayOf(
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to resolve app icons (${e.javaClass.simpleName}).",
                    "ICON_BATCH_FAILED",
                )
            },
        )
    }

    @PluginMethod
    fun clearIconCache(call: PluginCall) {
        val startedAt = SystemClock.elapsedRealtime()
        IconCacheManager.clearAllAsync(
            context = context,
            onSuccess = { cleared ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.iconCacheClear",
                    fields = arrayOf(
                        "clearedFiles" to cleared.clearedFiles,
                        "clearedBytes" to cleared.clearedBytes,
                        "epoch" to cleared.newEpoch,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                val result = JSObject().apply {
                    put("clearedFiles", cleared.clearedFiles)
                    put("clearedBytes", cleared.clearedBytes)
                }
                call.resolve(result)
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.iconCacheClearFailed",
                    fields = arrayOf(
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to clear icon cache (${e.javaClass.simpleName}).",
                    "ICON_CACHE_CLEAR_FAILED",
                )
            },
        )
    }

    @PluginMethod
    fun getIconCacheStats(call: PluginCall) {
        IconCacheManager.getStatsAsync(
            context = context,
            onSuccess = { stats ->
                val result = JSObject().apply {
                    put("memoryBytes", stats.memoryBytes)
                    put("memoryEntries", stats.memoryEntries)
                    put("diskBytes", stats.diskBytes)
                    put("diskEntries", stats.diskEntries)
                }
                call.resolve(result)
            },
            onError = { e ->
                PerfTracker.log(
                    "native.iconCacheStatsFailed",
                    fields = arrayOf("error" to e.javaClass.simpleName),
                )
                call.reject(
                    "Failed to inspect icon cache stats (${e.javaClass.simpleName}).",
                    "ICON_CACHE_STATS_FAILED",
                )
            },
        )
    }

    @PluginMethod
    fun getAppMetadata(call: PluginCall) {
        val packageName = call.getString("packageName")?.trim()
        if (packageName.isNullOrEmpty()) {
            call.reject("packageName is required.", "INVALID_PACKAGE")
            return
        }
        val componentName = call.getString("componentName")?.trim() ?: ""

        val startedAt = SystemClock.elapsedRealtime()
        LauncherAppRepository.inspectPackageMetadata(
            context = context,
            packageName = packageName,
            componentName = componentName,
            onSuccess = { inspected ->
                PerfTracker.log(
                    "native.getAppMetadata",
                    fields = arrayOf(
                        "isWebApk" to inspected.isWebApk,
                        "status" to inspected.metadataStatus,
                        "entryCount" to inspected.entryCount,
                        "truncated" to inspected.truncated,
                        "bytes" to inspected.payloadBytes,
                        "elapsedMs" to inspected.elapsedMs,
                    ),
                )
                call.resolve(inspected.payload)
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                val errorCode = when (e) {
                    is PackageManager.NameNotFoundException -> "PACKAGE_NOT_FOUND"
                    is SecurityException -> "SECURITY_ERROR"
                    is MetadataInspectorCore.PayloadSizeLimitExceededException -> "PAYLOAD_TOO_LARGE"
                    else -> "METADATA_FAILED"
                }
                PerfTracker.log(
                    "native.getAppMetadataFailed",
                    fields = arrayOf(
                        "code" to errorCode,
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to inspect package metadata (${e.javaClass.simpleName}).",
                    errorCode,
                )
            },
        )
    }

    @PluginMethod
    fun checkPackageAvailability(call: PluginCall) {
        val packageName = call.getString("packageName")?.trim()
        val componentName = call.getString("componentName")?.trim() ?: ""
        if (packageName.isNullOrEmpty()) {
            call.reject("packageName is required.", "INVALID_PACKAGE")
            return
        }
        val observedRemovedEvent = call.getBoolean("observedRemovedEvent", false) ?: false

        LauncherAppRepository.checkPackageAvailability(
            context = context,
            packageName = packageName,
            componentName = componentName,
            observedRemovedEvent = observedRemovedEvent,
            onSuccess = { availability ->
                PerfTracker.log(
                    "native.checkPackageAvailability",
                    fields = arrayOf("state" to availability.state),
                )
                val result = JSObject().apply {
                    put("state", availability.state)
                    put(
                        "replacementComponentName",
                        availability.replacementComponentName ?: JSONObject.NULL,
                    )
                }
                call.resolve(result)
            },
        )
    }

    @PluginMethod
    fun copyToClipboard(call: PluginCall) {
        val text = call.getString("text")
        if (text == null) {
            call.reject("text is required.", "INVALID_CLIPBOARD_TEXT")
            return
        }
        val label = call.getString("label")?.trim()?.takeIf { it.isNotEmpty() } ?: "Vaunch"
        val utf8Bytes = text.toByteArray(Charsets.UTF_8).size
        if (!MetadataInspectorCore.isClipboardPayloadWithinLimit(text)) {
            PerfTracker.log(
                "native.copyToClipboard",
                fields = arrayOf(
                    "ok" to false,
                    "code" to "CLIPBOARD_TOO_LARGE",
                    "bytes" to utf8Bytes,
                ),
            )
            call.reject("Clipboard payload exceeds safe size limit.", "CLIPBOARD_TOO_LARGE")
            return
        }

        val clipboard = context.getSystemService(ClipboardManager::class.java)
        if (clipboard == null) {
            PerfTracker.log(
                "native.copyToClipboard",
                fields = arrayOf("ok" to false, "code" to "CLIPBOARD_UNAVAILABLE"),
            )
            call.reject("Clipboard service is unavailable.", "CLIPBOARD_UNAVAILABLE")
            return
        }

        mainHandler.post {
            try {
                clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
                PerfTracker.log(
                    "native.copyToClipboard",
                    fields = arrayOf("ok" to true, "bytes" to utf8Bytes),
                )
                call.resolve(JSObject().apply { put("bytes", utf8Bytes) })
            } catch (e: Exception) {
                val code = if (e.javaClass.simpleName == "TransactionTooLargeException") {
                    "CLIPBOARD_TOO_LARGE"
                } else {
                    "CLIPBOARD_FAILED"
                }
                PerfTracker.log(
                    "native.copyToClipboard",
                    fields = arrayOf(
                        "ok" to false,
                        "code" to code,
                        "error" to e.javaClass.simpleName,
                        "bytes" to utf8Bytes,
                    ),
                )
                call.reject("Failed to write clipboard (${e.javaClass.simpleName}).", code)
            }
        }
    }

    @PluginMethod
    fun getWebApkSummaries(call: PluginCall) {
        val rawArray = call.getArray("packageNames")
        val packageNames = mutableListOf<String>()
        if (rawArray != null) {
            for (i in 0 until rawArray.length()) {
                val pkg = rawArray.optString(i, "").trim()
                if (pkg.isNotEmpty()) {
                    packageNames.add(pkg)
                }
            }
        }

        val startedAt = SystemClock.elapsedRealtime()
        LauncherAppRepository.getWebApkSummaries(
            context = context,
            packageNames = packageNames,
            onSuccess = { outcome ->
                PerfTracker.log(
                    "native.webApkSummaries",
                    fields = arrayOf(
                        "requested" to outcome.requestedCount,
                        "okCount" to outcome.okCount,
                        "notFoundCount" to outcome.notFoundCount,
                        "errorCount" to outcome.errorCount,
                        "elapsedMs" to outcome.elapsedMs,
                    ),
                )
                val result = JSObject().apply {
                    put("entries", outcome.entries)
                }
                call.resolve(result)
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.webApkSummariesFailed",
                    fields = arrayOf(
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to inspect WebAPK summaries (${e.javaClass.simpleName}).",
                    "WEBAPK_SUMMARY_FAILED",
                )
            },
        )
    }

    @PluginMethod
    fun logPerfEvent(call: PluginCall) {
        val eventName = call.getString("event")?.trim()
        if (eventName.isNullOrEmpty()) {
            call.resolve()
            return
        }

        val pairs = mutableListOf<Pair<String, Any?>>()
        call.getString("jsBootId")?.let { pairs.add("jsBoot" to it) }
        if (call.data.has("vueMountId") && !call.data.isNull("vueMountId")) {
            pairs.add("vueMount" to call.data.optInt("vueMountId"))
        }
        PerfTracker.sinceCurrentActivityCreateMs()?.let { pairs.add("sinceActMs" to it) }

        val fieldsObj = call.getObject("fields")
        if (fieldsObj != null) {
            val keys = fieldsObj.keys()
            var count = 0
            while (keys.hasNext() && count < MAX_PERF_FIELDS) {
                val key = keys.next()
                if (!fieldsObj.isNull(key)) {
                    val value = fieldsObj.opt(key)
                    if (value is Number || value is Boolean || value is String) {
                        pairs.add(key to value)
                        count += 1
                    }
                }
            }
        }

        PerfTracker.log(
            "js.$eventName",
            fields = pairs.toTypedArray(),
        )
        call.resolve()
    }

    private fun checkComponentLaunchable(
        launcherApps: LauncherApps,
        component: ComponentName,
    ): ComponentExistenceCheckOutcome {
        return try {
            val candidates = launcherApps.getActivityList(component.packageName, Process.myUserHandle())
            if (candidates.any { it.componentName == component }) {
                ComponentExistenceCheckOutcome.Exists
            } else {
                ComponentExistenceCheckOutcome.NotFound
            }
        } catch (e: SecurityException) {
            ComponentExistenceCheckOutcome.Error(
                code = "SECURITY_ERROR",
                message = "Permission denied to verify target app (${e.javaClass.simpleName}).",
                errorType = e.javaClass.simpleName,
            )
        } catch (e: Exception) {
            ComponentExistenceCheckOutcome.Error(
                code = "TARGET_CHECK_FAILED",
                message = "Failed to verify target app availability (${e.javaClass.simpleName}).",
                errorType = e.javaClass.simpleName,
            )
        }
    }

    private fun startLaunchableComponent(
        launcherApps: LauncherApps,
        component: ComponentName,
        verifyExists: Boolean,
    ): ComponentLaunchOutcome {
        val userHandle = Process.myUserHandle()
        return try {
            if (verifyExists) {
                when (val check = checkComponentLaunchable(launcherApps, component)) {
                    is ComponentExistenceCheckOutcome.Exists -> Unit
                    is ComponentExistenceCheckOutcome.NotFound -> {
                        return ComponentLaunchOutcome.Failure(
                            code = "APP_NOT_FOUND",
                            message = "Target app component was not found.",
                        )
                    }
                    is ComponentExistenceCheckOutcome.Error -> {
                        return ComponentLaunchOutcome.Failure(
                            code = check.code,
                            message = check.message,
                            errorType = check.errorType,
                        )
                    }
                }
            }
            launcherApps.startMainActivity(component, userHandle, null, null)
            ComponentLaunchOutcome.Success
        } catch (e: ActivityNotFoundException) {
            ComponentLaunchOutcome.Failure(
                code = "APP_NOT_FOUND",
                message = "Activity not found (${e.javaClass.simpleName}).",
                errorType = e.javaClass.simpleName,
            )
        } catch (e: SecurityException) {
            ComponentLaunchOutcome.Failure(
                code = "SECURITY_ERROR",
                message = "Permission denied to start app (${e.javaClass.simpleName}).",
                errorType = e.javaClass.simpleName,
            )
        } catch (e: IllegalArgumentException) {
            ComponentLaunchOutcome.Failure(
                code = "INVALID_COMPONENT",
                message = "Invalid launch component (${e.javaClass.simpleName}).",
                errorType = e.javaClass.simpleName,
            )
        } catch (e: Exception) {
            ComponentLaunchOutcome.Failure(
                code = "LAUNCH_FAILED",
                message = "Failed to start app (${e.javaClass.simpleName}).",
                errorType = e.javaClass.simpleName,
            )
        }
    }

    /**
     * 最終キャンセル判定・ホスト Activity 適格判定・startMainActivity をメインスレッド上で
     * 原子的（onNewIntent / onPause / onWindowFocusChanged と同一スレッド）に実行する。
     * タイムアウト／割り込み時はキューから Runnable を除去しつつ原子的状態遷移で競合を排他する。
     */
    private fun startHomeTargetOnMainThread(
        launcherApps: LauncherApps,
        component: ComponentName,
        isCancelled: () -> Boolean,
        isHostEligible: () -> Boolean,
    ): ComponentLaunchOutcome {
        return HomeTargetCore.runOnMainThreadCancellably(
            isMainThread = { Looper.myLooper() == Looper.getMainLooper() },
            postAction = { runnable -> mainHandler.post(runnable) },
            removeAction = { runnable -> mainHandler.removeCallbacks(runnable) },
            timeoutMs = MAIN_THREAD_LAUNCH_TIMEOUT_MS,
            execute = {
                when {
                    isCancelled() -> ComponentLaunchOutcome.Failure(
                        code = "LAUNCH_CANCELLED",
                        message = "Home target launch was cancelled.",
                    )
                    !isHostEligible() -> ComponentLaunchOutcome.Failure(
                        code = "ACTIVITY_NOT_FOREGROUND",
                        message = "Host activity is not active or focused.",
                    )
                    else -> startLaunchableComponent(launcherApps, component, verifyExists = false)
                }
            },
        )
    }

    @PluginMethod
    fun launchApp(call: PluginCall) {
        val rawComponent = call.getString("componentName")?.trim()
        if (rawComponent.isNullOrEmpty()) {
            call.reject("componentName is required.", "INVALID_COMPONENT")
            return
        }

        val component = ComponentName.unflattenFromString(rawComponent)
        if (component == null) {
            call.reject("Invalid componentName.", "INVALID_COMPONENT")
            return
        }

        val launcherApps = context.getSystemService(LauncherApps::class.java)
        if (launcherApps == null) {
            call.reject("LauncherApps service is unavailable.", "SERVICE_UNAVAILABLE")
            return
        }

        val startedAt = SystemClock.elapsedRealtime()
        val isWebApk = PerfDiagnostics.isLikelyWebApkPackage(component.packageName)
        when (val outcome = startLaunchableComponent(launcherApps, component, verifyExists = true)) {
            is ComponentLaunchOutcome.Success -> {
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.launchApp",
                    fields = arrayOf(
                        "ok" to true,
                        "isWebApk" to isWebApk,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.resolve()
            }
            is ComponentLaunchOutcome.Failure -> {
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                val fields = mutableListOf<Pair<String, Any?>>(
                    "ok" to false,
                    "isWebApk" to isWebApk,
                    "code" to outcome.code,
                )
                if (outcome.errorType != null) {
                    fields.add("error" to outcome.errorType)
                }
                fields.add("elapsedMs" to elapsedMs)
                PerfTracker.log("native.launchApp", fields = fields.toTypedArray())
                call.reject(outcome.message, outcome.code)
            }
        }
    }

    @PluginMethod
    fun cancelHomeTargetLaunch(call: PluginCall) {
        val requestId = call.data.optLong("requestId", 0L)
        homeTargetCancelGate.cancelUpTo(requestId)
        call.resolve()
    }

    @PluginMethod
    fun launchHomeTarget(call: PluginCall) {
        val kind = HomeTargetKind.fromIdOrNull(call.getString("kind")?.trim())
        if (kind == null) {
            call.reject("Valid kind (clock or date) is required.", "INVALID_TARGET_KIND")
            return
        }

        val launcherApps = context.getSystemService(LauncherApps::class.java)
        if (launcherApps == null) {
            call.reject("LauncherApps service is unavailable.", "SERVICE_UNAVAILABLE")
            return
        }

        val preferredComponentName = call.getString("preferredComponentName")?.trim()
        val requestId = call.data.optLong("requestId", 0L)
        val startEpoch = homeTargetCancelGate.snapshotEpoch()
        val startedAt = SystemClock.elapsedRealtime()
        val appContext = context.applicationContext ?: context
        val isCancelled: () -> Boolean = { homeTargetCancelGate.isCancelled(requestId, startEpoch) }
        val isHostEligible: () -> Boolean = { (activity as? MainActivity)?.isEligibleForUserLaunch() == true }

        // CapacitorPlugins スレッドを専有せず専用ワーカースレッドで候補解決を行うことで、
        // 解決中に JS から cancelHomeTargetLaunch が届いた場合も即座にキャンセルを反映できるようにする
        homeTargetExecutor.execute {
            val outcome = HomeTargetCore.executeHomeTargetLaunchPlan(
                preferredComponentName = preferredComponentName,
                isHostEligible = isHostEligible,
                isCancelled = isCancelled,
                checkComponentExists = { rawComp ->
                    val parsed = ComponentName.unflattenFromString(rawComp)
                    if (parsed == null) {
                        ComponentExistenceCheckOutcome.NotFound
                    } else {
                        checkComponentLaunchable(launcherApps, parsed)
                    }
                },
                resolveAutoTarget = {
                    HomeTargetResolver.resolveAutoTarget(
                        context = appContext,
                        kind = kind,
                        launcherApps = launcherApps,
                        isCancelled = isCancelled,
                    )
                },
                startComponent = { rawComp ->
                    val parsed = ComponentName.unflattenFromString(rawComp)
                    if (parsed == null) {
                        ComponentLaunchOutcome.Failure("INVALID_COMPONENT", "Invalid componentName.")
                    } else {
                        startHomeTargetOnMainThread(
                            launcherApps = launcherApps,
                            component = parsed,
                            isCancelled = isCancelled,
                            isHostEligible = isHostEligible,
                        )
                    }
                },
            )

            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            when (outcome) {
                is HomeTargetLaunchOutcome.Success -> {
                    PerfTracker.log(
                        "native.launchHomeTarget",
                        fields = arrayOf(
                            "ok" to true,
                            "kind" to kind.id,
                            "mode" to outcome.mode.id,
                            "candidates" to outcome.candidateCount,
                            "tier" to outcome.signalTier,
                            "elapsedMs" to elapsedMs,
                        ),
                    )
                    val result = JSObject().apply {
                        put("mode", outcome.mode.id)
                        put("componentName", outcome.componentName)
                    }
                    call.resolve(result)
                }
                is HomeTargetLaunchOutcome.Failure -> {
                    val fields = mutableListOf<Pair<String, Any?>>(
                        "ok" to false,
                        "kind" to kind.id,
                        "mode" to outcome.mode.id,
                        "code" to outcome.code,
                        "candidates" to outcome.candidateCount,
                        "tier" to outcome.signalTier,
                    )
                    if (outcome.errorType != null) {
                        fields.add("error" to outcome.errorType)
                    }
                    fields.add("elapsedMs" to elapsedMs)
                    PerfTracker.log("native.launchHomeTarget", fields = fields.toTypedArray())
                    call.reject(outcome.message, outcome.code)
                }
            }
        }
    }

    @PluginMethod
    fun isDefaultHome(call: PluginCall) {
        try {
            val result = JSObject().apply {
                put("value", checkIsDefaultHome())
            }
            call.resolve(result)
        } catch (e: Exception) {
            PerfTracker.log(
                "native.isDefaultHomeFailed",
                fields = arrayOf("error" to e.javaClass.simpleName),
            )
            call.reject(
                "Failed to check default home status (${e.javaClass.simpleName}).",
                "CHECK_HOME_FAILED",
            )
        }
    }

    @PluginMethod
    fun requestDefaultHome(call: PluginCall) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            call.reject("RoleManager.ROLE_HOME requires Android 10 or higher.", "ROLE_UNAVAILABLE")
            return
        }

        val roleManager = context.getSystemService(RoleManager::class.java)
        if (roleManager == null || !roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
            call.reject("RoleManager.ROLE_HOME is not available on this device.", "ROLE_UNAVAILABLE")
            return
        }

        if (roleManager.isRoleHeld(RoleManager.ROLE_HOME)) {
            call.resolve()
            return
        }

        try {
            val intent = roleManager.createRequestRoleIntent(RoleManager.ROLE_HOME)
            startActivityForResult(call, intent, "handleHomeRoleResult")
        } catch (e: Exception) {
            PerfTracker.log(
                "native.requestDefaultHomeFailed",
                fields = arrayOf("error" to e.javaClass.simpleName),
            )
            call.reject(
                "Failed to launch home role request (${e.javaClass.simpleName}).",
                "ROLE_REQUEST_FAILED",
            )
        }
    }

    @ActivityCallback
    private fun handleHomeRoleResult(call: PluginCall?, result: ActivityResult) {
        PerfTracker.log(
            "native.requestDefaultHomeResult",
            fields = arrayOf("resultCode" to result.resultCode),
        )
        // 承認・キャンセルいずれでも完了として返し、JS 側で isDefaultHome() を再取得する
        call?.resolve()
    }

    @PluginMethod
    fun openAppInfo(call: PluginCall) {
        val packageName = call.getString("packageName")?.trim()
        if (packageName.isNullOrEmpty()) {
            call.reject("packageName is required.", "INVALID_PACKAGE")
            return
        }
        val rawComponent = call.getString("componentName")?.trim()
        val component = if (!rawComponent.isNullOrEmpty()) ComponentName.unflattenFromString(rawComponent) else null
        val launcherApps = context.getSystemService(LauncherApps::class.java)

        if (component != null && launcherApps != null) {
            try {
                launcherApps.startAppDetailsActivity(component, Process.myUserHandle(), null, null)
                PerfTracker.log(
                    "native.openAppInfo",
                    fields = arrayOf("ok" to true, "mode" to "launcher_apps"),
                )
                call.resolve()
                return
            } catch (_: Exception) {
                // Fall through to ACTION_APPLICATION_DETAILS_SETTINGS
            }
        }

        try {
            val detailsIntent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(detailsIntent)
            PerfTracker.log(
                "native.openAppInfo",
                fields = arrayOf("ok" to true, "mode" to "settings_fallback"),
            )
            call.resolve()
        } catch (e: Exception) {
            PerfTracker.log(
                "native.openAppInfo",
                fields = arrayOf("ok" to false, "error" to e.javaClass.simpleName),
            )
            call.reject("Failed to open Android app info (${e.javaClass.simpleName}).", "APP_INFO_FAILED")
        }
    }

    @PluginMethod
    fun openHomeSettings(call: PluginCall) {
        val actions = listOf(
            Settings.ACTION_HOME_SETTINGS,
            Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
            Settings.ACTION_SETTINGS,
        )
        var lastError: Exception? = null
        for ((index, action) in actions.withIndex()) {
            try {
                val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                PerfTracker.log(
                    "native.openHomeSettings",
                    fields = arrayOf("ok" to true, "fallbackIdx" to index),
                )
                call.resolve()
                return
            } catch (e: ActivityNotFoundException) {
                lastError = e
            } catch (e: SecurityException) {
                lastError = e
            } catch (e: Exception) {
                lastError = e
            }
        }
        val errName = lastError?.javaClass?.simpleName ?: "UnknownException"
        PerfTracker.log(
            "native.openHomeSettings",
            fields = arrayOf("ok" to false, "error" to errName),
        )
        call.reject("Failed to open Android home settings ($errName).", "HOME_SETTINGS_FAILED")
    }

    @PluginMethod
    fun consumePendingHomeIntent(call: PluginCall) {
        val pendingSeq = PerfTracker.consumePendingHomeIntent(SystemClock.elapsedRealtime())
        val result = JSObject().apply {
            put("seq", pendingSeq ?: JSONObject.NULL)
        }
        call.resolve(result)
    }

    @PluginMethod
    fun loadSettings(call: PluginCall) {
        val startedAt = SystemClock.elapsedRealtime()
        SettingsRepository.getStore(context).loadRawAsync(
            onSuccess = { raw ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                val bytes = raw?.toByteArray(Charsets.UTF_8)?.size ?: 0
                PerfTracker.log(
                    "native.loadSettings",
                    fields = arrayOf(
                        "hasData" to (raw != null),
                        "bytes" to bytes,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                val result = JSObject().apply {
                    put("raw", raw ?: JSONObject.NULL)
                }
                call.resolve(result)
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.loadSettingsFailed",
                    fields = arrayOf(
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to load persisted settings (${e.javaClass.simpleName}).",
                    "SETTINGS_LOAD_FAILED",
                )
            },
        )
    }

    @PluginMethod
    fun saveSettings(call: PluginCall) {
        val raw = call.getString("raw")
        if (raw.isNullOrBlank()) {
            call.reject("raw settings JSON is required.", "INVALID_SETTINGS")
            return
        }

        val startedAt = SystemClock.elapsedRealtime()
        SettingsRepository.getStore(context).saveRawAsync(
            raw = raw,
            onSuccess = { bytes ->
                val finishResolve = {
                    val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                    PerfTracker.log(
                        "native.saveSettings",
                        fields = arrayOf(
                            "bytes" to bytes,
                            "elapsedMs" to elapsedMs,
                        ),
                    )
                    val result = JSObject().apply {
                        put("bytes", bytes)
                    }
                    call.resolve(result)
                }
                val hostActivity = activity as? MainActivity
                if (hostActivity != null && !hostActivity.isFinishing && !hostActivity.isDestroyed) {
                    hostActivity.runOnUiThread {
                        try {
                            hostActivity.syncPersistedBootAppearanceFromRaw(raw)
                        } catch (_: Throwable) {
                            // 永続化自体は完了しているためスクリプト更新例外で保存成功を失敗扱いにしない
                        }
                        finishResolve()
                    }
                } else {
                    finishResolve()
                }
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                val errorCode = when (e) {
                    is IllegalArgumentException -> "INVALID_SETTINGS"
                    is SettingsWriteException -> "SETTINGS_WRITE_FAILED"
                    else -> "SETTINGS_SAVE_FAILED"
                }
                PerfTracker.log(
                    "native.saveSettingsFailed",
                    fields = arrayOf(
                        "code" to errorCode,
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to save persisted settings (${e.javaClass.simpleName}).",
                    errorCode,
                )
            },
        )
    }

    @PluginMethod
    fun applyNativeAppearance(call: PluginCall) {
        val themeMode = SystemUiThemeMode.fromIdOrNull(call.getString("theme"))
        if (themeMode == null) {
            call.reject("Invalid theme mode.", "INVALID_THEME")
            return
        }
        val rawAccent = call.getString("accentColor")
        val accentRgb = if (rawAccent != null) {
            val parsed = SystemUiCore.parseHexColorRgb(rawAccent)
            if (parsed == null) {
                call.reject("Invalid accentColor format.", "INVALID_ACCENT_COLOR")
                return
            }
            parsed
        } else {
            null
        }

        val rawSurfaceMode = call.getString("surfaceMode")
        val surfaceMode = when (rawSurfaceMode) {
            null, "solid" -> SystemUiSurfaceMode.SOLID
            "wallpaper" -> SystemUiSurfaceMode.WALLPAPER
            else -> {
                call.reject("Invalid surfaceMode.", "INVALID_SURFACE_MODE")
                return
            }
        }

        val bootBackground = if (call.data.has("bootBackground") && !call.data.isNull("bootBackground")) {
            val rawBgObj = call.getObject("bootBackground")
            if (rawBgObj == null) {
                call.reject("Invalid bootBackground object.", "INVALID_BOOT_BACKGROUND")
                return
            }
            val parsedBg = SystemUiCore.parseBootBackgroundFields(
                rawMode = rawBgObj.opt("mode") as? String,
                rawTextColor = rawBgObj.opt("wallpaperTextColor") as? String,
                rawOverlayMode = rawBgObj.opt("wallpaperOverlayMode") as? String,
                rawOverlayOpacity = rawBgObj.opt("wallpaperOverlayOpacity"),
            )
            if (parsedBg == null) {
                call.reject("Invalid bootBackground fields.", "INVALID_BOOT_BACKGROUND")
                return
            }
            parsedBg
        } else {
            null
        }

        val rawBootBgMode = call.getString("bootBackgroundMode")
        val bootBackgroundMode = if (rawBootBgMode != null) {
            val parsed = HomeBackgroundMode.fromIdOrNull(rawBootBgMode)
            if (parsed == null) {
                call.reject("Invalid bootBackgroundMode.", "INVALID_BACKGROUND_MODE")
                return
            }
            parsed
        } else {
            null
        }

        val showWallpaperFlag = readOptionalBoolean(call, "showWallpaperFlag")
        val windowFormatTranslucent = readOptionalBoolean(call, "windowFormatTranslucent")
        val lightStatusBarIcons = readOptionalBoolean(call, "lightStatusBarIcons")
        val lightNavigationBarIcons = readOptionalBoolean(call, "lightNavigationBarIcons")
        val enforceNavigationBarContrast = readOptionalBoolean(call, "enforceNavigationBarContrast")

        val hostActivity = activity as? MainActivity
        dispatchNativeAppearanceApply(
            isActivityAvailable = {
                hostActivity != null && !hostActivity.isFinishing && !hostActivity.isDestroyed
            },
            isOnMainThread = { Looper.myLooper() == Looper.getMainLooper() },
            postToMainThread = { task -> hostActivity!!.runOnUiThread(task) },
            applyOnMainThread = {
                hostActivity!!.applyAppearancePreference(
                    themeMode = themeMode,
                    accentColorRgb = accentRgb,
                    surfaceMode = surfaceMode,
                    showWallpaperFlag = showWallpaperFlag,
                    windowFormatTranslucent = windowFormatTranslucent,
                    lightStatusBarIcons = lightStatusBarIcons,
                    lightNavigationBarIcons = lightNavigationBarIcons,
                    enforceNavigationBarContrast = enforceNavigationBarContrast,
                    bootBackground = bootBackground,
                    bootBackgroundMode = bootBackgroundMode,
                )
            },
            onResolve = { applied ->
                val result = JSObject().apply {
                    put(
                        "effectiveSurfaceMode",
                        if (applied.effectiveSurfaceMode == SystemUiSurfaceMode.WALLPAPER) "wallpaper" else "solid",
                    )
                    put("wallpaperSupported", applied.wallpaperSupported)
                    put("unavailableReason", applied.unavailableReason?.id ?: JSONObject.NULL)
                }
                call.resolve(result)
            },
            onReject = { message, code, error ->
                PerfTracker.log(
                    "native.applyAppearanceFailed",
                    fields = arrayOf(
                        "code" to code,
                        "themeMode" to themeMode.id,
                        "surface" to surfaceMode.name.lowercase(),
                        "error" to (error?.javaClass?.simpleName ?: "unavailable"),
                    ),
                )
                call.reject(message, code)
            },
        )
    }

    @PluginMethod
    fun getWallpaperState(call: PluginCall) {
        val refresh = call.getBoolean("refresh", false) ?: false
        val hostActivity = activity as? MainActivity
        if (hostActivity == null || hostActivity.isFinishing || hostActivity.isDestroyed) {
            call.reject("MainActivity is unavailable.", "ACTIVITY_UNAVAILABLE")
            return
        }
        hostActivity.runOnUiThread {
            if (hostActivity.isFinishing || hostActivity.isDestroyed) {
                call.reject("MainActivity is unavailable.", "ACTIVITY_UNAVAILABLE")
                return@runOnUiThread
            }
            hostActivity.requestWallpaperState(refresh) { snapshot ->
                if (snapshot == null) {
                    call.reject("Wallpaper state is unavailable.", "WALLPAPER_STATE_UNAVAILABLE")
                } else {
                    call.resolve(wallpaperSnapshotToJSObject(snapshot))
                }
            }
        }
    }

    @PluginMethod
    fun retryWallpaperDisplay(call: PluginCall) {
        val hostActivity = activity as? MainActivity
        if (hostActivity == null || hostActivity.isFinishing || hostActivity.isDestroyed) {
            call.reject("MainActivity is unavailable.", "ACTIVITY_UNAVAILABLE")
            return
        }
        hostActivity.runOnUiThread {
            if (hostActivity.isFinishing || hostActivity.isDestroyed) {
                call.reject("MainActivity is unavailable.", "ACTIVITY_UNAVAILABLE")
                return@runOnUiThread
            }
            hostActivity.retryWallpaperDisplay { snapshot ->
                if (snapshot == null) {
                    call.reject("Wallpaper state is unavailable.", "WALLPAPER_STATE_UNAVAILABLE")
                } else {
                    call.resolve(wallpaperSnapshotToJSObject(snapshot))
                }
            }
        }
    }

    @PluginMethod
    fun setWallpaperMonitoring(call: PluginCall) {
        val enabled = call.getBoolean("enabled", false) ?: false
        val hostActivity = activity as? MainActivity
        dispatchNativeAppearanceApply(
            isActivityAvailable = {
                hostActivity != null && !hostActivity.isFinishing && !hostActivity.isDestroyed
            },
            isOnMainThread = { Looper.myLooper() == Looper.getMainLooper() },
            postToMainThread = { task -> hostActivity!!.runOnUiThread(task) },
            applyOnMainThread = {
                hostActivity!!.setWallpaperMonitoring(enabled)
            },
            onResolve = { active ->
                val result = JSObject().apply {
                    put("active", active)
                }
                call.resolve(result)
            },
            onReject = { message, code, _ ->
                call.reject(message, code)
            },
        )
    }

    @PluginMethod
    fun openWallpaperPicker(call: PluginCall) {
        val (decision, intent) = WallpaperMonitor.resolvePickerIntent(context)
        when (decision) {
            WallpaperPickerDecision.DISALLOWED -> {
                PerfTracker.log(
                    "native.openWallpaperPicker",
                    fields = arrayOf("ok" to false, "code" to "WALLPAPER_CHANGE_DISALLOWED"),
                )
                call.reject(
                    "Wallpaper changes are not allowed on this device or user profile.",
                    "WALLPAPER_CHANGE_DISALLOWED",
                )
                return
            }
            WallpaperPickerDecision.UNAVAILABLE -> {
                PerfTracker.log(
                    "native.openWallpaperPicker",
                    fields = arrayOf("ok" to false, "code" to "WALLPAPER_PICKER_UNAVAILABLE"),
                )
                call.reject(
                    "No Android wallpaper picker activity is available.",
                    "WALLPAPER_PICKER_UNAVAILABLE",
                )
                return
            }
            WallpaperPickerDecision.LAUNCH_STANDARD,
            WallpaperPickerDecision.LAUNCH_LIVE_CHOOSER -> {
                val targetIntent = intent
                if (targetIntent == null) {
                    call.reject(
                        "No Android wallpaper picker activity is available.",
                        "WALLPAPER_PICKER_UNAVAILABLE",
                    )
                    return
                }
                val mode = if (decision == WallpaperPickerDecision.LAUNCH_STANDARD) "standard" else "live_chooser"
                try {
                    context.startActivity(targetIntent)
                    PerfTracker.log(
                        "native.openWallpaperPicker",
                        fields = arrayOf("ok" to true, "mode" to mode),
                    )
                    call.resolve(JSObject().apply { put("launched", true) })
                } catch (e: ActivityNotFoundException) {
                    PerfTracker.log(
                        "native.openWallpaperPicker",
                        fields = arrayOf("ok" to false, "mode" to mode, "code" to "WALLPAPER_PICKER_UNAVAILABLE", "error" to e.javaClass.simpleName),
                    )
                    call.reject("Wallpaper picker activity not found (${e.javaClass.simpleName}).", "WALLPAPER_PICKER_UNAVAILABLE")
                } catch (e: SecurityException) {
                    PerfTracker.log(
                        "native.openWallpaperPicker",
                        fields = arrayOf("ok" to false, "mode" to mode, "code" to "WALLPAPER_CHANGE_DISALLOWED", "error" to e.javaClass.simpleName),
                    )
                    call.reject("Permission denied to open wallpaper picker (${e.javaClass.simpleName}).", "WALLPAPER_CHANGE_DISALLOWED")
                } catch (e: Exception) {
                    PerfTracker.log(
                        "native.openWallpaperPicker",
                        fields = arrayOf("ok" to false, "mode" to mode, "code" to "WALLPAPER_PICKER_FAILED", "error" to e.javaClass.simpleName),
                    )
                    call.reject("Failed to open wallpaper picker (${e.javaClass.simpleName}).", "WALLPAPER_PICKER_FAILED")
                }
            }
        }
    }

    private fun readOptionalBoolean(call: PluginCall, key: String): Boolean? {
        if (!call.data.has(key) || call.data.isNull(key)) {
            return null
        }
        return call.getBoolean(key)
    }

    @PluginMethod
    fun consumePendingAppsChanged(call: PluginCall) {
        val isStarted = activity?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) == true
        val pendingBatch = PackageChangeMonitor.consumePendingBatch(
            context = context,
            pluginId = pluginConnectionId,
            plugin = this,
            activityId = resolveOwnerActivityId(),
            isActivityStarted = isStarted,
        )
        val result = JSObject().apply {
            put("event", if (pendingBatch != null) batchToJSObject(pendingBatch) else JSONObject.NULL)
            put("monitoring", PackageChangeMonitor.isMonitoring())
            put("currentChangeSeq", PackageChangeMonitor.currentChangeSeq())
        }
        call.resolve(result)
    }

    @PluginMethod
    fun ackAppsChanged(call: PluginCall) {
        val seq = if (call.data.has("seq") && !call.data.isNull("seq")) {
            call.data.optLong("seq", 0L)
        } else {
            0L
        }
        val acked = PackageChangeMonitor.ackAppliedSeq(
            pluginId = pluginConnectionId,
            plugin = this,
            appliedSeq = seq,
        )
        val result = JSObject().apply {
            put("acked", acked)
            put("currentChangeSeq", PackageChangeMonitor.currentChangeSeq())
        }
        call.resolve(result)
    }

    fun dispatchBackPressed(): Boolean {
        if (!hasListeners(EVENT_BACK_PRESSED)) {
            return false
        }
        notifyListeners(EVENT_BACK_PRESSED, JSObject())
        return true
    }

    fun dispatchHomeIntent(seq: Long): Boolean {
        // 明示的 HOME Intent 到着時点で進行中の時計・日付起動をメインスレッド上で即座にキャンセルする
        homeTargetCancelGate.cancelAll()
        if (!hasListeners(EVENT_HOME_INTENT)) {
            return false
        }
        notifyListeners(EVENT_HOME_INTENT, JSObject().apply { put("seq", seq) })
        return true
    }

    fun dispatchAppsChanged(batch: PackageChangeBatch): Boolean {
        if (!hasListeners(EVENT_APPS_CHANGED)) {
            return false
        }
        notifyListeners(EVENT_APPS_CHANGED, batchToJSObject(batch))
        return true
    }

    fun dispatchWallpaperChanged(snapshot: WallpaperStateSnapshot): Boolean {
        if (!hasListeners(EVENT_WALLPAPER_CHANGED)) {
            return false
        }
        notifyListeners(EVENT_WALLPAPER_CHANGED, wallpaperSnapshotToJSObject(snapshot))
        return true
    }

    private fun wallpaperSnapshotToJSObject(snapshot: WallpaperStateSnapshot): JSObject {
        return JSObject().apply {
            put("supported", snapshot.supported)
            put("unavailableReason", snapshot.unavailableReason?.id ?: JSONObject.NULL)
            put("wallpaperKind", snapshot.wallpaperKind.id)
            put("canOpenWallpaperPicker", snapshot.canOpenWallpaperPicker)
            put("setWallpaperAllowed", snapshot.setWallpaperAllowed)
            put("touchEventsControlSupported", snapshot.touchEventsControlSupported)
            put("colorSource", snapshot.colorSource.id)
            put("supportsDarkText", snapshot.supportsDarkText ?: JSONObject.NULL)
            put("primaryLuminance", snapshot.primaryLuminance ?: JSONObject.NULL)
            put("luminanceSpread", snapshot.luminanceSpread ?: JSONObject.NULL)
            put("seq", snapshot.seq)
        }
    }

    private fun batchToJSObject(batch: PackageChangeBatch): JSObject {
        val reasonsArr = JSArray()
        for (reason in batch.reasons) {
            reasonsArr.put(reason)
        }
        val packagesArr = JSArray()
        for (pkg in batch.packages) {
            packagesArr.put(pkg)
        }
        val removedPackagesArr = JSArray()
        for (pkg in batch.removedPackages) {
            removedPackagesArr.put(pkg)
        }
        return JSObject().apply {
            put("seq", batch.seq)
            put("reasons", reasonsArr)
            put("packages", packagesArr)
            put("removedPackages", removedPackagesArr)
            put("packageCount", batch.packageCount)
            put("eventCount", batch.eventCount)
            put("webApkAffected", batch.webApkAffected)
            put("overflowed", batch.overflowed)
        }
    }

    private fun checkIsDefaultHome(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = context.getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_HOME)) {
                return roleManager.isRoleHeld(RoleManager.ROLE_HOME)
            }
        }

        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val resolveInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.resolveActivity(
                homeIntent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }
        return resolveInfo?.activityInfo?.packageName == context.packageName
    }

    companion object {
        private const val MAX_PERF_FIELDS = 16
        private const val MAIN_THREAD_LAUNCH_TIMEOUT_MS = 2_000L
        private const val EVENT_BACK_PRESSED = "backPressed"
        private const val EVENT_HOME_INTENT = "homeIntent"
        private const val EVENT_APPS_CHANGED = "appsChanged"
        private const val EVENT_WALLPAPER_CHANGED = "wallpaperChanged"
        private val homeTargetExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "vaunch-home-target").apply { isDaemon = true }
        }
    }
}
