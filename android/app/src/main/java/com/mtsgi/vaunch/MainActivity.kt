package com.mtsgi.vaunch

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.getcapacitor.BridgeActivity
import com.getcapacitor.WebViewListener
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : BridgeActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pageStartSeq = AtomicInteger(0)

    private var activityId: String = "-"
    private var webViewId: String = "-"

    internal fun getActivityInstanceId(): String = activityId
    private val systemUiController = SystemUiController(
        mainHandler = mainHandler,
        activityIdProvider = { activityId },
        webViewIdProvider = { webViewId },
    )

    private var createdAtElapsedMs: Long = 0L
    private var isInOnCreate: Boolean = false
    private var resumeSeq: Int = 0
    private var lastPauseElapsedMs: Long = 0L
    private var lastStopElapsedMs: Long = 0L
    private var lastRuntimeNewIntentElapsedMs: Long = 0L
    private var lastConfiguration: Configuration? = null

    private var startInFallbackMode: Boolean = false
    private var isShowingFallbackUi: Boolean = false
    private var fallbackViewRefs: FallbackViewRefs? = null
    private var appearancePreference: NativeAppearancePreference = NativeAppearancePreference()
    private var appearanceLoadedFromStore: Boolean = false
    private val wallpaperRuntimeState = WallpaperRuntimeFailureState()
    private var wallpaperMonitor: WallpaperMonitor? = null
    private var bootAppearanceScriptHandler: ScriptHandler? = null
    private var bootAppearanceScriptSupported: Boolean = false
    private var bootAppearanceScriptOrigins: Set<String> = emptySet()
    private var pendingRendererRecovery: Boolean = false
    private var pendingRendererDidCrash: Boolean = false
    private var pendingFallbackUi: Boolean = false
    private var isRecoveringRenderer: Boolean = false
    @Volatile
    private var windowHasFocus: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val startedAt = SystemClock.elapsedRealtime()
        createdAtElapsedMs = startedAt
        isInOnCreate = true

        PerfTracker.initCrashStore(applicationContext)
        startInFallbackMode = PerfTracker.isRendererCrashLoopLocked(startedAt)

        val meta = PerfTracker.registerActivityCreated(System.identityHashCode(this), startedAt)
        activityId = meta.activityId
        PerfTracker.resetHomeIntentForActivity(activityId)

        val launchIntent = intent
        val isHome = launchIntent?.hasCategory(Intent.CATEGORY_HOME) == true
        val isLauncher = launchIntent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true

        PerfTracker.log(
            "activity.onCreate",
            activityId = activityId,
            webViewId = "-",
            "startKind" to meta.startKind,
            "savedState" to (savedInstanceState != null),
            "taskId" to taskId,
            "isTaskRoot" to isTaskRoot,
            "activeActs" to meta.activeActivitiesNow,
            "isHome" to isHome,
            "isLauncher" to isLauncher,
            "action" to (launchIntent?.action ?: "none"),
            "recovery" to meta.recoveryReason,
            "recoveryAgeMs" to meta.recoveryAgeMs,
            "lastDestroyFinishing" to meta.lastDestroyFinishing,
            "lastDestroyConfig" to meta.lastDestroyConfigChange,
            "lastDestroyAgeMs" to meta.lastDestroyAgeMs,
            "crashLoopLocked" to startInFallbackMode,
            "recentCrashes" to PerfTracker.recentRendererCrashCount(startedAt),
        )

        PackageChangeMonitor.ensureRegistered(applicationContext, source = "activity_create")

        if (!startInFallbackMode) {
            // #2 の起動最適化を維持するため、同期 SharedPreferences 読込より前にバックグラウンド先読みを開始する
            LauncherAppRepository.prefetchOnCreate(applicationContext)
        }

        systemUiController.setWallpaperRuntimeErrorCallback { reason ->
            wallpaperRuntimeState.onWindowError(reason)
            wallpaperMonitor?.recordRuntimeFallback(reason)
        }

        // OS スプラッシュ画面は onCreate() より前に XML テーマ (values / values-night) で描かれるため
        // OS ダークモード連動となる。それ以降のネイティブ起動背景・WebView 背景・システムバー・
        // WebView 初回描画は BridgeActivity.onCreate() -> load() より前に正本から同期復元して整合させる。
        ensureInitialAppearanceLoaded()

        registerPlugin(LauncherPlugin::class.java)
        bridgeBuilder.addWebViewListener(createDiagnosticWebViewListener())

        super.onCreate(savedInstanceState)
        isInOnCreate = false

        lastConfiguration = Configuration(resources.configuration)

        // ホームアプリとしての Back 処理:
        // - フォールバック UI 表示中や Bridge 未接続時は画面維持のみ
        // - IME が可視なら OS/WindowInsetsController で IME のみ閉じる（JS へ伝播しない）
        // - IME 非表示時は LauncherPlugin 経由で JS へ通知し、Activity 自体は終了しない
        // （AppPlugin のコールバックより後に登録されるため、WebView 破棄後も優先して消費される）
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isShowingFallbackUi || bridge == null) {
                        return
                    }
                    val decorView = window?.decorView
                    if (
                        decorView != null &&
                        ViewCompat.getRootWindowInsets(decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
                    ) {
                        WindowCompat.getInsetsController(window, decorView).hide(WindowInsetsCompat.Type.ime())
                        PerfTracker.log(
                            "activity.back",
                            activityId = activityId,
                            webViewId = webViewId,
                            "handledBy" to "ime_hide",
                        )
                        return
                    }
                    val delivered = getLauncherPlugin()?.dispatchBackPressed() == true
                    PerfTracker.log(
                        "activity.back",
                        activityId = activityId,
                        webViewId = webViewId,
                        "handledBy" to if (delivered) "js" else "ignored_no_listener",
                    )
                }
            },
        )

        ensureSystemUiInstalled()

        if (startInFallbackMode) {
            PerfTracker.setActiveContext(activityId, "-", createdAtElapsedMs)
            showNativeFallbackUi(trigger = "startup_crash_loop_lock")
            return
        }

        val currentWebView = bridge?.webView
        if (currentWebView == null) {
            PerfTracker.setActiveContext(activityId, "-", createdAtElapsedMs)
            showNativeFallbackUi(trigger = "webview_unavailable")
            return
        }

        webViewId = PerfTracker.registerWebView(currentWebView)
        PerfTracker.setActiveContext(activityId, webViewId, createdAtElapsedMs)
        systemUiController.attachWebView(currentWebView, resources.configuration)
        mainHandler.post {
            if (!isFinishing && !isDestroyed && !isShowingFallbackUi) {
                // Capacitor SystemBars.initSystemBars() の executeOnMainThread より後に確定再同期する
                systemUiController.syncAppearance(resources.configuration, requestInsets = true)
            }
        }

        val initMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
        val wvVersion = readWebViewVersion()
        val rendererPriority = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PerfDiagnostics.formatRendererPriority(currentWebView.rendererRequestedPriority)
        } else {
            "pre_o"
        }
        val waivedWhenHidden = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            currentWebView.rendererPriorityWaivedWhenNotVisible
        } else {
            null
        }

        PerfTracker.log(
            "webview.init",
            activityId = activityId,
            webViewId = webViewId,
            "initMs" to initMs,
            "wvVersion" to wvVersion,
            "rendererPriority" to rendererPriority,
            "waivedHidden" to waivedWhenHidden,
            "docStartBootScript" to bootAppearanceScriptSupported,
        )
    }

    override fun load() {
        ensureInitialAppearanceLoaded()
        ensureSystemUiInstalled()
        if (startInFallbackMode) {
            // 連続クラッシュ抑止中は Capacitor Bridge / WebView の読み込みをスキップし、
            // ネイティブフォールバック UI で復旧・脱出手段を提供する
            bridge = null
            return
        }
        findViewById<WebView>(com.getcapacitor.android.R.id.webview)?.let { initialWebView ->
            systemUiController.applyInitialWebViewBackground(initialWebView, resources.configuration)
            installOrUpdateDocumentStartAppearanceScript(initialWebView, localUrl = null)
        }
        super.load()
        bridge?.let { currentBridge ->
            currentBridge.setWebViewClient(VaunchBridgeWebViewClient(currentBridge))
            val desiredOrigins = SystemUiCore.buildDocumentStartOriginRules(currentBridge.localUrl)
            if (bootAppearanceScriptSupported && desiredOrigins != bootAppearanceScriptOrigins) {
                installOrUpdateDocumentStartAppearanceScript(
                    currentBridge.webView,
                    localUrl = currentBridge.localUrl,
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        PerfTracker.log(
            "activity.onStart",
            activityId = activityId,
            webViewId = webViewId,
            "pendingRecovery" to pendingRendererRecovery,
            "pendingFallback" to pendingFallbackUi,
            "inFallback" to isShowingFallbackUi,
        )

        if (pendingFallbackUi) {
            pendingFallbackUi = false
            pendingRendererRecovery = false
            showNativeFallbackUi(trigger = "deferred_crash_loop")
            return
        }

        if (pendingRendererRecovery && !isRecoveringRenderer) {
            val nowMs = SystemClock.elapsedRealtime()
            if (PerfTracker.isRendererCrashLoopLocked(nowMs)) {
                pendingRendererRecovery = false
                showNativeFallbackUi(trigger = "deferred_crash_loop_locked")
                return
            }

            pendingRendererRecovery = false
            isRecoveringRenderer = true
            val reason = if (pendingRendererDidCrash) {
                "webview_renderer_gone_crash"
            } else {
                "webview_renderer_gone_oom"
            }
            PerfTracker.log(
                "webview.recoverPending",
                activityId = activityId,
                webViewId = webViewId,
                "didCrash" to pendingRendererDidCrash,
                "reason" to reason,
            )
            PerfTracker.markPendingRecovery(reason, nowMs)
            scheduleSafeRecreate()
            return
        }

        if (!isShowingFallbackUi && bridge != null) {
            // フォアグラウンド復帰時に一度だけ再確認できるよう失敗フラグをクリアする（無限リトライはしない）
            wallpaperRuntimeState.onActivityStart()
            PackageChangeMonitor.onActivityForeground(applicationContext, activityId)
            wallpaperMonitor?.onActivityStart()
        }
    }

    override fun onRestart() {
        super.onRestart()
        PerfTracker.log(
            "activity.onRestart",
            activityId = activityId,
            webViewId = webViewId,
        )
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        val nowMs = SystemClock.elapsedRealtime()
        if (!isInOnCreate) {
            lastRuntimeNewIntentElapsedMs = nowMs
        }

        val isHome = intent.hasCategory(Intent.CATEGORY_HOME)
        val isLauncher = intent.hasCategory(Intent.CATEGORY_LAUNCHER)
        val categories = intent.categories?.sorted()?.joinToString("|") ?: "none"

        PerfTracker.log(
            "activity.onNewIntent",
            activityId = activityId,
            webViewId = webViewId,
            "fromOnCreate" to isInOnCreate,
            "isHome" to isHome,
            "isLauncher" to isLauncher,
            "action" to (intent.action ?: "none"),
            "categories" to categories,
            "taskId" to taskId,
        )

        if (!isInOnCreate && isHome && !isShowingFallbackUi && bridge != null) {
            val seq = PerfTracker.recordHomeIntent(activityId, nowMs)
            val delivered = getLauncherPlugin()?.dispatchHomeIntent(seq) == true
            if (delivered) {
                PerfTracker.markHomeIntentDelivered(seq)
            }
            PerfTracker.log(
                "activity.homeIntent",
                activityId = activityId,
                webViewId = webViewId,
                "seq" to seq,
                "delivered" to delivered,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        PerfTracker.setActiveContext(activityId, webViewId, createdAtElapsedMs)
        resumeSeq += 1
        val nowMs = SystemClock.elapsedRealtime()
        val sinceActMs = (nowMs - createdAtElapsedMs).coerceAtLeast(0L)
        val sincePauseMs = if (lastPauseElapsedMs > 0L) (nowMs - lastPauseElapsedMs).coerceAtLeast(0L) else null
        val sinceStopMs = if (lastStopElapsedMs > 0L) (nowMs - lastStopElapsedMs).coerceAtLeast(0L) else null
        val newIntentAgeMs = if (lastRuntimeNewIntentElapsedMs > 0L) {
            (nowMs - lastRuntimeNewIntentElapsedMs).coerceAtLeast(0L)
        } else {
            null
        }

        PerfTracker.log(
            "activity.onResume",
            activityId = activityId,
            webViewId = webViewId,
            "resumeSeq" to resumeSeq,
            "isNormalReturn" to (resumeSeq > 1),
            "sinceActMs" to sinceActMs,
            "sincePauseMs" to sincePauseMs,
            "sinceStopMs" to sinceStopMs,
            "newIntentAgeMs" to newIntentAgeMs,
            "pendingRecovery" to pendingRendererRecovery,
            "inFallback" to isShowingFallbackUi,
        )

        if (!isShowingFallbackUi && !pendingRendererRecovery && bridge != null) {
            PackageChangeMonitor.onActivityForeground(applicationContext, activityId)
        }
        systemUiController.syncAppearance(resources.configuration, requestInsets = true)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        windowHasFocus = hasFocus
        if (hasFocus && !isFinishing && !isDestroyed) {
            systemUiController.syncAppearance(resources.configuration)
        }
    }

    internal fun isEligibleForUserLaunch(): Boolean {
        return HomeTargetCore.isHostActivityEligibleForUserLaunch(
            isAvailable = !isShowingFallbackUi,
            isFinishing = isFinishing,
            isDestroyed = isDestroyed,
            isResumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            hasWindowFocus = windowHasFocus,
        )
    }

    override fun onPause() {
        lastPauseElapsedMs = SystemClock.elapsedRealtime()
        PerfTracker.log(
            "activity.onPause",
            activityId = activityId,
            webViewId = webViewId,
            "isFinishing" to isFinishing,
        )
        super.onPause()
    }

    override fun onStop() {
        windowHasFocus = false
        lastStopElapsedMs = SystemClock.elapsedRealtime()
        PackageChangeMonitor.onActivityBackground(activityId)
        wallpaperMonitor?.onActivityStop()
        PerfTracker.log(
            "activity.onStop",
            activityId = activityId,
            webViewId = webViewId,
            "isFinishing" to isFinishing,
            "isChangingConfigs" to isChangingConfigurations,
        )
        super.onStop()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        val diffMask = lastConfiguration?.diff(newConfig) ?: 0
        lastConfiguration = Configuration(newConfig)

        PerfTracker.log(
            "activity.onConfigurationChanged",
            activityId = activityId,
            webViewId = webViewId,
            "diff" to PerfDiagnostics.formatConfigDiffFlags(diffMask),
            "diffHex" to "0x${Integer.toHexString(diffMask)}",
            "wDp" to newConfig.screenWidthDp,
            "hDp" to newConfig.screenHeightDp,
            "dpi" to newConfig.densityDpi,
            "ori" to newConfig.orientation,
            "night" to PerfDiagnostics.isNightModeUiMode(newConfig.uiMode),
        )
        super.onConfigurationChanged(newConfig)
        // Capacitor SystemBars.handleOnConfigurationChanged の固定スタイル上書きを同一フレーム内で即時補正し、
        // 新しい density / 向き / 折りたたみ状態に合わせて Insets とフォールバック配色を再同期する
        systemUiController.onConfigurationChanged(newConfig)
        if (isShowingFallbackUi) {
            applyFallbackTheme(newConfig)
        }
    }

    override fun onDestroy() {
        val nowMs = SystemClock.elapsedRealtime()
        val lifetimeMs = (nowMs - createdAtElapsedMs).coerceAtLeast(0L)
        removeDocumentStartAppearanceScript()
        wallpaperMonitor?.dispose()
        wallpaperMonitor = null
        systemUiController.dispose()
        fallbackViewRefs = null
        PackageChangeMonitor.onActivityDestroyed(activityId)
        val remaining = PerfTracker.registerActivityDestroyed(
            activityId = activityId,
            isFinishing = isFinishing,
            isChangingConfigs = isChangingConfigurations,
            nowMs = nowMs,
        )
        PerfTracker.log(
            "activity.onDestroy",
            activityId = activityId,
            webViewId = webViewId,
            "isFinishing" to isFinishing,
            "isChangingConfigs" to isChangingConfigurations,
            "lifetimeMs" to lifetimeMs,
            "activeActsAfter" to remaining,
        )
        super.onDestroy()
    }

    private fun createDiagnosticWebViewListener(): WebViewListener {
        return object : WebViewListener() {
            override fun onPageStarted(webView: WebView) {
                systemUiController.onWebViewPageStarted(webView)
                val seq = pageStartSeq.incrementAndGet()
                val sinceActMs = (SystemClock.elapsedRealtime() - createdAtElapsedMs).coerceAtLeast(0L)
                PerfTracker.log(
                    "webview.pageStarted",
                    activityId = activityId,
                    webViewId = webViewId,
                    "pageStartSeq" to seq,
                    "isReload" to (seq > 1),
                    "sinceActMs" to sinceActMs,
                )
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                systemUiController.onWebViewPageCommitVisible(view)
                val sinceActMs = (SystemClock.elapsedRealtime() - createdAtElapsedMs).coerceAtLeast(0L)
                val appOrigin = bridge?.localUrl
                val isAppOrigin = appOrigin != null && url.startsWith(appOrigin)
                if (isAppOrigin && !bootAppearanceScriptSupported && !isFinishing && !isDestroyed) {
                    try {
                        view.evaluateJavascript(
                            SystemUiCore.buildLegacyBootAppearanceScript(
                                pref = appearancePreference,
                                surfaceMode = bootSurfaceModeForDocumentStart(),
                                wallpaperSupported = wallpaperRuntimeState.bootSupported(),
                            ),
                            null,
                        )
                    } catch (_: Throwable) {
                        // 破棄中 WebView での例外は無視
                    }
                }
                PerfTracker.log(
                    "webview.pageCommitVisible",
                    activityId = activityId,
                    webViewId = webViewId,
                    "pageStartSeq" to pageStartSeq.get(),
                    "isAppOrigin" to isAppOrigin,
                    "sinceActMs" to sinceActMs,
                )
            }

            override fun onPageLoaded(webView: WebView) {
                systemUiController.onWebViewPageLoaded(webView)
                val sinceActMs = (SystemClock.elapsedRealtime() - createdAtElapsedMs).coerceAtLeast(0L)
                PerfTracker.log(
                    "webview.pageLoaded",
                    activityId = activityId,
                    webViewId = webViewId,
                    "pageStartSeq" to pageStartSeq.get(),
                    "sinceActMs" to sinceActMs,
                )
            }

            override fun onReceivedError(webView: WebView) {
                PerfTracker.log(
                    "webview.receivedError",
                    activityId = activityId,
                    webViewId = webViewId,
                    "pageStartSeq" to pageStartSeq.get(),
                )
            }

            override fun onReceivedHttpError(webView: WebView) {
                PerfTracker.log(
                    "webview.receivedHttpError",
                    activityId = activityId,
                    webViewId = webViewId,
                    "pageStartSeq" to pageStartSeq.get(),
                )
            }

            override fun onRenderProcessGone(webView: WebView, detail: RenderProcessGoneDetail): Boolean {
                val nowMs = SystemClock.elapsedRealtime()
                val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    detail.didCrash()
                } else {
                    false
                }
                val priorityAtExit = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    PerfDiagnostics.formatRendererPriority(detail.rendererPriorityAtExit())
                } else {
                    "pre_o"
                }
                val isForeground = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                val previousWebViewId = webViewId

                // Capacitor のライフサイクル (onResume/onPause/onStop/SystemBars Insets 等) が
                // 破棄済み WebView へアクセスしないよう、Bridge と WebView を即座に切り離して破棄する
                teardownDeadBridgeAndWebView(webView)

                val decision = PerfTracker.recordRendererGoneAndDecide(didCrash, nowMs)
                val recentCrashes = PerfTracker.recentRendererCrashCount(nowMs)

                val action = when {
                    isFinishing || isDestroyed -> "ignore_finishing"
                    decision == RendererRecoveryDecision.SHOW_FALLBACK_UI && isForeground -> "show_fallback_now"
                    decision == RendererRecoveryDecision.SHOW_FALLBACK_UI -> "defer_fallback_until_start"
                    isForeground -> "recreate_now"
                    else -> "defer_until_start"
                }

                PerfTracker.log(
                    "webview.renderProcessGone",
                    activityId = activityId,
                    webViewId = previousWebViewId,
                    "didCrash" to didCrash,
                    "priorityAtExit" to priorityAtExit,
                    "isForeground" to isForeground,
                    "recentCrashes" to recentCrashes,
                    "action" to action,
                )

                when (action) {
                    "ignore_finishing" -> Unit
                    "show_fallback_now" -> {
                        pendingRendererRecovery = false
                        pendingFallbackUi = false
                        showNativeFallbackUi(trigger = "renderer_crash_loop")
                    }
                    "defer_fallback_until_start" -> {
                        pendingRendererRecovery = false
                        pendingFallbackUi = true
                    }
                    "recreate_now" -> {
                        if (!isRecoveringRenderer) {
                            isRecoveringRenderer = true
                            val reason = if (didCrash) {
                                "webview_renderer_gone_crash"
                            } else {
                                "webview_renderer_gone_oom"
                            }
                            PerfTracker.markPendingRecovery(reason, nowMs)
                            scheduleSafeRecreate()
                        }
                    }
                    else -> {
                        pendingRendererRecovery = true
                        pendingRendererDidCrash = didCrash
                    }
                }

                // ホームアプリとしてプロセス強制終了→自動再起動による無限ループを防ぐため、常に true を返す
                return true
            }
        }
    }

    /**
     * レンダラー終了済みの WebView とそれに紐づく Capacitor Bridge・SystemUiController の
     * 参照・パディングを安全に解除・破棄する。
     * BridgeActivity の各ライフサイクルは bridge == null ならスキップされるため、破棄済み WebView へのアクセスを防げる。
     */
    private fun teardownDeadBridgeAndWebView(deadWebView: WebView) {
        PackageChangeMonitor.onActivityBackground(activityId)
        wallpaperMonitor?.onWebViewDetached()
        removeDocumentStartAppearanceScript()
        systemUiController.detachWebView()
        val decorView = window?.decorView
        if (decorView != null) {
            ViewCompat.setOnApplyWindowInsetsListener(decorView, null)
            decorView.setPadding(0, 0, 0, 0)
        }

        val deadBridge = bridge
        bridge = null
        webViewId = "-"
        PerfTracker.setActiveContext(activityId, webViewId, createdAtElapsedMs)

        if (deadBridge != null) {
            try {
                deadBridge.onDestroy()
            } catch (_: Exception) {
                // Bridge 破棄中の副次例外は復旧を妨げない
            }
        }

        (deadWebView.parent as? ViewGroup)?.removeView(deadWebView)
        try {
            deadWebView.removeAllViews()
            deadWebView.destroy()
        } catch (_: Exception) {
            // 既に破棄済みの場合は無視
        }
    }

    private fun destroyLingeringWebViews(view: View?) {
        if (view == null) {
            return
        }
        if (view is WebView) {
            (view.parent as? ViewGroup)?.removeView(view)
            try {
                view.removeAllViews()
                view.destroy()
            } catch (_: Exception) {
                // 既に破棄済みの場合は無視
            }
            return
        }
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                destroyLingeringWebViews(view.getChildAt(i))
            }
        }
    }

    /**
     * WebView を使用できない連続クラッシュ抑止時に表示する最小限のネイティブ復旧・脱出 UI。
     * システムのライト／ダーク設定と Edge-to-Edge WindowInsets に追従する。
     */
    private fun showNativeFallbackUi(trigger: String) {
        if (isShowingFallbackUi || isFinishing || isDestroyed) {
            return
        }
        isShowingFallbackUi = true
        ensureInitialAppearanceLoaded()
        ensureSystemUiInstalled()

        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        destroyLingeringWebViews(contentRoot)

        val effectiveDark = resolveEffectiveDark(resources.configuration)
        val palette = SystemUiCore.paletteFor(effectiveDark, appearancePreference.accentColorRgb)

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(palette.backgroundColor)
        }

        val basePadH = dp(20)
        val basePadV = dp(24)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL or Gravity.CENTER_VERTICAL
            setBackgroundColor(palette.backgroundColor)
            setPadding(basePadH, basePadV, basePadH, basePadV)
        }

        val card = MaxWidthLinearLayout(this, maxWidthDp = FALLBACK_CARD_MAX_WIDTH_DP).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = createRoundedDrawable(palette.surfaceColor, palette.borderColor, dp(12).toFloat())
        }

        val titleView = TextView(this).apply {
            text = "Vaunch を復旧できませんでした"
            setTextColor(palette.textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(0, 0, 0, dp(10))
        }

        val messageView = TextView(this).apply {
            text = if (trigger == "webview_unavailable") {
                "WebView を初期化できませんでした。Android System WebView の更新中または無効化により画面を表示できない状態です。\n\n「再試行」で再読み込みするか、ホームアプリ設定から別のホームアプリへ切り替えてください。"
            } else {
                "WebView の描画プロセスが短時間に繰り返し終了したため、クラッシュループを防ぐ目的で自動再読み込みを停止しました。\n\n「再試行」で再読み込みするか、ホームアプリ設定から別のホームアプリへ切り替えてください。"
            }
            setTextColor(palette.mutedTextColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, 0, 0, dp(20))
        }

        val retryButton = createFallbackButton(
            label = "再試行",
            fillColor = palette.accentColor,
            strokeColor = palette.accentColor,
            textColor = palette.accentTextColor,
        ).apply {
            setOnClickListener { button ->
                if (isRecoveringRenderer) {
                    return@setOnClickListener
                }
                isRecoveringRenderer = true
                button.isEnabled = false
                PerfTracker.log(
                    "webview.fallbackAction",
                    activityId = activityId,
                    webViewId = "-",
                    "action" to "retry",
                )
                PerfTracker.clearRendererCrashHistory()
                PerfTracker.markPendingRecovery("manual_fallback_retry", SystemClock.elapsedRealtime())
                scheduleSafeRecreate()
            }
        }

        val homeSettingsButton = createFallbackButton(
            label = "ホームアプリ設定を開く",
            fillColor = palette.backgroundColor,
            strokeColor = palette.borderColor,
            textColor = palette.textColor,
        ).apply {
            setOnClickListener {
                openEscapeSettings(
                    actionName = "open_home_settings",
                    actions = listOf(
                        Settings.ACTION_HOME_SETTINGS,
                        Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS,
                        Settings.ACTION_SETTINGS,
                    ),
                )
            }
        }

        val androidSettingsButton = createFallbackButton(
            label = "Android 設定を開く",
            fillColor = palette.backgroundColor,
            strokeColor = palette.borderColor,
            textColor = palette.textColor,
        ).apply {
            setOnClickListener {
                openEscapeSettings(
                    actionName = "open_settings",
                    actions = listOf(Settings.ACTION_SETTINGS),
                )
            }
        }

        card.addView(titleView)
        card.addView(messageView)
        card.addView(retryButton, createButtonLayoutParams(bottomMarginDp = 10))
        card.addView(homeSettingsButton, createButtonLayoutParams(bottomMarginDp = 10))
        card.addView(androidSettingsButton, createButtonLayoutParams(bottomMarginDp = 0))

        container.addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )
        scrollView.addView(
            container,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ),
        )

        fallbackViewRefs = FallbackViewRefs(
            scrollView = scrollView,
            container = container,
            card = card,
            titleView = titleView,
            messageView = messageView,
            retryButton = retryButton,
            homeSettingsButton = homeSettingsButton,
            androidSettingsButton = androidSettingsButton,
        )

        setContentView(scrollView)
        systemUiController.enterFallbackMode(resources.configuration) { snapshot ->
            val pad = SystemUiCore.computeFallbackPaddingPx(
                baseHorizontalPx = dp(20),
                baseVerticalPx = dp(24),
                systemBarsAndCutoutPx = snapshot.systemBarsAndCutoutPx,
                imePx = snapshot.imePx,
                imeVisible = snapshot.imeVisible,
                osAlreadyShrunkPx = snapshot.osAlreadyShrunkPx,
            )
            if (
                container.paddingLeft != pad.left ||
                container.paddingTop != pad.top ||
                container.paddingRight != pad.right ||
                container.paddingBottom != pad.bottom
            ) {
                container.setPadding(pad.left, pad.top, pad.right, pad.bottom)
            }
        }

        PerfTracker.log(
            "webview.fallbackUiShown",
            activityId = activityId,
            webViewId = "-",
            "trigger" to trigger,
            "recentCrashes" to PerfTracker.recentRendererCrashCount(SystemClock.elapsedRealtime()),
            "dark" to effectiveDark,
            "themeMode" to appearancePreference.themeMode.id,
        )
    }

    private fun applyFallbackTheme(config: Configuration) {
        val refs = fallbackViewRefs ?: return
        val effectiveDark = resolveEffectiveDark(config)
        val palette = SystemUiCore.paletteFor(effectiveDark, appearancePreference.accentColorRgb)
        refs.scrollView.setBackgroundColor(palette.backgroundColor)
        refs.container.setBackgroundColor(palette.backgroundColor)
        refs.card.background = createRoundedDrawable(palette.surfaceColor, palette.borderColor, dp(12).toFloat())
        refs.titleView.setTextColor(palette.textColor)
        refs.messageView.setTextColor(palette.mutedTextColor)
        refs.retryButton.setTextColor(palette.accentTextColor)
        refs.retryButton.background = createRoundedDrawable(palette.accentColor, palette.accentColor, dp(10).toFloat())
        refs.homeSettingsButton.setTextColor(palette.textColor)
        refs.homeSettingsButton.background = createRoundedDrawable(palette.backgroundColor, palette.borderColor, dp(10).toFloat())
        refs.androidSettingsButton.setTextColor(palette.textColor)
        refs.androidSettingsButton.background = createRoundedDrawable(palette.backgroundColor, palette.borderColor, dp(10).toFloat())
    }

    private fun openEscapeSettings(actionName: String, actions: List<String>) {
        var lastError: String? = null
        for ((index, settingsAction) in actions.withIndex()) {
            try {
                val settingsIntent = Intent(settingsAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(settingsIntent)
                PerfTracker.log(
                    "webview.fallbackAction",
                    activityId = activityId,
                    webViewId = "-",
                    "action" to actionName,
                    "ok" to true,
                    "fallbackIdx" to index,
                )
                return
            } catch (e: ActivityNotFoundException) {
                lastError = e.javaClass.simpleName
            } catch (e: SecurityException) {
                lastError = e.javaClass.simpleName
            } catch (e: Exception) {
                lastError = e.javaClass.simpleName
            }
        }
        PerfTracker.log(
            "webview.fallbackAction",
            activityId = activityId,
            webViewId = "-",
            "action" to actionName,
            "ok" to false,
            "error" to (lastError ?: "unknown"),
        )
    }

    private fun createFallbackButton(
        label: String,
        fillColor: Int,
        strokeColor: Int,
        textColor: Int,
    ): Button {
        return Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            minHeight = dp(48)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            background = createRoundedDrawable(fillColor, strokeColor, dp(10).toFloat())
        }
    }

    private fun createRoundedDrawable(fillColor: Int, strokeColor: Int, radiusPx: Float): GradientDrawable {
        return GradientDrawable().apply {
            setColor(fillColor)
            setStroke(dp(1), strokeColor)
            cornerRadius = radiusPx
        }
    }

    private fun createButtonLayoutParams(bottomMarginDp: Int): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply {
            bottomMargin = dp(bottomMarginDp)
        }
    }

    private fun dp(value: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value.toFloat(),
            resources.displayMetrics,
        ).toInt()
    }

    private fun scheduleSafeRecreate() {
        mainHandler.post {
            if (!isFinishing && !isDestroyed) {
                recreate()
            }
        }
    }

    private fun ensureWallpaperMonitor(): WallpaperMonitor {
        val existing = wallpaperMonitor
        if (existing != null) {
            return existing
        }
        val created = WallpaperMonitor(
            context = applicationContext,
            mainHandler = mainHandler,
            activityIdProvider = { activityId },
            webViewIdProvider = { webViewId },
            onSnapshotChanged = { snapshot ->
                if (!isFinishing && !isDestroyed) {
                    val reconciled = wallpaperRuntimeState.reconcileListenerSnapshot(snapshot)
                    if (reconciled != null) {
                        getLauncherPlugin()?.dispatchWallpaperChanged(reconciled)
                    }
                }
            },
        )
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            created.onActivityStart()
        }
        wallpaperMonitor = created
        return created
    }

    private fun bootSurfaceModeForDocumentStart(): SystemUiSurfaceMode {
        val wantWallpaper = !startInFallbackMode &&
            !isShowingFallbackUi &&
            !wallpaperRuntimeState.isWindowFailed() &&
            appearancePreference.background.mode == HomeBackgroundMode.WALLPAPER &&
            wallpaperRuntimeState.bootSupported() == true
        return if (wantWallpaper) SystemUiSurfaceMode.WALLPAPER else SystemUiSurfaceMode.SOLID
    }

    private fun ensureInitialAppearanceLoaded() {
        if (appearanceLoadedFromStore) {
            return
        }
        appearanceLoadedFromStore = true
        val readStartNs = SystemClock.elapsedRealtimeNanos()
        var readFailed = false
        val raw = try {
            SettingsRepository.getStore(applicationContext).loadRawSync()
        } catch (_: Throwable) {
            readFailed = true
            null
        }
        val parseStartNs = SystemClock.elapsedRealtimeNanos()
        appearancePreference = SystemUiCore.parseNativeAppearanceFromSettingsJson(raw)
        val doneNs = SystemClock.elapsedRealtimeNanos()

        if (!startInFallbackMode && appearancePreference.background.mode == HomeBackgroundMode.WALLPAPER) {
            val (supported, reason) = WallpaperMonitor.probeSupportSync(applicationContext)
            wallpaperRuntimeState.recordSyncSupportProbe(supported, reason)
            if (supported) {
                val provisionalUi = WallpaperCore.resolveBootWallpaperUi(
                    background = appearancePreference.background,
                    metrics = WallpaperCore.UNAVAILABLE_COLOR_METRICS,
                )
                val appliedBootSurface = systemUiController.setAppearanceAndSurface(
                    themeMode = appearancePreference.themeMode,
                    surfaceMode = SystemUiSurfaceMode.WALLPAPER,
                    showWallpaperFlagOverride = true,
                    windowFormatTranslucentOverride = true,
                    lightStatusBarIconsOverride = provisionalUi.lightStatusBarIcons,
                    lightNavigationBarIconsOverride = provisionalUi.lightNavigationBarIcons,
                    enforceNavigationBarContrastOverride = provisionalUi.enforceNavigationBarContrast,
                )
                if (appliedBootSurface == SystemUiSurfaceMode.WALLPAPER && !wallpaperRuntimeState.isWindowFailed()) {
                    // 初回の壁紙種別・色情報取得をバックグラウンドで先行開始する
                    ensureWallpaperMonitor().requestSnapshot(
                        refresh = true,
                        source = "boot_prefetch",
                        notifyOnChange = true,
                    )
                }
            } else {
                systemUiController.setAppearanceAndSurface(
                    themeMode = appearancePreference.themeMode,
                    surfaceMode = SystemUiSurfaceMode.SOLID,
                    showWallpaperFlagOverride = false,
                    windowFormatTranslucentOverride = false,
                    lightStatusBarIconsOverride = null,
                    lightNavigationBarIconsOverride = null,
                    enforceNavigationBarContrastOverride = null,
                )
            }
        } else {
            wallpaperRuntimeState.resetBootProbeForSolidMode()
            systemUiController.setThemeMode(appearancePreference.themeMode)
        }

        val readUs = ((parseStartNs - readStartNs) / 1_000L).coerceAtLeast(0L)
        val parseUs = ((doneNs - parseStartNs) / 1_000L).coerceAtLeast(0L)
        val totalUs = ((doneNs - readStartNs) / 1_000L).coerceAtLeast(0L)
        val rawBytes = raw?.toByteArray(Charsets.UTF_8)?.size ?: 0
        PerfTracker.log(
            "native.bootAppearance",
            activityId = activityId,
            webViewId = webViewId,
            "hasData" to (raw != null),
            "readFailed" to readFailed,
            "bytes" to rawBytes,
            "themeMode" to appearancePreference.themeMode.id,
            "hasAccent" to (appearancePreference.accentColorRgb != null),
            "bgMode" to appearancePreference.background.mode.id,
            "wpBootOk" to wallpaperRuntimeState.bootSupported(),
            "readUs" to readUs,
            "parseUs" to parseUs,
            "totalUs" to totalUs,
        )
    }

    private fun removeDocumentStartAppearanceScript() {
        val handler = bootAppearanceScriptHandler
        bootAppearanceScriptHandler = null
        bootAppearanceScriptOrigins = emptySet()
        if (handler != null) {
            try {
                handler.remove()
            } catch (_: Throwable) {
                // 破棄中 WebView での解除例外は無視
            }
        }
    }

    private fun installOrUpdateDocumentStartAppearanceScript(
        targetWebView: WebView?,
        localUrl: String?,
    ) {
        removeDocumentStartAppearanceScript()
        if (targetWebView == null || isFinishing || isDestroyed) {
            return
        }
        val supported = try {
            WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        } catch (_: Throwable) {
            false
        }
        bootAppearanceScriptSupported = supported
        if (!supported) {
            return
        }
        val originRules = SystemUiCore.buildDocumentStartOriginRules(localUrl)
        val script = SystemUiCore.buildDocumentStartAppearanceScript(
            pref = appearancePreference,
            surfaceMode = bootSurfaceModeForDocumentStart(),
            wallpaperSupported = wallpaperRuntimeState.bootSupported(),
        )
        try {
            bootAppearanceScriptHandler = WebViewCompat.addDocumentStartJavaScript(
                targetWebView,
                script,
                originRules,
            )
            bootAppearanceScriptOrigins = originRules
        } catch (_: Throwable) {
            bootAppearanceScriptHandler = null
            bootAppearanceScriptOrigins = emptySet()
            bootAppearanceScriptSupported = false
        }
    }

    internal fun syncPersistedBootAppearanceFromRaw(raw: String) {
        if (isFinishing || isDestroyed) {
            return
        }
        val parsed = SystemUiCore.parseNativeAppearanceFromSettingsJson(raw)
        appearanceLoadedFromStore = true
        appearancePreference = parsed
        if (
            !startInFallbackMode &&
            !isShowingFallbackUi &&
            parsed.background.mode == HomeBackgroundMode.WALLPAPER &&
            wallpaperRuntimeState.shouldRunSyncSupportProbe()
        ) {
            val (supported, reason) = WallpaperMonitor.probeSupportSync(applicationContext)
            wallpaperRuntimeState.recordSyncSupportProbe(supported, reason)
        }
        installOrUpdateDocumentStartAppearanceScript(bridge?.webView, localUrl = bridge?.localUrl)
    }

    internal fun applyAppearancePreference(
        themeMode: SystemUiThemeMode,
        accentColorRgb: Int?,
        surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID,
        showWallpaperFlag: Boolean? = null,
        windowFormatTranslucent: Boolean? = null,
        lightStatusBarIcons: Boolean? = null,
        lightNavigationBarIcons: Boolean? = null,
        enforceNavigationBarContrast: Boolean? = null,
        bootBackground: NativeBackgroundPreference? = null,
        bootBackgroundMode: HomeBackgroundMode? = null,
    ): NativeAppearanceApplyResult {
        appearanceLoadedFromStore = true
        appearancePreference = SystemUiCore.mergeBootAppearancePreference(
            current = appearancePreference,
            themeMode = themeMode,
            accentColorRgb = accentColorRgb,
            bootBackground = bootBackground,
            bootBackgroundMode = bootBackgroundMode,
        )

        if (isShowingFallbackUi) {
            systemUiController.setThemeMode(themeMode, forceSync = true)
            applyFallbackTheme(resources.configuration)
            return NativeAppearanceApplyResult(
                effectiveSurfaceMode = SystemUiSurfaceMode.SOLID,
                wallpaperSupported = false,
                unavailableReason = WallpaperUnavailableReason.NOT_SUPPORTED,
            )
        }

        val wantsWallpaperWindow = surfaceMode == SystemUiSurfaceMode.WALLPAPER ||
            showWallpaperFlag == true ||
            windowFormatTranslucent == true
        val needsWallpaperProbe = wantsWallpaperWindow ||
            appearancePreference.background.mode == HomeBackgroundMode.WALLPAPER

        var effectiveRequestedSurface = surfaceMode
        var effectiveShowFlag = showWallpaperFlag
        var effectiveTranslucent = windowFormatTranslucent
        var effectiveLightStatus = lightStatusBarIcons
        var effectiveLightNav = lightNavigationBarIcons
        var effectiveEnforceNav = enforceNavigationBarContrast

        if (needsWallpaperProbe && wallpaperRuntimeState.shouldRunSyncSupportProbe()) {
            val (supported, reason) = WallpaperMonitor.probeSupportSync(applicationContext)
            wallpaperRuntimeState.recordSyncSupportProbe(supported, reason)
        }

        if (wantsWallpaperWindow && !wallpaperRuntimeState.canAttemptWallpaperWindow()) {
            effectiveRequestedSurface = SystemUiSurfaceMode.SOLID
            effectiveShowFlag = false
            effectiveTranslucent = false
            effectiveLightStatus = null
            effectiveLightNav = null
            effectiveEnforceNav = null
        }

        val appliedSurface = systemUiController.setAppearanceAndSurface(
            themeMode = themeMode,
            surfaceMode = effectiveRequestedSurface,
            showWallpaperFlagOverride = effectiveShowFlag,
            windowFormatTranslucentOverride = effectiveTranslucent,
            lightStatusBarIconsOverride = effectiveLightStatus,
            lightNavigationBarIconsOverride = effectiveLightNav,
            enforceNavigationBarContrastOverride = effectiveEnforceNav,
        )

        installOrUpdateDocumentStartAppearanceScript(bridge?.webView, localUrl = bridge?.localUrl)

        return NativeAppearanceApplyResult(
            effectiveSurfaceMode = appliedSurface,
            wallpaperSupported = wallpaperRuntimeState.effectiveWallpaperSupported(),
            unavailableReason = wallpaperRuntimeState.effectiveUnavailableReason(),
        )
    }

    internal fun requestWallpaperState(
        refresh: Boolean,
        onResult: (WallpaperStateSnapshot?) -> Unit,
    ) {
        if (isFinishing || isDestroyed || isShowingFallbackUi) {
            onResult(null)
            return
        }
        val monitor = ensureWallpaperMonitor()
        monitor.requestSnapshot(
            refresh = refresh,
            source = if (refresh) "js_refresh" else "js_read",
            notifyOnChange = false,
        ) { snapshot ->
            if (snapshot == null || isFinishing || isDestroyed || isShowingFallbackUi) {
                onResult(null)
                return@requestSnapshot
            }
            val reconciled = wallpaperRuntimeState.reconcileNormalReadSnapshot(snapshot)
            onResult(reconciled)
        }
    }

    internal fun retryWallpaperDisplay(
        onResult: (WallpaperStateSnapshot?) -> Unit,
    ) {
        if (isFinishing || isDestroyed || isShowingFallbackUi) {
            onResult(null)
            return
        }
        val expectedFailureGen = wallpaperRuntimeState.currentFailureGen()
        val wasWindowFailed = wallpaperRuntimeState.isWindowFailed()
        PerfTracker.log(
            "wallpaper.retryRequested",
            activityId = activityId,
            webViewId = webViewId,
            "wasWindowFailed" to wasWindowFailed,
            "failureGen" to expectedFailureGen,
        )
        val monitor = ensureWallpaperMonitor()
        monitor.requestSnapshot(
            refresh = true,
            source = "js_retry",
            notifyOnChange = false,
        ) { snapshot ->
            if (snapshot == null || isFinishing || isDestroyed || isShowingFallbackUi) {
                onResult(null)
                return@requestSnapshot
            }
            val reconciled = wallpaperRuntimeState.completeExplicitRetry(
                expectedFailureGen = expectedFailureGen,
                snapshot = snapshot,
            )
            onResult(reconciled)
        }
    }

    internal fun setWallpaperMonitoring(enabled: Boolean): Boolean {
        if (isFinishing || isDestroyed || isShowingFallbackUi) {
            return false
        }
        if (!enabled) {
            return wallpaperMonitor?.setMonitoringDesired(false) ?: false
        }
        return ensureWallpaperMonitor().setMonitoringDesired(true)
    }

    private fun resolveEffectiveDark(config: Configuration): Boolean {
        return SystemUiCore.resolveEffectiveDark(
            themeMode = appearancePreference.themeMode,
            systemIsDark = PerfDiagnostics.isNightModeUiMode(config.uiMode),
        )
    }

    private fun ensureSystemUiInstalled() {
        val contentRoot = findViewById<ViewGroup>(android.R.id.content) ?: return
        systemUiController.install(this, contentRoot, resources.configuration)
    }

    private fun getLauncherPlugin(): LauncherPlugin? {
        return bridge?.getPlugin("Launcher")?.instance as? LauncherPlugin
    }

    private fun readWebViewVersion(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
        } else {
            "pre_o"
        }
    }

    private data class FallbackViewRefs(
        val scrollView: ScrollView,
        val container: LinearLayout,
        val card: LinearLayout,
        val titleView: TextView,
        val messageView: TextView,
        val retryButton: Button,
        val homeSettingsButton: Button,
        val androidSettingsButton: Button,
    )

    private class MaxWidthLinearLayout(
        context: Context,
        private val maxWidthDp: Int,
    ) : LinearLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxWidthPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP,
                maxWidthDp.toFloat(),
                resources.displayMetrics,
            ).toInt()
            val measuredWidth = MeasureSpec.getSize(widthMeasureSpec)
            val clampedWidthSpec = if (maxWidthPx in 1 until measuredWidth) {
                MeasureSpec.makeMeasureSpec(maxWidthPx, MeasureSpec.getMode(widthMeasureSpec))
            } else {
                widthMeasureSpec
            }
            super.onMeasure(clampedWidthSpec, heightMeasureSpec)
        }
    }

    companion object {
        private const val FALLBACK_CARD_MAX_WIDTH_DP = 560
    }
}
