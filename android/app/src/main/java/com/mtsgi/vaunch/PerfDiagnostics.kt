package com.mtsgi.vaunch

import java.util.Locale

enum class RendererRecoveryDecision {
    ALLOW,
    ABORT_CRASH_LOOP,
}

/**
 * WebView レンダラー終了時の復旧可否を判定するガード。
 * OS によるメモリ回収 (!didCrash) は毎回復旧を許可し、クラッシュ (didCrash) が短時間に連続した場合のみ
 * 無限ループを防ぐため復旧を打ち切る。
 */
class RendererRecoveryGuard(
    private val maxCrashesInWindow: Int = 2,
    private val windowMs: Long = 30_000L,
) {
    private val recentCrashTimestamps = ArrayDeque<Long>()

    @Synchronized
    fun recordAndDecide(didCrash: Boolean, nowMs: Long): RendererRecoveryDecision {
        if (!didCrash) {
            return RendererRecoveryDecision.ALLOW
        }

        val cutoff = nowMs - windowMs
        while (recentCrashTimestamps.isNotEmpty() && recentCrashTimestamps.first() < cutoff) {
            recentCrashTimestamps.removeFirst()
        }

        if (recentCrashTimestamps.size >= maxCrashesInWindow) {
            return RendererRecoveryDecision.ABORT_CRASH_LOOP
        }

        recentCrashTimestamps.addLast(nowMs)
        return RendererRecoveryDecision.ALLOW
    }

    @Synchronized
    fun recentCrashCount(nowMs: Long): Int {
        val cutoff = nowMs - windowMs
        while (recentCrashTimestamps.isNotEmpty() && recentCrashTimestamps.first() < cutoff) {
            recentCrashTimestamps.removeFirst()
        }
        return recentCrashTimestamps.size
    }
}

object PerfDiagnostics {
    private const val CONFIG_MCC = 0x0001
    private const val CONFIG_MNC = 0x0002
    private const val CONFIG_LOCALE = 0x0004
    private const val CONFIG_TOUCHSCREEN = 0x0008
    private const val CONFIG_KEYBOARD = 0x0010
    private const val CONFIG_KEYBOARD_HIDDEN = 0x0020
    private const val CONFIG_NAVIGATION = 0x0040
    private const val CONFIG_ORIENTATION = 0x0080
    private const val CONFIG_SCREEN_LAYOUT = 0x0100
    private const val CONFIG_UI_MODE = 0x0200
    private const val CONFIG_SCREEN_SIZE = 0x0400
    private const val CONFIG_SMALLEST_SCREEN_SIZE = 0x0800
    private const val CONFIG_DENSITY = 0x1000
    private const val CONFIG_LAYOUT_DIRECTION = 0x2000
    private const val CONFIG_COLOR_MODE = 0x4000
    private const val CONFIG_GRAMMATICAL_GENDER = 0x8000
    private const val CONFIG_FONT_WEIGHT_ADJUSTMENT = 0x10000000
    private const val CONFIG_FONT_SCALE = 0x40000000
    private const val CONFIG_ASSETS_PATHS = -0x80000000

    private val CONFIG_FLAG_NAMES = listOf(
        CONFIG_MCC to "mcc",
        CONFIG_MNC to "mnc",
        CONFIG_LOCALE to "locale",
        CONFIG_TOUCHSCREEN to "touchscreen",
        CONFIG_KEYBOARD to "keyboard",
        CONFIG_KEYBOARD_HIDDEN to "keyboardHidden",
        CONFIG_NAVIGATION to "navigation",
        CONFIG_ORIENTATION to "orientation",
        CONFIG_SCREEN_LAYOUT to "screenLayout",
        CONFIG_UI_MODE to "uiMode",
        CONFIG_SCREEN_SIZE to "screenSize",
        CONFIG_SMALLEST_SCREEN_SIZE to "smallestScreenSize",
        CONFIG_DENSITY to "density",
        CONFIG_LAYOUT_DIRECTION to "layoutDirection",
        CONFIG_COLOR_MODE to "colorMode",
        CONFIG_GRAMMATICAL_GENDER to "grammaticalGender",
        CONFIG_FONT_WEIGHT_ADJUSTMENT to "fontWeightAdjustment",
        CONFIG_FONT_SCALE to "fontScale",
        CONFIG_ASSETS_PATHS to "assetsPaths",
    )

    private val SENSITIVE_URI_REGEX = Regex("(?i)(https?|file|content|intent|capacitor|data|javascript)://|data:")

    fun classifyActivityStartKind(activitySeq: Int, activeActivitiesBefore: Int): String {
        return when {
            activitySeq <= 1 -> "cold_process"
            activeActivitiesBefore > 0 -> "concurrent_activity"
            else -> "activity_recreate"
        }
    }

    fun formatConfigDiffFlags(diffMask: Int): String {
        if (diffMask == 0) {
            return "none"
        }
        val names = mutableListOf<String>()
        var remaining = diffMask
        for ((bit, name) in CONFIG_FLAG_NAMES) {
            if ((diffMask and bit) != 0) {
                names.add(name)
                remaining = remaining and bit.inv()
            }
        }
        if (remaining != 0) {
            names.add("unknown(0x${Integer.toHexString(remaining)})")
        }
        return names.joinToString("|")
    }

    fun formatExitReason(reason: Int): String {
        return when (reason) {
            0 -> "UNKNOWN"
            1 -> "EXIT_SELF"
            2 -> "SIGNALED"
            3 -> "LOW_MEMORY"
            4 -> "CRASH"
            5 -> "CRASH_NATIVE"
            6 -> "ANR"
            7 -> "INITIALIZATION_FAILURE"
            8 -> "PERMISSION_CHANGE"
            9 -> "EXCESSIVE_RESOURCE_USAGE"
            10 -> "USER_REQUESTED"
            11 -> "USER_STOPPED"
            12 -> "DEPENDENCY_DIED"
            13 -> "OTHER"
            14 -> "FREEZER"
            15 -> "PACKAGE_STATE_CHANGE"
            16 -> "PACKAGE_UPDATED"
            else -> "REASON_$reason"
        }
    }

    fun formatTrimMemoryLevel(level: Int): String {
        return when (level) {
            5 -> "RUNNING_MODERATE"
            10 -> "RUNNING_LOW"
            15 -> "RUNNING_CRITICAL"
            20 -> "UI_HIDDEN"
            40 -> "BACKGROUND"
            60 -> "MODERATE"
            80 -> "COMPLETE"
            else -> "LEVEL_$level"
        }
    }

    fun formatRendererPriority(priority: Int): String {
        return when (priority) {
            0 -> "WAIVED"
            1 -> "BOUND"
            2 -> "IMPORTANT"
            else -> "PRIORITY_$priority"
        }
    }

    /**
     * 診断ログへ機微な URL や制御文字が混入しないようトークンを無害化する。
     */
    fun sanitizeToken(raw: String?, maxLength: Int = 64): String {
        if (raw.isNullOrBlank()) {
            return "-"
        }
        if (SENSITIVE_URI_REGEX.containsMatchIn(raw)) {
            return "[redacted]"
        }
        val cleaned = buildString(minOf(raw.length, maxLength)) {
            for (ch in raw) {
                if (length >= maxLength) {
                    break
                }
                if (ch.isLetterOrDigit() || ch == '_' || ch == '-' || ch == '.' || ch == '|' || ch == '@' || ch == ':') {
                    append(ch)
                } else {
                    append('_')
                }
            }
        }
        return cleaned.ifEmpty { "-" }
    }

    fun isLikelyWebApkPackage(packageName: String): Boolean {
        return packageName.trim().lowercase(Locale.ROOT).startsWith("org.chromium.webapk.")
    }
}
