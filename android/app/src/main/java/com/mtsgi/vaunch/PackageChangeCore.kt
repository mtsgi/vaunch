package com.mtsgi.vaunch

/**
 * LauncherApps.Callback で検知するパッケージ変更種別。
 */
enum class AppChangeReason(val wireValue: String) {
    ADDED("added"),
    REMOVED("removed"),
    CHANGED("changed"),
    AVAILABLE("available"),
    UNAVAILABLE("unavailable"),
    SUSPENDED("suspended"),
    UNSUSPENDED("unsuspended"),
}

/**
 * Capacitor 経由で JS へ通知／回収する集約済み変更バッチ。
 * 機微情報（packages 等）は診断ログへ出力してはならない。
 */
data class PackageChangeBatch(
    val seq: Long,
    val reasons: List<String>,
    val packages: List<String>,
    val packageCount: Int,
    val eventCount: Int,
    val webApkAffected: Boolean,
    val overflowed: Boolean,
)

data class PackageEventRecordOutcome(
    val seq: Long,
    val recorded: Boolean,
    val acceptedPackageCount: Int,
    val webApkAffected: Boolean,
    val isForeground: Boolean,
    val pendingEventCount: Int,
    val scheduleDelayMs: Long?,
    val overflowedNow: Boolean,
)

enum class ForegroundSyncActionKind {
    NONE,
    FLUSH_NOW,
    SCHEDULE_DELAYED,
}

data class ForegroundSyncAction(
    val kind: ForegroundSyncActionKind,
    val delayMs: Long = 0L,
)

/**
 * Pure JVM でテスト可能なパッケージ変更集約・Ack 付き未反映ジャーナル・デバウンス調停コア。
 *
 * 設計上の不変条件:
 * - notifyListeners() による Push 送出だけでは反映完了とみなさず、JS からの明示的 ackChangeSeq(appliedSeq)
 *   （または consumePendingBatch(appliedSeq)）まで未反映エントリを安全に保持する。
 * - Push および初期回収は常に ackedChangeSeq より新しい全未反映エントリを統合したバッチを返すため、
 *   Push 直後の WebView 終了・再生成や Push と初期回収の順序逆転が起きても変更パッケージを失わない。
 * - onPackagesUnavailable(replacing=true) のみが保留中の場合は一時消失ちらつきを抑えるため猶予デバウンスを適用し、
 *   後続イベント到着時に通常デバウンスへ短縮合流する。
 */
class PackageChangeAggregator(
    private val normalDebounceMs: Long = DEFAULT_NORMAL_DEBOUNCE_MS,
    private val replacingDebounceMs: Long = DEFAULT_REPLACING_DEBOUNCE_MS,
    private val maxWaitMs: Long = DEFAULT_MAX_WAIT_MS,
    private val maxTrackedPackages: Int = DEFAULT_MAX_TRACKED_PACKAGES,
) {
    private data class UnackedEventEntry(
        val seq: Long,
        val replacingUnavailable: Boolean,
        val webApkAffected: Boolean,
        val recordedAtMs: Long,
    )

    private val lock = Any()

    private var currentChangeSeq: Long = 0L
    private var ackedChangeSeq: Long = 0L
    private var lastPushedSeq: Long = 0L

    private var foregroundActivityId: String? = null
    private var isForeground: Boolean = false

    private val unackedPackageSeqs = LinkedHashMap<String, Long>()
    private val unackedReasonSeqs = LinkedHashMap<String, Long>()
    private val unackedEvents = ArrayDeque<UnackedEventEntry>()
    private var droppedOldEventCount: Int = 0
    private var droppedOldEventHadNonReplacing: Boolean = false
    private var droppedOldEventHadWebApk: Boolean = false
    private var unackedOverflowedSeq: Long = 0L

    private var unpushedWindowFirstAtMs: Long = 0L
    private var latestUnackedEventAtMs: Long = 0L

    fun currentChangeSeq(): Long = synchronized(lock) { currentChangeSeq }

    fun ackedChangeSeq(): Long = synchronized(lock) { ackedChangeSeq }

    fun isForeground(): Boolean = synchronized(lock) { isForeground }

    fun hasUnackedChanges(): Boolean = synchronized(lock) {
        currentChangeSeq > ackedChangeSeq && hasAnyUnackedStateLocked()
    }

    /**
     * LauncherApps.Callback からの変更イベントを記録する。
     */
    fun recordEvent(
        reason: AppChangeReason,
        packages: Collection<String>,
        replacing: Boolean,
        nowMs: Long,
    ): PackageEventRecordOutcome {
        val cleaned = LinkedHashSet<String>(packages.size)
        for (raw in packages) {
            val pkg = raw.trim()
            if (pkg.isNotEmpty()) {
                cleaned.add(pkg)
            }
        }
        if (cleaned.isEmpty()) {
            return synchronized(lock) {
                PackageEventRecordOutcome(
                    seq = currentChangeSeq,
                    recorded = false,
                    acceptedPackageCount = 0,
                    webApkAffected = false,
                    isForeground = isForeground,
                    pendingEventCount = totalUnackedEventCountLocked(),
                    scheduleDelayMs = null,
                    overflowedNow = false,
                )
            }
        }

        val eventWebApk = cleaned.any { PerfDiagnostics.isLikelyWebApkPackage(it) }
        val isReplacingUnavailable = reason == AppChangeReason.UNAVAILABLE && replacing

        synchronized(lock) {
            currentChangeSeq += 1L
            val seq = currentChangeSeq

            unackedReasonSeqs[reason.wireValue] = seq
            var overflowedNow = false
            for (pkg in cleaned) {
                if (pkg in unackedPackageSeqs || unackedPackageSeqs.size < maxTrackedPackages) {
                    unackedPackageSeqs[pkg] = seq
                } else {
                    unackedOverflowedSeq = maxOf(unackedOverflowedSeq, seq)
                    overflowedNow = true
                }
            }

            appendUnackedEventLocked(
                UnackedEventEntry(
                    seq = seq,
                    replacingUnavailable = isReplacingUnavailable,
                    webApkAffected = eventWebApk,
                    recordedAtMs = nowMs,
                ),
            )
            latestUnackedEventAtMs = nowMs

            if (unpushedWindowFirstAtMs == 0L) {
                unpushedWindowFirstAtMs = nowMs
            }

            val scheduleDelayMs = if (isForeground) {
                computeDebounceDelayLocked(nowMs)
            } else {
                null
            }

            return PackageEventRecordOutcome(
                seq = seq,
                recorded = true,
                acceptedPackageCount = cleaned.size,
                webApkAffected = eventWebApk,
                isForeground = isForeground,
                pendingEventCount = totalUnackedEventCountLocked(),
                scheduleDelayMs = scheduleDelayMs,
                overflowedNow = overflowedNow,
            )
        }
    }

    /**
     * 監視登録の再試行成功時など、不在期間の取りこぼし復旧用に合成フル再同期イベントを 1 件記録する。
     */
    fun recordSyntheticFullResync(nowMs: Long): PackageEventRecordOutcome {
        synchronized(lock) {
            currentChangeSeq += 1L
            val seq = currentChangeSeq
            unackedReasonSeqs[AppChangeReason.CHANGED.wireValue] = seq
            unackedOverflowedSeq = maxOf(unackedOverflowedSeq, seq)
            appendUnackedEventLocked(
                UnackedEventEntry(
                    seq = seq,
                    replacingUnavailable = false,
                    webApkAffected = true,
                    recordedAtMs = nowMs,
                ),
            )
            latestUnackedEventAtMs = nowMs
            if (unpushedWindowFirstAtMs == 0L) {
                unpushedWindowFirstAtMs = nowMs
            }
            val scheduleDelayMs = if (isForeground) {
                computeDebounceDelayLocked(nowMs)
            } else {
                null
            }
            return PackageEventRecordOutcome(
                seq = seq,
                recorded = true,
                acceptedPackageCount = 0,
                webApkAffected = true,
                isForeground = isForeground,
                pendingEventCount = totalUnackedEventCountLocked(),
                scheduleDelayMs = scheduleDelayMs,
                overflowedNow = true,
            )
        }
    }

    /**
     * Activity のフォアグラウンド/バックグラウンド状態を同期する。
     * WebView 復旧後に onStart() を経由しないケースでも、現在の Lifecycle.State.STARTED を渡すことで
     * 監視状態と未反映バッチのフラッシュを安全に復元できる。
     */
    fun syncForegroundState(
        activityId: String?,
        isStarted: Boolean,
        nowMs: Long,
        resetPushCursor: Boolean = false,
    ): ForegroundSyncAction {
        synchronized(lock) {
            if (resetPushCursor) {
                lastPushedSeq = ackedChangeSeq
                unpushedWindowFirstAtMs = if (hasAnyUnackedStateLocked()) nowMs else 0L
            }

            if (!isStarted) {
                if (activityId == null || foregroundActivityId == null || foregroundActivityId == activityId) {
                    isForeground = false
                }
                return ForegroundSyncAction(ForegroundSyncActionKind.NONE)
            }

            val wasForeground = isForeground
            isForeground = true
            if (activityId != null) {
                foregroundActivityId = activityId
            }

            if (!hasAnyUnackedStateLocked() || currentChangeSeq <= ackedChangeSeq) {
                return ForegroundSyncAction(ForegroundSyncActionKind.NONE)
            }

            // フォアグラウンド復帰・復旧時は、未 Ack 変更があれば未 Push でなくても再送可能にする
            if (!wasForeground || resetPushCursor) {
                lastPushedSeq = minOf(lastPushedSeq, ackedChangeSeq)
            }

            if (currentChangeSeq <= lastPushedSeq) {
                return ForegroundSyncAction(ForegroundSyncActionKind.NONE)
            }

            if (isOnlyReplacingUnavailableLocked()) {
                val ageMs = (nowMs - latestUnackedEventAtMs).coerceAtLeast(0L)
                val remainingMs = (replacingDebounceMs - ageMs).coerceAtLeast(0L)
                if (remainingMs > 0L) {
                    return ForegroundSyncAction(ForegroundSyncActionKind.SCHEDULE_DELAYED, remainingMs)
                }
            }
            return ForegroundSyncAction(ForegroundSyncActionKind.FLUSH_NOW, 0L)
        }
    }

    fun onActivityBackground(activityId: String) {
        synchronized(lock) {
            if (foregroundActivityId == null || foregroundActivityId == activityId) {
                isForeground = false
            }
        }
    }

    fun onActivityDestroyed(activityId: String) {
        synchronized(lock) {
            if (foregroundActivityId == activityId) {
                foregroundActivityId = null
                isForeground = false
            }
        }
    }

    /**
     * Plugin/WebView の切り離し・再接続時に Push カーソルを ackedChangeSeq へ戻す。
     * 未 Ack ジャーナルは保持されるため、新 WebView 接続後に取りこぼしなく再送／回収できる。
     */
    fun onPluginDetached() {
        synchronized(lock) {
            lastPushedSeq = ackedChangeSeq
        }
    }

    /**
     * デバウンス完了時またはフォアグラウンド復帰時に、Push 送信すべき未 Ack 統合バッチを構築する。
     * 注意: ジャーナル自体は削除せず、JS からの ackChangeSeq() を待つ。
     */
    fun peekPushBatch(forceIncludeAlreadyPushedUnacked: Boolean = false): PackageChangeBatch? {
        synchronized(lock) {
            if (!isForeground || !hasAnyUnackedStateLocked() || currentChangeSeq <= ackedChangeSeq) {
                return null
            }
            if (!forceIncludeAlreadyPushedUnacked && currentChangeSeq <= lastPushedSeq) {
                return null
            }
            return buildBatchLocked(afterSeq = ackedChangeSeq)
        }
    }

    /**
     * Push 送出後に連打抑止カーソルを進める（反映完了 Ack ではないため未 Ack ジャーナルは保持）。
     */
    fun markBatchPushed(seq: Long) {
        synchronized(lock) {
            if (seq > lastPushedSeq) {
                lastPushedSeq = seq
            }
            unpushedWindowFirstAtMs = 0L
        }
    }

    /**
     * JS 側の初期回収（consumePendingAppsChanged）用。
     * appliedSeq が指定されていれば既反映分を安全に刈り込んだうえで、それより新しい全未 Ack 変更を返す。
     * 返却した未反映分は JS 側での一覧反映＋キャッシュ無効化完了後の ackChangeSeq() まで保持する。
     */
    fun consumePendingBatch(appliedSeq: Long? = null): PackageChangeBatch? {
        synchronized(lock) {
            if (appliedSeq != null && appliedSeq > 0L) {
                ackLocked(appliedSeq)
            }
            if (!hasAnyUnackedStateLocked() || currentChangeSeq <= ackedChangeSeq) {
                return null
            }
            val batch = buildBatchLocked(afterSeq = ackedChangeSeq)
            if (batch != null && batch.seq > lastPushedSeq) {
                lastPushedSeq = batch.seq
            }
            unpushedWindowFirstAtMs = 0L
            return batch
        }
    }

    /**
     * JS 側で一覧反映・キャッシュ無効化まで完了したシーケンスを Ack し、
     * appliedSeq 以下のエントリのみジャーナルから削除する（appliedSeq より新しい変更は保持）。
     */
    fun ackChangeSeq(appliedSeq: Long): Boolean {
        if (appliedSeq <= 0L) {
            return false
        }
        synchronized(lock) {
            return ackLocked(appliedSeq)
        }
    }

    private fun ackLocked(appliedSeq: Long): Boolean {
        val boundedAck = minOf(appliedSeq, currentChangeSeq)
        if (boundedAck <= ackedChangeSeq) {
            return false
        }
        ackedChangeSeq = boundedAck
        if (lastPushedSeq < ackedChangeSeq) {
            lastPushedSeq = ackedChangeSeq
        }

        val pkgIter = unackedPackageSeqs.entries.iterator()
        while (pkgIter.hasNext()) {
            if (pkgIter.next().value <= ackedChangeSeq) {
                pkgIter.remove()
            }
        }

        val reasonIter = unackedReasonSeqs.entries.iterator()
        while (reasonIter.hasNext()) {
            if (reasonIter.next().value <= ackedChangeSeq) {
                reasonIter.remove()
            }
        }

        while (unackedEvents.isNotEmpty() && unackedEvents.first().seq <= ackedChangeSeq) {
            unackedEvents.removeFirst()
        }

        if (unackedOverflowedSeq <= ackedChangeSeq) {
            unackedOverflowedSeq = 0L
        }

        if (unackedEvents.isEmpty() && currentChangeSeq <= ackedChangeSeq) {
            droppedOldEventCount = 0
            droppedOldEventHadNonReplacing = false
            droppedOldEventHadWebApk = false
            unpushedWindowFirstAtMs = 0L
            latestUnackedEventAtMs = 0L
        }
        return true
    }

    private fun appendUnackedEventLocked(entry: UnackedEventEntry) {
        if (unackedEvents.size >= MAX_RETAINED_EVENT_RECORDS) {
            val evicted = unackedEvents.removeFirst()
            droppedOldEventCount += 1
            if (!evicted.replacingUnavailable) {
                droppedOldEventHadNonReplacing = true
            }
            if (evicted.webApkAffected) {
                droppedOldEventHadWebApk = true
            }
        }
        unackedEvents.addLast(entry)
    }

    private fun hasAnyUnackedStateLocked(): Boolean {
        return unackedPackageSeqs.isNotEmpty() ||
            unackedReasonSeqs.isNotEmpty() ||
            unackedEvents.isNotEmpty() ||
            droppedOldEventCount > 0 ||
            unackedOverflowedSeq > ackedChangeSeq
    }

    private fun totalUnackedEventCountLocked(): Int {
        return unackedEvents.size + droppedOldEventCount
    }

    private fun isOnlyReplacingUnavailableLocked(): Boolean {
        if (droppedOldEventHadNonReplacing || unackedOverflowedSeq > ackedChangeSeq) {
            return false
        }
        if (unackedEvents.isEmpty()) {
            return false
        }
        for (event in unackedEvents) {
            if (!event.replacingUnavailable) {
                return false
            }
        }
        return true
    }

    private fun computeDebounceDelayLocked(nowMs: Long): Long {
        val baseDelay = if (isOnlyReplacingUnavailableLocked()) {
            replacingDebounceMs
        } else {
            normalDebounceMs
        }
        val firstAt = if (unpushedWindowFirstAtMs > 0L) unpushedWindowFirstAtMs else nowMs
        val elapsedSinceFirst = (nowMs - firstAt).coerceAtLeast(0L)
        val remainingMaxWait = (maxWaitMs - elapsedSinceFirst).coerceAtLeast(0L)
        return minOf(baseDelay, remainingMaxWait).coerceAtLeast(0L)
    }

    private fun buildBatchLocked(afterSeq: Long): PackageChangeBatch? {
        if (currentChangeSeq <= afterSeq || !hasAnyUnackedStateLocked()) {
            return null
        }

        val packages = ArrayList<String>(unackedPackageSeqs.size)
        for ((pkg, pkgSeq) in unackedPackageSeqs) {
            if (pkgSeq > afterSeq) {
                packages.add(pkg)
            }
        }

        val reasons = ArrayList<String>(unackedReasonSeqs.size)
        for ((reason, reasonSeq) in unackedReasonSeqs) {
            if (reasonSeq > afterSeq) {
                reasons.add(reason)
            }
        }

        val overflowed = unackedOverflowedSeq > afterSeq
        val webApkAffected = droppedOldEventHadWebApk ||
            unackedEvents.any { it.seq > afterSeq && it.webApkAffected } ||
            packages.any { PerfDiagnostics.isLikelyWebApkPackage(it) }
        val eventCount = (unackedEvents.count { it.seq > afterSeq } + droppedOldEventCount).coerceAtLeast(1)

        if (packages.isEmpty() && reasons.isEmpty() && !overflowed) {
            return null
        }

        return PackageChangeBatch(
            seq = currentChangeSeq,
            reasons = reasons,
            packages = packages,
            packageCount = packages.size,
            eventCount = eventCount,
            webApkAffected = webApkAffected,
            overflowed = overflowed,
        )
    }

    companion object {
        const val DEFAULT_NORMAL_DEBOUNCE_MS = 350L
        const val DEFAULT_REPLACING_DEBOUNCE_MS = 1_000L
        const val DEFAULT_MAX_WAIT_MS = 1_500L
        const val DEFAULT_MAX_TRACKED_PACKAGES = 64
        private const val MAX_RETAINED_EVENT_RECORDS = 256
    }
}
