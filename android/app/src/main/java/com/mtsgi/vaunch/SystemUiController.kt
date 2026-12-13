package com.mtsgi.vaunch

import android.content.res.Configuration
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.WebView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

data class FallbackInsetsSnapshot(
    val systemBarsAndCutoutPx: RawInsetsPx,
    val imePx: RawInsetsPx,
    val imeVisible: Boolean,
    val osAlreadyShrunkPx: RawInsetsPx,
)

/**
 * Vaunch の Edge-to-Edge・WindowInsets・システムバー配色・WebView CSS 安全領域注入を一元管理するコントローラ。
 *
 * - Capacitor 8.6.2 SystemBars は insetsHandling="disable" とし、DecorView パディングや
 *   WebView バージョン依存の分岐を排除する。
 * - SystemBars.initSystemBars() / handleOnConfigurationChanged() による setStyle() 上書きに対して、
 *   同一フレーム／直後キューで確定再同期して単一責務を維持する。
 */
class SystemUiController(
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val activityIdProvider: () -> String,
    private val webViewIdProvider: () -> String,
) {
    enum class Mode {
        WEBVIEW,
        FALLBACK,
    }

    private data class CachedRawInsets(
        val systemBarsAndCutoutPx: RawInsetsPx,
        val imePx: RawInsetsPx,
        val imeVisible: Boolean,
        val systemGesturesPx: RawInsetsPx,
    )

    private val injectionCoordinator = InsetsInjectionCoordinator()
    private val locationScratch = IntArray(2)

    private var activity: AppCompatActivity? = null
    private var contentRoot: ViewGroup? = null
    private var attachedWebView: WebView? = null
    private var mode: Mode = Mode.WEBVIEW
    private var isInstalled: Boolean = false
    private var isDisposed: Boolean = false

    private var surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID
    private var lightStatusBarIconsOverride: Boolean? = null
    private var lightNavigationBarIconsOverride: Boolean? = null
    private var enforceNavigationBarContrastOverride: Boolean? = null

    private var lastConfig: Configuration? = null
    private var lastRawInsets: CachedRawInsets? = null
    private var lastLoggedAppearance: ResolvedSystemUiAppearance? = null
    private var lastLoggedPlan: WebViewInsetsPlan? = null
    private var lastMeasuredShrunkPx: RawInsetsPx = RawInsetsPx.ZERO

    private var fallbackInsetsCallback: ((FallbackInsetsSnapshot) -> Unit)? = null
    private var pendingRetryRunnable: Runnable? = null

    private val contentLayoutChangeListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val root = contentRoot ?: return@OnLayoutChangeListener
        val decor = activity?.window?.decorView ?: return@OnLayoutChangeListener
        val currentShrunk = measureOsAlreadyShrunkPx(decor, root)
        if (currentShrunk != lastMeasuredShrunkPx) {
            lastMeasuredShrunkPx = currentShrunk
            recomputeFromCachedInsets()
        }
    }

    fun install(
        hostActivity: AppCompatActivity,
        root: ViewGroup,
        config: Configuration,
    ) {
        if (isDisposed) {
            return
        }
        activity = hostActivity
        contentRoot = root
        lastConfig = Configuration(config)

        val window = hostActivity.window
        WindowCompat.setDecorFitsSystemWindows(window, false)
        resetViewPaddingIfNeeded(window.decorView)
        clearIntermediateFitsSystemWindows(window.decorView, root)

        if (!isInstalled) {
            isInstalled = true
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                handleApplyWindowInsets(view, insets)
            }
            root.addOnLayoutChangeListener(contentLayoutChangeListener)
        }

        applyAppearance(config, force = true)
        ViewCompat.requestApplyInsets(root)
    }

    /**
     * Bridge.loadWebView() より前段で WebView 背景色を同期し、ダーク起動時の白フラッシュを防ぐ。
     */
    fun applyInitialWebViewBackground(webView: WebView, config: Configuration) {
        if (isDisposed) {
            return
        }
        val resolved = resolveAppearanceFor(config)
        webView.setBackgroundColor(resolved.webViewBackgroundColor)
    }

    fun attachWebView(webView: WebView, config: Configuration) {
        if (isDisposed) {
            return
        }
        cancelPendingRetry()
        mode = Mode.WEBVIEW
        fallbackInsetsCallback = null
        attachedWebView = webView
        lastConfig = Configuration(config)

        applyAppearance(config, force = true)
        val attempt = injectionCoordinator.onWebViewAttached()
        if (attempt != null) {
            executeInjectionAttempt(webView, attempt)
        }
        contentRoot?.let { ViewCompat.requestApplyInsets(it) }
    }

    fun onWebViewPageStarted(webView: WebView) {
        if (isDisposed || webView !== attachedWebView) {
            return
        }
        cancelPendingRetry()
        injectionCoordinator.onPageStarted()
    }

    fun onWebViewPageCommitVisible(webView: WebView) {
        if (isDisposed || webView !== attachedWebView) {
            return
        }
        cancelPendingRetry()
        val attempt = injectionCoordinator.onPageCommitVisible()
        if (attempt != null) {
            executeInjectionAttempt(webView, attempt)
        }
    }

    fun onWebViewPageLoaded(webView: WebView) {
        if (isDisposed || webView !== attachedWebView) {
            return
        }
        val attempt = injectionCoordinator.onPageLoaded()
        if (attempt != null) {
            executeInjectionAttempt(webView, attempt)
        }
    }

    fun detachWebView() {
        cancelPendingRetry()
        attachedWebView = null
        injectionCoordinator.onWebViewDetached()
        activity?.window?.decorView?.let { resetViewPaddingIfNeeded(it) }
        contentRoot?.let { resetViewPaddingIfNeeded(it) }
    }

    fun enterFallbackMode(
        config: Configuration,
        onInsetsChanged: (FallbackInsetsSnapshot) -> Unit,
    ) {
        if (isDisposed) {
            return
        }
        cancelPendingRetry()
        attachedWebView = null
        injectionCoordinator.onWebViewDetached()
        mode = Mode.FALLBACK
        fallbackInsetsCallback = onInsetsChanged
        lastConfig = Configuration(config)

        activity?.window?.decorView?.let { resetViewPaddingIfNeeded(it) }
        contentRoot?.let { resetViewPaddingIfNeeded(it) }
        applyAppearance(config, force = true)

        val cached = lastRawInsets
        if (cached != null) {
            val shrunk = currentOsAlreadyShrunkPx()
            onInsetsChanged(
                FallbackInsetsSnapshot(
                    systemBarsAndCutoutPx = cached.systemBarsAndCutoutPx,
                    imePx = cached.imePx,
                    imeVisible = cached.imeVisible,
                    osAlreadyShrunkPx = shrunk,
                ),
            )
        }
        contentRoot?.let { ViewCompat.requestApplyInsets(it) }
    }

    fun onConfigurationChanged(newConfig: Configuration) {
        if (isDisposed) {
            return
        }
        lastConfig = Configuration(newConfig)
        applyAppearance(newConfig, force = true)
        recomputeFromCachedInsets()
        contentRoot?.let { ViewCompat.requestApplyInsets(it) }
    }

    fun syncAppearance(config: Configuration, requestInsets: Boolean = false) {
        if (isDisposed) {
            return
        }
        lastConfig = Configuration(config)
        applyAppearance(config, force = true)
        if (requestInsets) {
            contentRoot?.let { ViewCompat.requestApplyInsets(it) }
        }
    }

    /**
     * 後続 Issue (#9 テーマ明示指定 / #10 壁紙モード / オーバーレイ個別バー制御) 向けの拡張ポイント。
     */
    fun setSurfaceOverrides(
        surfaceMode: SystemUiSurfaceMode = this.surfaceMode,
        lightStatusBarIconsOverride: Boolean? = this.lightStatusBarIconsOverride,
        lightNavigationBarIconsOverride: Boolean? = this.lightNavigationBarIconsOverride,
        enforceNavigationBarContrastOverride: Boolean? = this.enforceNavigationBarContrastOverride,
    ) {
        this.surfaceMode = surfaceMode
        this.lightStatusBarIconsOverride = lightStatusBarIconsOverride
        this.lightNavigationBarIconsOverride = lightNavigationBarIconsOverride
        this.enforceNavigationBarContrastOverride = enforceNavigationBarContrastOverride
        val config = lastConfig ?: activity?.resources?.configuration ?: return
        applyAppearance(config, force = true)
    }

    fun dispose() {
        isDisposed = true
        cancelPendingRetry()
        attachedWebView = null
        fallbackInsetsCallback = null
        injectionCoordinator.onWebViewDetached()
        contentRoot?.let { root ->
            ViewCompat.setOnApplyWindowInsetsListener(root, null)
            root.removeOnLayoutChangeListener(contentLayoutChangeListener)
        }
        contentRoot = null
        activity = null
        isInstalled = false
    }

    private fun resolveAppearanceFor(config: Configuration): ResolvedSystemUiAppearance {
        val isDark = PerfDiagnostics.isNightModeUiMode(config.uiMode)
        val spec = SystemUiAppearanceSpec(
            isDark = isDark,
            surfaceMode = surfaceMode,
            lightStatusBarIconsOverride = lightStatusBarIconsOverride,
            lightNavigationBarIconsOverride = lightNavigationBarIconsOverride,
            enforceNavigationBarContrastOverride = enforceNavigationBarContrastOverride,
        )
        return SystemUiCore.resolveAppearance(Build.VERSION.SDK_INT, spec)
    }

    private fun applyAppearance(config: Configuration, force: Boolean) {
        val hostActivity = activity ?: return
        val window = hostActivity.window ?: return
        val resolved = resolveAppearanceFor(config)

        if (!force && resolved == lastLoggedAppearance) {
            return
        }

        WindowCompat.setDecorFitsSystemWindows(window, false)
        applyCutoutMode(window, resolved.cutoutPolicy)

        if (resolved.shouldApplyLegacyBarColors) {
            applyLegacyBarColors(window, resolved.statusBarColor, resolved.navigationBarColor)
        }
        applyContrastEnforcement(window, resolved)

        val decorView = window.decorView
        resetViewPaddingIfNeeded(decorView)
        window.setBackgroundDrawable(ColorDrawable(resolved.decorBackgroundColor))
        decorView.setBackgroundColor(resolved.decorBackgroundColor)

        val controller = WindowCompat.getInsetsController(window, decorView)
        controller.isAppearanceLightStatusBars = resolved.lightStatusBarIcons
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            controller.isAppearanceLightNavigationBars = resolved.lightNavigationBarIcons
        }

        if (mode == Mode.WEBVIEW) {
            attachedWebView?.setBackgroundColor(resolved.webViewBackgroundColor)
        }

        if (resolved != lastLoggedAppearance) {
            lastLoggedAppearance = resolved
            PerfTracker.log(
                "systemui.appearance",
                activityId = activityIdProvider(),
                webViewId = webViewIdProvider(),
                "api" to resolved.apiLevel,
                "mode" to mode.name.lowercase(),
                "surface" to resolved.surfaceMode.name.lowercase(),
                "dark" to resolved.isDark,
                "lightStatus" to resolved.lightStatusBarIcons,
                "lightNav" to resolved.lightNavigationBarIcons,
                "navContrast" to resolved.enforceNavigationBarContrast,
                "cutout" to resolved.cutoutPolicy.name.lowercase(),
            )
        }
    }

    private fun handleApplyWindowInsets(view: View, insets: WindowInsetsCompat): WindowInsetsCompat {
        if (isDisposed) {
            return insets
        }

        val barsAndCutout = insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
        )
        val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
        val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
        val gestures = insets.getInsets(WindowInsetsCompat.Type.systemGestures())

        val cached = CachedRawInsets(
            systemBarsAndCutoutPx = RawInsetsPx(barsAndCutout.left, barsAndCutout.top, barsAndCutout.right, barsAndCutout.bottom),
            imePx = RawInsetsPx(ime.left, ime.top, ime.right, ime.bottom),
            imeVisible = imeVisible,
            systemGesturesPx = RawInsetsPx(gestures.left, gestures.top, gestures.right, gestures.bottom),
        )
        lastRawInsets = cached

        val osShrunk = currentOsAlreadyShrunkPx()
        lastMeasuredShrunkPx = osShrunk

        if (mode == Mode.FALLBACK) {
            resetViewPaddingIfNeeded(view)
            fallbackInsetsCallback?.invoke(
                FallbackInsetsSnapshot(
                    systemBarsAndCutoutPx = cached.systemBarsAndCutoutPx,
                    imePx = cached.imePx,
                    imeVisible = cached.imeVisible,
                    osAlreadyShrunkPx = osShrunk,
                ),
            )
            return insets
        }

        val density = currentDensity()
        val plan = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = cached.systemBarsAndCutoutPx,
            imePx = cached.imePx,
            imeVisible = cached.imeVisible,
            systemGesturesPx = cached.systemGesturesPx,
            density = density,
            osAlreadyShrunkPx = osShrunk,
        )

        applyWebViewPlanToViewAndJs(view, plan, density)

        return buildChildInsetsForWebView(insets, plan)
    }

    private fun recomputeFromCachedInsets() {
        val cached = lastRawInsets ?: return
        val root = contentRoot ?: return
        val osShrunk = currentOsAlreadyShrunkPx()
        lastMeasuredShrunkPx = osShrunk

        if (mode == Mode.FALLBACK) {
            resetViewPaddingIfNeeded(root)
            fallbackInsetsCallback?.invoke(
                FallbackInsetsSnapshot(
                    systemBarsAndCutoutPx = cached.systemBarsAndCutoutPx,
                    imePx = cached.imePx,
                    imeVisible = cached.imeVisible,
                    osAlreadyShrunkPx = osShrunk,
                ),
            )
            return
        }

        val density = currentDensity()
        val plan = SystemUiCore.computeWebViewInsetsPlan(
            systemBarsAndCutoutPx = cached.systemBarsAndCutoutPx,
            imePx = cached.imePx,
            imeVisible = cached.imeVisible,
            systemGesturesPx = cached.systemGesturesPx,
            density = density,
            osAlreadyShrunkPx = osShrunk,
        )
        applyWebViewPlanToViewAndJs(root, plan, density)
    }

    private fun applyWebViewPlanToViewAndJs(
        view: View,
        plan: WebViewInsetsPlan,
        density: Float,
    ) {
        if (
            view.paddingLeft != 0 ||
            view.paddingTop != 0 ||
            view.paddingRight != 0 ||
            view.paddingBottom != plan.contentBottomPaddingPx
        ) {
            view.setPadding(0, 0, 0, plan.contentBottomPaddingPx)
        }

        val webView = attachedWebView
        val attempt = injectionCoordinator.onInsetsUpdated(plan)
        if (webView != null && attempt != null) {
            executeInjectionAttempt(webView, attempt)
        }

        if (plan != lastLoggedPlan) {
            lastLoggedPlan = plan
            PerfTracker.log(
                "systemui.insets",
                activityId = activityIdProvider(),
                webViewId = webViewIdProvider(),
                "density" to SystemUiCore.formatCssNumber(density.toDouble()),
                "safeTop" to SystemUiCore.formatCssNumber(plan.safeAreaCss.top),
                "safeRight" to SystemUiCore.formatCssNumber(plan.safeAreaCss.right),
                "safeBottom" to SystemUiCore.formatCssNumber(plan.safeAreaCss.bottom),
                "safeLeft" to SystemUiCore.formatCssNumber(plan.safeAreaCss.left),
                "gestL" to SystemUiCore.formatCssNumber(plan.gestureExclusionCss.left),
                "gestR" to SystemUiCore.formatCssNumber(plan.gestureExclusionCss.right),
                "imeVis" to plan.imeVisible,
                "imeDocked" to plan.imeDocked,
                "imePadPx" to plan.contentBottomPaddingPx,
                "osShrunkB" to plan.osAlreadyShrunkPx.bottom,
            )
        }
    }

    private fun buildChildInsetsForWebView(
        insets: WindowInsetsCompat,
        plan: WebViewInsetsPlan,
    ): WindowInsetsCompat {
        if (plan.contentBottomPaddingPx <= 0 && !plan.shouldClearChildImeInsets) {
            return insets
        }

        // contentRoot の bottom パディングで吸収した IME 高さを inset() で差し引く（API 24〜36 共通）
        val insetted = if (plan.contentBottomPaddingPx > 0) {
            insets.inset(0, 0, 0, plan.contentBottomPaddingPx)
        } else {
            insets
        }

        // WebView >= 139 は Type.ime() を受け取ると visualViewport を追加縮小するため、
        // API 29+ では Type.ime() を明示的に 0 / 非可視にして二重縮小を防ぐ（CONSUMED は返さない）
        if (plan.shouldClearChildImeInsets && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return WindowInsetsCompat.Builder(insetted)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
                .setVisible(WindowInsetsCompat.Type.ime(), false)
                .build()
        }

        return insetted
    }

    private fun executeInjectionAttempt(webView: WebView, attempt: InsetsInjectionAttempt) {
        if (isDisposed || webView !== attachedWebView) {
            return
        }
        val script = SystemUiCore.buildWebViewInsetsScript(attempt.plan)
        try {
            webView.evaluateJavascript(script) { rawResult ->
                if (isDisposed || webView !== attachedWebView) {
                    return@evaluateJavascript
                }
                val applied = SystemUiCore.isEvaluateResultApplied(rawResult)
                when (val followUp = injectionCoordinator.onInjectionResult(attempt, applied)) {
                    is InsetsInjectionFollowUp.None -> Unit
                    is InsetsInjectionFollowUp.InjectNow -> {
                        executeInjectionAttempt(webView, followUp.attempt)
                    }
                    is InsetsInjectionFollowUp.ScheduleRetry -> {
                        scheduleDomRetry(webView, followUp.attempt, followUp.delayMs)
                    }
                }
            }
        } catch (_: Exception) {
            // 破棄直前の WebView への評価失敗は復旧を妨げず無視
        }
    }

    private fun scheduleDomRetry(
        webView: WebView,
        scheduledAttempt: InsetsInjectionAttempt,
        delayMs: Long,
    ) {
        cancelPendingRetry()
        val runnable = Runnable {
            pendingRetryRunnable = null
            if (isDisposed || webView !== attachedWebView) {
                return@Runnable
            }
            val due = injectionCoordinator.onScheduledRetryDue(scheduledAttempt)
            if (due != null) {
                executeInjectionAttempt(webView, due)
            }
        }
        pendingRetryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingRetry() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
    }

    private fun currentDensity(): Float {
        return activity?.resources?.displayMetrics?.density ?: 1f
    }

    private fun currentOsAlreadyShrunkPx(): RawInsetsPx {
        val decor = activity?.window?.decorView ?: return RawInsetsPx.ZERO
        val root = contentRoot ?: return RawInsetsPx.ZERO
        return measureOsAlreadyShrunkPx(decor, root)
    }

    /**
     * DecorView に対する contentRoot の実位置・サイズ差を計測し、
     * API 24〜29 や OEM 側の adjustResize / fitsSystemWindows による事前縮小量を検出する。
     * contentRoot 自身の padding は height に含まれるため自己発振しない。
     */
    private fun measureOsAlreadyShrunkPx(decorView: View, root: View): RawInsetsPx {
        val decorW = decorView.width
        val decorH = decorView.height
        val rootW = root.width
        val rootH = root.height
        if (decorW <= 0 || decorH <= 0 || rootW <= 0 || rootH <= 0) {
            return RawInsetsPx.ZERO
        }
        root.getLocationInWindow(locationScratch)
        val rootLeft = locationScratch[0]
        val rootTop = locationScratch[1]
        val rootRight = rootLeft + rootW
        val rootBottom = rootTop + rootH

        return RawInsetsPx(
            left = rootLeft.coerceAtLeast(0),
            top = rootTop.coerceAtLeast(0),
            right = (decorW - rootRight).coerceAtLeast(0),
            bottom = (decorH - rootBottom).coerceAtLeast(0),
        )
    }

    /**
     * API 24〜29 で AppCompat の action_bar_root 等の中間コンテナが fitsSystemWindows=true のまま
     * WindowInsets を消費・パディングしてしまう挙動を抑止し、Edge-to-Edge を一貫有効化する。
     */
    private fun clearIntermediateFitsSystemWindows(decorView: View, root: View) {
        var parent = root.parent
        while (parent is View && parent !== decorView) {
            if (parent.fitsSystemWindows) {
                parent.fitsSystemWindows = false
            }
            resetViewPaddingIfNeeded(parent)
            parent = parent.parent
        }
    }

    private fun resetViewPaddingIfNeeded(view: View) {
        if (
            view.paddingLeft != 0 ||
            view.paddingTop != 0 ||
            view.paddingRight != 0 ||
            view.paddingBottom != 0
        ) {
            view.setPadding(0, 0, 0, 0)
        }
    }

    private fun applyCutoutMode(window: Window, policy: DisplayCutoutPolicy) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return
        }
        val desired = when (policy) {
            DisplayCutoutPolicy.ALWAYS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else {
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            DisplayCutoutPolicy.SHORT_EDGES -> {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            DisplayCutoutPolicy.NONE -> return
        }
        val attrs = window.attributes
        if (attrs.layoutInDisplayCutoutMode != desired) {
            attrs.layoutInDisplayCutoutMode = desired
            window.attributes = attrs
        }
    }

    @Suppress("DEPRECATION")
    private fun applyLegacyBarColors(window: Window, statusBarColor: Int, navigationBarColor: Int) {
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        window.clearFlags(
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
        )
        window.statusBarColor = statusBarColor
        window.navigationBarColor = navigationBarColor
    }

    @Suppress("DEPRECATION")
    private fun applyContrastEnforcement(window: Window, resolved: ResolvedSystemUiAppearance) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.isStatusBarContrastEnforced = resolved.enforceStatusBarContrast
        }
        window.isNavigationBarContrastEnforced = resolved.enforceNavigationBarContrast
    }
}
