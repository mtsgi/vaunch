package com.mtsgi.vaunch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemUiCoreTest {
    @Test
    fun resolveAppearance_handlesApi24To36BarColorsContrastAndCutoutModes() {
        // API 24-25 Light: OS forces white nav icons -> protective dark scrim required
        val api24Light = SystemUiCore.resolveAppearance(24, SystemUiAppearanceSpec(isDark = false))
        assertEquals(SystemUiCore.LIGHT_BACKGROUND_COLOR, api24Light.decorBackgroundColor)
        assertEquals(SystemUiCore.LIGHT_BACKGROUND_COLOR, api24Light.webViewBackgroundColor)
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, api24Light.statusBarColor)
        assertEquals(SystemUiCore.API24_LIGHT_NAV_SCRIM_COLOR, api24Light.navigationBarColor)
        assertTrue(api24Light.shouldApplyLegacyBarColors)
        assertTrue(api24Light.lightStatusBarIcons)
        assertFalse(api24Light.lightNavigationBarIcons)
        assertEquals(DisplayCutoutPolicy.NONE, api24Light.cutoutPolicy)

        // API 24-25 Dark: dark bg already provides high contrast for white nav icons
        val api25Dark = SystemUiCore.resolveAppearance(25, SystemUiAppearanceSpec(isDark = true))
        assertEquals(SystemUiCore.DARK_BACKGROUND_COLOR, api25Dark.decorBackgroundColor)
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, api25Dark.navigationBarColor)
        assertFalse(api25Dark.lightStatusBarIcons)
        assertFalse(api25Dark.lightNavigationBarIcons)

        // API 26-27: light navigation bar icons supported -> transparent nav bar
        val api26Light = SystemUiCore.resolveAppearance(26, SystemUiAppearanceSpec(isDark = false))
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, api26Light.navigationBarColor)
        assertTrue(api26Light.lightStatusBarIcons)
        assertTrue(api26Light.lightNavigationBarIcons)
        assertEquals(DisplayCutoutPolicy.NONE, api26Light.cutoutPolicy)

        // API 28-29: shortEdges cutout, contrast scrim disabled on solid background
        val api28Light = SystemUiCore.resolveAppearance(28, SystemUiAppearanceSpec(isDark = false))
        assertEquals(DisplayCutoutPolicy.SHORT_EDGES, api28Light.cutoutPolicy)
        val api29Dark = SystemUiCore.resolveAppearance(29, SystemUiAppearanceSpec(isDark = true))
        assertEquals(DisplayCutoutPolicy.SHORT_EDGES, api29Dark.cutoutPolicy)
        assertFalse(api29Dark.enforceStatusBarContrast)
        assertFalse(api29Dark.enforceNavigationBarContrast)
        assertTrue(api29Dark.shouldApplyLegacyBarColors)

        // API 30-34: ALWAYS cutout mode, still applies legacy bar colors
        val api34Light = SystemUiCore.resolveAppearance(34, SystemUiAppearanceSpec(isDark = false))
        assertEquals(DisplayCutoutPolicy.ALWAYS, api34Light.cutoutPolicy)
        assertTrue(api34Light.shouldApplyLegacyBarColors)

        // API 35-36: skips deprecated bar color setters, keeps nav contrast configurable
        val api35Dark = SystemUiCore.resolveAppearance(35, SystemUiAppearanceSpec(isDark = true))
        val api36Light = SystemUiCore.resolveAppearance(36, SystemUiAppearanceSpec(isDark = false))
        assertFalse(api35Dark.shouldApplyLegacyBarColors)
        assertFalse(api36Light.shouldApplyLegacyBarColors)
        assertEquals(DisplayCutoutPolicy.ALWAYS, api36Light.cutoutPolicy)
        assertFalse(api36Light.enforceNavigationBarContrast)
        assertTrue(api36Light.lightStatusBarIcons)
        assertTrue(api36Light.lightNavigationBarIcons)
    }

    @Test
    fun resolveAppearance_supportsFutureThemeAndWallpaperOverrides() {
        val wallpaperApi36 = SystemUiCore.resolveAppearance(
            apiLevel = 36,
            spec = SystemUiAppearanceSpec(
                isDark = false,
                surfaceMode = SystemUiSurfaceMode.WALLPAPER,
                lightStatusBarIconsOverride = false,
                lightNavigationBarIconsOverride = true,
            ),
        )
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, wallpaperApi36.decorBackgroundColor)
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, wallpaperApi36.webViewBackgroundColor)
        assertFalse(wallpaperApi36.lightStatusBarIcons)
        assertTrue(wallpaperApi36.lightNavigationBarIcons)
        assertTrue(wallpaperApi36.enforceNavigationBarContrast)

        val wallpaperApi24 = SystemUiCore.resolveAppearance(
            apiLevel = 24,
            spec = SystemUiAppearanceSpec(
                isDark = true,
                surfaceMode = SystemUiSurfaceMode.WALLPAPER,
            ),
        )
        assertEquals(SystemUiCore.API24_LIGHT_NAV_SCRIM_COLOR, wallpaperApi24.navigationBarColor)
    }

    @Test
    fun contrastRatios_meetWcagAaForLightScrim025DarkScrimAndApi24NavProtection() {
        // Light mode + ActionSheet scrim (0.25 over #F8F9FA -> #BEBFC1)
        val lightScrimmed = SystemUiCore.compositeOver(
            SystemUiCore.LIGHT_SHEET_SCRIM_COLOR,
            SystemUiCore.LIGHT_BACKGROUND_COLOR,
        )
        assertEquals(0xFFBEBFC1.toInt(), lightScrimmed)
        // AOSP 60% dark icon & Pixel 70% dark icon both pass WCAG AA (>= 4.5:1)
        assertTrue(SystemUiCore.contrastRatio(0x99000000.toInt(), lightScrimmed) >= 4.5)
        assertTrue(SystemUiCore.contrastRatio(0xB3000000.toInt(), lightScrimmed) >= 6.0)

        // Dark mode base & ActionSheet scrim (0.56 over #0F1115)
        val darkScrimmed = SystemUiCore.compositeOver(
            SystemUiCore.DARK_SHEET_SCRIM_COLOR,
            SystemUiCore.DARK_BACKGROUND_COLOR,
        )
        assertTrue(SystemUiCore.contrastRatio(0xB3FFFFFF.toInt(), SystemUiCore.DARK_BACKGROUND_COLOR) >= 9.0)
        assertTrue(SystemUiCore.contrastRatio(0xB3FFFFFF.toInt(), darkScrimmed) >= 9.0)

        // API 24-25 Light navigation bar protection scrim (#B30F1115 over #F8F9FA -> #545659)
        val api24NavBg = SystemUiCore.compositeOver(
            SystemUiCore.API24_LIGHT_NAV_SCRIM_COLOR,
            SystemUiCore.LIGHT_BACKGROUND_COLOR,
        )
        assertEquals(0xFF545659.toInt(), api24NavBg)
        assertTrue(SystemUiCore.contrastRatio(0xB3FFFFFF.toInt(), api24NavBg) >= 4.5)
        assertTrue(SystemUiCore.contrastRatio(0xFFFFFFFF.toInt(), api24NavBg) >= 7.0)
    }

    @Test
    fun computeWebViewInsetsPlan_preventsDoubleImeAndSafeAreaAcrossOsResizeFloatingAndClose() {
        val density = 2.625f // Pixel 6a (420dpi)
        val bars = RawInsetsPx(left = 0, top = 112, right = 0, bottom = 126)
        val gestures = RawInsetsPx(left = 84, top = 112, right = 84, bottom = 126)

        // 1. IME closed: full safe area & dynamic OS edge gestures preserved
        val closed = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = gestures,
            density = density,
        )
        assertEquals(0, closed.contentBottomPaddingPx)
        assertEquals(bars, closed.effectiveSafeAreaPx)
        assertEquals(42.67, closed.safeAreaCss.top, 0.001) // 112 / 2.625 = 42.666... (no int truncation!)
        assertEquals(48.0, closed.safeAreaCss.bottom, 0.001)
        assertEquals(32.0, closed.gestureExclusionCss.left, 0.001)
        assertFalse(closed.imeDocked)
        assertFalse(closed.shouldClearChildImeInsets)

        // 2. Docked IME on Edge-to-Edge (osAlreadyShrunk = 0): pad content by IME height, safe bottom becomes 0
        val docked = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx(bottom = 840),
            imeVisible = true,
            systemGesturesPx = gestures,
            density = density,
        )
        assertEquals(840, docked.contentBottomPaddingPx)
        assertEquals(0, docked.effectiveSafeAreaPx.bottom)
        assertEquals(0.0, docked.safeAreaCss.bottom, 0.001)
        assertEquals(320.0, docked.imeBottomCss, 0.001)
        assertTrue(docked.imeDocked)
        assertTrue(docked.shouldClearChildImeInsets)

        // 3. API 24-29 / OEM already resized contentRoot by full IME height (840px) -> ZERO additional padding
        val oemFullResize = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx(bottom = 840),
            imeVisible = true,
            systemGesturesPx = gestures,
            density = density,
            osAlreadyShrunkPx = RawInsetsPx(bottom = 840),
        )
        assertEquals(0, oemFullResize.contentBottomPaddingPx)
        assertEquals(0, oemFullResize.effectiveSafeAreaPx.bottom)
        assertTrue(oemFullResize.imeDocked)
        assertTrue(oemFullResize.shouldClearChildImeInsets)

        // 4. API 24-29 / OEM partially shrunk contentRoot by nav bar (126px) -> pad only remaining 714px
        val oemPartialResize = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx(bottom = 840),
            imeVisible = true,
            systemGesturesPx = gestures,
            density = density,
            osAlreadyShrunkPx = RawInsetsPx(bottom = 126),
        )
        assertEquals(714, oemPartialResize.contentBottomPaddingPx)
        assertEquals(0, oemPartialResize.effectiveSafeAreaPx.bottom)

        // 5. Floating IME (imeVisible=true, ime.bottom=0): zero IME padding, bottom nav bar safe area kept
        val floating = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx.ZERO,
            imeVisible = true,
            systemGesturesPx = gestures,
            density = density,
        )
        assertEquals(0, floating.contentBottomPaddingPx)
        assertEquals(126, floating.effectiveSafeAreaPx.bottom)
        assertEquals(48.0, floating.safeAreaCss.bottom, 0.001)
        assertFalse(floating.imeDocked)
        assertFalse(floating.shouldClearChildImeInsets)

        // 6. Non-edge-to-edge OEM already padded status + nav bars -> zero duplicate CSS safe area
        val oemNonEdge = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = gestures,
            density = density,
            osAlreadyShrunkPx = RawInsetsPx(top = 112, bottom = 126),
        )
        assertEquals(0, oemNonEdge.effectiveSafeAreaPx.top)
        assertEquals(0, oemNonEdge.effectiveSafeAreaPx.bottom)
        assertEquals(32.0, oemNonEdge.gestureExclusionCss.left, 0.001)
    }

    @Test
    fun computeFallbackPaddingPx_appliesBarsCutoutAndImeOnceWithoutDuplicatingOsShrink() {
        val pad = SystemUiCore.computeFallbackPaddingPx(
            baseHorizontalPx = 40,
            baseVerticalPx = 48,
            systemBarsAndCutoutPx = RawInsetsPx(left = 96, top = 80, right = 120, bottom = 60),
            imePx = RawInsetsPx(bottom = 500),
            imeVisible = true,
            osAlreadyShrunkPx = RawInsetsPx(top = 80, bottom = 100),
        )
        assertEquals(136, pad.left)
        assertEquals(48, pad.top) // top 80 already absorbed by OS
        assertEquals(160, pad.right)
        assertEquals(448, pad.bottom) // 48 + (max(60, 500) - 100)
    }

    @Test
    fun buildWebViewInsetsScript_formatsSafeCssAndHandlesInvalidDensity() {
        val plan = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = RawInsetsPx(left = 48, top = 77, right = 0, bottom = 36),
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = RawInsetsPx(left = 60, top = 77, right = 60, bottom = 48),
            density = 0f, // invalid density safely falls back to 1.0
        )
        val script = SystemUiCore.buildWebViewInsetsScript(plan)
        assertTrue(script.contains("--vaunch-safe-top\",\"77px\""))
        assertTrue(script.contains("--vaunch-gesture-left\",\"60px\""))
        assertTrue(script.contains("vaunch:insets"))
        assertTrue(script.contains("\"no_dom\""))
        assertTrue(script.contains("\"applied\""))
        assertFalse(script.contains("NaN"))
        assertFalse(script.contains("Infinity"))
        assertTrue(SystemUiCore.isEvaluateResultApplied("\"applied\""))
        assertFalse(SystemUiCore.isEvaluateResultApplied("\"no_dom\""))
        assertFalse(SystemUiCore.isEvaluateResultApplied(null))
    }

    @Test
    fun insetsInjectionCoordinator_reinjectsIdenticalPlanOnNewPageAndNewWebViewAndDropsStaleCallbacks() {
        val coordinator = InsetsInjectionCoordinator(retryDelaysMs = listOf(32L, 80L))
        val planA = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = RawInsetsPx(top = 90, bottom = 60),
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = RawInsetsPx(left = 60, top = 90, right = 60, bottom = 60),
            density = 3f,
        )
        val planB = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = RawInsetsPx(top = 90, bottom = 60),
            imePx = RawInsetsPx(bottom = 900),
            imeVisible = true,
            systemGesturesPx = RawInsetsPx(left = 60, top = 90, right = 60, bottom = 60),
            density = 3f,
        )

        // Initial attach before insets arrive
        assertNull(coordinator.onWebViewAttached())
        val firstAttempt = coordinator.onInsetsUpdated(planA)
        assertNotNull(firstAttempt)
        assertEquals(InsetsInjectionFollowUp.None, coordinator.onInjectionResult(firstAttempt!!, applied = true))

        // Same plan on same page/WebView is deduplicated
        assertNull(coordinator.onInsetsUpdated(planA))

        // Navigation / reload starts -> pageGen increments, identical planA MUST be injected on commitVisible
        coordinator.onPageStarted()
        assertNull(coordinator.onInsetsUpdated(planA)) // held during LOADING
        val page2Attempt = coordinator.onPageCommitVisible()
        assertNotNull(page2Attempt)
        assertEquals(planA, page2Attempt!!.plan)
        assertTrue(page2Attempt.pageGen > firstAttempt.pageGen)

        // Late callback from page 1 must be ignored and must not confirm page 2
        assertEquals(InsetsInjectionFollowUp.None, coordinator.onInjectionResult(firstAttempt, applied = true))

        // Page 2 DOM not ready yet ("no_dom") -> schedules bounded retry rather than confirming
        val retry1 = coordinator.onInjectionResult(page2Attempt, applied = false)
        assertTrue(retry1 is InsetsInjectionFollowUp.ScheduleRetry)
        val scheduled = (retry1 as InsetsInjectionFollowUp.ScheduleRetry).attempt
        assertEquals(32L, retry1.delayMs)

        // Retry fires and succeeds
        val dueAttempt = coordinator.onScheduledRetryDue(scheduled)
        assertNotNull(dueAttempt)
        assertEquals(InsetsInjectionFollowUp.None, coordinator.onInjectionResult(dueAttempt!!, applied = true))
        // Now onPageLoaded sees page 2 already confirmed for planA -> no redundant injection
        assertNull(coordinator.onPageLoaded())

        // Newer planB arrives while planB injection is replaced? Test in-flight superseding:
        // First trigger a planB attempt, then update to planA before callback returns
        val inFlightPlanB = coordinator.onInsetsUpdated(planB)
        assertNotNull(inFlightPlanB)
        // Update to planA while planB is in flight -> immediately injects planA
        val immediatePlanA = coordinator.onInsetsUpdated(planA)
        assertNotNull(immediatePlanA)
        // Older planB callback completes late with applied=true -> latest is planA, must not corrupt confirmation
        val stalePlanBFollowUp = coordinator.onInjectionResult(inFlightPlanB!!, applied = true)
        assertEquals(InsetsInjectionFollowUp.None, stalePlanBFollowUp)
        // Latest planA completes
        assertEquals(InsetsInjectionFollowUp.None, coordinator.onInjectionResult(immediatePlanA!!, applied = true))

        // WebView renderer crash recovery: detach & attach new WebView -> identical planA MUST be injected again
        coordinator.onWebViewDetached()
        val recoveredAttempt = coordinator.onWebViewAttached()
        assertNotNull(recoveredAttempt)
        assertEquals(planA, recoveredAttempt!!.plan)
        assertTrue(recoveredAttempt.webViewGen > immediatePlanA.webViewGen)

        // Late callback from dead WebView must be discarded
        assertEquals(InsetsInjectionFollowUp.None, coordinator.onInjectionResult(immediatePlanA, applied = false))
    }

    @Test
    fun osWindowShrinkTracker_detectsSimultaneousDecorAndContentShrinkAndResetsOnConfigChange() {
        val tracker = OsWindowShrinkTracker()
        val portraitKey = WindowShrinkBaselineKey(
            decorWidthPx = 1080,
            screenWidthDp = 411,
            screenHeightDp = 914,
            orientation = 1,
            densityDpi = 420,
            isInMultiWindowMode = false,
        )

        // 1. IME closed establishes unshrunk baseline (1080x2400)
        assertEquals(
            RawInsetsPx.ZERO,
            tracker.measure(
                WindowShrinkMeasurementInput(
                    decorWidthPx = 1080,
                    decorHeightPx = 2400,
                    contentLeftInWindowPx = 0,
                    contentTopInWindowPx = 0,
                    contentWidthPx = 1080,
                    contentHeightPx = 2400,
                    imeVisible = false,
                    baselineKey = portraitKey,
                ),
            ),
        )

        // 2. Layout fires 1 frame before imeVisible=true arrives: baseline MUST NOT shrink to 1560
        assertEquals(
            RawInsetsPx.ZERO,
            tracker.measure(
                WindowShrinkMeasurementInput(
                    decorWidthPx = 1080,
                    decorHeightPx = 1560,
                    contentLeftInWindowPx = 0,
                    contentTopInWindowPx = 0,
                    contentWidthPx = 1080,
                    contentHeightPx = 1560,
                    imeVisible = false,
                    baselineKey = portraitKey,
                ),
            ),
        )

        // 3. API 24-29 simultaneous DecorView + contentRoot shrink (both 1560px) while IME is visible
        val simultaneousShrink = tracker.measure(
            WindowShrinkMeasurementInput(
                decorWidthPx = 1080,
                decorHeightPx = 1560,
                contentLeftInWindowPx = 0,
                contentTopInWindowPx = 0,
                contentWidthPx = 1080,
                contentHeightPx = 1560,
                imeVisible = true,
                baselineKey = portraitKey,
            ),
        )
        assertEquals(RawInsetsPx(bottom = 840), simultaneousShrink)

        // 4. Combined DecorView shrink (500px) + contentRoot inner shrink (340px) = 840px total
        val combinedShrink = tracker.measure(
            WindowShrinkMeasurementInput(
                decorWidthPx = 1080,
                decorHeightPx = 1900,
                contentLeftInWindowPx = 0,
                contentTopInWindowPx = 0,
                contentWidthPx = 1080,
                contentHeightPx = 1560,
                imeVisible = true,
                baselineKey = portraitKey,
            ),
        )
        assertEquals(RawInsetsPx(bottom = 840), combinedShrink)

        // 5. Config change (landscape / fold / split-screen) resets old baseline -> no false shrink
        val landscapeKey = WindowShrinkBaselineKey(
            decorWidthPx = 2400,
            screenWidthDp = 914,
            screenHeightDp = 411,
            orientation = 2,
            densityDpi = 420,
            isInMultiWindowMode = false,
        )
        assertEquals(
            RawInsetsPx.ZERO,
            tracker.measure(
                WindowShrinkMeasurementInput(
                    decorWidthPx = 2400,
                    decorHeightPx = 1080,
                    contentLeftInWindowPx = 0,
                    contentTopInWindowPx = 0,
                    contentWidthPx = 2400,
                    contentHeightPx = 1080,
                    imeVisible = true,
                    baselineKey = landscapeKey,
                ),
            ),
        )

        // 6. API 30+ WindowMetrics bounds accurately separate top vs bottom DecorView frame shrink
        val api30Tracker = OsWindowShrinkTracker()
        val api30Shrink = api30Tracker.measure(
            WindowShrinkMeasurementInput(
                decorWidthPx = 1080,
                decorHeightPx = 1448,
                contentLeftInWindowPx = 0,
                contentTopInWindowPx = 0,
                contentWidthPx = 1080,
                contentHeightPx = 1448,
                imeVisible = true,
                baselineKey = portraitKey,
                decorScreenRectPx = WindowRectPx(0, 112, 1080, 1560),
                windowBoundsRectPx = WindowRectPx(0, 0, 1080, 2400),
            ),
        )
        assertEquals(RawInsetsPx(top = 112, bottom = 840), api30Shrink)

        // 7. Geometrically inconsistent windowBounds (decor outside bounds) are safely ignored
        assertEquals(
            RawInsetsPx.ZERO,
            api30Tracker.measure(
                WindowShrinkMeasurementInput(
                    decorWidthPx = 1080,
                    decorHeightPx = 2400,
                    contentLeftInWindowPx = 0,
                    contentTopInWindowPx = 0,
                    contentWidthPx = 1080,
                    contentHeightPx = 2400,
                    imeVisible = false,
                    baselineKey = portraitKey,
                    decorScreenRectPx = WindowRectPx(0, 0, 1080, 2400),
                    windowBoundsRectPx = WindowRectPx(0, 0, 1080, 2000),
                ),
            ),
        )
    }

    @Test
    fun computeWebViewInsetsPlan_keepsNativePaddingCssAndChildInsetsConsumeAlignedAcrossRecomputes() {
        val bars = RawInsetsPx(left = 0, top = 112, right = 0, bottom = 126)
        val gestures = RawInsetsPx(left = 84, top = 112, right = 84, bottom = 126)

        // Pass 1 (before OS layout shrink): Native pads 840px and consumes 840px for child WebView
        val beforeLayout = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx(bottom = 840),
            imeVisible = true,
            systemGesturesPx = gestures,
            density = 2.625f,
            osAlreadyShrunkPx = RawInsetsPx.ZERO,
        )
        assertEquals(840, beforeLayout.contentBottomPaddingPx)
        assertEquals(RawInsetsPx(bottom = 840), beforeLayout.childInsetsConsumePx)
        assertEquals(0, beforeLayout.effectiveSafeAreaPx.bottom)
        assertTrue(beforeLayout.shouldClearChildImeInsets)

        // Pass 2 (recompute after OS simultaneously shrunk DecorView+contentRoot by 840px):
        // Native padding drops to 0, while childInsetsConsumePx still consumes 840px so WebView env()/ime stay aligned
        val afterSimultaneousShrink = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx(bottom = 840),
            imeVisible = true,
            systemGesturesPx = gestures,
            density = 2.625f,
            osAlreadyShrunkPx = RawInsetsPx(bottom = 840),
        )
        assertEquals(0, afterSimultaneousShrink.contentBottomPaddingPx)
        assertEquals(RawInsetsPx(bottom = 840), afterSimultaneousShrink.childInsetsConsumePx)
        assertEquals(0, afterSimultaneousShrink.effectiveSafeAreaPx.bottom)
        assertTrue(afterSimultaneousShrink.shouldClearChildImeInsets)

        // Non-edge-to-edge OEM shrunk top+bottom bars with IME closed -> childInsetsConsumePx mirrors OS shrink
        val oemBarsShrunk = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = bars,
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = gestures,
            density = 2.625f,
            osAlreadyShrunkPx = RawInsetsPx(top = 112, bottom = 126),
        )
        assertEquals(0, oemBarsShrunk.contentBottomPaddingPx)
        assertEquals(RawInsetsPx.ZERO, oemBarsShrunk.effectiveSafeAreaPx)
        assertEquals(RawInsetsPx(top = 112, bottom = 126), oemBarsShrunk.childInsetsConsumePx)
        assertFalse(oemBarsShrunk.shouldClearChildImeInsets)
    }

    @Test
    fun dispatchInsetsInjectionAttempt_recoversFromTransientEvaluateExceptionWithoutStuckInFlight() {
        val coordinator = InsetsInjectionCoordinator(retryDelaysMs = listOf(32L, 80L))
        val plan = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = RawInsetsPx(top = 90, bottom = 60),
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = RawInsetsPx(left = 60, top = 90, right = 60, bottom = 60),
            density = 3f,
        )

        coordinator.onWebViewAttached()
        val attempt1 = coordinator.onInsetsUpdated(plan)
        assertNotNull(attempt1)
        assertTrue(coordinator.hasInFlightAttempt())

        val scheduledRetries = mutableListOf<Pair<InsetsInjectionAttempt, Long>>()
        var evalCalls = 0

        // 1st attempt throws transient exception on a valid WebView -> inFlight cleared & retry scheduled
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = attempt1!!,
            isTargetUsable = { true },
            evaluateJs = { _, _ ->
                evalCalls += 1
                throw RuntimeException("transient ipc error")
            },
            scheduleRetry = { retryAttempt, delayMs ->
                scheduledRetries.add(retryAttempt to delayMs)
            },
        )
        assertEquals(1, evalCalls)
        assertFalse(coordinator.hasInFlightAttempt())
        assertEquals(1, scheduledRetries.size)
        assertEquals(32L, scheduledRetries[0].second)

        // Retry 1 fires and also throws -> schedules retry 2 at 80ms
        val due1 = coordinator.onScheduledRetryDue(scheduledRetries[0].first)
        assertNotNull(due1)
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = due1!!,
            isTargetUsable = { true },
            evaluateJs = { _, _ ->
                evalCalls += 1
                throw IllegalStateException("temporary renderer busy")
            },
            scheduleRetry = { retryAttempt, delayMs ->
                scheduledRetries.add(retryAttempt to delayMs)
            },
        )
        assertEquals(2, evalCalls)
        assertFalse(coordinator.hasInFlightAttempt())
        assertEquals(2, scheduledRetries.size)
        assertEquals(80L, scheduledRetries[1].second)

        // Retry 2 fires and also throws -> retry budget exhausted, inFlight MUST still be cleared
        val due2 = coordinator.onScheduledRetryDue(scheduledRetries[1].first)
        assertNotNull(due2)
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = due2!!,
            isTargetUsable = { true },
            evaluateJs = { _, _ ->
                evalCalls += 1
                throw RuntimeException("still transient")
            },
            scheduleRetry = { retryAttempt, delayMs ->
                scheduledRetries.add(retryAttempt to delayMs)
            },
        )
        assertEquals(3, evalCalls)
        assertFalse(coordinator.hasInFlightAttempt())
        assertEquals(2, scheduledRetries.size) // bounded retries respected

        // Because inFlight was NOT stuck, subsequent onInsetsUpdated(same plan) or onPageLoaded() can re-inject and succeed
        val recoveryAttempt = coordinator.onInsetsUpdated(plan)
        assertNotNull(recoveryAttempt)
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = recoveryAttempt!!,
            isTargetUsable = { true },
            evaluateJs = { _, onResult ->
                evalCalls += 1
                onResult("\"applied\"")
            },
            scheduleRetry = { retryAttempt, delayMs ->
                scheduledRetries.add(retryAttempt to delayMs)
            },
        )
        assertEquals(4, evalCalls)
        assertFalse(coordinator.hasInFlightAttempt())
        assertNull(coordinator.onPageLoaded()) // now confirmed!
    }

    @Test
    fun dispatchInsetsInjectionAttempt_neverRetriesDestroyedOrDetachedWebView() {
        val coordinator = InsetsInjectionCoordinator(retryDelaysMs = listOf(32L, 80L))
        val plan = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = RawInsetsPx(top = 90, bottom = 60),
            imePx = RawInsetsPx.ZERO,
            imeVisible = false,
            systemGesturesPx = RawInsetsPx(left = 60, top = 90, right = 60, bottom = 60),
            density = 3f,
        )

        coordinator.onWebViewAttached()
        val attempt1 = coordinator.onInsetsUpdated(plan)
        assertNotNull(attempt1)

        var retryCount = 0
        // 1. Destroyed-WebView exception -> clears inFlight and schedules ZERO retries
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = attempt1!!,
            isTargetUsable = { true },
            evaluateJs = { _, _ ->
                throw IllegalStateException("Application attempted to call on a destroyed WebView")
            },
            scheduleRetry = { _, _ -> retryCount += 1 },
        )
        assertFalse(coordinator.hasInFlightAttempt())
        assertEquals(0, retryCount)
        assertTrue(
            SystemUiCore.isDestroyedWebViewException(
                RuntimeException("wrapper", IllegalStateException("WebView called after destroy()")),
            ),
        )
        assertFalse(SystemUiCore.isDestroyedWebViewException(RuntimeException("transient ipc error")))

        // 2. Unusable (detached/finishing) WebView -> does NOT invoke evaluateJs, clears inFlight, schedules ZERO retries
        val attempt2 = coordinator.onInsetsUpdated(plan)
        assertNotNull(attempt2)
        var evalCalledOnDeadWebView = false
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = attempt2!!,
            isTargetUsable = { false },
            evaluateJs = { _, _ -> evalCalledOnDeadWebView = true },
            scheduleRetry = { _, _ -> retryCount += 1 },
        )
        assertFalse(evalCalledOnDeadWebView)
        assertFalse(coordinator.hasInFlightAttempt())
        assertEquals(0, retryCount)

        // 3. WebView becomes unusable during evaluateJs throw -> clears inFlight, schedules ZERO retries
        var usable = true
        val attempt3 = coordinator.onInsetsUpdated(plan)
        assertNotNull(attempt3)
        dispatchInsetsInjectionAttempt(
            coordinator = coordinator,
            attempt = attempt3!!,
            isTargetUsable = { usable },
            evaluateJs = { _, _ ->
                usable = false
                throw RuntimeException("generic error during teardown")
            },
            scheduleRetry = { _, _ -> retryCount += 1 },
        )
        assertFalse(coordinator.hasInFlightAttempt())
        assertEquals(0, retryCount)

        // 4. Newly recovered WebView attaches cleanly and injects immediately
        coordinator.onWebViewDetached()
        val recovered = coordinator.onWebViewAttached()
        assertNotNull(recovered)
        assertEquals(plan, recovered!!.plan)
    }

    @Test
    fun resolveEffectiveDark_respectsExplicitLightAndDarkOverridesOverSystemMode() {
        assertFalse(SystemUiCore.resolveEffectiveDark(SystemUiThemeMode.SYSTEM, systemIsDark = false))
        assertTrue(SystemUiCore.resolveEffectiveDark(SystemUiThemeMode.SYSTEM, systemIsDark = true))
        assertFalse(SystemUiCore.resolveEffectiveDark(SystemUiThemeMode.LIGHT, systemIsDark = false))
        assertFalse(SystemUiCore.resolveEffectiveDark(SystemUiThemeMode.LIGHT, systemIsDark = true))
        assertTrue(SystemUiCore.resolveEffectiveDark(SystemUiThemeMode.DARK, systemIsDark = false))
        assertTrue(SystemUiCore.resolveEffectiveDark(SystemUiThemeMode.DARK, systemIsDark = true))
    }

    @Test
    fun dispatchNativeAppearanceApply_resolvesOnlyAfterMainThreadCompletionAndRejectsWhenUnavailableOrFailed() {
        // 1. Off-main-thread: must NOT resolve until queued UI task executes applyOnMainThread
        val events = mutableListOf<String>()
        var queuedTask: Runnable? = null
        dispatchNativeAppearanceApply(
            isActivityAvailable = { true },
            isOnMainThread = { false },
            postToMainThread = { task ->
                events.add("posted")
                queuedTask = task
            },
            applyOnMainThread = { events.add("applied") },
            onResolve = { events.add("resolved") },
            onReject = { _, code, _ -> events.add("rejected:$code") },
        )
        assertEquals(listOf("posted"), events)
        assertNotNull(queuedTask)
        queuedTask!!.run()
        assertEquals(listOf("posted", "applied", "resolved"), events)

        // 2. Activity unavailable before dispatch -> rejects immediately without posting
        val unavailableEvents = mutableListOf<String>()
        dispatchNativeAppearanceApply(
            isActivityAvailable = { false },
            isOnMainThread = { false },
            postToMainThread = { unavailableEvents.add("posted") },
            applyOnMainThread = { unavailableEvents.add("applied") },
            onResolve = { unavailableEvents.add("resolved") },
            onReject = { _, code, _ -> unavailableEvents.add("rejected:$code") },
        )
        assertEquals(listOf("rejected:ACTIVITY_UNAVAILABLE"), unavailableEvents)

        // 3. Activity becomes finishing/destroyed while queued on main thread -> rejects without apply/resolve
        var available = true
        var pendingTask: Runnable? = null
        val raceEvents = mutableListOf<String>()
        dispatchNativeAppearanceApply(
            isActivityAvailable = { available },
            isOnMainThread = { false },
            postToMainThread = { pendingTask = it },
            applyOnMainThread = { raceEvents.add("applied") },
            onResolve = { raceEvents.add("resolved") },
            onReject = { _, code, _ -> raceEvents.add("rejected:$code") },
        )
        available = false
        pendingTask!!.run()
        assertEquals(listOf("rejected:ACTIVITY_UNAVAILABLE"), raceEvents)

        // 4. applyOnMainThread throws -> rejects APPEARANCE_APPLY_FAILED without resolving
        val errorEvents = mutableListOf<String>()
        dispatchNativeAppearanceApply(
            isActivityAvailable = { true },
            isOnMainThread = { true },
            postToMainThread = { errorEvents.add("posted") },
            applyOnMainThread = { throw IllegalStateException("window detached") },
            onResolve = { errorEvents.add("resolved") },
            onReject = { _, code, _ -> errorEvents.add("rejected:$code") },
        )
        assertEquals(listOf("rejected:APPEARANCE_APPLY_FAILED"), errorEvents)

        // 5. Already on main thread -> applies synchronously then resolves
        val mainEvents = mutableListOf<String>()
        dispatchNativeAppearanceApply(
            isActivityAvailable = { true },
            isOnMainThread = { true },
            postToMainThread = { mainEvents.add("posted") },
            applyOnMainThread = { mainEvents.add("applied") },
            onResolve = { mainEvents.add("resolved") },
            onReject = { _, code, _ -> mainEvents.add("rejected:$code") },
        )
        assertEquals(listOf("applied", "resolved"), mainEvents)
    }

    @Test
    fun parseNativeAppearanceFromSettingsJson_handlesV1V2V3CorruptNestedStringsAndFutureVersions() {
        // Null / blank / corrupt JSON -> safe defaults
        assertEquals(NativeAppearancePreference(), SystemUiCore.parseNativeAppearanceFromSettingsJson(null))
        assertEquals(NativeAppearancePreference(), SystemUiCore.parseNativeAppearanceFromSettingsJson("   "))
        assertEquals(NativeAppearancePreference(), SystemUiCore.parseNativeAppearanceFromSettingsJson("{corrupt"))
        assertEquals(NativeAppearancePreference(), SystemUiCore.parseNativeAppearanceFromSettingsJson("[]"))

        // v1 settings (even with tricky label or bogus appearance object) -> SYSTEM + SOLID default
        val v1Raw = """{"schemaVersion":1,"home":{"favorites":[{"componentName":"a/.B","label":"\"theme\":\"dark\""}],"favoritesAlign":"bottom"},"appearance":{"theme":"dark","accentColor":"#3B82F6"}}"""
        assertEquals(NativeAppearancePreference(), SystemUiCore.parseNativeAppearanceFromSettingsJson(v1Raw))

        // Valid v2 settings -> extracts explicit theme and accentColor, defaults background to SOLID
        val v2Raw = """{"schemaVersion":2,"home":{"favorites":[],"favoritesAlign":"top"},"appearance":{"theme":"dark","homeItemSize":"large","drawerItemSize":"small","iconShape":"circle","accentColor":"#3b82f6"}}"""
        assertEquals(
            NativeAppearancePreference(
                themeMode = SystemUiThemeMode.DARK,
                accentColorRgb = 0x3B82F6,
                background = NativeBackgroundPreference(),
            ),
            SystemUiCore.parseNativeAppearanceFromSettingsJson(v2Raw),
        )

        // Valid v3 settings -> extracts theme, accentColor, and full background preferences
        val v3Raw = """{"schemaVersion":3,"home":{"favorites":[]},"appearance":{"theme":"light","accentColor":"#0d9488"},"background":{"mode":"wallpaper","wallpaperTextColor":"black","wallpaperOverlayMode":"manual","wallpaperOverlayOpacity":62}}"""
        assertEquals(
            NativeAppearancePreference(
                themeMode = SystemUiThemeMode.LIGHT,
                accentColorRgb = 0x0D9488,
                background = NativeBackgroundPreference(
                    mode = HomeBackgroundMode.WALLPAPER,
                    wallpaperTextColor = WallpaperTextColorMode.BLACK,
                    wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
                    wallpaperOverlayOpacity = 62,
                ),
            ),
            SystemUiCore.parseNativeAppearanceFromSettingsJson(v3Raw),
        )

        // v3 with invalid background fields -> sanitizes field-by-field while preserving valid fields
        val v3SanitizedRaw = """{"schemaVersion":3,"appearance":{"theme":"dark","accentColor":"#3B82F6"},"background":{"mode":"wallpaper","wallpaperTextColor":"neon","wallpaperOverlayMode":"manual","wallpaperOverlayOpacity":140}}"""
        assertEquals(
            NativeAppearancePreference(
                themeMode = SystemUiThemeMode.DARK,
                accentColorRgb = 0x3B82F6,
                background = NativeBackgroundPreference(
                    mode = HomeBackgroundMode.WALLPAPER,
                    wallpaperTextColor = WallpaperTextColorMode.AUTO,
                    wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
                    wallpaperOverlayOpacity = WallpaperCore.DEFAULT_WALLPAPER_OVERLAY_OPACITY,
                ),
            ),
            SystemUiCore.parseNativeAppearanceFromSettingsJson(v3SanitizedRaw),
        )

        // Strict theme matching matches TypeScript settings.ts & index.html (uppercase / whitespace rejected)
        assertNull(SystemUiThemeMode.fromIdOrNull("DARK"))
        assertNull(SystemUiThemeMode.fromIdOrNull(" dark "))
        assertEquals(
            NativeAppearancePreference(themeMode = SystemUiThemeMode.SYSTEM, accentColorRgb = null),
            SystemUiCore.parseNativeAppearanceFromSettingsJson("""{"schemaVersion":2,"appearance":{"theme":"DARK","accentColor":"#42B883FF"}}"""),
        )

        // v2 with invalid theme/accent -> safely falls back field-by-field
        val v2Partial = """{"schemaVersion":2,"home":{"favorites":[],"favoritesAlign":"bottom"},"appearance":{"theme":"amoled","accentColor":"#123"}}"""
        assertEquals(
            NativeAppearancePreference(themeMode = SystemUiThemeMode.SYSTEM, accentColorRgb = null),
            SystemUiCore.parseNativeAppearanceFromSettingsJson(v2Partial),
        )

        // v4 settings with home clock/date targets -> extracts appearance & background cleanly
        val v4Raw = """{"schemaVersion":4,"home":{"favorites":[],"favoritesAlign":"bottom","clockLaunchTarget":{"mode":"auto"},"dateLaunchTarget":{"mode":"disabled"}},"appearance":{"theme":"dark","accentColor":"#FF0000"},"background":{"mode":"wallpaper","wallpaperTextColor":"white","wallpaperOverlayMode":"manual","wallpaperOverlayOpacity":45}}"""
        assertEquals(
            NativeAppearancePreference(
                themeMode = SystemUiThemeMode.DARK,
                accentColorRgb = 0xFF0000,
                background = NativeBackgroundPreference(
                    mode = HomeBackgroundMode.WALLPAPER,
                    wallpaperTextColor = WallpaperTextColorMode.WHITE,
                    wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
                    wallpaperOverlayOpacity = 45,
                ),
            ),
            SystemUiCore.parseNativeAppearanceFromSettingsJson(v4Raw),
        )

        // Future schemaVersion (v5+) -> falls back to defaults without throwing
        val v5Raw = """{"schemaVersion":5,"home":{"favorites":[]},"appearance":{"theme":"dark","accentColor":"#FF0000"},"background":{"mode":"wallpaper"}}"""
        assertEquals(NativeAppearancePreference(), SystemUiCore.parseNativeAppearanceFromSettingsJson(v5Raw))

        // Float schemaVersion or trailing garbage -> rejected safely
        assertEquals(
            NativeAppearancePreference(),
            SystemUiCore.parseNativeAppearanceFromSettingsJson("""{"schemaVersion":2.5,"appearance":{"theme":"dark"}}"""),
        )
        assertEquals(
            NativeAppearancePreference(),
            SystemUiCore.parseNativeAppearanceFromSettingsJson("""{"schemaVersion":3,"appearance":{"theme":"dark"}} trailing"""),
        )
    }

    @Test
    fun buildDocumentStartBootScriptsAndOriginRules_restrictToAppOriginsAndEmitValidPayload() {
        val defaultRules = SystemUiCore.buildDocumentStartOriginRules(null)
        assertEquals(setOf("https://localhost", "http://localhost"), defaultRules)

        val customRules = SystemUiCore.buildDocumentStartOriginRules("https://app.local:8443/index.html")
        assertTrue(customRules.contains("https://localhost"))
        assertTrue(customRules.contains("http://localhost"))
        assertTrue(customRules.contains("https://app.local:8443"))
        assertFalse(customRules.contains("*"))

        val scriptDark = SystemUiCore.buildDocumentStartAppearanceScript(
            pref = NativeAppearancePreference(
                themeMode = SystemUiThemeMode.DARK,
                accentColorRgb = 0x3B82F6,
                background = NativeBackgroundPreference(
                    mode = HomeBackgroundMode.WALLPAPER,
                    wallpaperTextColor = WallpaperTextColorMode.WHITE,
                    wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
                    wallpaperOverlayOpacity = 45,
                ),
            ),
            surfaceMode = SystemUiSurfaceMode.WALLPAPER,
            wallpaperSupported = true,
        )
        assertEquals(
            """window.__VAUNCH_NATIVE_BOOT_APPEARANCE__={theme:"dark",accentColor:"#3B82F6",surface:"wallpaper",wallpaperSupported:true,background:{mode:"wallpaper",wallpaperTextColor:"white",wallpaperOverlayMode:"manual",wallpaperOverlayOpacity:45}};""",
            scriptDark,
        )

        val scriptSystem = SystemUiCore.buildDocumentStartAppearanceScript(NativeAppearancePreference())
        assertEquals(
            """window.__VAUNCH_NATIVE_BOOT_APPEARANCE__={theme:"system",accentColor:null,surface:"solid",wallpaperSupported:null,background:{mode:"solid",wallpaperTextColor:"auto",wallpaperOverlayMode:"auto",wallpaperOverlayOpacity:30}};""",
            scriptSystem,
        )

        val legacyScript = SystemUiCore.buildLegacyBootAppearanceScript(
            pref = NativeAppearancePreference(SystemUiThemeMode.LIGHT, 0x42B883),
            surfaceMode = SystemUiSurfaceMode.WALLPAPER,
            wallpaperSupported = true,
        )
        assertTrue(legacyScript.contains("window.__VAUNCH_NATIVE_BOOT_APPEARANCE__"))
        assertTrue(legacyScript.contains("__VAUNCH_APPEARANCE_HYDRATED__"))
        assertTrue(legacyScript.contains("""theme:"light""""))
        assertTrue(legacyScript.contains("""accentColor:"#42B883""""))
        assertTrue(legacyScript.contains("""surface:"wallpaper""""))
        assertTrue(legacyScript.contains("""r.dataset.surface="wallpaper""""))
    }

    @Test
    fun resolveAppearance_separatesShowWallpaperFlagAndPixelFormatAndEnforcesApi24To33Privacy() {
        // API 24-33 on SOLID opaque screen: MUST clear showWallpaperFlag even if override=true
        val api33Opaque = SystemUiCore.resolveAppearance(
            apiLevel = 33,
            spec = SystemUiAppearanceSpec(
                isDark = false,
                surfaceMode = SystemUiSurfaceMode.SOLID,
                showWallpaperFlagOverride = true,
                windowFormatTranslucentOverride = true,
            ),
        )
        assertFalse(api33Opaque.showWallpaperFlag)
        assertTrue(api33Opaque.windowFormatTranslucent)
        assertFalse(api33Opaque.disableWallpaperTouchEvents)
        assertEquals(SystemUiCore.LIGHT_BACKGROUND_COLOR, api33Opaque.decorBackgroundColor)
        assertEquals(SystemUiCore.LIGHT_BACKGROUND_COLOR, api33Opaque.webViewBackgroundColor)

        // API 34+ on SOLID opaque screen during wallpaper session: allows showWallpaperFlag=true AND disables wallpaper touch events
        val api34Opaque = SystemUiCore.resolveAppearance(
            apiLevel = 34,
            spec = SystemUiAppearanceSpec(
                isDark = true,
                surfaceMode = SystemUiSurfaceMode.SOLID,
                showWallpaperFlagOverride = true,
                windowFormatTranslucentOverride = true,
            ),
        )
        assertTrue(api34Opaque.showWallpaperFlag)
        assertTrue(api34Opaque.windowFormatTranslucent)
        assertTrue(api34Opaque.disableWallpaperTouchEvents)
        assertEquals(SystemUiCore.DARK_BACKGROUND_COLOR, api34Opaque.decorBackgroundColor)

        // API 35 on WALLPAPER screen: transparent backgrounds, FLAG_SHOW_WALLPAPER, touch forwarding disabled
        val api35Wallpaper = SystemUiCore.resolveAppearance(
            apiLevel = 35,
            spec = SystemUiAppearanceSpec(
                isDark = false,
                surfaceMode = SystemUiSurfaceMode.WALLPAPER,
                lightStatusBarIconsOverride = false,
                lightNavigationBarIconsOverride = false,
                enforceNavigationBarContrastOverride = true,
            ),
        )
        assertTrue(api35Wallpaper.showWallpaperFlag)
        assertTrue(api35Wallpaper.windowFormatTranslucent)
        assertTrue(api35Wallpaper.disableWallpaperTouchEvents)
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, api35Wallpaper.decorBackgroundColor)
        assertEquals(SystemUiCore.TRANSPARENT_COLOR, api35Wallpaper.webViewBackgroundColor)
        assertFalse(api35Wallpaper.lightStatusBarIcons)
        assertFalse(api35Wallpaper.lightNavigationBarIcons)
        assertTrue(api35Wallpaper.enforceNavigationBarContrast)

        // API 24 on WALLPAPER screen: protects white-only nav bar icons with legacy nav scrim
        val api24Wallpaper = SystemUiCore.resolveAppearance(
            apiLevel = 24,
            spec = SystemUiAppearanceSpec(
                isDark = false,
                surfaceMode = SystemUiSurfaceMode.WALLPAPER,
                lightNavigationBarIconsOverride = true,
            ),
        )
        assertTrue(api24Wallpaper.showWallpaperFlag)
        assertFalse(api24Wallpaper.disableWallpaperTouchEvents)
        assertFalse(api24Wallpaper.lightNavigationBarIcons)
        assertEquals(SystemUiCore.API24_LIGHT_NAV_SCRIM_COLOR, api24Wallpaper.navigationBarColor)
    }

    @Test
    fun resolveAccentPalette_andPaletteFor_meetWcagAaAcrossAllSurfacesPressedStatesAndExtremeColors() {
        val sampleColors = listOf(
            null,
            0x42B883,
            0x0D9488,
            0x3B82F6,
            0x6366F1,
            0x8B5CF6,
            0xE11D48,
            0xD97706,
            0x64748B,
            // White & black
            0xFFFFFF,
            0x000000,
            // Midtones
            0x808080,
            0x777777,
            0x999999,
            0x6B7280,
            0xA1A1AA,
            // High-saturation colors
            0xFF0000,
            0x00FF00,
            0x0000FF,
            0xFFFF00,
            0x00FFFF,
            0xFF00FF,
            0xFF6B00,
            0xA3E635,
            0xEC4899,
            0x1E3A8A,
        )

        val lightTextSurfaces = intArrayOf(
            SystemUiCore.LIGHT_BACKGROUND_COLOR,
            SystemUiCore.LIGHT_SURFACE_COLOR,
            SystemUiCore.LIGHT_ERROR_SURFACE_COLOR,
            SystemUiCore.LIGHT_WARNING_SURFACE_COLOR,
        )
        val darkTextSurfaces = intArrayOf(
            SystemUiCore.DARK_BACKGROUND_COLOR,
            SystemUiCore.DARK_SURFACE_COLOR,
            SystemUiCore.DARK_ERROR_SURFACE_COLOR,
            SystemUiCore.DARK_WARNING_SURFACE_COLOR,
        )

        for (rgb in sampleColors) {
            val lightPalette = SystemUiCore.paletteFor(isDark = false, accentColorRgb = rgb)
            for (surface in lightTextSurfaces) {
                assertTrue(
                    "Light text surface contrast failed for ${rgb?.toString(16)}",
                    SystemUiCore.contrastRatio(lightPalette.accentColor, surface) >= SystemUiCore.MIN_ACCENT_CONTRAST_RATIO,
                )
                val pressed = SystemUiCore.compositeOverAlpha(
                    lightPalette.accentColor,
                    SystemUiCore.LIGHT_ACCENT_SOFT_ALPHA,
                    surface,
                )
                assertTrue(
                    "Light pressed composite contrast failed for ${rgb?.toString(16)}",
                    SystemUiCore.contrastRatio(lightPalette.accentColor, pressed) >= SystemUiCore.MIN_ACCENT_CONTRAST_RATIO,
                )
            }
            assertTrue(
                "Light hover non-text UI contrast failed for ${rgb?.toString(16)}",
                SystemUiCore.contrastRatio(lightPalette.accentColor, SystemUiCore.LIGHT_SURFACE_HOVER_COLOR) >= SystemUiCore.MIN_NON_TEXT_CONTRAST_RATIO,
            )
            assertTrue(
                "Light button text contrast failed for ${rgb?.toString(16)}",
                SystemUiCore.contrastRatio(lightPalette.accentTextColor, lightPalette.accentColor) >= SystemUiCore.MIN_ACCENT_CONTRAST_RATIO,
            )

            val darkPalette = SystemUiCore.paletteFor(isDark = true, accentColorRgb = rgb)
            for (surface in darkTextSurfaces) {
                assertTrue(
                    "Dark text surface contrast failed for ${rgb?.toString(16)}",
                    SystemUiCore.contrastRatio(darkPalette.accentColor, surface) >= SystemUiCore.MIN_ACCENT_CONTRAST_RATIO,
                )
                val pressed = SystemUiCore.compositeOverAlpha(
                    darkPalette.accentColor,
                    SystemUiCore.DARK_ACCENT_SOFT_ALPHA,
                    surface,
                )
                assertTrue(
                    "Dark pressed composite contrast failed for ${rgb?.toString(16)}",
                    SystemUiCore.contrastRatio(darkPalette.accentColor, pressed) >= SystemUiCore.MIN_ACCENT_CONTRAST_RATIO,
                )
            }
            assertTrue(
                "Dark hover non-text UI contrast failed for ${rgb?.toString(16)}",
                SystemUiCore.contrastRatio(darkPalette.accentColor, SystemUiCore.DARK_SURFACE_HOVER_COLOR) >= SystemUiCore.MIN_NON_TEXT_CONTRAST_RATIO,
            )
            assertTrue(
                "Dark button text contrast failed for ${rgb?.toString(16)}",
                SystemUiCore.contrastRatio(darkPalette.accentTextColor, darkPalette.accentColor) >= SystemUiCore.MIN_ACCENT_CONTRAST_RATIO,
            )
        }
    }

    @Test
    fun resolveAccentPalette_matchesTypeScriptGoldenTable() {
        // Must stay strictly identical to src/launcher/appearance.test.ts golden table
        val golden = listOf(
            Triple(0x42B883, "#276D4E", "#42B883"),
            Triple(0x0D9488, "#0A6C64", "#10B3A4"),
            Triple(0x3B82F6, "#0A57D6", "#6EA3F8"),
            Triple(0x6366F1, "#4346EE", "#999AF6"),
            Triple(0x8B5CF6, "#6B2FF4", "#B192F9"),
            Triple(0xE11D48, "#BA183C", "#EF839A"),
            Triple(0xD97706, "#925004", "#F58707"),
            Triple(0x64748B, "#556276", "#9AA5B6"),
            Triple(0xFFFFFF, "#616161", "#FFFFFF"),
            Triple(0x000000, "#000000", "#A4A4A4"),
            Triple(0x808080, "#616161", "#A4A4A4"),
            Triple(0xFF0000, "#BF0000", "#FF7A7A"),
            Triple(0x00FF00, "#007000", "#00FF00"),
            Triple(0x0000FF, "#0000FF", "#9999FF"),
            Triple(0xFFFF00, "#646400", "#FFFF00"),
        )

        for ((sourceRgb, expectedLight, expectedDark) in golden) {
            val (lightArgb, _) = SystemUiCore.resolveAccentPalette(sourceRgb, isDark = false)
            val (darkArgb, _) = SystemUiCore.resolveAccentPalette(sourceRgb, isDark = true)
            assertEquals("Light mismatch for ${SystemUiCore.formatHexColorRgb(sourceRgb)}", expectedLight, SystemUiCore.formatHexColorRgb(lightArgb))
            assertEquals("Dark mismatch for ${SystemUiCore.formatHexColorRgb(sourceRgb)}", expectedDark, SystemUiCore.formatHexColorRgb(darkArgb))
        }
    }

    @Test
    fun parseBootBackgroundFields_validatesAllFourFieldsStrictly() {
        val valid = SystemUiCore.parseBootBackgroundFields(
            rawMode = "wallpaper",
            rawTextColor = "black",
            rawOverlayMode = "manual",
            rawOverlayOpacity = 68,
        )
        assertEquals(
            NativeBackgroundPreference(
                mode = HomeBackgroundMode.WALLPAPER,
                wallpaperTextColor = WallpaperTextColorMode.BLACK,
                wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
                wallpaperOverlayOpacity = 68,
            ),
            valid,
        )

        val validDoubleInt = SystemUiCore.parseBootBackgroundFields(
            rawMode = "solid",
            rawTextColor = "white",
            rawOverlayMode = "auto",
            rawOverlayOpacity = 0.0,
        )
        assertEquals(
            NativeBackgroundPreference(
                mode = HomeBackgroundMode.SOLID,
                wallpaperTextColor = WallpaperTextColorMode.WHITE,
                wallpaperOverlayMode = WallpaperOverlayMode.AUTO,
                wallpaperOverlayOpacity = 0,
            ),
            validDoubleInt,
        )

        assertNull(SystemUiCore.parseBootBackgroundFields("invalid", "auto", "auto", 30))
        assertNull(SystemUiCore.parseBootBackgroundFields("wallpaper", "red", "auto", 30))
        assertNull(SystemUiCore.parseBootBackgroundFields("wallpaper", "auto", "fixed", 30))
        assertNull(SystemUiCore.parseBootBackgroundFields("wallpaper", "auto", "manual", -1))
        assertNull(SystemUiCore.parseBootBackgroundFields("wallpaper", "auto", "manual", 101))
        assertNull(SystemUiCore.parseBootBackgroundFields("wallpaper", "auto", "manual", 42.5))
        assertNull(SystemUiCore.parseBootBackgroundFields("wallpaper", "auto", "manual", "42"))
    }

    @Test
    fun mergeBootAppearancePreference_updatesAllPersistedWallpaperFieldsForReloadAndPreservesWhenOmitted() {
        val initialPersisted = NativeAppearancePreference(
            themeMode = SystemUiThemeMode.DARK,
            accentColorRgb = 0x3B82F6,
            background = NativeBackgroundPreference(
                mode = HomeBackgroundMode.WALLPAPER,
                wallpaperTextColor = WallpaperTextColorMode.AUTO,
                wallpaperOverlayMode = WallpaperOverlayMode.AUTO,
                wallpaperOverlayOpacity = 30,
            ),
        )

        // When bootBackground is omitted (e.g. initial load_failed / pending / preview draft not saved),
        // native keeps its SharedPreferences-loaded background intact.
        val preserved = SystemUiCore.mergeBootAppearancePreference(
            current = initialPersisted,
            themeMode = SystemUiThemeMode.LIGHT,
            accentColorRgb = 0x42B883,
            bootBackground = null,
            bootBackgroundMode = null,
        )
        assertEquals(initialPersisted.background, preserved.background)

        // When persisted wallpaper display settings are updated (even without changing mode),
        // all 4 fields propagate into Document Start Script and Legacy Boot Script for same-Activity reload.
        val updatedBg = NativeBackgroundPreference(
            mode = HomeBackgroundMode.WALLPAPER,
            wallpaperTextColor = WallpaperTextColorMode.BLACK,
            wallpaperOverlayMode = WallpaperOverlayMode.MANUAL,
            wallpaperOverlayOpacity = 74,
        )
        val merged = SystemUiCore.mergeBootAppearancePreference(
            current = initialPersisted,
            themeMode = SystemUiThemeMode.DARK,
            accentColorRgb = 0x3B82F6,
            bootBackground = updatedBg,
        )
        assertEquals(updatedBg, merged.background)

        val docStartScript = SystemUiCore.buildDocumentStartAppearanceScript(
            pref = merged,
            surfaceMode = SystemUiSurfaceMode.WALLPAPER,
            wallpaperSupported = true,
        )
        assertTrue(
            docStartScript.contains(
                "background:{mode:\"wallpaper\",wallpaperTextColor:\"black\",wallpaperOverlayMode:\"manual\",wallpaperOverlayOpacity:74}",
            ),
        )

        val legacyScript = SystemUiCore.buildLegacyBootAppearanceScript(
            pref = merged,
            surfaceMode = SystemUiSurfaceMode.WALLPAPER,
            wallpaperSupported = true,
        )
        assertTrue(
            legacyScript.contains(
                "background:{mode:\"wallpaper\",wallpaperTextColor:\"black\",wallpaperOverlayMode:\"manual\",wallpaperOverlayOpacity:74}",
            ),
        )

        // Switching mode back to solid preserves wallpaper display settings inside boot scripts too.
        val solidWithPreservedDisplay = updatedBg.copy(mode = HomeBackgroundMode.SOLID)
        val mergedSolid = SystemUiCore.mergeBootAppearancePreference(
            current = merged,
            themeMode = SystemUiThemeMode.DARK,
            accentColorRgb = 0x3B82F6,
            bootBackground = solidWithPreservedDisplay,
        )
        val solidScript = SystemUiCore.buildDocumentStartAppearanceScript(
            pref = mergedSolid,
            surfaceMode = SystemUiSurfaceMode.SOLID,
            wallpaperSupported = true,
        )
        assertTrue(
            solidScript.contains(
                "surface:\"solid\",wallpaperSupported:true,background:{mode:\"solid\",wallpaperTextColor:\"black\",wallpaperOverlayMode:\"manual\",wallpaperOverlayOpacity:74}",
            ),
        )
    }
}
