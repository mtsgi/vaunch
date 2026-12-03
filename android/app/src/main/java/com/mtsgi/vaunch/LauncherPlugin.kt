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
                PerfTracker.log(
                    "native.getAppsFailed",
                    fields = arrayOf("error" to e.javaClass.simpleName),
                )
                call.reject(
                    "Failed to enumerate launchable apps: ${e.message ?: e.javaClass.simpleName}",
                    "QUERY_FAILED",
                    e,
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
                PerfTracker.log(
                    "native.getAppMetadataFailed",
                    fields = arrayOf("error" to e.javaClass.simpleName),
                )
                call.reject(
                    "Failed to inspect package metadata: ${e.message ?: e.javaClass.simpleName}",
                    "METADATA_FAILED",
                    e,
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

        LauncherAppRepository.getWebApkSummaries(
            context = context,
            packageNames = packageNames,
            onSuccess = { outcome ->
                PerfTracker.log(
                    "native.webApkSummaries",
                    fields = arrayOf(
                        "requested" to outcome.requestedCount,
                        "resolved" to outcome.resolvedCount,
                        "elapsedMs" to outcome.elapsedMs,
                    ),
                )
                val result = JSObject().apply {
                    put("summaries", outcome.summaries)
                }
                call.resolve(result)
            },
            onError = { e ->
                PerfTracker.log(
                    "native.webApkSummariesFailed",
                    fields = arrayOf("error" to e.javaClass.simpleName),
                )
                call.reject(
                    "Failed to inspect WebAPK summaries: ${e.message ?: e.javaClass.simpleName}",
                    "WEBAPK_SUMMARY_FAILED",
                    e,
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
            call.reject("Invalid componentName: $rawComponent", "INVALID_COMPONENT")
            return
        }

        val launcherApps = context.getSystemService(LauncherApps::class.java)
        if (launcherApps == null) {
            call.reject("LauncherApps service is unavailable.", "SERVICE_UNAVAILABLE")
            return
        }

        val startedAt = SystemClock.elapsedRealtime()
        val userHandle = Process.myUserHandle()
        try {
            val candidates = launcherApps.getActivityList(component.packageName, userHandle)
            val exists = candidates.any { it.componentName == component }
            if (!exists) {
                call.reject("Target app component was not found: $rawComponent", "APP_NOT_FOUND")
                return
            }

            launcherApps.startMainActivity(component, userHandle, null, null)
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            PerfTracker.log(
                "native.launchApp",
                fields = arrayOf(
                    "ok" to true,
                    "isWebApk" to PerfDiagnostics.isLikelyWebApkPackage(component.packageName),
                    "elapsedMs" to elapsedMs,
                ),
            )
            call.resolve()
        } catch (e: ActivityNotFoundException) {
            PerfTracker.log("native.launchApp", fields = arrayOf("ok" to false, "code" to "APP_NOT_FOUND"))
            call.reject("Activity not found: ${e.message ?: rawComponent}", "APP_NOT_FOUND", e)
        } catch (e: SecurityException) {
            PerfTracker.log("native.launchApp", fields = arrayOf("ok" to false, "code" to "SECURITY_ERROR"))
            call.reject("Permission denied to start app: ${e.message ?: rawComponent}", "SECURITY_ERROR", e)
        } catch (e: IllegalArgumentException) {
            PerfTracker.log("native.launchApp", fields = arrayOf("ok" to false, "code" to "INVALID_COMPONENT"))
            call.reject("Invalid launch component: ${e.message ?: rawComponent}", "INVALID_COMPONENT", e)
        } catch (e: Exception) {
            PerfTracker.log("native.launchApp", fields = arrayOf("ok" to false, "code" to "LAUNCH_FAILED"))
            call.reject("Failed to start app: ${e.message ?: e.javaClass.simpleName}", "LAUNCH_FAILED", e)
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
            call.reject(
                "Failed to check default home status: ${e.message ?: e.javaClass.simpleName}",
                "CHECK_HOME_FAILED",
                e,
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
            call.reject(
                "Failed to launch home role request: ${e.message ?: e.javaClass.simpleName}",
                "ROLE_REQUEST_FAILED",
                e,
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
