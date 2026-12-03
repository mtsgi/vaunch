package com.mtsgi.vaunch

import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.Lifecycle
import com.getcapacitor.BridgeActivity
import com.getcapacitor.WebViewListener
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : BridgeActivity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pageStartSeq = AtomicInteger(0)

    private var activityId: String = "-"
    private var webViewId: String = "-"
    private var createdAtElapsedMs: Long = 0L
    private var isInOnCreate: Boolean = false
    private var resumeSeq: Int = 0
    private var lastPauseElapsedMs: Long = 0L
    private var lastStopElapsedMs: Long = 0L
    private var lastRuntimeNewIntentElapsedMs: Long = 0L
    private var lastConfiguration: Configuration? = null

    private var pendingRendererRecovery: Boolean = false
    private var pendingRendererDidCrash: Boolean = false
    private var isRecoveringRenderer: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val startedAt = SystemClock.elapsedRealtime()
        createdAtElapsedMs = startedAt
        isInOnCreate = true

        val meta = PerfTracker.registerActivityCreated(System.identityHashCode(this), startedAt)
        activityId = meta.activityId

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
        )

        // WebView 初期化と並列でアプリ一覧を先読みし、初回描画までの待ち時間を短縮する
        LauncherAppRepository.prefetchOnCreate(applicationContext)

        registerPlugin(LauncherPlugin::class.java)
        bridgeBuilder.addWebViewListener(createDiagnosticWebViewListener())

        super.onCreate(savedInstanceState)
        isInOnCreate = false

        lastConfiguration = Configuration(resources.configuration)

        val currentWebView = bridge?.webView
        webViewId = PerfTracker.registerWebView(currentWebView)
        PerfTracker.setActiveContext(activityId, webViewId, createdAtElapsedMs)

        val initMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
        val wvVersion = readWebViewVersion()
        val rendererPriority = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && currentWebView != null) {
            PerfDiagnostics.formatRendererPriority(currentWebView.rendererRequestedPriority)
        } else {
            "pre_o"
        }
        val waivedWhenHidden = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && currentWebView != null) {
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

        // ホームアプリとしての最小挙動: 戻る操作を常に無効化して画面を維持する
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    // Intentionally ignored on home screen
                }
            },
        )
    }

    override fun onStart() {
        super.onStart()
        PerfTracker.log(
            "activity.onStart",
            activityId = activityId,
            webViewId = webViewId,
            "pendingRecovery" to pendingRendererRecovery,
        )

        if (pendingRendererRecovery && !isRecoveringRenderer) {
            pendingRendererRecovery = false
            isRecoveringRenderer = true
            val nowMs = SystemClock.elapsedRealtime()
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
        lastStopElapsedMs = SystemClock.elapsedRealtime()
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
        )
        super.onConfigurationChanged(newConfig)
    }

    override fun onDestroy() {
        val nowMs = SystemClock.elapsedRealtime()
        val lifetimeMs = (nowMs - createdAtElapsedMs).coerceAtLeast(0L)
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

                // Android 仕様に従い、レンダラー終了済みの WebView インスタンスは必ず破棄して再利用しない
                (webView.parent as? ViewGroup)?.removeView(webView)
                try {
                    webView.destroy()
                } catch (_: Exception) {
                    // 既に破棄済みの場合は無視
                }

                val decision = PerfTracker.recordRendererGoneAndDecide(didCrash, nowMs)
                val recentCrashes = PerfTracker.recentRendererCrashCount(nowMs)

                val action = when {
                    isFinishing || isDestroyed -> "ignore_finishing"
                    decision == RendererRecoveryDecision.ABORT_CRASH_LOOP -> "abort_crash_loop"
                    isForeground -> "recreate_now"
                    else -> "defer_until_start"
                }

                PerfTracker.log(
                    "webview.renderProcessGone",
                    activityId = activityId,
                    webViewId = webViewId,
                    "didCrash" to didCrash,
                    "priorityAtExit" to priorityAtExit,
                    "isForeground" to isForeground,
                    "recentCrashes" to recentCrashes,
                    "action" to action,
                )

                return when (action) {
                    "ignore_finishing" -> true
                    "abort_crash_loop" -> false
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
                        true
                    }
                    else -> {
                        pendingRendererRecovery = true
                        pendingRendererDidCrash = didCrash
                        true
                    }
                }
            }
        }
    }

    private fun scheduleSafeRecreate() {
        mainHandler.post {
            if (!isFinishing && !isDestroyed) {
                recreate()
            }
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
