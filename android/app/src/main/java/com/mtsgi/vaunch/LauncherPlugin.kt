package com.mtsgi.vaunch

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.activity.result.ActivityResult
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin

@CapacitorPlugin(name = "Launcher")
class LauncherPlugin : Plugin() {
    @PluginMethod
    fun getApps(call: PluginCall) {
        val forceRefresh = call.getBoolean("forceRefresh", false) ?: false
        val startedAt = SystemClock.elapsedRealtime()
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
                        "queryMs" to outcome.snapshot.queryElapsedMs,
                        "waitMs" to outcome.waitElapsedMs,
                    ),
                )

                val result = JSObject().apply {
                    put("apps", appsArray)
                    put("source", outcome.source)
                    put("nativeElapsedMs", outcome.snapshot.queryElapsedMs)
                }
                call.resolve(result)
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
    fun getAppMetadata(call: PluginCall) {
        val packageName = call.getString("packageName")?.trim()
        if (packageName.isNullOrEmpty()) {
            call.reject("packageName is required.", "INVALID_PACKAGE")
            return
        }

        val startedAt = SystemClock.elapsedRealtime()
        LauncherAppRepository.inspectPackageMetadata(
            context = context,
            packageName = packageName,
            onSuccess = { inspected ->
                PerfTracker.log(
                    "native.getAppMetadata",
                    fields = arrayOf(
                        "isWebApk" to inspected.isWebApk,
                        "entryCount" to inspected.entryCount,
                        "elapsedMs" to inspected.elapsedMs,
                    ),
                )

                val result = JSObject().apply {
                    put("packageName", inspected.packageName)
                    put("metadata", inspected.metadata)
                    if (inspected.webApk != null) {
                        put("webApk", inspected.webApk)
                    }
                }
                call.resolve(result)
            },
            onError = { e ->
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.getAppMetadataFailed",
                    fields = arrayOf(
                        "error" to e.javaClass.simpleName,
                        "elapsedMs" to elapsedMs,
                    ),
                )
                call.reject(
                    "Failed to inspect package metadata (${e.javaClass.simpleName}).",
                    "METADATA_FAILED",
                )
            },
        )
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
        val userHandle = Process.myUserHandle()
        val isWebApk = PerfDiagnostics.isLikelyWebApkPackage(component.packageName)
        try {
            val candidates = launcherApps.getActivityList(component.packageName, userHandle)
            val exists = candidates.any { it.componentName == component }
            if (!exists) {
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                PerfTracker.log(
                    "native.launchApp",
                    fields = arrayOf("ok" to false, "isWebApk" to isWebApk, "code" to "APP_NOT_FOUND", "elapsedMs" to elapsedMs),
                )
                call.reject("Target app component was not found.", "APP_NOT_FOUND")
                return
            }

            launcherApps.startMainActivity(component, userHandle, null, null)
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
        } catch (e: ActivityNotFoundException) {
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            PerfTracker.log(
                "native.launchApp",
                fields = arrayOf("ok" to false, "isWebApk" to isWebApk, "code" to "APP_NOT_FOUND", "error" to e.javaClass.simpleName, "elapsedMs" to elapsedMs),
            )
            call.reject("Activity not found (${e.javaClass.simpleName}).", "APP_NOT_FOUND")
        } catch (e: SecurityException) {
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            PerfTracker.log(
                "native.launchApp",
                fields = arrayOf("ok" to false, "isWebApk" to isWebApk, "code" to "SECURITY_ERROR", "error" to e.javaClass.simpleName, "elapsedMs" to elapsedMs),
            )
            call.reject("Permission denied to start app (${e.javaClass.simpleName}).", "SECURITY_ERROR")
        } catch (e: IllegalArgumentException) {
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            PerfTracker.log(
                "native.launchApp",
                fields = arrayOf("ok" to false, "isWebApk" to isWebApk, "code" to "INVALID_COMPONENT", "error" to e.javaClass.simpleName, "elapsedMs" to elapsedMs),
            )
            call.reject("Invalid launch component (${e.javaClass.simpleName}).", "INVALID_COMPONENT")
        } catch (e: Exception) {
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            PerfTracker.log(
                "native.launchApp",
                fields = arrayOf("ok" to false, "isWebApk" to isWebApk, "code" to "LAUNCH_FAILED", "error" to e.javaClass.simpleName, "elapsedMs" to elapsedMs),
            )
            call.reject("Failed to start app (${e.javaClass.simpleName}).", "LAUNCH_FAILED")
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
    }
}
