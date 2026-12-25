package com.mtsgi.vaunch

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Build
import android.os.Process
import android.provider.AlarmClock
import android.provider.CalendarContract

/**
 * Android の公開 Intent・PackageManager・LauncherApps API のみを用いて、
 * 時計／カレンダーの自動起動候補をユーザー操作時にオンデマンド解決する。
 *
 * - 特定メーカー・特定パッケージ名やアプリ名の文字列推測に依存しない。
 * - 時計のアラーム関連 Intent は候補パッケージ検出のみに使用し、直接起動しない。
 * - すべての候補を LauncherApps.getActivityList() 上の通常のランチャー Activity へ解決して返す。
 */
object HomeTargetResolver {
    private data class QuerySignal(
        val tier: Int,
        val intent: Intent,
    )

    fun resolveAutoTarget(
        context: Context,
        kind: HomeTargetKind,
        launcherApps: LauncherApps,
        isCancelled: () -> Boolean = { false },
    ): AutoTargetResolution {
        val packageManager = context.packageManager
        val selfPackage = context.packageName
        val userHandle = Process.myUserHandle()
        val launcherActivitiesCache = HashMap<String, List<LauncherActivityInfo>>()
        val launchIntentComponentCache = HashMap<String, String?>()

        val signalGroups: List<List<QuerySignal>> = when (kind) {
            HomeTargetKind.DATE -> buildCalendarSignalGroups()
            HomeTargetKind.CLOCK -> buildClockSignalGroups()
        }

        val collected = ArrayList<ResolvedTargetCandidate>()
        for (group in signalGroups) {
            if (isCancelled()) {
                return AutoTargetResolution(selected = null, candidateCount = 0)
            }
            for (signal in group) {
                if (isCancelled()) {
                    return AutoTargetResolution(selected = null, candidateCount = 0)
                }
                val defaultMatch = resolveDefaultActivity(packageManager, signal.intent)
                val defaultComponentKey = defaultMatch?.activityInfo?.let { info ->
                    if (
                        isUsableActivityInfo(info.packageName, info.name, info.exported, info.enabled, info.applicationInfo?.enabled) &&
                        !HomeTargetCore.isSystemResolverComponent(info.packageName, info.name)
                    ) {
                        ComponentName(info.packageName, info.name).flattenToString()
                    } else {
                        null
                    }
                }
                val defaultPackage = defaultMatch?.activityInfo?.let { info ->
                    if (defaultComponentKey != null) info.packageName else null
                }

                val matches = ArrayList<ResolveInfo>()
                matches.addAll(queryActivities(packageManager, signal.intent))
                if (defaultMatch != null && defaultComponentKey != null) {
                    val alreadyPresent = matches.any { existing ->
                        existing.activityInfo?.packageName == defaultMatch.activityInfo?.packageName &&
                            existing.activityInfo?.name == defaultMatch.activityInfo?.name
                    }
                    if (!alreadyPresent) {
                        matches.add(defaultMatch)
                    }
                }

                for (resolveInfo in matches) {
                    val activityInfo = resolveInfo.activityInfo ?: continue
                    val pkg = activityInfo.packageName ?: continue
                    val cls = activityInfo.name ?: continue
                    if (pkg == selfPackage) {
                        continue
                    }
                    if (HomeTargetCore.isSystemResolverComponent(pkg, cls)) {
                        continue
                    }
                    if (!isUsableActivityInfo(pkg, cls, activityInfo.exported, activityInfo.enabled, activityInfo.applicationInfo?.enabled)) {
                        continue
                    }

                    val launchableInfos = launcherActivitiesCache.getOrPut(pkg) {
                        try {
                            launcherApps.getActivityList(pkg, userHandle)
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    if (launchableInfos.isEmpty()) {
                        continue
                    }

                    val launchableComponentStrings = launchableInfos.map { it.componentName.flattenToString() }
                    val matchedComponentString = ComponentName(pkg, cls).flattenToString()
                    val packageLaunchComponent = launchIntentComponentCache.getOrPut(pkg) {
                        try {
                            packageManager.getLaunchIntentForPackage(pkg)?.component?.flattenToString()
                        } catch (_: Exception) {
                            null
                        }
                    }

                    val primaryComponent = HomeTargetCore.selectPrimaryLauncherComponent(
                        launchableComponents = launchableComponentStrings,
                        matchedActivityComponent = matchedComponentString,
                        packageLaunchComponent = packageLaunchComponent,
                    ) ?: continue

                    val resolvedAppInfo = launchableInfos
                        .firstOrNull { it.componentName.flattenToString() == primaryComponent }
                        ?.applicationInfo
                        ?: activityInfo.applicationInfo
                    val flags = resolvedAppInfo?.flags ?: 0
                    val isSystemApp = (flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
                    val isDefaultResolved = defaultComponentKey != null && (
                        matchedComponentString == defaultComponentKey ||
                            primaryComponent == defaultComponentKey ||
                            pkg == defaultPackage
                        )

                    collected.add(
                        ResolvedTargetCandidate(
                            packageName = pkg,
                            componentName = primaryComponent,
                            signalTier = signal.tier,
                            isDefaultResolved = isDefaultResolved,
                            isSystemApp = isSystemApp,
                        ),
                    )
                }
            }

            // 上位ティアで有効な起動可能候補が見つかった場合は下位フォールバック信号へ進まない
            val partial = HomeTargetCore.selectAutoCandidate(collected, selfPackage)
            if (partial.selected != null) {
                return partial
            }
        }

        return HomeTargetCore.selectAutoCandidate(collected, selfPackage)
    }

    private fun buildCalendarSignalGroups(): List<List<QuerySignal>> {
        val selectorIntent = Intent.makeMainSelectorActivity(
            Intent.ACTION_MAIN,
            Intent.CATEGORY_APP_CALENDAR,
        )
        val categoryIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)
        val timeUri = CalendarContract.CONTENT_URI.buildUpon()
            .appendPath("time")
            .appendPath(System.currentTimeMillis().toString())
            .build()
        val viewTimeIntent = Intent(Intent.ACTION_VIEW).setData(timeUri)

        return listOf(
            listOf(
                QuerySignal(tier = 0, intent = selectorIntent),
                QuerySignal(tier = 0, intent = categoryIntent),
            ),
            listOf(
                QuerySignal(tier = 1, intent = viewTimeIntent),
            ),
        )
    }

    private fun buildClockSignalGroups(): List<List<QuerySignal>> {
        val groups = ArrayList<List<QuerySignal>>(3)
        groups.add(listOf(QuerySignal(tier = 0, intent = Intent(AlarmClock.ACTION_SHOW_ALARMS))))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            groups.add(listOf(QuerySignal(tier = 1, intent = Intent(AlarmClock.ACTION_SHOW_TIMERS))))
        }
        groups.add(listOf(QuerySignal(tier = 2, intent = Intent(AlarmClock.ACTION_SET_ALARM))))
        return groups
    }

    private fun isUsableActivityInfo(
        packageName: String?,
        className: String?,
        exported: Boolean,
        activityEnabled: Boolean,
        appEnabled: Boolean?,
    ): Boolean {
        if (packageName.isNullOrBlank() || className.isNullOrBlank()) {
            return false
        }
        if (!exported || !activityEnabled) {
            return false
        }
        if (appEnabled == false) {
            return false
        }
        return true
    }

    private fun resolveDefaultActivity(
        packageManager: PackageManager,
        intent: Intent,
    ): ResolveInfo? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.resolveActivity(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryActivities(
        packageManager: PackageManager,
        intent: Intent,
    ): List<ResolveInfo> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    intent,
                    PackageManager.ResolveInfoFlags.of(0L),
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(intent, 0)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
