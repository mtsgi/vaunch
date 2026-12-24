package com.mtsgi.vaunch

import java.util.Locale

enum class HomeTargetKind(val id: String) {
    CLOCK("clock"),
    DATE("date"),
    ;

    companion object {
        fun fromIdOrNull(raw: String?): HomeTargetKind? {
            if (raw == null) {
                return null
            }
            return entries.firstOrNull { it.id == raw }
        }
    }
}

enum class HomeTargetLaunchMode(val id: String) {
    MANUAL("manual"),
    AUTO("auto"),
    FALLBACK_AUTO("fallback_auto"),
}

data class ResolvedTargetCandidate(
    val packageName: String,
    val componentName: String,
    val signalTier: Int,
    val isDefaultResolved: Boolean,
    val isSystemApp: Boolean,
)

data class AutoTargetResolution(
    val selected: ResolvedTargetCandidate?,
    val candidateCount: Int,
)

sealed class ComponentLaunchOutcome {
    data object Success : ComponentLaunchOutcome()

    data class Failure(
        val code: String,
        val message: String,
        val errorType: String? = null,
    ) : ComponentLaunchOutcome()
}

sealed class HomeTargetLaunchOutcome {
    data class Success(
        val mode: HomeTargetLaunchMode,
        val componentName: String,
        val candidateCount: Int,
        val signalTier: Int,
    ) : HomeTargetLaunchOutcome()

    data class Failure(
        val code: String,
        val message: String,
        val mode: HomeTargetLaunchMode,
        val candidateCount: Int,
        val signalTier: Int,
        val errorType: String? = null,
    ) : HomeTargetLaunchOutcome()
}

/**
 * 時計・カレンダー自動候補の決定論的選択・ホスト適格判定・最大 1 回自動フォールバックを司る純粋ロジック。
 * Android フレームワーク非依存のため JVM 単体テストで全分岐を検証可能。
 */
object HomeTargetCore {
    private val RESOLVER_CLASS_SUFFIXES = listOf(
        ".ResolverActivity",
        ".ChooserActivity",
        ".IntentForwarderActivity",
        ".ForwardIntentToManagedProfile",
    )

    private val RESOLVER_SIMPLE_NAMES = setOf(
        "ResolverActivity",
        "ChooserActivity",
        "IntentForwarderActivity",
        "ForwardIntentToManagedProfile",
    )

    fun isSystemResolverComponent(packageName: String?, className: String?): Boolean {
        val pkg = packageName?.trim().orEmpty()
        val cls = className?.trim().orEmpty()
        if (pkg.isEmpty()) {
            return true
        }
        if (pkg == "android" || pkg == "com.android.intentresolver") {
            return true
        }
        if (cls.isEmpty()) {
            return false
        }
        if (RESOLVER_SIMPLE_NAMES.contains(cls)) {
            return true
        }
        return RESOLVER_CLASS_SUFFIXES.any { suffix -> cls.endsWith(suffix) }
    }

    /**
     * 検出されたパッケージの起動可能な通常ランチャー Activity 一覧から代表 1 件を決定論的に選ぶ。
     * - 該当パッケージに通常ランチャー Activity が存在しない場合は null を返す（アラーム画面等への直接遷移を行わない）。
     */
    fun selectPrimaryLauncherComponent(
        launchableComponents: List<String>,
        matchedActivityComponent: String?,
        packageLaunchComponent: String?,
    ): String? {
        val normalized = launchableComponents
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .toList()
        if (normalized.isEmpty()) {
            return null
        }

        val matched = matchedActivityComponent?.trim()
        if (!matched.isNullOrEmpty() && normalized.contains(matched)) {
            return matched
        }

        val pkgLaunch = packageLaunchComponent?.trim()
        if (!pkgLaunch.isNullOrEmpty() && normalized.contains(pkgLaunch)) {
            return pkgLaunch
        }

        return normalized.minWith(compareBy<String> { it.lowercase(Locale.ROOT) }.thenBy { it })
    }

    /**
     * 収集された起動可能候補から、決定論的な優先順位で 1 件を選択する。
     * 1. 自パッケージおよびシステムリゾルバ系を除外し、componentName 単位で重複統合
     * 2. 最上位（最小値）の signalTier に属する候補群を対象化
     * 3. Android の既定解決結果 (isDefaultResolved = true) を優先
     * 4. システムアプリ (isSystemApp = true) を優先
     * 5. 同順位は packageName 昇順 -> componentName 昇順で決定論的に 1 件を選択
     */
    fun selectAutoCandidate(
        candidates: List<ResolvedTargetCandidate>,
        selfPackageName: String,
    ): AutoTargetResolution {
        val normalizedSelf = selfPackageName.trim()
        val mergedByComponent = LinkedHashMap<String, ResolvedTargetCandidate>()

        for (candidate in candidates) {
            val pkg = candidate.packageName.trim()
            val comp = candidate.componentName.trim()
            if (pkg.isEmpty() || comp.isEmpty()) {
                continue
            }
            if (pkg == normalizedSelf) {
                continue
            }
            val className = comp.substringAfter('/', missingDelimiterValue = "")
            if (isSystemResolverComponent(pkg, className)) {
                continue
            }

            val existing = mergedByComponent[comp]
            if (existing == null) {
                mergedByComponent[comp] = candidate.copy(
                    packageName = pkg,
                    componentName = comp,
                )
            } else {
                val mergedTier = minOf(existing.signalTier, candidate.signalTier)
                mergedByComponent[comp] = existing.copy(
                    signalTier = mergedTier,
                    isDefaultResolved = existing.isDefaultResolved || candidate.isDefaultResolved,
                    isSystemApp = existing.isSystemApp || candidate.isSystemApp,
                )
            }
        }

        if (mergedByComponent.isEmpty()) {
            return AutoTargetResolution(selected = null, candidateCount = 0)
        }

        val allValid = mergedByComponent.values.toList()
        val bestTier = allValid.minOf { it.signalTier }
        val tierCandidates = allValid.filter { it.signalTier == bestTier }

        val selected = tierCandidates.minWith(
            compareByDescending<ResolvedTargetCandidate> { it.isDefaultResolved }
                .thenByDescending { it.isSystemApp }
                .thenBy { it.packageName }
                .thenBy { it.componentName },
        )

        return AutoTargetResolution(
            selected = selected,
            candidateCount = allValid.size,
        )
    }

    /**
     * ユーザー操作由来の外部アプリ起動を実行してよい Activity 状態か判定する。
     * STARTED 以上のみでは別ダイアログ表示中・フォーカス喪失中・バックグラウンド遷移直前を
     * 許容してしまうため、RESUMED かつウィンドウフォーカス保持・未終了/未破棄を要求する。
     */
    fun isHostActivityEligibleForUserLaunch(
        isAvailable: Boolean,
        isFinishing: Boolean,
        isDestroyed: Boolean,
        isResumed: Boolean,
        hasWindowFocus: Boolean,
    ): Boolean {
        return isAvailable && !isFinishing && !isDestroyed && isResumed && hasWindowFocus
    }

    /**
     * 手動指定の最終確認と、利用不可（存在確認不在または起動直前の APP_NOT_FOUND）時の
     * 最大 1 回の自動フォールバックを一貫実行する。
     */
    fun executeHomeTargetLaunchPlan(
        preferredComponentName: String?,
        isHostEligible: () -> Boolean,
        checkComponentExists: (componentName: String) -> Boolean,
        resolveAutoTarget: () -> AutoTargetResolution,
        startComponent: (componentName: String) -> ComponentLaunchOutcome,
    ): HomeTargetLaunchOutcome {
        val preferred = preferredComponentName?.trim().orEmpty()
        var fallbackToAuto = false

        if (preferred.isNotEmpty()) {
            val exists = try {
                checkComponentExists(preferred)
            } catch (_: Exception) {
                false
            }

            if (exists) {
                if (!isHostEligible()) {
                    return HomeTargetLaunchOutcome.Failure(
                        code = "ACTIVITY_NOT_FOREGROUND",
                        message = "Host activity is not active or focused.",
                        mode = HomeTargetLaunchMode.MANUAL,
                        candidateCount = 1,
                        signalTier = -1,
                    )
                }

                return when (val manualResult = startComponent(preferred)) {
                    is ComponentLaunchOutcome.Success -> HomeTargetLaunchOutcome.Success(
                        mode = HomeTargetLaunchMode.MANUAL,
                        componentName = preferred,
                        candidateCount = 1,
                        signalTier = -1,
                    )
                    is ComponentLaunchOutcome.Failure -> {
                        if (manualResult.code == "APP_NOT_FOUND") {
                            // 存在確認〜起動の間にアプリが消失したケースのみ最大 1 回自動選択へフォールバックする
                            fallbackToAuto = true
                            executeAutoOnly(
                                mode = HomeTargetLaunchMode.FALLBACK_AUTO,
                                isHostEligible = isHostEligible,
                                resolveAutoTarget = resolveAutoTarget,
                                startComponent = startComponent,
                            )
                        } else {
                            HomeTargetLaunchOutcome.Failure(
                                code = manualResult.code,
                                message = manualResult.message,
                                mode = HomeTargetLaunchMode.MANUAL,
                                candidateCount = 1,
                                signalTier = -1,
                                errorType = manualResult.errorType,
                            )
                        }
                    }
                }
            } else {
                fallbackToAuto = true
            }
        }

        val effectiveMode = if (fallbackToAuto) {
            HomeTargetLaunchMode.FALLBACK_AUTO
        } else {
            HomeTargetLaunchMode.AUTO
        }
        return executeAutoOnly(
            mode = effectiveMode,
            isHostEligible = isHostEligible,
            resolveAutoTarget = resolveAutoTarget,
            startComponent = startComponent,
        )
    }

    private fun executeAutoOnly(
        mode: HomeTargetLaunchMode,
        isHostEligible: () -> Boolean,
        resolveAutoTarget: () -> AutoTargetResolution,
        startComponent: (componentName: String) -> ComponentLaunchOutcome,
    ): HomeTargetLaunchOutcome {
        val resolution = resolveAutoTarget()
        val selected = resolution.selected ?: return HomeTargetLaunchOutcome.Failure(
            code = "NO_CANDIDATE",
            message = "No launchable candidate was found.",
            mode = mode,
            candidateCount = resolution.candidateCount,
            signalTier = -1,
        )

        if (!isHostEligible()) {
            return HomeTargetLaunchOutcome.Failure(
                code = "ACTIVITY_NOT_FOREGROUND",
                message = "Host activity is not active or focused.",
                mode = mode,
                candidateCount = resolution.candidateCount,
                signalTier = selected.signalTier,
            )
        }

        return when (val autoResult = startComponent(selected.componentName)) {
            is ComponentLaunchOutcome.Success -> HomeTargetLaunchOutcome.Success(
                mode = mode,
                componentName = selected.componentName,
                candidateCount = resolution.candidateCount,
                signalTier = selected.signalTier,
            )
            is ComponentLaunchOutcome.Failure -> HomeTargetLaunchOutcome.Failure(
                code = autoResult.code,
                message = autoResult.message,
                mode = mode,
                candidateCount = resolution.candidateCount,
                signalTier = selected.signalTier,
                errorType = autoResult.errorType,
            )
        }
    }
}
