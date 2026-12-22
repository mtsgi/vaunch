package com.mtsgi.vaunch

import android.content.res.Configuration
import android.graphics.PixelFormat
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
 * Vaunch の Edge-to-Edge・WindowInsets・システムバー配色・壁紙透過ウィンドウ・WebView CSS 安全領域注入を一元管理するコントローラ。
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

    private data class ChildInsetsDispatchState(
        val rawInsets: CachedRawInsets,
        val contentBottomPaddingPx: Int,
        val childInsetsConsumePx: RawInsetsPx,
        val shouldClearChildImeInsets: Boolean,
    )

    private val injectionCoordinator = InsetsInjectionCoordinator()
    private val windowShrinkTracker = OsWindowShrinkTracker()
    private val locationScratch = IntArray(2)
    private val decorScreenScratch = IntArray(2)

    private var activity: AppCompatActivity? = null
    private var contentRoot: ViewGroup? = null
    private var installedDecorView: View? = null
    private var attachedWebView: WebView? = null
    private var mode: Mode = Mode.WEBVIEW
    private var isInstalled: Boolean = false
    private var isDisposed: Boolean = false

    private var themeMode: SystemUiThemeMode = SystemUiThemeMode.SYSTEM
    private var surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID
    private var showWallpaperFlagOverride: Boolean? = null
    private var windowFormatTranslucentOverride: Boolean? = null
    private var lightStatusBarIconsOverride: Boolean? = null
    private var lightNavigationBarIconsOverride: Boolean? = null
    private var enforceNavigationBarContrastOverride: Boolean? = null

    private var appliedWindowFormatTranslucent: Boolean = false
    private var lastEffectiveSurfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID
    private var wallpaperRuntimeErrorCallback: ((WallpaperUnavailableReason) -> Unit)? = null

    private var lastConfig: Configuration? = null
    private var lastRawInsets: CachedRawInsets? = null
    private var lastWindowInsetsCompat: WindowInsetsCompat? = null
    private var lastDispatchedChildState: ChildInsetsDispatchState? = null
    private var lastLoggedAppearance: ResolvedSystemUiAppearance? = null
    private var lastLoggedPlan: WebViewInsetsPlan? = null
    private var lastMeasuredShrunkPx: RawInsetsPx = RawInsetsPx.ZERO

    private var fallbackInsetsCallback: ((FallbackInsetsSnapshot) -> Unit)? = null
    private var pendingRetryRunnable: Runnable? = null

    private val layoutChangeListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        val root = contentRoot ?: return@OnLayoutChangeListener
        val decor = activity?.window?.decorView ?: return@OnLayoutChangeListener
        val imeVisible = lastRawInsets?.imeVisible
            ?: (ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true)
        val currentShrunk = measureOsAlreadyShrunkPx(decor, root, imeVisible)
        if (currentShrunk != lastMeasuredShrunkPx) {
            lastMeasuredShrunkPx = currentShrunk
            recomputeFromCachedInsets(precomputedShrunk = currentShrunk)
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
            installedDecorView = window.decorView
            ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
                handleApplyWindowInsets(view, insets)
            }
            root.addOnLayoutChangeListener(layoutChangeListener)
            window.decorView.addOnLayoutChangeListener(layoutChangeListener)
        }

        applyAppearance(config, force = true)
        ViewCompat.requestApplyInsets(root)
    }

    /**
     * Bridge.loadWebView() より前段で WebView 背景色を同期し、ダーク起動時の白フラッシュや
     * 壁紙起動時の不透明中間レイヤによる遮蔽を防ぐ。
     */
    fun applyInitialWebViewBackground(webView: WebView, config: Configuration) {
        if (isDisposed) {
            return
        }
        val resolved = resolveAppearanceFor(config)
        webView.setBackgroundColor(resolved.webViewBackgroundColor)
        if (resolved.surfaceMode == SystemUiSurfaceMode.WALLPAPER) {
            val decorView = activity?.window?.decorView
            clearIntermediateBackgrounds(decorView, contentRoot, webView)
        }
    }

    fun attachWebView(webView: WebView, config: Configuration) {
        if (isDisposed) {
            return
        }
        cancelPendingRetry()
        mode = Mode.WEBVIEW
        fallbackInsetsCallback = null
        attachedWebView = webView
        lastDispatchedChildState = null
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
        lastDispatchedChildState = null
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
        lastDispatchedChildState = null
        injectionCoordinator.onWebViewDetached()
        mode = Mode.FALLBACK
        fallbackInsetsCallback = onInsetsChanged
        lastConfig = Configuration(config)

        activity?.window?.decorView?.let { resetViewPaddingIfNeeded(it) }
        contentRoot?.let { resetViewPaddingIfNeeded(it) }
        applyAppearance(config, force = true)

        val cached = lastRawInsets
        if (cached != null) {
            val shrunk = currentOsAlreadyShrunkPx(imeVisible = cached.imeVisible)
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

    fun setWallpaperRuntimeErrorCallback(callback: ((WallpaperUnavailableReason) -> Unit)?) {
        wallpaperRuntimeErrorCallback = callback
    }

    fun currentEffectiveSurfaceMode(): SystemUiSurfaceMode = lastEffectiveSurfaceMode

    /**
     * 外観設定 (#9) による明示テーマモード（SYSTEM / LIGHT / DARK）を即時適用する。
     * Activity や WebView を再生成せず、ウィンドウ背景・WebView 背景・システムバーのみ更新する。
     */
    fun setThemeMode(mode: SystemUiThemeMode, forceSync: Boolean = false) {
        if (isDisposed) {
            return
        }
        val changed = this.themeMode != mode
        this.themeMode = mode
        if (!changed && !forceSync) {
            return
        }
        val config = lastConfig ?: activity?.resources?.configuration ?: return
        applyAppearance(config, force = true)
    }

    /**
     * テーマ・壁紙サーフェス・システムバー制御を 1 回の applyAppearance で原子的に適用し、
     * 実際に適用された実効サーフェスモード（SOLID / WALLPAPER）を返す。
     */
    fun setAppearanceAndSurface(
        themeMode: SystemUiThemeMode,
        surfaceMode: SystemUiSurfaceMode,
        showWallpaperFlagOverride: Boolean?,
        windowFormatTranslucentOverride: Boolean?,
        lightStatusBarIconsOverride: Boolean?,
        lightNavigationBarIconsOverride: Boolean?,
        enforceNavigationBarContrastOverride: Boolean?,
    ): SystemUiSurfaceMode {
        if (isDisposed) {
            return SystemUiSurfaceMode.SOLID
        }
        this.themeMode = themeMode
        this.surfaceMode = surfaceMode
        this.showWallpaperFlagOverride = showWallpaperFlagOverride
        this.windowFormatTranslucentOverride = windowFormatTranslucentOverride
        this.lightStatusBarIconsOverride = lightStatusBarIconsOverride
        this.lightNavigationBarIconsOverride = lightNavigationBarIconsOverride
        this.enforceNavigationBarContrastOverride = enforceNavigationBarContrastOverride
        val config = lastConfig ?: activity?.resources?.configuration ?: return lastEffectiveSurfaceMode
        return applyAppearance(config, force = true)
    }

    /**
     * 壁紙モード・システムバー個別明暗・透過フラグのオーバーライドを更新する。
     */
    fun setSurfaceOverrides(
        surfaceMode: SystemUiSurfaceMode = this.surfaceMode,
        lightStatusBarIconsOverride: Boolean? = this.lightStatusBarIconsOverride,
        lightNavigationBarIconsOverride: Boolean? = this.lightNavigationBarIconsOverride,
        enforceNavigationBarContrastOverride: Boolean? = this.enforceNavigationBarContrastOverride,
        showWallpaperFlagOverride: Boolean? = this.showWallpaperFlagOverride,
        windowFormatTranslucentOverride: Boolean? = this.windowFormatTranslucentOverride,
    ): SystemUiSurfaceMode {
        if (isDisposed) {
            return SystemUiSurfaceMode.SOLID
        }
        this.surfaceMode = surfaceMode
        this.showWallpaperFlagOverride = showWallpaperFlagOverride
        this.windowFormatTranslucentOverride = windowFormatTranslucentOverride
        this.lightStatusBarIconsOverride = lightStatusBarIconsOverride
        this.lightNavigationBarIconsOverride = lightNavigationBarIconsOverride
        this.enforceNavigationBarContrastOverride = enforceNavigationBarContrastOverride
        val config = lastConfig ?: activity?.resources?.configuration ?: return lastEffectiveSurfaceMode
        return applyAppearance(config, force = true)
    }

    fun dispose() {
        isDisposed = true
        cancelPendingRetry()
        attachedWebView = null
        fallbackInsetsCallback = null
        wallpaperRuntimeErrorCallback = null
        injectionCoordinator.onWebViewDetached()
        contentRoot?.let { root ->
            ViewCompat.setOnApplyWindowInsetsListener(root, null)
            root.removeOnLayoutChangeListener(layoutChangeListener)
        }
        installedDecorView?.removeOnLayoutChangeListener(layoutChangeListener)
        installedDecorView = null
        lastRawInsets = null
        lastWindowInsetsCompat = null
        lastDispatchedChildState = null
        lastMeasuredShrunkPx = RawInsetsPx.ZERO
        windowShrinkTracker.reset()
        contentRoot = null
        activity = null
        isInstalled = false
    }

    private fun resolveAppearanceFor(config: Configuration): ResolvedSystemUiAppearance {
        val systemIsDark = PerfDiagnostics.isNightModeUiMode(config.uiMode)
        val isDark = SystemUiCore.resolveEffectiveDark(themeMode, systemIsDark)
        val spec = if (mode == Mode.FALLBACK) {
            // ネイティブフォールバック UI は常に不透明な単色テーマ背景で描画し、壁紙透過・フラグをすべて解除する
            SystemUiAppearanceSpec(
                isDark = isDark,
                surfaceMode = SystemUiSurfaceMode.SOLID,
                showWallpaperFlagOverride = false,
                windowFormatTranslucentOverride = false,
                lightStatusBarIconsOverride = null,
                lightNavigationBarIconsOverride = null,
                enforceNavigationBarContrastOverride = null,
            )
        } else {
            SystemUiAppearanceSpec(
                isDark = isDark,
                surfaceMode = surfaceMode,
                showWallpaperFlagOverride = showWallpaperFlagOverride,
                windowFormatTranslucentOverride = windowFormatTranslucentOverride,
                lightStatusBarIconsOverride = lightStatusBarIconsOverride,
                lightNavigationBarIconsOverride = lightNavigationBarIconsOverride,
                enforceNavigationBarContrastOverride = enforceNavigationBarContrastOverride,
            )
        }
        return SystemUiCore.resolveAppearance(Build.VERSION.SDK_INT, spec)
    }

    private fun applyAppearance(config: Configuration, force: Boolean): SystemUiSurfaceMode {
        val hostActivity = activity ?: return lastEffectiveSurfaceMode
        val window = hostActivity.window ?: return lastEffectiveSurfaceMode
        var resolved = resolveAppearanceFor(config)

        if (!force && resolved == lastLoggedAppearance) {
            return lastEffectiveSurfaceMode
        }

        val attemptedWallpaperWindow =
            resolved.surfaceMode == SystemUiSurfaceMode.WALLPAPER ||
                resolved.showWallpaperFlag ||
                resolved.windowFormatTranslucent

        var wallpaperWindowFailed = false
        try {
            applyWallpaperWindowState(window, resolved)
        } catch (error: Throwable) {
            wallpaperWindowFailed = true
            PerfTracker.log(
                "systemui.wallpaperError",
                activityId = activityIdProvider(),
                webViewId = webViewIdProvider(),
                "api" to resolved.apiLevel,
                "error" to error.javaClass.simpleName,
            )
        }

        if (wallpaperWindowFailed && attemptedWallpaperWindow) {
            // ウィンドウ透過の適用に失敗した場合は即座に不透明な単色背景へロールバックし、Web 側へ同期する
            surfaceMode = SystemUiSurfaceMode.SOLID
            showWallpaperFlagOverride = false
            windowFormatTranslucentOverride = false
            lightStatusBarIconsOverride = null
            lightNavigationBarIconsOverride = null
            enforceNavigationBarContrastOverride = null
            resolved = resolveAppearanceFor(config)
            try {
                window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
            } catch (_: Throwable) {
                // ロールバック時の副次例外は無視
            }
            try {
                window.setFormat(PixelFormat.OPAQUE)
            } catch (_: Throwable) {
                // ロールバック時の副次例外は無視
            }
            appliedWindowFormatTranslucent = false
            wallpaperRuntimeErrorCallback?.invoke(WallpaperUnavailableReason.WINDOW_ERROR)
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
            if (resolved.surfaceMode == SystemUiSurfaceMode.WALLPAPER) {
                clearIntermediateBackgrounds(decorView, contentRoot, attachedWebView)
            }
            attachedWebView?.setBackgroundColor(resolved.webViewBackgroundColor)
            if (resolved.surfaceMode == SystemUiSurfaceMode.WALLPAPER) {
                attachedWebView?.invalidate()
                decorView.invalidate()
            }
        }

        lastEffectiveSurfaceMode = resolved.surfaceMode

        if (resolved != lastLoggedAppearance) {
            lastLoggedAppearance = resolved
            PerfTracker.log(
                "systemui.appearance",
                activityId = activityIdProvider(),
                webViewId = webViewIdProvider(),
                "api" to resolved.apiLevel,
                "mode" to mode.name.lowercase(),
                "themeMode" to themeMode.id,
                "surface" to resolved.surfaceMode.name.lowercase(),
                "showWp" to resolved.showWallpaperFlag,
                "translucent" to resolved.windowFormatTranslucent,
                "wpTouchOff" to resolved.disableWallpaperTouchEvents,
                "dark" to resolved.isDark,
                "lightStatus" to resolved.lightStatusBarIcons,
                "lightNav" to resolved.lightNavigationBarIcons,
                "navContrast" to resolved.enforceNavigationBarContrast,
                "cutout" to resolved.cutoutPolicy.name.lowercase(),
            )
        }
        return resolved.surfaceMode
    }

    private fun applyWallpaperWindowState(window: Window, resolved: ResolvedSystemUiAppearance) {
        val currentFormat = window.attributes.format
        if (resolved.windowFormatTranslucent) {
            if (currentFormat != PixelFormat.TRANSLUCENT) {
                window.setFormat(PixelFormat.TRANSLUCENT)
            }
            appliedWindowFormatTranslucent = true
        } else if (appliedWindowFormatTranslucent || currentFormat == PixelFormat.TRANSLUCENT) {
            window.setFormat(PixelFormat.OPAQUE)
            appliedWindowFormatTranslucent = false
        }

        val currentHasWallpaperFlag =
            (window.attributes.flags and WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER) != 0
        if (resolved.showWallpaperFlag && !currentHasWallpaperFlag) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        } else if (!resolved.showWallpaperFlag && currentHasWallpaperFlag) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && resolved.disableWallpaperTouchEvents) {
            val attrs = window.attributes
            if (attrs.areWallpaperTouchEventsEnabled()) {
                attrs.setWallpaperTouchEventsEnabled(false)
                window.attributes = attrs
            }
        }
    }

    /**
     * 壁紙透過表示時に DecorView 〜 contentRoot 〜 WebView 間のコンテナ背景（Capacitor CoordinatorLayout 等）が
     * OS 壁紙を覆い隠さないよう透過（background = null）に揃える。
     */
    private fun clearIntermediateBackgrounds(decorView: View?, root: View?, webView: WebView?) {
        var rootNode: View? = root
        while (rootNode != null && rootNode !== decorView) {
            if (rootNode.background != null) {
                rootNode.background = null
            }
            rootNode = rootNode.parent as? View
        }
        var parent = webView?.parent
        while (parent is View && parent !== decorView) {
            if (parent.background != null) {
                parent.background = null
            }
            parent = parent.parent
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
        lastWindowInsetsCompat = insets

        val osShrunk = currentOsAlreadyShrunkPx(imeVisible = cached.imeVisible)
        lastMeasuredShrunkPx = osShrunk

        if (mode == Mode.FALLBACK) {
            lastDispatchedChildState = null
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

        val childInsets = buildChildInsetsForWebView(insets, plan)
        lastDispatchedChildState = ChildInsetsDispatchState(
            rawInsets = cached,
            contentBottomPaddingPx = plan.contentBottomPaddingPx,
            childInsetsConsumePx = plan.childInsetsConsumePx,
            shouldClearChildImeInsets = plan.shouldClearChildImeInsets,
        )
        return childInsets
    }

    private fun recomputeFromCachedInsets(precomputedShrunk: RawInsetsPx? = null) {
        val cached = lastRawInsets ?: return
        val root = contentRoot ?: return
        val osShrunk = precomputedShrunk ?: currentOsAlreadyShrunkPx(imeVisible = cached.imeVisible)
        lastMeasuredShrunkPx = osShrunk

        if (mode == Mode.FALLBACK) {
            lastDispatchedChildState = null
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

        val cachedCompat = lastWindowInsetsCompat ?: return
        dispatchChildInsetsIfNeeded(root, cachedCompat, cached, plan)
    }

    private fun dispatchChildInsetsIfNeeded(
        root: ViewGroup,
        rawCompat: WindowInsetsCompat,
        cached: CachedRawInsets,
        plan: WebViewInsetsPlan,
    ) {
        val nextState = ChildInsetsDispatchState(
            rawInsets = cached,
            contentBottomPaddingPx = plan.contentBottomPaddingPx,
            childInsetsConsumePx = plan.childInsetsConsumePx,
            shouldClearChildImeInsets = plan.shouldClearChildImeInsets,
        )
        if (nextState == lastDispatchedChildState) {
            return
        }
        lastDispatchedChildState = nextState
        val childInsets = buildChildInsetsForWebView(rawCompat, plan)
        for (i in 0 until root.childCount) {
            ViewCompat.dispatchApplyWindowInsets(root.getChildAt(i), childInsets)
        }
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
        val consume = plan.childInsetsConsumePx
        val hasConsume = consume.left > 0 || consume.top > 0 || consume.right > 0 || consume.bottom > 0
        if (!hasConsume && !plan.shouldClearChildImeInsets) {
            return insets
        }

        // OS 側の事前縮小分と contentRoot の bottom パディングで吸収した分を inset() で差し引く（API 24〜36 共通）
        val insetted = if (hasConsume) {
            insets.inset(consume.left, consume.top, consume.right, consume.bottom)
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
        cancelPendingRetry()
        dispatchInsetsInjectionAttempt(
            coordinator = injectionCoordinator,
            attempt = attempt,
            isTargetUsable = { isWebViewUsable(webView) },
            evaluateJs = { script, onResult ->
                webView.evaluateJavascript(script) { rawResult ->
                    onResult(rawResult)
                }
            },
            scheduleRetry = { scheduledAttempt, delayMs ->
                scheduleDomRetry(webView, scheduledAttempt, delayMs)
            },
        )
    }

    private fun scheduleDomRetry(
        webView: WebView,
        scheduledAttempt: InsetsInjectionAttempt,
        delayMs: Long,
    ) {
        cancelPendingRetry()
        if (!isWebViewUsable(webView)) {
            injectionCoordinator.onScheduledRetryAborted(scheduledAttempt)
            return
        }
        val runnable = Runnable {
            pendingRetryRunnable = null
            if (!isWebViewUsable(webView)) {
                injectionCoordinator.onScheduledRetryAborted(scheduledAttempt)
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

    private fun isWebViewUsable(webView: WebView): Boolean {
        if (isDisposed || webView !== attachedWebView) {
            return false
        }
        val host = activity ?: return false
        if (host.isFinishing || host.isDestroyed) {
            return false
        }
        return webView.parent != null
    }

    private fun cancelPendingRetry() {
        pendingRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRetryRunnable = null
    }

    private fun currentDensity(): Float {
        return activity?.resources?.displayMetrics?.density ?: 1f
    }

    private fun currentOsAlreadyShrunkPx(imeVisible: Boolean): RawInsetsPx {
        val decor = activity?.window?.decorView ?: return RawInsetsPx.ZERO
        val root = contentRoot ?: return RawInsetsPx.ZERO
        return measureOsAlreadyShrunkPx(decor, root, imeVisible)
    }

    /**
     * DecorView と contentRoot の実位置・サイズ差に加え、OS 側で DecorView と contentRoot の
     * 双方が同時に縮小された場合（API 24〜29 の adjustResize や OEM 実装）も計測して返す。
     * contentRoot 自身の padding は height に含まれるため自己発振しない。
     */
    private fun measureOsAlreadyShrunkPx(
        decorView: View,
        root: View,
        imeVisible: Boolean,
    ): RawInsetsPx {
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

        val hostActivity = activity
        val config = lastConfig ?: hostActivity?.resources?.configuration
        val baselineKey = if (config != null) {
            WindowShrinkBaselineKey(
                decorWidthPx = decorW,
                screenWidthDp = config.screenWidthDp,
                screenHeightDp = config.screenHeightDp,
                orientation = config.orientation,
                densityDpi = config.densityDpi,
                isInMultiWindowMode = hostActivity?.isInMultiWindowMode == true,
            )
        } else {
            null
        }

        val windowBoundsRect = if (hostActivity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = hostActivity.windowManager.currentWindowMetrics.bounds
            WindowRectPx(bounds.left, bounds.top, bounds.right, bounds.bottom)
        } else {
            null
        }

        val decorScreenRect = if (windowBoundsRect != null && decorView.isAttachedToWindow) {
            decorView.getLocationOnScreen(decorScreenScratch)
            val decorScreenLeft = decorScreenScratch[0]
            val decorScreenTop = decorScreenScratch[1]
            WindowRectPx(
                left = decorScreenLeft,
                top = decorScreenTop,
                right = decorScreenLeft + decorW,
                bottom = decorScreenTop + decorH,
            )
        } else {
            null
        }

        return windowShrinkTracker.measure(
            WindowShrinkMeasurementInput(
                decorWidthPx = decorW,
                decorHeightPx = decorH,
                contentLeftInWindowPx = rootLeft,
                contentTopInWindowPx = rootTop,
                contentWidthPx = rootW,
                contentHeightPx = rootH,
                imeVisible = imeVisible,
                baselineKey = baselineKey,
                decorScreenRectPx = decorScreenRect,
                windowBoundsRectPx = windowBoundsRect,
            ),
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
