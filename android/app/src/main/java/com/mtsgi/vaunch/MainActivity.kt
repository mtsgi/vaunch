package com.mtsgi.vaunch

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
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
import com.getcapacitor.BridgeActivity
import com.getcapacitor.WebViewListener
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : BridgeActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pageStartSeq = AtomicInteger(0)

    private var activityId: String = "-"
    private var webViewId: String = "-"

    internal fun getActivityInstanceId(): String = activityId
    private var createdAtElapsedMs: Long = 0L
    private var isInOnCreate: Boolean = false
    private var resumeSeq: Int = 0
    private var lastPauseElapsedMs: Long = 0L
    private var lastStopElapsedMs: Long = 0L
    private var lastRuntimeNewIntentElapsedMs: Long = 0L
    private var lastConfiguration: Configuration? = null

    private var startInFallbackMode: Boolean = false
    private var isShowingFallbackUi: Boolean = false
    private var pendingRendererRecovery: Boolean = false
    private var pendingRendererDidCrash: Boolean = false
    private var pendingFallbackUi: Boolean = false
    private var isRecoveringRenderer: Boolean = false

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
            // WebView 初期化と並列でアプリ一覧を先読みし、初回描画までの待ち時間を短縮する
            LauncherAppRepository.prefetchOnCreate(applicationContext)
        }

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
        syncSystemThemeAppearance(resources.configuration)
        mainHandler.post {
            if (!isFinishing && !isDestroyed && !isShowingFallbackUi) {
                syncSystemThemeAppearance(resources.configuration)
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
        )
    }

    override fun load() {
        if (startInFallbackMode) {
            // 連続クラッシュ抑止中は Capacitor Bridge / WebView の読み込みをスキップし、
            // ネイティブフォールバック UI で復旧・脱出手段を提供する
            bridge = null
            return
        }
        super.load()
        bridge?.let { currentBridge ->
            currentBridge.setWebViewClient(VaunchBridgeWebViewClient(currentBridge))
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
            PackageChangeMonitor.onActivityForeground(applicationContext, activityId)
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
        lastStopElapsedMs = SystemClock.elapsedRealtime()
        PackageChangeMonitor.onActivityBackground(activityId)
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
        // Capacitor SystemBars は初回初期化時に STYLE_DEFAULT を具体値へ固定するため、
        // super.onConfigurationChanged の後に現在の uiMode と再同期する
        syncSystemThemeAppearance(newConfig)
    }

    override fun onDestroy() {
        val nowMs = SystemClock.elapsedRealtime()
        val lifetimeMs = (nowMs - createdAtElapsedMs).coerceAtLeast(0L)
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
                val sinceActMs = (SystemClock.elapsedRealtime() - createdAtElapsedMs).coerceAtLeast(0L)
                val appOrigin = bridge?.localUrl
                val isAppOrigin = appOrigin != null && url.startsWith(appOrigin)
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
     * レンダラー終了済みの WebView とそれに紐づく Capacitor Bridge・SystemBars リスナーを安全に解除・破棄する。
     * BridgeActivity の各ライフサイクルは bridge == null ならスキップされるため、破棄済み WebView へのアクセスを防げる。
     */
    private fun teardownDeadBridgeAndWebView(deadWebView: WebView) {
        PackageChangeMonitor.onActivityBackground(activityId)
        val decorView = window?.decorView
        if (decorView != null) {
            ViewCompat.setOnApplyWindowInsetsListener(decorView, null)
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
     */
    private fun showNativeFallbackUi(trigger: String) {
        if (isShowingFallbackUi || isFinishing || isDestroyed) {
            return
        }
        isShowingFallbackUi = true

        val contentRoot = findViewById<ViewGroup>(android.R.id.content)
        destroyLingeringWebViews(contentRoot)

        val bgColor = Color.parseColor("#0f1115")
        val surfaceColor = Color.parseColor("#181c23")
        val borderColor = Color.parseColor("#2a313d")
        val textColor = Color.parseColor("#eef1f6")
        val mutedColor = Color.parseColor("#98a2b3")
        val accentColor = Color.parseColor("#4c8dff")

        window?.decorView?.setBackgroundColor(bgColor)
        window?.let { win ->
            val controller = WindowCompat.getInsetsController(win, win.decorView)
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
        }

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(bgColor)
        }

        val basePadH = dp(20)
        val basePadV = dp(24)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(bgColor)
            setPadding(basePadH, basePadV, basePadH, basePadV)
        }

        ViewCompat.setOnApplyWindowInsetsListener(container) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(
                basePadH + bars.left,
                basePadV + bars.top,
                basePadH + bars.right,
                basePadV + bars.bottom,
            )
            insets
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = createRoundedDrawable(surfaceColor, borderColor, dp(12).toFloat())
        }

        val titleView = TextView(this).apply {
            text = "Vaunch を復旧できませんでした"
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setPadding(0, 0, 0, dp(10))
        }

        val messageView = TextView(this).apply {
            text = if (trigger == "webview_unavailable") {
                "WebView を初期化できませんでした。Android System WebView の更新中または無効化により画面を表示できない状態です。\n\n「再試行」で再読み込みするか、ホームアプリ設定から別のホームアプリへ切り替えてください。"
            } else {
                "WebView の描画プロセスが短時間に繰り返し終了したため、クラッシュループを防ぐ目的で自動再読み込みを停止しました。\n\n「再試行」で再読み込みするか、ホームアプリ設定から別のホームアプリへ切り替えてください。"
            }
            setTextColor(mutedColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, 0, 0, dp(20))
        }

        val retryButton = createFallbackButton(
            label = "再試行",
            fillColor = accentColor,
            strokeColor = accentColor,
            textColor = Color.WHITE,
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
            fillColor = surfaceColor,
            strokeColor = borderColor,
            textColor = textColor,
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
            fillColor = surfaceColor,
            strokeColor = borderColor,
            textColor = textColor,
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
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        setContentView(scrollView)
        ViewCompat.requestApplyInsets(container)

        PerfTracker.log(
            "webview.fallbackUiShown",
            activityId = activityId,
            webViewId = "-",
            "trigger" to trigger,
            "recentCrashes" to PerfTracker.recentRendererCrashCount(SystemClock.elapsedRealtime()),
        )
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

    private fun getLauncherPlugin(): LauncherPlugin? {
        return bridge?.getPlugin("Launcher")?.instance as? LauncherPlugin
    }

    private fun syncSystemThemeAppearance(config: Configuration) {
        if (isShowingFallbackUi) {
            return
        }
        val isNight = PerfDiagnostics.isNightModeUiMode(config.uiMode)
        val bgColor = if (isNight) {
            Color.parseColor("#0F1115")
        } else {
            Color.parseColor("#F8F9FA")
        }
        window?.decorView?.setBackgroundColor(bgColor)
        bridge?.webView?.setBackgroundColor(bgColor)
        window?.let { win ->
            val controller = WindowCompat.getInsetsController(win, win.decorView)
            controller.isAppearanceLightStatusBars = !isNight
            controller.isAppearanceLightNavigationBars = !isNight
        }
    }

    private fun readWebViewVersion(): String {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WebView.getCurrentWebViewPackage()?.versionName ?: "unknown"
        } else {
            "pre_o"
        }
    }
}
