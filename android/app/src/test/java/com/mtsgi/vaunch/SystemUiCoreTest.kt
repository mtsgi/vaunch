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
}
