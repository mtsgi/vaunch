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

        // 新 WebView が起動し consumePendingBatch(appliedSeq = null) を呼ぶと取りこぼしなく回収できる
        val recovered = aggregator.consumePendingBatch(appliedSeq = null)
        assertNotNull(recovered)
        assertEquals(1L, recovered!!.seq)
        assertEquals(listOf("com.example.newapp"), recovered.packages)

        // JS 側で一覧反映・キャッシュ無効化が完了し ackChangeSeq(1) した後は空になる
        assertTrue(aggregator.ackChangeSeq(1L))
        assertNull(aggregator.consumePendingBatch(appliedSeq = 1L))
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
        val remaining = aggregator.consumePendingBatch(appliedSeq = 1L)
        assertNotNull(remaining)
        assertEquals(2L, remaining!!.seq)
        assertEquals(listOf("com.example.pkgB"), remaining.packages)

        // seq=2 を Ack すると全件クリア
        assertTrue(aggregator.ackChangeSeq(2L))
        assertNull(aggregator.consumePendingBatch(appliedSeq = 2L))
    }

    @Test
    fun webViewRecoveryWithoutOnStart_restoresForegroundMonitoringAndDrainsPending() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)

        // WebView レンダラー終了による teardownDeadBridgeAndWebView -> バックグラウンド扱い・プラグイン切断
        aggregator.onActivityBackground("a1")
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
    fun oldActivityStopOrDestroyDoesNotBackgroundNewerForegroundActivity() {
        val aggregator = PackageChangeAggregator()
        aggregator.syncForegroundState(activityId = "a1", isStarted = true, nowMs = 1_000L)
        // 新しい Activity a2 がフォアグラウンドへ遷移
        aggregator.syncForegroundState(activityId = "a2", isStarted = true, nowMs = 1_200L)
        // 旧 Activity a1 の onStop / onDestroy が遅れて到着しても a2 のフォアグラウンド状態を壊さない
        aggregator.onActivityBackground("a1")
        aggregator.onActivityDestroyed("a1")
        assertTrue(aggregator.isForeground())

        // a2 自身の onStop でバックグラウンド化される
        aggregator.onActivityBackground("a2")
        assertFalse(aggregator.isForeground())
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
}
