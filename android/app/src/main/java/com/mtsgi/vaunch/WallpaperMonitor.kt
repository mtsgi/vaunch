package com.mtsgi.vaunch

import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Android 壁紙のサポート状況・種別・色情報取得とフォアグラウンド限定の変更監視を行うネイティブマネージャ。
 *
 * - すべての WallpaperManager 問い合わせは専用バックグラウンドスレッドで実行する。
 * - API 27+ は WallpaperManager.OnColorsChangedListener、API 24〜26 はフォアグラウンド限定の
 *   動的 ACTION_WALLPAPER_CHANGED レシーバで壁紙変更に追従する（常駐サービス・マニフェストレシーバ不使用）。
 * - WallpaperMonitorCoordinator による世代管理で Activity 再生成・WebView 復旧・監視停止後の遅延通知を安全に破棄する。
 */
class WallpaperMonitor(
    context: Context,
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val activityIdProvider: () -> String,
    private val webViewIdProvider: () -> String,
    private val onSnapshotChanged: (WallpaperStateSnapshot) -> Unit,
) {
    private val appContext: Context = context.applicationContext
    private val coordinator = WallpaperMonitorCoordinator()

    private var colorsChangedListener: WallpaperManager.OnColorsChangedListener? = null
    private var legacyWallpaperReceiver: BroadcastReceiver? = null
    private var pendingDebounceRunnable: Runnable? = null

    fun currentSnapshot(): WallpaperStateSnapshot? = coordinator.lastSnapshot()

    fun isMonitoringActive(): Boolean = coordinator.isListenerRegistered()

    fun onActivityStart() {
        applyTransition(coordinator.onActivityStart(), trigger = "activity_start")
    }

    fun onActivityStop() {
        applyTransition(coordinator.onActivityStop(), trigger = "activity_stop")
    }

    fun setMonitoringDesired(desired: Boolean): Boolean {
        applyTransition(coordinator.setMonitoringDesired(desired), trigger = "js_toggle")
        return coordinator.isListenerRegistered()
    }

    fun onWebViewDetached() {
        applyTransition(coordinator.onWebViewDetached(), trigger = "webview_detached")
    }

    fun dispose() {
        applyTransition(coordinator.dispose(), trigger = "activity_destroy")
    }

    /**
     * 壁紙状態を取得する。refresh=false でキャッシュ済みスナップショットがあれば即時返す。
     * WebView 切り離しや Activity 破棄で無効化された場合は onResult(null) を返す。
     */
    fun requestSnapshot(
        refresh: Boolean,
        source: String,
        notifyOnChange: Boolean = false,
        onResult: (WallpaperStateSnapshot?) -> Unit = {},
    ) {
        if (coordinator.isDisposed()) {
            onResult(null)
            return
        }
        val cached = coordinator.lastSnapshot()
        if (!refresh && cached != null) {
            onResult(cached)
            return
        }
        val token = coordinator.beginExplicitFetch()
        if (token == null) {
            onResult(null)
            return
        }
        val startedAt = SystemClock.elapsedRealtime()
        ioExecutor.execute {
            val raw = querySnapshotBlocking(appContext)
            val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
            mainHandler.post {
                if (coordinator.isDisposed() || token.sessionEpoch != coordinator.currentSessionEpoch()) {
                    onResult(null)
                    return@post
                }
                val previous = coordinator.lastSnapshot()
                val accepted = coordinator.acceptFetchResult(token, raw)
                if (accepted == null) {
                    // より新しいリクエストが既に完了している場合は最新スナップショットを返す
                    onResult(coordinator.lastSnapshot())
                    return@post
                }
                val changed = WallpaperCore.hasMeaningfulChange(previous, accepted)
                PerfTracker.log(
                    "wallpaper.snapshot",
                    activityId = activityIdProvider(),
                    webViewId = webViewIdProvider(),
                    "source" to source,
                    "supported" to accepted.supported,
                    "reason" to (accepted.unavailableReason?.id ?: "none"),
                    "kind" to accepted.wallpaperKind.id,
                    "colorSrc" to accepted.colorSource.id,
                    "darkText" to accepted.supportsDarkText,
                    "picker" to accepted.canOpenWallpaperPicker,
                    "changed" to changed,
                    "seq" to accepted.seq,
                    "elapsedMs" to elapsedMs,
                )
                onResult(accepted)
                if (notifyOnChange && changed) {
                    onSnapshotChanged(accepted)
                }
            }
        }
    }

    /**
     * ウィンドウ透過適用エラー等のランタイム失敗を記録し、Web 側へ確実に同期する。
     */
    fun recordRuntimeFallback(reason: WallpaperUnavailableReason): WallpaperStateSnapshot? {
        val base = coordinator.lastSnapshot()
        val failed = WallpaperStateSnapshot(
            supported = false,
            unavailableReason = reason,
            wallpaperKind = base?.wallpaperKind ?: WallpaperKind.UNKNOWN,
            canOpenWallpaperPicker = base?.canOpenWallpaperPicker ?: false,
            setWallpaperAllowed = base?.setWallpaperAllowed ?: false,
            touchEventsControlSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
            colorSource = WallpaperColorSource.UNAVAILABLE,
            supportsDarkText = null,
            primaryLuminance = null,
            luminanceSpread = null,
        )
        val previous = coordinator.lastSnapshot()
        val published = coordinator.recordRuntimeOverride(failed) ?: return null
        if (WallpaperCore.hasMeaningfulChange(previous, published)) {
            onSnapshotChanged(published)
        }
        return published
    }

    private fun applyTransition(transition: WallpaperListenerTransition, trigger: String) {
        when (transition) {
            WallpaperListenerTransition.NONE -> Unit
            WallpaperListenerTransition.REGISTER -> registerOsListener(trigger)
            WallpaperListenerTransition.UNREGISTER -> unregisterOsListener(trigger)
        }
    }

    private fun registerOsListener(trigger: String) {
        cancelPendingDebounce()
        val expectedEpoch = coordinator.currentMonitorEpoch()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            try {
                val wm = WallpaperManager.getInstance(appContext)
                val listener = WallpaperManager.OnColorsChangedListener { _, which ->
                    if ((which and WallpaperManager.FLAG_SYSTEM) == 0) {
                        return@OnColorsChangedListener
                    }
                    scheduleDebouncedListenerRefresh(expectedEpoch, source = "os_colors")
                }
                wm.addOnColorsChangedListener(listener, mainHandler)
                colorsChangedListener = listener
                PerfTracker.log(
                    "wallpaper.monitor",
                    activityId = activityIdProvider(),
                    webViewId = webViewIdProvider(),
                    "action" to "register",
                    "mode" to "colors_listener",
                    "trigger" to trigger,
                    "epoch" to expectedEpoch,
                )
            } catch (error: Throwable) {
                colorsChangedListener = null
                PerfTracker.log(
                    "wallpaper.monitorError",
                    activityId = activityIdProvider(),
                    webViewId = webViewIdProvider(),
                    "action" to "register",
                    "trigger" to trigger,
                    "error" to error.javaClass.simpleName,
                )
            }
        } else {
            @Suppress("DEPRECATION")
            try {
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context?, intent: Intent?) {
                        if (intent?.action != Intent.ACTION_WALLPAPER_CHANGED) {
                            return
                        }
                        scheduleDebouncedListenerRefresh(expectedEpoch, source = "os_broadcast")
                    }
                }
                appContext.registerReceiver(receiver, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED))
                legacyWallpaperReceiver = receiver
                PerfTracker.log(
                    "wallpaper.monitor",
                    activityId = activityIdProvider(),
                    webViewId = webViewIdProvider(),
                    "action" to "register",
                    "mode" to "legacy_broadcast",
                    "trigger" to trigger,
                    "epoch" to expectedEpoch,
                )
            } catch (error: Throwable) {
                legacyWallpaperReceiver = null
                PerfTracker.log(
                    "wallpaper.monitorError",
                    activityId = activityIdProvider(),
                    webViewId = webViewIdProvider(),
                    "action" to "register",
                    "trigger" to trigger,
                    "error" to error.javaClass.simpleName,
                )
            }
        }
    }

    private fun unregisterOsListener(trigger: String) {
        cancelPendingDebounce()
        var didUnregister = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            val listener = colorsChangedListener
            colorsChangedListener = null
            if (listener != null) {
                didUnregister = true
                try {
                    WallpaperManager.getInstance(appContext).removeOnColorsChangedListener(listener)
                } catch (_: Throwable) {
                    // 既に解除済み・サービス不可時は無視
                }
            }
        }
        val receiver = legacyWallpaperReceiver
        legacyWallpaperReceiver = null
        if (receiver != null) {
            didUnregister = true
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: Throwable) {
                // 既に解除済みの場合は無視
            }
        }
        if (didUnregister) {
            PerfTracker.log(
                "wallpaper.monitor",
                activityId = activityIdProvider(),
                webViewId = webViewIdProvider(),
                "action" to "unregister",
                "trigger" to trigger,
                "epoch" to coordinator.currentMonitorEpoch(),
            )
        }
    }

    private fun scheduleDebouncedListenerRefresh(expectedEpoch: Long, source: String) {
        if (!coordinator.isListenerEpochActive(expectedEpoch)) {
            return
        }
        cancelPendingDebounce()
        val runnable = Runnable {
            pendingDebounceRunnable = null
            if (!coordinator.isListenerEpochActive(expectedEpoch)) {
                return@Runnable
            }
            val token = coordinator.beginListenerFetch() ?: return@Runnable
            val startedAt = SystemClock.elapsedRealtime()
            ioExecutor.execute {
                val raw = querySnapshotBlocking(appContext)
                val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(0L)
                mainHandler.post {
                    val previous = coordinator.lastSnapshot()
                    val accepted = coordinator.acceptFetchResult(token, raw) ?: return@post
                    val changed = WallpaperCore.hasMeaningfulChange(previous, accepted)
                    PerfTracker.log(
                        "wallpaper.snapshot",
                        activityId = activityIdProvider(),
                        webViewId = webViewIdProvider(),
                        "source" to source,
                        "supported" to accepted.supported,
                        "reason" to (accepted.unavailableReason?.id ?: "none"),
                        "kind" to accepted.wallpaperKind.id,
                        "colorSrc" to accepted.colorSource.id,
                        "darkText" to accepted.supportsDarkText,
                        "changed" to changed,
                        "seq" to accepted.seq,
                        "elapsedMs" to elapsedMs,
                    )
                    if (changed) {
                        onSnapshotChanged(accepted)
                    }
                }
            }
        }
        pendingDebounceRunnable = runnable
        mainHandler.postDelayed(runnable, LISTENER_DEBOUNCE_MS)
    }

    private fun cancelPendingDebounce() {
        pendingDebounceRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingDebounceRunnable = null
    }

    companion object {
        private const val LISTENER_DEBOUNCE_MS = 120L

        private val threadSeq = AtomicInteger(1)
        private val ioExecutor = Executors.newSingleThreadExecutor(
            ThreadFactory { runnable ->
                Thread(runnable, "vaunch-wallpaper-io-${threadSeq.getAndIncrement()}").apply {
                    isDaemon = true
                }
            },
        )

        /**
         * コールドスタート時に壁紙モード保存済みの場合のみ呼ぶ軽量同期チェック。
         * 単色モード起動時は呼び出さないことでゼロオーバーヘッドを維持する。
         */
        fun probeSupportSync(context: Context): Pair<Boolean, WallpaperUnavailableReason?> {
            val wm = try {
                WallpaperManager.getInstance(context.applicationContext)
            } catch (_: Throwable) {
                return false to WallpaperUnavailableReason.SERVICE_UNAVAILABLE
            }
            val supported = try {
                wm.isWallpaperSupported
            } catch (_: Throwable) {
                return false to WallpaperUnavailableReason.SERVICE_UNAVAILABLE
            }
            return if (supported) {
                true to null
            } else {
                false to WallpaperUnavailableReason.NOT_SUPPORTED
            }
        }

        fun resolvePickerIntent(context: Context): Pair<WallpaperPickerDecision, Intent?> {
            val appCtx = context.applicationContext
            val setWallpaperAllowed = try {
                val wm = WallpaperManager.getInstance(appCtx)
                wm.isWallpaperSupported && wm.isSetWallpaperAllowed
            } catch (_: Throwable) {
                false
            }
            val standardIntent = Intent(Intent.ACTION_SET_WALLPAPER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val liveIntent = Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            val hasStandard = canResolveActivity(appCtx, standardIntent)
            val hasLive = canResolveActivity(appCtx, liveIntent)

            return when (
                val decision = WallpaperCore.resolveWallpaperPickerDecision(
                    setWallpaperAllowed = setWallpaperAllowed,
                    hasStandardPicker = hasStandard,
                    hasLiveChooser = hasLive,
                )
            ) {
                WallpaperPickerDecision.LAUNCH_STANDARD -> decision to standardIntent
                WallpaperPickerDecision.LAUNCH_LIVE_CHOOSER -> decision to liveIntent
                WallpaperPickerDecision.DISALLOWED,
                WallpaperPickerDecision.UNAVAILABLE -> decision to null
            }
        }

        private fun canResolveActivity(context: Context, intent: Intent): Boolean {
            return try {
                val pm = context.packageManager
                val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.resolveActivity(
                        intent,
                        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                }
                resolved != null
            } catch (_: Throwable) {
                false
            }
        }

        private fun querySnapshotBlocking(appContext: Context): WallpaperStateSnapshot {
            val touchEventsControlSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
            val wm = try {
                WallpaperManager.getInstance(appContext)
            } catch (_: Throwable) {
                return WallpaperStateSnapshot(
                    supported = false,
                    unavailableReason = WallpaperUnavailableReason.SERVICE_UNAVAILABLE,
                    wallpaperKind = WallpaperKind.UNKNOWN,
                    canOpenWallpaperPicker = false,
                    setWallpaperAllowed = false,
                    touchEventsControlSupported = touchEventsControlSupported,
                    colorSource = WallpaperColorSource.UNAVAILABLE,
                    supportsDarkText = null,
                    primaryLuminance = null,
                    luminanceSpread = null,
                )
            }

            val supported = try {
                wm.isWallpaperSupported
            } catch (_: Throwable) {
                return WallpaperStateSnapshot(
                    supported = false,
                    unavailableReason = WallpaperUnavailableReason.SERVICE_UNAVAILABLE,
                    wallpaperKind = WallpaperKind.UNKNOWN,
                    canOpenWallpaperPicker = false,
                    setWallpaperAllowed = false,
                    touchEventsControlSupported = touchEventsControlSupported,
                    colorSource = WallpaperColorSource.UNAVAILABLE,
                    supportsDarkText = null,
                    primaryLuminance = null,
                    luminanceSpread = null,
                )
            }

            if (!supported) {
                return WallpaperStateSnapshot(
                    supported = false,
                    unavailableReason = WallpaperUnavailableReason.NOT_SUPPORTED,
                    wallpaperKind = WallpaperKind.UNKNOWN,
                    canOpenWallpaperPicker = false,
                    setWallpaperAllowed = false,
                    touchEventsControlSupported = touchEventsControlSupported,
                    colorSource = WallpaperColorSource.UNAVAILABLE,
                    supportsDarkText = null,
                    primaryLuminance = null,
                    luminanceSpread = null,
                )
            }

            val setWallpaperAllowed = try {
                wm.isSetWallpaperAllowed
            } catch (_: Throwable) {
                false
            }
            val (pickerDecision, _) = resolvePickerIntent(appContext)
            val canOpenPicker = pickerDecision == WallpaperPickerDecision.LAUNCH_STANDARD ||
                pickerDecision == WallpaperPickerDecision.LAUNCH_LIVE_CHOOSER

            val wallpaperId = try {
                wm.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
            } catch (_: Throwable) {
                -1
            }

            var hasWallpaperInfo = false
            var infoQueryFailed = false
            try {
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    wm.getWallpaperInfo(WallpaperManager.FLAG_SYSTEM)
                } else {
                    wm.wallpaperInfo
                }
                hasWallpaperInfo = info != null
            } catch (_: Throwable) {
                infoQueryFailed = true
            }

            val wallpaperKind = WallpaperCore.classifyWallpaperKind(
                apiLevel = Build.VERSION.SDK_INT,
                hasWallpaperInfo = hasWallpaperInfo,
                infoQueryFailed = infoQueryFailed,
                wallpaperId = wallpaperId,
            )

            var colorMetrics = WallpaperCore.UNAVAILABLE_COLOR_METRICS
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                try {
                    val colors = wm.getWallpaperColors(WallpaperManager.FLAG_SYSTEM)
                    if (colors != null) {
                        val primaryArgb = colors.primaryColor.toArgb()
                        val secondaryArgb = colors.secondaryColor?.toArgb()
                        val tertiaryArgb = colors.tertiaryColor?.toArgb()
                        val colorHints = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            colors.colorHints
                        } else {
                            null
                        }
                        colorMetrics = WallpaperCore.analyzeWallpaperColors(
                            apiLevel = Build.VERSION.SDK_INT,
                            primaryArgb = primaryArgb,
                            secondaryArgb = secondaryArgb,
                            tertiaryArgb = tertiaryArgb,
                            colorHints = colorHints,
                        )
                    }
                } catch (_: Throwable) {
                    colorMetrics = WallpaperCore.UNAVAILABLE_COLOR_METRICS
                }
            }

            return WallpaperStateSnapshot(
                supported = true,
                unavailableReason = null,
                wallpaperKind = wallpaperKind,
                canOpenWallpaperPicker = canOpenPicker,
                setWallpaperAllowed = setWallpaperAllowed,
                touchEventsControlSupported = touchEventsControlSupported,
                colorSource = colorMetrics.colorSource,
                supportsDarkText = colorMetrics.supportsDarkText,
                primaryLuminance = colorMetrics.primaryLuminance,
                luminanceSpread = colorMetrics.luminanceSpread,
            )
        }
    }
}
