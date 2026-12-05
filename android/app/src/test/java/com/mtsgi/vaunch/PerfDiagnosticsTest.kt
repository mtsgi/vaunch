package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryCrashTimestampStore : CrashTimestampStore {
    private var stored: String = ""

    override fun loadTimestamps(): List<Long> = PerfDiagnostics.decodeCrashTimestamps(stored)

    override fun saveTimestamps(timestamps: List<Long>) {
        stored = PerfDiagnostics.encodeCrashTimestamps(timestamps)
    }

    override fun clear() {
        stored = ""
    }
}

class PerfDiagnosticsTest {
    @Test
    fun classifyActivityStartKind_distinguishesColdRecreateAndConcurrent() {
        assertEquals("cold_process", PerfDiagnostics.classifyActivityStartKind(activitySeq = 1, activeActivitiesBefore = 0))
        assertEquals("activity_recreate", PerfDiagnostics.classifyActivityStartKind(activitySeq = 2, activeActivitiesBefore = 0))
        assertEquals("concurrent_activity", PerfDiagnostics.classifyActivityStartKind(activitySeq = 2, activeActivitiesBefore = 1))
    }

    @Test
    fun formatConfigDiffFlags_decodesKnownAndUnknownBits() {
        assertEquals("none", PerfDiagnostics.formatConfigDiffFlags(0))
        assertEquals(
            "mcc|mnc|orientation|screenSize|colorMode",
            PerfDiagnostics.formatConfigDiffFlags(0x0001 or 0x0002 or 0x0080 or 0x0400 or 0x4000),
        )
        assertEquals("fontWeightAdjustment|fontScale", PerfDiagnostics.formatConfigDiffFlags(0x10000000 or 0x40000000))
        assertEquals("unknown(0x10000)", PerfDiagnostics.formatConfigDiffFlags(0x10000))
    }

    @Test
    fun formatExitReasonAndTrimMemory_coverKeyAndroidConstants() {
        assertEquals("LOW_MEMORY", PerfDiagnostics.formatExitReason(3))
        assertEquals("DEPENDENCY_DIED", PerfDiagnostics.formatExitReason(12))
        assertEquals("FREEZER", PerfDiagnostics.formatExitReason(14))
        assertEquals("REASON_99", PerfDiagnostics.formatExitReason(99))

        assertEquals("RUNNING_CRITICAL", PerfDiagnostics.formatTrimMemoryLevel(15))
        assertEquals("UI_HIDDEN", PerfDiagnostics.formatTrimMemoryLevel(20))
        assertEquals("COMPLETE", PerfDiagnostics.formatTrimMemoryLevel(80))
        assertEquals("LEVEL_123", PerfDiagnostics.formatTrimMemoryLevel(123))

        assertEquals("WAIVED", PerfDiagnostics.formatRendererPriority(0))
        assertEquals("BOUND", PerfDiagnostics.formatRendererPriority(1))
        assertEquals("IMPORTANT", PerfDiagnostics.formatRendererPriority(2))
    }

    @Test
    fun sanitizeToken_blocksUrlsAndControlCharacters() {
        assertEquals("-", PerfDiagnostics.sanitizeToken(null))
        assertEquals("-", PerfDiagnostics.sanitizeToken("   "))
        assertEquals("[redacted]", PerfDiagnostics.sanitizeToken("https://example.com/secret"))
        assertEquals("[redacted]", PerfDiagnostics.sanitizeToken("http://localhost:8080/path"))
        assertEquals("[redacted]", PerfDiagnostics.sanitizeToken("content://com.example.provider/item"))
        assertEquals("[redacted]", PerfDiagnostics.sanitizeToken("data:text/html;base64,abc"))
        assertEquals("prefetch_hit", PerfDiagnostics.sanitizeToken("prefetch_hit"))
        assertEquals("a_b_c", PerfDiagnostics.sanitizeToken("a b\nc"))
    }

    @Test
    fun formatWebApkInspectionLog_omitsSensitiveFieldsAndKeepsMetrics() {
        val okLog = PerfDiagnostics.formatWebApkInspectionLog(
            status = "ok",
            entryCount = 12,
            hasStartUrl = true,
            hasScope = true,
            hasThemeColor = false,
            elapsedMs = 7L,
        )
        assertEquals(
            "status=ok count=12 hasStartUrl=true hasScope=true hasThemeColor=false elapsedMs=7",
            okLog,
        )
        assertFalse(okLog.contains("package="))
        assertFalse(okLog.contains("http"))

        val errLog = PerfDiagnostics.formatWebApkInspectionLog(
            status = "error",
            entryCount = 0,
            hasStartUrl = false,
            hasScope = false,
            hasThemeColor = false,
            elapsedMs = 2L,
            errorType = "NameNotFoundException",
        )
        assertEquals(
            "status=error count=0 hasStartUrl=false hasScope=false hasThemeColor=false elapsedMs=2 error=NameNotFoundException",
            errLog,
        )
        assertFalse(errLog.contains("org.chromium.webapk"))
    }

    @Test
    fun isLikelyWebApkPackage_matchesPrefixCaseInsensitively() {
        assertTrue(PerfDiagnostics.isLikelyWebApkPackage("org.chromium.webapk.a1b2c3"))
        assertTrue(PerfDiagnostics.isLikelyWebApkPackage("  ORG.CHROMIUM.WEBAPK.XYZ  "))
        assertFalse(PerfDiagnostics.isLikelyWebApkPackage("com.android.chrome"))
    }

    @Test
    fun crashTimestampCodec_roundTripsAndIgnoresMalformedTokens() {
        val encoded = PerfDiagnostics.encodeCrashTimestamps(listOf(1_000L, 25_000L, -5L))
        assertEquals("1000,25000", encoded)
        assertEquals(listOf(1_000L, 25_000L), PerfDiagnostics.decodeCrashTimestamps("1000, bad, , 25000, -1"))
        assertEquals(emptyList<Long>(), PerfDiagnostics.decodeCrashTimestamps(null))
    }

    @Test
    fun rendererRecoveryGuard_distinguishesOomKillsFromCrashes() {
        val store = InMemoryCrashTimestampStore()
        val guard = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = store)

        // OS memory kills (!didCrash) are always allowed and never pollute crash counter
        assertEquals(RendererRecoveryDecision.AUTO_RECOVER, guard.recordAndDecide(didCrash = false, nowElapsedMs = 1_000L))
        assertEquals(RendererRecoveryDecision.AUTO_RECOVER, guard.recordAndDecide(didCrash = false, nowElapsedMs = 2_000L))
        assertEquals(RendererRecoveryDecision.AUTO_RECOVER, guard.recordAndDecide(didCrash = false, nowElapsedMs = 3_000L))
        assertEquals(0, guard.recentCrashCount(3_000L))
        assertFalse(guard.isCrashLoopLocked(3_000L))
    }

    @Test
    fun rendererRecoveryGuard_persistsAcrossProcessRestartsAndSupportsRetryAndWindowExpiry() {
        val sharedStore = InMemoryCrashTimestampStore()

        // Process #1: crash #1 -> auto recover
        val proc1 = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = sharedStore)
        assertEquals(RendererRecoveryDecision.AUTO_RECOVER, proc1.recordAndDecide(didCrash = true, nowElapsedMs = 10_000L))
        assertFalse(proc1.isCrashLoopLocked(10_000L))

        // Process #2 (fresh in-memory instance, same persistent store): crash #2 -> auto recover
        val proc2 = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = sharedStore)
        assertEquals(1, proc2.recentCrashCount(20_000L))
        assertEquals(RendererRecoveryDecision.AUTO_RECOVER, proc2.recordAndDecide(didCrash = true, nowElapsedMs = 20_000L))
        assertFalse(proc2.isCrashLoopLocked(20_000L))

        // Process #3: crash #3 within 60s -> switch to native fallback UI (do not crash loop)
        val proc3 = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = sharedStore)
        assertEquals(RendererRecoveryDecision.SHOW_FALLBACK_UI, proc3.recordAndDecide(didCrash = true, nowElapsedMs = 25_000L))
        assertTrue(proc3.isCrashLoopLocked(25_000L))
        assertEquals(3, proc3.recentCrashCount(25_000L))

        // Process #4 starting immediately afterward detects cross-process crash-loop lock on startup
        val proc4 = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = sharedStore)
        assertTrue(proc4.isCrashLoopLocked(30_000L))

        // Once the window expires (t = 90s), lock releases automatically
        assertFalse(proc4.isCrashLoopLocked(90_000L))
        assertEquals(0, proc4.recentCrashCount(90_000L))
    }

    @Test
    fun rendererRecoveryGuard_prunesTimestampsAfterDeviceRebootAndClearsOnManualRetry() {
        val sharedStore = InMemoryCrashTimestampStore()
        val guard = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = sharedStore)

        guard.recordAndDecide(didCrash = true, nowElapsedMs = 100_000L)
        guard.recordAndDecide(didCrash = true, nowElapsedMs = 105_000L)
        assertEquals(RendererRecoveryDecision.SHOW_FALLBACK_UI, guard.recordAndDecide(didCrash = true, nowElapsedMs = 110_000L))
        assertTrue(guard.isCrashLoopLocked(112_000L))

        // Simulated device reboot resets elapsedRealtime() to a smaller value -> old boot history cleared
        val afterReboot = RendererRecoveryGuard(maxAutoRecoverCrashes = 2, windowMs = 60_000L, store = sharedStore)
        assertFalse(afterReboot.isCrashLoopLocked(5_000L))
        assertEquals(0, afterReboot.recentCrashCount(5_000L))

        // Manual retry clears active lock immediately
        afterReboot.recordAndDecide(didCrash = true, nowElapsedMs = 10_000L)
        afterReboot.recordAndDecide(didCrash = true, nowElapsedMs = 12_000L)
        afterReboot.recordAndDecide(didCrash = true, nowElapsedMs = 14_000L)
        assertTrue(afterReboot.isCrashLoopLocked(15_000L))

        afterReboot.clearHistory()
        assertFalse(afterReboot.isCrashLoopLocked(15_000L))
        assertEquals(0, afterReboot.recentCrashCount(15_000L))
    }

    @Test
    fun homeIntentTracker_preservesPendingBeforeListenerAndDropsStaleOrRecreatedActivityEvents() {
        val tracker = HomeIntentTracker(maxPendingAgeMs = 5_000L)
        tracker.resetForActivity("a1@111")

        // Event arrives before JS listener registers -> preserved and consumed once
        val seq1 = tracker.recordHomeIntent("a1@111", nowElapsedMs = 1_000L)
        assertEquals(1L, seq1)
        assertEquals(1L, tracker.consumePending("a1@111", nowElapsedMs = 2_000L))
        // Second consume returns null (one-shot)
        assertEquals(null, tracker.consumePending("a1@111", nowElapsedMs = 2_100L))

        // Event delivered immediately via JS listener is cleared by markDelivered
        val seq2 = tracker.recordHomeIntent("a1@111", nowElapsedMs = 3_000L)
        assertEquals(2L, seq2)
        tracker.markDelivered(seq2)
        assertEquals(null, tracker.consumePending("a1@111", nowElapsedMs = 3_100L))

        // Event older than maxPendingAgeMs is discarded to prevent late unwanted resets
        val seq3 = tracker.recordHomeIntent("a1@111", nowElapsedMs = 10_000L)
        assertEquals(3L, seq3)
        assertEquals(null, tracker.consumePending("a1@111", nowElapsedMs = 16_000L))

        // Activity recreation resets pending event from old activity while keeping seq monotonic
        tracker.recordHomeIntent("a1@111", nowElapsedMs = 20_000L)
        tracker.resetForActivity("a2@222")
        assertEquals(null, tracker.consumePending("a2@222", nowElapsedMs = 20_500L))
        val seq5 = tracker.recordHomeIntent("a2@222", nowElapsedMs = 21_000L)
        assertEquals(5L, seq5)
        assertEquals(null, tracker.consumePending("a1@111", nowElapsedMs = 21_100L))
    }

    @Test
    fun isNightModeUiMode_detectsLightAndNightFlagsAccurately() {
        assertFalse(PerfDiagnostics.isNightModeUiMode(0x00))
        assertFalse(PerfDiagnostics.isNightModeUiMode(0x10)) // UI_MODE_NIGHT_NO
        assertTrue(PerfDiagnostics.isNightModeUiMode(0x20)) // UI_MODE_NIGHT_YES
        assertTrue(PerfDiagnostics.isNightModeUiMode(0x21)) // UI_MODE_TYPE_NORMAL | UI_MODE_NIGHT_YES
        assertFalse(PerfDiagnostics.isNightModeUiMode(0x11)) // UI_MODE_TYPE_NORMAL | UI_MODE_NIGHT_NO
    }
}
