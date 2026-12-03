package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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
    fun isLikelyWebApkPackage_matchesPrefixCaseInsensitively() {
        assertTrue(PerfDiagnostics.isLikelyWebApkPackage("org.chromium.webapk.a1b2c3"))
        assertTrue(PerfDiagnostics.isLikelyWebApkPackage("  ORG.CHROMIUM.WEBAPK.XYZ  "))
        assertFalse(PerfDiagnostics.isLikelyWebApkPackage("com.android.chrome"))
    }

    @Test
    fun rendererRecoveryGuard_allowsOomKillsAndStopsCrashLoops() {
        val guard = RendererRecoveryGuard(maxCrashesInWindow = 2, windowMs = 30_000L)

        // OS memory kills (!didCrash) are always allowed and do not increment crash counter
        assertEquals(RendererRecoveryDecision.ALLOW, guard.recordAndDecide(didCrash = false, nowMs = 1_000L))
        assertEquals(RendererRecoveryDecision.ALLOW, guard.recordAndDecide(didCrash = false, nowMs = 2_000L))
        assertEquals(RendererRecoveryDecision.ALLOW, guard.recordAndDecide(didCrash = false, nowMs = 3_000L))
        assertEquals(0, guard.recentCrashCount(3_000L))

        // First two crashes within window are allowed
        assertEquals(RendererRecoveryDecision.ALLOW, guard.recordAndDecide(didCrash = true, nowMs = 10_000L))
        assertEquals(RendererRecoveryDecision.ALLOW, guard.recordAndDecide(didCrash = true, nowMs = 20_000L))
        // Third crash within 30s window aborts recovery to avoid crash loop
        assertEquals(RendererRecoveryDecision.ABORT_CRASH_LOOP, guard.recordAndDecide(didCrash = true, nowMs = 25_000L))

        // Once the first crash falls outside the 30s window, recovery is allowed again
        assertEquals(RendererRecoveryDecision.ALLOW, guard.recordAndDecide(didCrash = true, nowMs = 45_000L))
    }
}
