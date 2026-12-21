package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperCoreTest {

    @Test
    fun classifyWallpaperKind_usesThreeStatesAndNeverAssumesStaticOnApi30To33OrExceptions() {
        // Explicit WallpaperInfo present -> LIVE across all API levels
        for (api in listOf(24, 27, 30, 33, 34, 36)) {
            assertEquals(
                WallpaperKind.LIVE,
                WallpaperCore.classifyWallpaperKind(
                    apiLevel = api,
                    hasWallpaperInfo = true,
                    infoQueryFailed = false,
                    wallpaperId = -1,
                ),
            )
        }

        // Exception during getWallpaperInfo -> UNKNOWN (never treated as static)
        assertEquals(
            WallpaperKind.UNKNOWN,
            WallpaperCore.classifyWallpaperKind(
                apiLevel = 35,
                hasWallpaperInfo = false,
                infoQueryFailed = true,
                wallpaperId = 42,
            ),
        )

        // API 30-33 without QUERY_ALL_PACKAGES -> null WallpaperInfo must stay UNKNOWN
        for (api in 30..33) {
            assertEquals(
                WallpaperKind.UNKNOWN,
                WallpaperCore.classifyWallpaperKind(
                    apiLevel = api,
                    hasWallpaperInfo = false,
                    infoQueryFailed = false,
                    wallpaperId = 12,
                ),
            )
        }

        // API 24-29 and API 34+ (with WallpaperService <queries>) -> null info + valid wallpaperId > 0 => STATIC
        for (api in listOf(24, 29, 34, 35, 36)) {
            assertEquals(
                WallpaperKind.STATIC,
                WallpaperCore.classifyWallpaperKind(
                    apiLevel = api,
                    hasWallpaperInfo = false,
                    infoQueryFailed = false,
                    wallpaperId = 7,
                ),
            )
            // wallpaperId <= 0 -> UNKNOWN
            assertEquals(
                WallpaperKind.UNKNOWN,
                WallpaperCore.classifyWallpaperKind(
                    apiLevel = api,
                    hasWallpaperInfo = false,
                    infoQueryFailed = false,
                    wallpaperId = -1,
                ),
            )
        }
    }

    @Test
    fun analyzeWallpaperColors_handlesApi24To36AndMixedContrastProtection() {
        // API 24-26 -> UNAVAILABLE
        val pre27 = WallpaperCore.analyzeWallpaperColors(
            apiLevel = 26,
            primaryArgb = 0xFFFFFFFF.toInt(),
            secondaryArgb = null,
            tertiaryArgb = null,
            colorHints = WallpaperCore.HINT_SUPPORTS_DARK_TEXT,
        )
        assertEquals(WallpaperColorSource.UNAVAILABLE, pre27.colorSource)
        assertNull(pre27.supportsDarkText)

        // API 27-30 bright uniform palette -> supportsDarkText = true
        val api28Bright = WallpaperCore.analyzeWallpaperColors(
            apiLevel = 28,
            primaryArgb = 0xFFF2F4F8.toInt(),
            secondaryArgb = 0xFFE5EAF0.toInt(),
            tertiaryArgb = null,
            colorHints = null,
        )
        assertEquals(WallpaperColorSource.PALETTE, api28Bright.colorSource)
        assertEquals(true, api28Bright.supportsDarkText)

        // API 27-30 high-contrast mixed palette (white primary + black secondary) -> minLum < 0.25 protects against black text
        val api29Mixed = WallpaperCore.analyzeWallpaperColors(
            apiLevel = 29,
            primaryArgb = 0xFFFFFFFF.toInt(),
            secondaryArgb = 0xFF000000.toInt(),
            tertiaryArgb = null,
            colorHints = null,
        )
        assertEquals(WallpaperColorSource.PALETTE, api29Mixed.colorSource)
        assertEquals(false, api29Mixed.supportsDarkText)
        assertTrue((api29Mixed.luminanceSpread ?: 0.0) >= 0.99)

        // API 31+ prefers HINT_SUPPORTS_DARK_TEXT
        val api31DarkHint = WallpaperCore.analyzeWallpaperColors(
            apiLevel = 31,
            primaryArgb = 0xFF333333.toInt(),
            secondaryArgb = null,
            tertiaryArgb = null,
            colorHints = WallpaperCore.HINT_SUPPORTS_DARK_TEXT,
        )
        assertEquals(WallpaperColorSource.HINTS, api31DarkHint.colorSource)
        assertEquals(true, api31DarkHint.supportsDarkText)

        val api34NoDarkHint = WallpaperCore.analyzeWallpaperColors(
            apiLevel = 34,
            primaryArgb = 0xFFE0E0E0.toInt(),
            secondaryArgb = null,
            tertiaryArgb = null,
            colorHints = 0,
        )
        assertEquals(WallpaperColorSource.HINTS, api34NoDarkHint.colorSource)
        assertEquals(false, api34NoDarkHint.supportsDarkText)
    }

    @Test
    fun resolveAutoOverlayOpacity_matchesTypeScriptGoldenTable() {
        data class GoldenRow(
            val effectiveTextIsBlack: Boolean,
            val source: WallpaperColorSource,
            val supportsDarkText: Boolean?,
            val primaryLuminance: Double?,
            val luminanceSpread: Double?,
            val expected: Int,
        )

        // Keep strictly identical to src/launcher/wallpaper.test.ts
        val golden = listOf(
            GoldenRow(false, WallpaperColorSource.UNAVAILABLE, null, null, null, 54),
            GoldenRow(true, WallpaperColorSource.UNAVAILABLE, null, null, null, 56),
            GoldenRow(false, WallpaperColorSource.HINTS, false, 0.05, 0.05, 16),
            GoldenRow(false, WallpaperColorSource.HINTS, false, 0.25, 0.10, 28),
            GoldenRow(false, WallpaperColorSource.HINTS, false, 0.55, 0.10, 46),
            GoldenRow(false, WallpaperColorSource.HINTS, true, 0.85, 0.10, 54),
            GoldenRow(false, WallpaperColorSource.PALETTE, false, 0.08, 0.40, 24),
            GoldenRow(false, WallpaperColorSource.PALETTE, true, 0.85, 0.60, 56),
            GoldenRow(true, WallpaperColorSource.HINTS, true, 0.90, 0.05, 18),
            GoldenRow(true, WallpaperColorSource.HINTS, true, 0.60, 0.10, 32),
            GoldenRow(true, WallpaperColorSource.HINTS, false, 0.30, 0.10, 52),
            GoldenRow(true, WallpaperColorSource.HINTS, false, 0.05, 0.10, 58),
            GoldenRow(true, WallpaperColorSource.PALETTE, true, 0.85, 0.50, 26),
            GoldenRow(true, WallpaperColorSource.PALETTE, false, 0.05, 0.50, 62),
        )

        for (row in golden) {
            val actual = WallpaperCore.resolveAutoOverlayOpacity(
                effectiveTextIsBlack = row.effectiveTextIsBlack,
                metrics = WallpaperColorMetrics(
                    colorSource = row.source,
                    supportsDarkText = row.supportsDarkText,
                    primaryLuminance = row.primaryLuminance,
                    luminanceSpread = row.luminanceSpread,
                ),
            )
            assertEquals("Mismatch for $row", row.expected, actual)
        }
    }

    @Test
    fun fallbackAutoOverlay_meetsWcagAaContrastOnWorstCasePureWhiteAndPureBlackWallpapers() {
        val whiteOnWhiteContrast = WallpaperCore.computeWallpaperTextContrast(
            effectiveTextIsBlack = false,
            overlayOpacityPercent = WallpaperCore.UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY,
            wallpaperBgArgb = 0xFFFFFFFF.toInt(),
        )
        assertTrue("Expected >= 4.5, got $whiteOnWhiteContrast", whiteOnWhiteContrast >= 4.5)

        val blackOnBlackContrast = WallpaperCore.computeWallpaperTextContrast(
            effectiveTextIsBlack = true,
            overlayOpacityPercent = WallpaperCore.UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY,
            wallpaperBgArgb = 0xFF000000.toInt(),
        )
        assertTrue("Expected >= 4.5, got $blackOnBlackContrast", blackOnBlackContrast >= 4.5)
    }

    @Test
    fun resolveBootWallpaperUi_matchesWebProvisionalBootPaletteBeforeFirstColorFetch() {
        val autoPref = NativeBackgroundPreference(
            mode = HomeBackgroundMode.WALLPAPER,
            wallpaperTextColor = WallpaperTextColorMode.AUTO,
            wallpaperOverlayMode = WallpaperOverlayMode.AUTO,
            wallpaperOverlayOpacity = 30,
        )
        val autoBoot = WallpaperCore.resolveBootWallpaperUi(autoPref)
        assertFalse(autoBoot.effectiveTextIsBlack)
        assertEquals(54, autoBoot.overlayOpacityPercent)
        assertFalse(autoBoot.lightStatusBarIcons)
        assertFalse(autoBoot.lightNavigationBarIcons)
        assertTrue(autoBoot.enforceNavigationBarContrast)

        val blackManualOpaque = NativeBackgroundPreference(
            mode = HomeBackgroundMode.WALLPAPER,
            wallpaperTextColor = WallpaperTextColorMode.BLACK,
            wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
            wallpaperOverlayOpacity = 90,
        )
        val blackBoot = WallpaperCore.resolveBootWallpaperUi(blackManualOpaque)
        assertTrue(blackBoot.effectiveTextIsBlack)
        assertEquals(90, blackBoot.overlayOpacityPercent)
        assertTrue(blackBoot.lightStatusBarIcons)
        assertTrue(blackBoot.lightNavigationBarIcons)
        assertFalse(blackBoot.enforceNavigationBarContrast)
    }

    @Test
    fun resolveWallpaperPickerDecision_followsPermissionAndIntentResolutionOrder() {
        assertEquals(
            WallpaperPickerDecision.DISALLOWED,
            WallpaperCore.resolveWallpaperPickerDecision(
                setWallpaperAllowed = false,
                hasStandardPicker = true,
                hasLiveChooser = true,
            ),
        )
        assertEquals(
            WallpaperPickerDecision.LAUNCH_STANDARD,
            WallpaperCore.resolveWallpaperPickerDecision(
                setWallpaperAllowed = true,
                hasStandardPicker = true,
                hasLiveChooser = true,
            ),
        )
        assertEquals(
            WallpaperPickerDecision.LAUNCH_LIVE_CHOOSER,
            WallpaperCore.resolveWallpaperPickerDecision(
                setWallpaperAllowed = true,
                hasStandardPicker = false,
                hasLiveChooser = true,
            ),
        )
        assertEquals(
            WallpaperPickerDecision.UNAVAILABLE,
            WallpaperCore.resolveWallpaperPickerDecision(
                setWallpaperAllowed = true,
                hasStandardPicker = false,
                hasLiveChooser = false,
            ),
        )
    }

    @Test
    fun wallpaperMonitorCoordinator_guardsEpochsAcrossStopWebViewDetachAndDispose() {
        val coord = WallpaperMonitorCoordinator()
        val rawSnapshot = WallpaperStateSnapshot(
            supported = true,
            unavailableReason = null,
            wallpaperKind = WallpaperKind.STATIC,
            canOpenWallpaperPicker = true,
            setWallpaperAllowed = true,
            touchEventsControlSupported = true,
            colorSource = WallpaperColorSource.HINTS,
            supportsDarkText = true,
            primaryLuminance = 0.8,
            luminanceSpread = 0.1,
        )

        // Requires BOTH foreground and monitoringDesired to register OS listener
        assertEquals(WallpaperListenerTransition.NONE, coord.onActivityStart())
        assertFalse(coord.isListenerRegistered())
        assertEquals(WallpaperListenerTransition.REGISTER, coord.setMonitoringDesired(true))
        assertTrue(coord.isListenerRegistered())

        val epoch1 = coord.currentMonitorEpoch()
        val listenerToken1 = coord.beginListenerFetch()
        assertNotNull(listenerToken1)

        // Activity stops while listener fetch is in flight -> unregisters and invalidates delayed callback
        assertEquals(WallpaperListenerTransition.UNREGISTER, coord.onActivityStop())
        assertFalse(coord.isListenerRegistered())
        assertFalse(coord.isListenerEpochActive(epoch1))
        assertNull(coord.acceptFetchResult(listenerToken1!!, rawSnapshot))

        // Activity restarts -> re-registers on new epoch
        assertEquals(WallpaperListenerTransition.REGISTER, coord.onActivityStart())
        val listenerToken2 = coord.beginListenerFetch()!!
        val published2 = coord.acceptFetchResult(listenerToken2, rawSnapshot)
        assertNotNull(published2)
        assertEquals(1L, published2!!.seq)

        // Out-of-order explicit fetches: older fetch completing after newer fetch is rejected
        val older = coord.beginExplicitFetch()!!
        val newer = coord.beginExplicitFetch()!!
        val publishedNewer = coord.acceptFetchResult(newer, rawSnapshot.copy(supportsDarkText = false))
        assertNotNull(publishedNewer)
        assertEquals(2L, publishedNewer!!.seq)
        assertNull(coord.acceptFetchResult(older, rawSnapshot))

        // WebView detached (renderer recovery) invalidates in-flight explicit fetch AND unregisters listener
        val beforeDetach = coord.beginExplicitFetch()!!
        assertEquals(WallpaperListenerTransition.UNREGISTER, coord.onWebViewDetached())
        assertFalse(coord.isMonitoringDesired())
        assertNull(coord.acceptFetchResult(beforeDetach, rawSnapshot))

        // Dispose blocks all future fetches and transitions
        assertEquals(WallpaperListenerTransition.NONE, coord.dispose())
        assertNull(coord.beginExplicitFetch())
        assertNull(coord.beginListenerFetch())
        assertEquals(WallpaperListenerTransition.NONE, coord.setMonitoringDesired(true))

        // Meaningful change ignores seq-only differences
        assertFalse(WallpaperCore.hasMeaningfulChange(published2, published2.copy(seq = 99L)))
        assertTrue(WallpaperCore.hasMeaningfulChange(published2, published2.copy(supportsDarkText = false)))
    }

    @Test
    fun wallpaperRuntimeFailureState_keepsWindowErrorAcrossNormalReadsAndWallpaperChangedUntilExplicitRetry() {
        val state = WallpaperRuntimeFailureState()
        val supportedSnap = WallpaperStateSnapshot(
            supported = true,
            unavailableReason = null,
            wallpaperKind = WallpaperKind.STATIC,
            canOpenWallpaperPicker = true,
            setWallpaperAllowed = true,
            touchEventsControlSupported = true,
            colorSource = WallpaperColorSource.HINTS,
            supportsDarkText = false,
            primaryLuminance = 0.14,
            luminanceSpread = 0.06,
            seq = 1L,
        )
        val runtimeFallbackSnap = supportedSnap.copy(
            supported = false,
            unavailableReason = WallpaperUnavailableReason.WINDOW_ERROR,
            colorSource = WallpaperColorSource.UNAVAILABLE,
            supportsDarkText = null,
            primaryLuminance = null,
            luminanceSpread = null,
            seq = 2L,
        )

        // Initially healthy
        assertFalse(state.isWindowFailed())
        assertTrue(state.canAttemptWallpaperWindow())
        assertEquals(supportedSnap, state.reconcileNormalReadSnapshot(supportedSnap))
        assertEquals(true, state.bootSupported())

        // Real window_error occurs during wallpaper window apply
        state.onWindowError(WallpaperUnavailableReason.WINDOW_ERROR)
        assertTrue(state.isWindowFailed())
        assertFalse(state.canAttemptWallpaperWindow())
        assertFalse(state.effectiveWallpaperSupported())
        assertEquals(WallpaperUnavailableReason.WINDOW_ERROR, state.effectiveUnavailableReason())

        // Initial runtime fallback notification passes through once for failureGen=1
        val dispatchedFallback = state.reconcileListenerSnapshot(runtimeFallbackSnap)
        assertNotNull(dispatchedFallback)
        assertFalse(dispatchedFallback!!.supported)
        assertEquals(WallpaperUnavailableReason.WINDOW_ERROR, dispatchedFallback.unavailableReason)

        // Subsequent OS wallpaperChanged (even with supported=true) MUST NOT clear failure flag or dispatch supported=true
        assertNull(state.reconcileListenerSnapshot(supportedSnap.copy(seq = 3L)))
        assertTrue(state.isWindowFailed())
        assertFalse(state.canAttemptWallpaperWindow())
        assertEquals(false, state.bootSupported())

        // Normal getWallpaperState / refresh MUST NOT clear failure flag and MUST stay masked as WINDOW_ERROR
        val normalRead = state.reconcileNormalReadSnapshot(supportedSnap.copy(seq = 4L))
        assertFalse(normalRead.supported)
        assertEquals(WallpaperUnavailableReason.WINDOW_ERROR, normalRead.unavailableReason)
        assertTrue(state.isWindowFailed())
        assertFalse(state.canAttemptWallpaperWindow())

        // Explicit manual retry WITHOUT Activity restart (onActivityStart NOT called) clears failure and recovers
        val retryGen1 = state.currentFailureGen()
        val retryRecovered = state.completeExplicitRetry(retryGen1, supportedSnap.copy(seq = 5L))
        assertTrue(retryRecovered.supported)
        assertNull(retryRecovered.unavailableReason)
        assertFalse(state.isWindowFailed())
        assertTrue(state.canAttemptWallpaperWindow())
        assertTrue(state.effectiveWallpaperSupported())
        assertNull(state.effectiveUnavailableReason())
        assertEquals(true, state.bootSupported())

        // Subsequent normal OS wallpaperChanged works normally again after recovery
        val postRecoveryChange = state.reconcileListenerSnapshot(supportedSnap.copy(supportsDarkText = true, seq = 6L))
        assertNotNull(postRecoveryChange)
        assertTrue(postRecoveryChange!!.supported)
        assertEquals(true, postRecoveryChange.supportsDarkText)

        // If retry's window re-apply fails AGAIN, state cleanly returns to window_error and notifies once for failureGen=2
        state.onWindowError(WallpaperUnavailableReason.WINDOW_ERROR)
        assertTrue(state.isWindowFailed())
        assertFalse(state.canAttemptWallpaperWindow())
        val secondFallback = state.reconcileListenerSnapshot(runtimeFallbackSnap.copy(seq = 7L))
        assertNotNull(secondFallback)
        assertEquals(WallpaperUnavailableReason.WINDOW_ERROR, secondFallback!!.unavailableReason)
        assertNull(state.reconcileListenerSnapshot(supportedSnap.copy(seq = 8L)))
    }

    @Test
    fun wallpaperRuntimeFailureState_guardsConcurrentWindowErrorDuringRetryAndSupportsUnsupportedAndActivityStart() {
        val state = WallpaperRuntimeFailureState()
        val supportedSnap = WallpaperStateSnapshot(
            supported = true,
            unavailableReason = null,
            wallpaperKind = WallpaperKind.LIVE,
            canOpenWallpaperPicker = true,
            setWallpaperAllowed = true,
            touchEventsControlSupported = true,
            colorSource = WallpaperColorSource.HINTS,
            supportsDarkText = false,
            primaryLuminance = 0.2,
            luminanceSpread = 0.1,
            seq = 1L,
        )

        // (1) Concurrent new window_error while an explicit retry probe is in flight MUST NOT be overwritten
        state.onWindowError(WallpaperUnavailableReason.WINDOW_ERROR)
        val startedRetryGen = state.currentFailureGen()
        state.onWindowError(WallpaperUnavailableReason.WINDOW_ERROR)
        val staleRetryResult = state.completeExplicitRetry(startedRetryGen, supportedSnap.copy(seq = 2L))
        assertFalse(staleRetryResult.supported)
        assertEquals(WallpaperUnavailableReason.WINDOW_ERROR, staleRetryResult.unavailableReason)
        assertTrue(state.isWindowFailed())
        assertFalse(state.canAttemptWallpaperWindow())

        // (2) Explicit retry when OS now reports SERVICE_UNAVAILABLE clears windowFailed and records actual reason
        val latestGen = state.currentFailureGen()
        val unsupportedSnap = supportedSnap.copy(
            supported = false,
            unavailableReason = WallpaperUnavailableReason.SERVICE_UNAVAILABLE,
            seq = 3L,
        )
        val retryUnsupported = state.completeExplicitRetry(latestGen, unsupportedSnap)
        assertFalse(retryUnsupported.supported)
        assertEquals(WallpaperUnavailableReason.SERVICE_UNAVAILABLE, retryUnsupported.unavailableReason)
        assertFalse(state.isWindowFailed())
        assertFalse(state.canAttemptWallpaperWindow())
        assertEquals(WallpaperUnavailableReason.SERVICE_UNAVAILABLE, state.effectiveUnavailableReason())

        // (3) onActivityStart resets window_error once on foreground return (existing behavior preserved)
        state.onWindowError(WallpaperUnavailableReason.WINDOW_ERROR)
        assertTrue(state.isWindowFailed())
        assertTrue(state.onActivityStart())
        assertFalse(state.isWindowFailed())
        assertNull(state.bootSupported())
        assertTrue(state.shouldRunSyncSupportProbe())
        assertFalse(state.onActivityStart())
    }
}

