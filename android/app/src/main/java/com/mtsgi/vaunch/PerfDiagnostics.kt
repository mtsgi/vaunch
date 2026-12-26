package com.mtsgi.vaunch

import java.util.Locale

enum class RendererRecoveryDecision {
    AUTO_RECOVER,
    SHOW_FALLBACK_UI,
}

interface CrashTimestampStore {
    fun loadTimestamps(): List<Long>
    fun saveTimestamps(timestamps: List<Long>)
    fun clear()
}

/**
 * WebView レンダラー終了時の復旧可否を判定するガード。
 *
 * - OS によるメモリ回収 (!didCrash) はクラッシュ回数へ計上せず、常に自動復旧 (AUTO_RECOVER) を許可する。
 * - レンダラー自体のクラッシュ (didCrash) は任意永続ストア (CrashTimestampStore) を通じてプロセスをまたいで
 *   直近ウィンドウ内の発生回数を追跡し、上限超過時はプロセスを殺さずネイティブフォールバック UI
 *   (SHOW_FALLBACK_UI) へ切り替える。
 * - elapsedRealtime() ベースのため、端末再起動等で現在時刻が保存時刻より小さくなった履歴は自動破棄する。
 */
class RendererRecoveryGuard(
    private val maxAutoRecoverCrashes: Int = 2,
    private val windowMs: Long = 60_000L,
    private val store: CrashTimestampStore? = null,
) {
    private val inMemoryTimestamps = ArrayDeque<Long>()

    @Synchronized
    fun recordAndDecide(didCrash: Boolean, nowElapsedMs: Long): RendererRecoveryDecision {
        if (!didCrash) {
            return RendererRecoveryDecision.AUTO_RECOVER
        }

        val pruned = loadPrunedTimestamps(nowElapsedMs)
        pruned.add(nowElapsedMs)
        persistTimestamps(pruned)

        return if (pruned.size > maxAutoRecoverCrashes) {
            RendererRecoveryDecision.SHOW_FALLBACK_UI
        } else {
            RendererRecoveryDecision.AUTO_RECOVER
        }
    }

    @Synchronized
    fun isCrashLoopLocked(nowElapsedMs: Long): Boolean {
        val pruned = loadPrunedTimestamps(nowElapsedMs)
        return pruned.size > maxAutoRecoverCrashes
    }

    @Synchronized
    fun recentCrashCount(nowElapsedMs: Long): Int {
        return loadPrunedTimestamps(nowElapsedMs).size
    }

    @Synchronized
    fun clearHistory() {
        inMemoryTimestamps.clear()
        store?.clear()
    }

    private fun loadPrunedTimestamps(nowElapsedMs: Long): MutableList<Long> {
        val raw = store?.loadTimestamps() ?: inMemoryTimestamps.toList()
        val cutoff = nowElapsedMs - windowMs
        val valid = mutableListOf<Long>()
        var changed = false

        for (ts in raw) {
            if (ts in cutoff..nowElapsedMs) {
                valid.add(ts)
            } else {
                changed = true
            }
        }

        if (changed) {
            persistTimestamps(valid)
        } else if (store != null) {
            inMemoryTimestamps.clear()
            inMemoryTimestamps.addAll(valid)
        }
        return valid
    }

    private fun persistTimestamps(timestamps: List<Long>) {
        val bounded = if (timestamps.size > MAX_STORED_TIMESTAMPS) {
            timestamps.takeLast(MAX_STORED_TIMESTAMPS)
        } else {
            timestamps
        }
        inMemoryTimestamps.clear()
        inMemoryTimestamps.addAll(bounded)
        store?.saveTimestamps(bounded)
    }

    companion object {
        private const val MAX_STORED_TIMESTAMPS = 10
    }
}

/**
 * 明示的 HOME Intent (onNewIntent with CATEGORY_HOME) の連番と未配信保留を管理する。
 * - JS リスナー登録前に届いた HOME Intent を短時間（既定 5 秒）のみ保留し、初期同期で取りこぼしを防ぐ。
 * - Activity 再生成・WebView 復旧時は前 Activity の保留イベントを破棄し、古いイベントによる不要リセットを防ぐ。
 */
class HomeIntentTracker(
    private val maxPendingAgeMs: Long = DEFAULT_MAX_PENDING_AGE_MS,
) {
    private var nextSeq: Long = 0L
    private var activeActivityId: String = "-"
    private var pendingSeq: Long? = null
    private var pendingActivityId: String? = null
    private var pendingRecordedAtMs: Long = 0L

    @Synchronized
    fun resetForActivity(activityId: String) {
        activeActivityId = activityId
        pendingSeq = null
        pendingActivityId = null
        pendingRecordedAtMs = 0L
    }

    @Synchronized
    fun recordHomeIntent(activityId: String, nowElapsedMs: Long): Long {
        nextSeq += 1L
        val seq = nextSeq
        activeActivityId = activityId
        pendingSeq = seq
        pendingActivityId = activityId
        pendingRecordedAtMs = nowElapsedMs
        return seq
    }

    @Synchronized
    fun markDelivered(seq: Long) {
        if (pendingSeq == seq) {
            pendingSeq = null
            pendingActivityId = null
            pendingRecordedAtMs = 0L
        }
    }

    @Synchronized
    fun consumePending(activityId: String, nowElapsedMs: Long): Long? {
        val seq = pendingSeq ?: return null
        val sameActivity = pendingActivityId == activityId && activeActivityId == activityId
        val ageMs = nowElapsedMs - pendingRecordedAtMs
        val isFresh = ageMs in 0L..maxPendingAgeMs

        // 有効・期限切れ・別 Activity いずれの場合も保留を消費/破棄し再送しない
        pendingSeq = null
        pendingActivityId = null
        pendingRecordedAtMs = 0L

        return if (sameActivity && isFresh) seq else null
    }

    companion object {
        const val DEFAULT_MAX_PENDING_AGE_MS = 5_000L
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
     * VaunchWebApk 診断ログ用フォーマッタ。
     * パッケージ名・URL・メタデータ値・例外メッセージは含めず、状態・件数・有無・所要時間・例外クラスのみ出力する。
     */
    fun formatWebApkInspectionLog(
        status: String,
        entryCount: Int,
        hasStartUrl: Boolean,
        hasScope: Boolean,
        hasThemeColor: Boolean,
        elapsedMs: Long,
        errorType: String? = null,
        truncated: Boolean = false,
    ): String {
        val sb = StringBuilder(144)
        sb.append("status=").append(sanitizeToken(status))
        sb.append(" count=").append(entryCount)
        if (truncated) {
            sb.append(" truncated=true")
        }
        sb.append(" hasStartUrl=").append(hasStartUrl)
        sb.append(" hasScope=").append(hasScope)
        sb.append(" hasThemeColor=").append(hasThemeColor)
        sb.append(" elapsedMs=").append(elapsedMs.coerceAtLeast(0L))
        if (!errorType.isNullOrBlank()) {
            sb.append(" error=").append(sanitizeToken(errorType))
        }
        return sb.toString()
    }

    fun encodeCrashTimestamps(timestamps: List<Long>): String {
        return timestamps.filter { it >= 0L }.joinToString(",")
    }

    fun decodeCrashTimestamps(raw: String?): List<Long> {
        if (raw.isNullOrBlank()) {
            return emptyList()
        }
        return raw
            .split(',')
            .mapNotNull { token -> token.trim().toLongOrNull()?.takeIf { it >= 0L } }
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

    /**
     * Android Configuration.uiMode の UI_MODE_NIGHT_MASK (0x30) が UI_MODE_NIGHT_YES (0x20) かを判定する。
     */
    fun isNightModeUiMode(uiMode: Int): Boolean {
        return (uiMode and 0x30) == 0x20
    }
}
