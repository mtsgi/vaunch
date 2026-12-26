package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageChangeCoreTest {
    @Test
    fun aggregatesAllCallbackReasonsAndDetectsWebApk() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        val r1 = aggregator.recordEvent(AppChangeReason.ADDED, listOf("com.example.a"), replacing = false, nowMs = 1_000L)
        assertTrue(r1.recorded)
        assertEquals(1L, r1.seq)
        assertEquals(350L, r1.scheduleDelayMs)
        assertFalse(r1.webApkAffected)

        val r2 = aggregator.recordEvent(AppChangeReason.CHANGED, listOf("org.chromium.webapk.abc"), replacing = false, nowMs = 1_100L)
        assertEquals(2L, r2.seq)
        assertTrue(r2.webApkAffected)

        aggregator.recordEvent(AppChangeReason.REMOVED, listOf("com.example.old"), replacing = false, nowMs = 1_150L)
        aggregator.recordEvent(AppChangeReason.AVAILABLE, listOf("com.example.sd"), replacing = false, nowMs = 1_200L)
        aggregator.recordEvent(AppChangeReason.UNAVAILABLE, listOf("com.example.sd2"), replacing = false, nowMs = 1_250L)
        aggregator.recordEvent(AppChangeReason.SUSPENDED, listOf("com.example.sus"), replacing = false, nowMs = 1_300L)
        aggregator.recordEvent(AppChangeReason.UNSUSPENDED, listOf("com.example.sus"), replacing = false, nowMs = 1_350L)

        val batch = aggregator.peekPushBatch()
        assertNotNull(batch)
        assertEquals(7L, batch!!.seq)
        assertEquals(7, batch.eventCount)
        assertEquals(6, batch.packageCount)
        assertTrue(batch.webApkAffected)
        assertFalse(batch.overflowed)
        assertEquals(
            setOf("added", "changed", "removed", "available", "unavailable", "suspended", "unsuspended"),
            batch.reasons.toSet(),
        )
    }

    @Test
    fun replacingUnavailableUsesLongerGraceAndShortensWhenAvailableOrChangedArrives() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        // アプリ更新中の一時 UNAVAILABLE (replacing=true) 単独時は 1000ms 猶予
        val r1 = aggregator.recordEvent(
            AppChangeReason.UNAVAILABLE,
            listOf("com.example.updating"),
            replacing = true,
            nowMs = 1_000L,
        )
        assertEquals(1_000L, r1.scheduleDelayMs)

        // 直後に AVAILABLE / CHANGED が届いたら通常デバウンス (350ms) へ短縮合流
        val r2 = aggregator.recordEvent(
            AppChangeReason.AVAILABLE,
            listOf("com.example.updating"),
            replacing = true,
            nowMs = 1_200L,
        )
        assertEquals(350L, r2.scheduleDelayMs)

        // 連続イベントで maxWaitMs (1500ms) 上限を超えない
        val r3 = aggregator.recordEvent(
            AppChangeReason.CHANGED,
            listOf("com.example.updating"),
            replacing = false,
            nowMs = 2_400L,
        )
        assertEquals(100L, r3.scheduleDelayMs)
    }

    @Test
    fun backgroundEventsCoalesceWithoutWakeupAndFlushOnceOnForegroundReturn() {
        val aggregator = PackageChangeAggregator()
        // バックグラウンド中 (onStop 後) に複数アプリ更新が発生
        aggregator.onActivityBackground("a1")

        val e1 = aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.one"), replacing = false, nowMs = 1_000L)
        val e2 = aggregator.recordEvent(AppChangeReason.ADDED, listOf("com.example.two"), replacing = false, nowMs = 2_000L)
        assertNull(e1.scheduleDelayMs)
        assertNull(e2.scheduleDelayMs)
        assertNull(aggregator.peekPushBatch())

        // フォアグラウンド復帰で即 1 回フラッシュ指示が出る
        val action = aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 5_000L)
        assertEquals(ForegroundSyncActionKind.FLUSH_NOW, action.kind)

        val batch = aggregator.peekPushBatch()
        assertNotNull(batch)
        assertEquals(2L, batch!!.seq)
        assertEquals(listOf("com.example.one", "com.example.two"), batch.packages)
        aggregator.markBatchPushed(batch.seq)
        assertTrue(aggregator.ackChangeSeq(batch.seq))

        // 変更がない通常の HOME 復帰では一切フラッシュしない
        aggregator.onActivityBackground("a1")
        val normalReturn = aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 9_000L)
        assertEquals(ForegroundSyncActionKind.NONE, normalReturn.kind)
        assertNull(aggregator.peekPushBatch())
    }

    @Test
    fun pushFollowedByWebViewCrashBeforeAck_preservesUnackedBatchForNewWebView() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        aggregator.recordEvent(AppChangeReason.ADDED, listOf("com.example.newapp"), replacing = false, nowMs = 1_000L)
        val pushed = aggregator.peekPushBatch()
        assertNotNull(pushed)
        assertEquals(1L, pushed!!.seq)
        assertEquals(listOf("com.example.newapp"), pushed.packages)

        // Push 送出成功直後に WebView レンダラーが終了（JS 側からの ackChangeSeq 未到達）
        aggregator.markBatchPushed(pushed.seq)
        aggregator.onPluginDetached()

        // 新 WebView が起動し consumePendingBatch() を非破壊的に呼ぶと取りこぼしなく回収できる
        val recovered = aggregator.consumePendingBatch()
        assertNotNull(recovered)
        assertEquals(1L, recovered!!.seq)
        assertEquals(listOf("com.example.newapp"), recovered.packages)
        // 非破壊的回収のため、明示的な ackChangeSeq まではジャーナルが消えない
        assertEquals(0L, aggregator.ackedChangeSeq())
        val recoveredAgain = aggregator.consumePendingBatch()
        assertNotNull(recoveredAgain)
        assertEquals(1L, recoveredAgain!!.seq)

        // JS 側で一覧反映・キャッシュ無効化が完了し ackChangeSeq(1) した後は空になる
        assertTrue(aggregator.ackChangeSeq(1L))
        assertNull(aggregator.consumePendingBatch())
    }

    @Test
    fun overlappingPushAndPendingConsume_retainsOlderUnackedPackagesUntilAcked() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        // Event 1: pkgA を Push（まだ未 Ack）
        aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.pkgA"), replacing = false, nowMs = 1_000L)
        val push1 = aggregator.peekPushBatch()!!
        assertEquals(1L, push1.seq)
        assertEquals(listOf("com.example.pkgA"), push1.packages)
        aggregator.markBatchPushed(push1.seq)

        // Ack 前に Event 2: pkgB が到着 -> Push #2 も pkgA と pkgB の両方を包含する
        aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.pkgB"), replacing = false, nowMs = 1_400L)
        val push2 = aggregator.peekPushBatch()!!
        assertEquals(2L, push2.seq)
        assertEquals(listOf("com.example.pkgA", "com.example.pkgB"), push2.packages)
        aggregator.markBatchPushed(push2.seq)

        // 部分 Ack (seq=1 まで完了): pkgA のみ消え、pkgB (seq=2) はジャーナルに保持される
        assertTrue(aggregator.ackChangeSeq(1L))
        val remaining = aggregator.consumePendingBatch()
        assertNotNull(remaining)
        assertEquals(2L, remaining!!.seq)
        assertEquals(listOf("com.example.pkgB"), remaining.packages)

        // seq=2 を Ack すると全件クリア
        assertTrue(aggregator.ackChangeSeq(2L))
        assertNull(aggregator.consumePendingBatch())
    }

    @Test
    fun webViewRecoveryWithoutOnStart_restoresForegroundMonitoringAndDrainsPending() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        // WebView レンダラー終了による teardownDeadBridgeAndWebView -> バックグラウンド扱い・プラグイン切断
        assertTrue(aggregator.onActivityBackground("a1"))
        aggregator.onPluginDetached()
        assertFalse(aggregator.isForeground())

        // 復旧中にアプリ更新が発生
        aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.recovered"), replacing = false, nowMs = 1_500L)

        // Activity.onStart() が再実行されないまま、新 Plugin が STARTED 状態で再接続（resetPushCursor=true）
        val action = aggregator.syncForegroundState(
            activityId = "a1",
            isStarted = true,
            nowMs = 2_000L,
            resetPushCursor = true,
        )
        assertTrue(aggregator.isForeground())
        assertEquals(ForegroundSyncActionKind.FLUSH_NOW, action.kind)

        val pending = aggregator.peekPushBatch()
        assertNotNull(pending)
        assertEquals(1L, pending!!.seq)
        assertEquals(listOf("com.example.recovered"), pending.packages)

        // 復旧後に届いた後続イベントも通常どおりフォアグラウンドでデバウンススケジュールされる
        val followUp = aggregator.recordEvent(AppChangeReason.ADDED, listOf("com.example.after"), replacing = false, nowMs = 2_500L)
        assertTrue(followUp.isForeground)
        assertNotNull(followUp.scheduleDelayMs)
    }

    @Test
    fun oldActivityStopOrDestroyAfterNewActivityStart_doesNotTransitionToBackgroundOrCancelTimer() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)
        // 新しい Activity a2 がフォアグラウンドへ遷移し、a2 上で変更イベントがデバウンス待機中になる
        aggregator.syncForegroundState(activityId = "a2", isStarted = true, nowMs = 1_200L)
        val recorded = aggregator.recordEvent(
            AppChangeReason.CHANGED,
            listOf("com.example.a2app"),
            replacing = false,
            nowMs = 1_250L,
        )
        assertNotNull(recorded.scheduleDelayMs)

        // 旧 Activity a1 の onStop / onDestroy が遅れて到着しても false を返し、
        // a2 のフォアグラウンド状態やデバウンスタイマーをキャンセルさせない
        assertFalse(aggregator.onActivityBackground("a1"))
        assertFalse(aggregator.onActivityDestroyed("a1"))
        assertTrue(aggregator.isForeground())
        val stillPending = aggregator.peekPushBatch()
        assertNotNull(stillPending)
        assertEquals(listOf("com.example.a2app"), stillPending!!.packages)

        // a2 自身の onStop で初めて実際にバックグラウンド遷移し true（タイマー停止対象）を返す
        assertTrue(aggregator.onActivityBackground("a2"))
        assertFalse(aggregator.isForeground())
        // 既にバックグラウンド済みなので二重呼び出し・onDestroy は false
        assertFalse(aggregator.onActivityBackground("a2"))
        assertFalse(aggregator.onActivityDestroyed("a2"))
    }

    @Test
    fun activityRecreationDuringDebounceWait_preservesAndFlushesUnackedEventInBothSequentialAndOverlappingOrders() {
        // Case A: 逐次再生成 (a1 onStop -> a1 detach -> a2 attach -> a2 onStart)
        val seqAggregator = PackageChangeAggregator()
        val p1 = seqAggregator.allocatePluginId()
        seqAggregator.attachPlugin(p1, activityId = "a1", isStarted = true, nowMs = 1_000L)

        val e1 = seqAggregator.recordEvent(
            AppChangeReason.CHANGED,
            listOf("com.example.debounceSeq"),
            replacing = false,
            nowMs = 1_050L,
        )
        assertEquals(350L, e1.scheduleDelayMs)

        // デバウンス発火前に a1 がバックグラウンド化・破棄される
        assertTrue(seqAggregator.onActivityBackground("a1"))
        assertTrue(seqAggregator.detachPlugin(p1))
        assertFalse(seqAggregator.onActivityDestroyed("a1"))

        // 新 Activity a2 / 新 Plugin p2 が作成→開始される
        val p2 = seqAggregator.allocatePluginId()
        val attachAction = seqAggregator.attachPlugin(p2, activityId = "a2", isStarted = false, nowMs = 1_200L)
        assertEquals(ForegroundSyncActionKind.NONE, attachAction.kind)

        val startAction = seqAggregator.syncForegroundState(activityId = "a2", isStarted = true, nowMs = 1_250L)
        assertEquals(ForegroundSyncActionKind.FLUSH_NOW, startAction.kind)

        // Push がリスナー未登録で不達だったとしても、p2 の非破壊的初期回収で確実に取り出せる
        val consumeOutcome = seqAggregator.consumePendingBatchForPlugin(
            pluginId = p2,
            activityId = "a2",
            isStarted = true,
            nowMs = 1_300L,
        )
        assertTrue(consumeOutcome.accepted)
        assertTrue(consumeOutcome.shouldCancelScheduledFlush)
        assertEquals(listOf("com.example.debounceSeq"), consumeOutcome.batch?.packages)
        assertTrue(seqAggregator.ackChangeSeqForPlugin(p2, 1L))
        assertFalse(seqAggregator.hasUnackedChanges())

        // Case B: 重複再生成 (a2 create/attach/start が a1 onStop/detach より先に来るケース)
        val overlapAggregator = PackageChangeAggregator()
        val op1 = overlapAggregator.allocatePluginId()
        overlapAggregator.attachPlugin(op1, activityId = "a1", isStarted = true, nowMs = 2_000L)

        val e2 = overlapAggregator.recordEvent(
            AppChangeReason.ADDED,
            listOf("com.example.debounceOverlap"),
            replacing = false,
            nowMs = 2_050L,
        )
        assertEquals(350L, e2.scheduleDelayMs)

        val op2 = overlapAggregator.allocatePluginId()
        overlapAggregator.attachPlugin(op2, activityId = "a2", isStarted = false, nowMs = 2_100L)
        val a2Start = overlapAggregator.syncForegroundState(activityId = "a2", isStarted = true, nowMs = 2_150L)
        assertEquals(ForegroundSyncActionKind.FLUSH_NOW, a2Start.kind)

        // 遅れて届いた a1 の onStop / detach / onDestroy はいずれも false を返し a2 のタイマー・状態を壊さない
        assertFalse(overlapAggregator.onActivityBackground("a1"))
        assertFalse(overlapAggregator.detachPlugin(op1))
        assertFalse(overlapAggregator.onActivityDestroyed("a1"))
        assertTrue(overlapAggregator.isForeground())
        assertEquals(op2, overlapAggregator.activePluginId())

        val flushedForA2 = overlapAggregator.peekPushBatch()
        assertNotNull(flushedForA2)
        assertEquals(listOf("com.example.debounceOverlap"), flushedForA2!!.packages)
    }

    @Test
    fun oldPluginDetachAfterNewPluginAttached_doesNotDetachOrResetNewPluginState() {
        val aggregator = PackageChangeAggregator()
        val p1 = aggregator.allocatePluginId()
        val p2 = aggregator.allocatePluginId()

        aggregator.attachPlugin(p1, activityId = "a1", isStarted = true, nowMs = 1_000L)
        aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.app"), replacing = false, nowMs = 1_050L)
        aggregator.markBatchPushed(1L)

        // 新プラグイン p2 が接続され、p2 向けに seq=1 を Push 済みとする（まだ未 Ack）
        val p2Attach = aggregator.attachPlugin(p2, activityId = "a2", isStarted = true, nowMs = 1_200L)
        assertEquals(ForegroundSyncActionKind.FLUSH_NOW, p2Attach.kind)
        assertEquals(p2, aggregator.activePluginId())
        assertNotNull(aggregator.peekPushBatch())
        aggregator.markBatchPushed(1L)
        assertNull(aggregator.peekPushBatch())

        // 新プラグイン接続後に旧プラグイン p1 が破棄されても完全 no-op
        assertFalse(aggregator.detachPlugin(p1))
        assertEquals(p2, aggregator.activePluginId())
        // p2 の Push カーソルが勝手にリセットされない（重複 Push されない）
        assertNull(aggregator.peekPushBatch())

        // p2 自身が切断されたときのみ true を返して切断・Push カーソルリセットする
        assertTrue(aggregator.detachPlugin(p2))
        assertNull(aggregator.activePluginId())
        assertNotNull(aggregator.peekPushBatch())
    }

    @Test
    fun delayedConsumeAndAckFromOldPlugin_areIgnoredWithoutAffectingNewPluginOrJournal() {
        val aggregator = PackageChangeAggregator()
        val p1 = aggregator.allocatePluginId()
        val p2 = aggregator.allocatePluginId()

        aggregator.attachPlugin(p1, activityId = "a1", isStarted = true, nowMs = 1_000L)
        aggregator.attachPlugin(p2, activityId = "a2", isStarted = true, nowMs = 1_100L)

        val recorded = aggregator.recordEvent(
            AppChangeReason.CHANGED,
            listOf("com.example.critical"),
            replacing = false,
            nowMs = 1_150L,
        )
        assertEquals(1L, recorded.seq)

        // 旧プラグイン p1 からの遅延した初期回収は拒否され、a2 のフォアグラウンド状態・タイマー・Push カーソルへ影響しない
        val staleConsume = aggregator.consumePendingBatchForPlugin(
            pluginId = p1,
            activityId = "a1",
            isStarted = false,
            nowMs = 1_200L,
        )
        assertFalse(staleConsume.accepted)
        assertNull(staleConsume.batch)
        assertFalse(staleConsume.shouldCancelScheduledFlush)
        assertTrue(aggregator.isForeground())
        assertNotNull(aggregator.peekPushBatch())

        // 旧プラグイン p1 からの遅延した Ack も拒否され、未 Ack ジャーナルを誤削除しない
        assertFalse(aggregator.ackChangeSeqForPlugin(p1, 1L))
        assertEquals(0L, aggregator.ackedChangeSeq())
        assertTrue(aggregator.hasUnackedChanges())

        // 新プラグイン p2 は非破壊的に未 Ack バッチを回収でき、明示的 Ack までジャーナルが維持される
        val activeConsume1 = aggregator.consumePendingBatchForPlugin(
            pluginId = p2,
            activityId = "a2",
            isStarted = true,
            nowMs = 1_250L,
        )
        assertTrue(activeConsume1.accepted)
        assertTrue(activeConsume1.shouldCancelScheduledFlush)
        assertEquals(1L, activeConsume1.batch?.seq)
        assertEquals(listOf("com.example.critical"), activeConsume1.batch?.packages)
        assertEquals(0L, aggregator.ackedChangeSeq())

        // 明示的 Ack 前の再回収でも同じバッチが残っている（非破壊的）
        val activeConsume2 = aggregator.consumePendingBatchForPlugin(
            pluginId = p2,
            activityId = "a2",
            isStarted = true,
            nowMs = 1_260L,
        )
        assertTrue(activeConsume2.accepted)
        assertEquals(1L, activeConsume2.batch?.seq)

        // 新プラグイン p2 からの明示的 Ack で初めてジャーナルが刈り込まれる
        assertTrue(aggregator.ackChangeSeqForPlugin(p2, 1L))
        assertEquals(1L, aggregator.ackedChangeSeq())
        val afterAck = aggregator.consumePendingBatchForPlugin(
            pluginId = p2,
            activityId = "a2",
            isStarted = true,
            nowMs = 1_300L,
        )
        assertTrue(afterAck.accepted)
        assertNull(afterAck.batch)
        assertFalse(afterAck.shouldCancelScheduledFlush)
    }

    @Test
    fun overflowedBatchCapsTrackedPackagesAndResetsAfterAck() {
        val aggregator = PackageChangeAggregator(maxTrackedPackages = 3)
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        val outcome = aggregator.recordEvent(
            AppChangeReason.CHANGED,
            listOf("pkg.1", "pkg.2", "pkg.3", "pkg.4", "pkg.5"),
            replacing = false,
            nowMs = 1_000L,
        )
        assertTrue(outcome.overflowedNow)

        val batch = aggregator.peekPushBatch()!!
        assertTrue(batch.overflowed)
        assertEquals(3, batch.packages.size)

        assertTrue(aggregator.ackChangeSeq(batch.seq))
        // Ack 後の通常 1 件更新では overflowed=false に戻る
        aggregator.recordEvent(AppChangeReason.ADDED, listOf("pkg.single"), replacing = false, nowMs = 2_000L)
        val nextBatch = aggregator.peekPushBatch()!!
        assertFalse(nextBatch.overflowed)
        assertEquals(listOf("pkg.single"), nextBatch.packages)
    }

    @Test
    fun mixedBatchTracksRemovedPackagesPerPackageAndClearsOnReinstallOrChange() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        // 同一バッチ内で削除・更新・追加が混在しても removedPackages には実際に REMOVED されたパッケージのみ含まれる
        aggregator.recordEvent(AppChangeReason.REMOVED, listOf("com.example.removed"), replacing = false, nowMs = 1_000L)
        aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.updated"), replacing = false, nowMs = 1_050L)
        aggregator.recordEvent(AppChangeReason.ADDED, listOf("com.example.added"), replacing = false, nowMs = 1_100L)
        // 削除直後に同パッケージが再インストールされた場合は removedPackages から除外される
        aggregator.recordEvent(AppChangeReason.REMOVED, listOf("com.example.reinstalled"), replacing = false, nowMs = 1_120L)
        aggregator.recordEvent(AppChangeReason.ADDED, listOf("com.example.reinstalled"), replacing = false, nowMs = 1_150L)

        val batch = aggregator.peekPushBatch()!!
        assertEquals(
            listOf("com.example.removed", "com.example.updated", "com.example.added", "com.example.reinstalled"),
            batch.packages,
        )
        assertEquals(listOf("com.example.removed"), batch.removedPackages)

        assertTrue(aggregator.ackChangeSeq(batch.seq))
        aggregator.recordEvent(AppChangeReason.CHANGED, listOf("com.example.updated"), replacing = false, nowMs = 2_000L)
        val afterAck = aggregator.peekPushBatch()!!
        assertTrue(afterAck.removedPackages.isEmpty())
    }
}
