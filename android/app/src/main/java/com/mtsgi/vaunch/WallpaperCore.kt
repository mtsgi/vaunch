package com.mtsgi.vaunch

import kotlin.math.max
import kotlin.math.min

enum class HomeBackgroundMode(val id: String) {
    SOLID("solid"),
    WALLPAPER("wallpaper"),
    ;

    companion object {
        fun fromIdOrNull(raw: String?): HomeBackgroundMode? {
            if (raw == null) {
                return null
            }
            return entries.firstOrNull { it.id == raw }
        }

        fun fromId(raw: String?): HomeBackgroundMode {
            return fromIdOrNull(raw) ?: SOLID
        }
    }
}

enum class WallpaperTextColorMode(val id: String) {
    AUTO("auto"),
    WHITE("white"),
    BLACK("black"),
    ;

    companion object {
        fun fromIdOrNull(raw: String?): WallpaperTextColorMode? {
            if (raw == null) {
                return null
            }
            return entries.firstOrNull { it.id == raw }
        }

        fun fromId(raw: String?): WallpaperTextColorMode {
            return fromIdOrNull(raw) ?: AUTO
        }
    }
}

enum class WallpaperOverlayMode(val id: String) {
    AUTO("auto"),
    MANUAL("manual"),
    ;

    companion object {
        fun fromIdOrNull(raw: String?): WallpaperOverlayMode? {
            if (raw == null) {
                return null
            }
            return entries.firstOrNull { it.id == raw }
        }

        fun fromId(raw: String?): WallpaperOverlayMode {
            return fromIdOrNull(raw) ?: AUTO
        }
    }
}

/**
 * 端末壁紙の種別（公開 API 制約を考慮し 3 状態で表現）。
 * - getWallpaperInfo() が null または例外を返しても静止画と断定しない。
 */
enum class WallpaperKind(val id: String) {
    STATIC("static"),
    LIVE("live"),
    UNKNOWN("unknown"),
}

enum class WallpaperColorSource(val id: String) {
    HINTS("hints"),
    PALETTE("palette"),
    UNAVAILABLE("unavailable"),
}

enum class WallpaperUnavailableReason(val id: String) {
    NOT_SUPPORTED("not_supported"),
    SERVICE_UNAVAILABLE("service_unavailable"),
    WINDOW_ERROR("window_error"),
    WEB_ENVIRONMENT("web_environment"),
}

data class NativeBackgroundPreference(
    val mode: HomeBackgroundMode = HomeBackgroundMode.SOLID,
    val wallpaperTextColor: WallpaperTextColorMode = WallpaperTextColorMode.AUTO,
    val wallpaperOverlayMode: WallpaperOverlayMode = WallpaperOverlayMode.AUTO,
    val wallpaperOverlayOpacity: Int = WallpaperCore.DEFAULT_WALLPAPER_OVERLAY_OPACITY,
)

data class WallpaperColorMetrics(
    val colorSource: WallpaperColorSource,
    val supportsDarkText: Boolean?,
    val primaryLuminance: Double?,
    val luminanceSpread: Double?,
)

data class WallpaperStateSnapshot(
    val supported: Boolean,
    val unavailableReason: WallpaperUnavailableReason?,
    val wallpaperKind: WallpaperKind,
    val canOpenWallpaperPicker: Boolean,
    val setWallpaperAllowed: Boolean,
    val touchEventsControlSupported: Boolean,
    val colorSource: WallpaperColorSource,
    val supportsDarkText: Boolean?,
    val primaryLuminance: Double?,
    val luminanceSpread: Double?,
    val seq: Long = 0L,
)

data class ResolvedBootWallpaperUi(
    val effectiveTextIsBlack: Boolean,
    val overlayOpacityPercent: Int,
    val lightStatusBarIcons: Boolean,
    val lightNavigationBarIcons: Boolean,
    val enforceNavigationBarContrast: Boolean,
)

data class NativeAppearanceApplyResult(
    val effectiveSurfaceMode: SystemUiSurfaceMode,
    val wallpaperSupported: Boolean,
    val unavailableReason: WallpaperUnavailableReason?,
)

enum class WallpaperPickerDecision {
    LAUNCH_STANDARD,
    LAUNCH_LIVE_CHOOSER,
    DISALLOWED,
    UNAVAILABLE,
}

enum class WallpaperListenerTransition {
    NONE,
    REGISTER,
    UNREGISTER,
}

data class WallpaperFetchToken(
    val sessionEpoch: Long,
    val monitorEpoch: Long,
    val requestGen: Long,
    val fromListener: Boolean,
)

/**
 * Android 壁紙対応（#10）の純粋ロジック群。
 * Android フレームワーク非依存で JVM 単体テストから直接検証可能とし、
 * Web 側 (src/launcher/wallpaper.ts) と同一のアルゴリズム・閾値を共有する。
 */
object WallpaperCore {
    const val DEFAULT_WALLPAPER_OVERLAY_OPACITY: Int = 30

    /**
     * WallpaperColors.HINT_SUPPORTS_DARK_TEXT (API 31+, 1 shl 0)
     */
    const val HINT_SUPPORTS_DARK_TEXT: Int = 0x1

    /**
     * 色情報取得不能時（API 24〜26 / WallpaperColors == null）の自動オーバーレイ濃さ。
     * - 白文字 (#FFFFFF) + 黒 54%: 純白壁紙 (#FFFFFF) 上でも 4.61:1 >= 4.5:1 (WCAG 2.1 AA)
     * - 黒文字 (#111317) + 白 56%: 純黒壁紙 (#000000) 上でも 5.83:1 >= 4.5:1 (WCAG 2.1 AA)
     */
    const val UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY: Int = 54
    const val UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY: Int = 56

    const val OVERLAY_NAV_CONTRAST_DISABLE_THRESHOLD: Int = 85

    const val WALLPAPER_WHITE_TEXT_ARGB: Int = 0xFFFFFFFF.toInt()
    const val WALLPAPER_BLACK_TEXT_ARGB: Int = 0xFF111317.toInt()
    const val WALLPAPER_BLACK_OVERLAY_ARGB: Int = 0xFF000000.toInt()
    const val WALLPAPER_WHITE_OVERLAY_ARGB: Int = 0xFFFFFFFF.toInt()

    val UNAVAILABLE_COLOR_METRICS = WallpaperColorMetrics(
        colorSource = WallpaperColorSource.UNAVAILABLE,
        supportsDarkText = null,
        primaryLuminance = null,
        luminanceSpread = null,
    )

    fun sanitizeOverlayOpacity(raw: Long?): Int {
        if (raw == null || raw < 0L || raw > 100L) {
            return DEFAULT_WALLPAPER_OVERLAY_OPACITY
        }
        return raw.toInt()
    }

    /**
     * 壁紙種別を static / live / unknown の 3 状態で判定する。
     * - getWallpaperInfo() が例外を送出した場合は unknown とする（壁紙表示自体は継続）。
     * - getWallpaperInfo() が非 null ならライブ壁紙と判定する。
     * - API 30〜33 では QUERY_ALL_PACKAGES なしのパッケージ可視性制約によりライブ壁紙でも null が返り得るため unknown とする。
     * - API 24〜29 または API 34+（WallpaperService queries 宣言あり）で getWallpaperInfo() == null かつ
     *   getWallpaperId(FLAG_SYSTEM) > 0 の場合のみ静止画壁紙と判定する。
     */
    fun classifyWallpaperKind(
        apiLevel: Int,
        hasWallpaperInfo: Boolean,
        infoQueryFailed: Boolean,
        wallpaperId: Int,
    ): WallpaperKind {
        if (infoQueryFailed) {
            return WallpaperKind.UNKNOWN
        }
        if (hasWallpaperInfo) {
            return WallpaperKind.LIVE
        }
        if (apiLevel in 30..33) {
            return WallpaperKind.UNKNOWN
        }
        if (wallpaperId > 0) {
            return WallpaperKind.STATIC
        }
        return WallpaperKind.UNKNOWN
    }

    /**
     * API レベルに応じた公開壁紙色情報（WallpaperColors / colorHints）から明暗判定・輝度統計を算出する。
     * - API 24〜26 または primaryArgb == null: UNAVAILABLE
     * - API 31+ かつ colorHints != null: HINT_SUPPORTS_DARK_TEXT を優先 (HINTS)
     * - API 27〜30（または hints 欠落時）: primary/secondary/tertiary の重み付き相対輝度で判定 (PALETTE)
     */
    fun analyzeWallpaperColors(
        apiLevel: Int,
        primaryArgb: Int?,
        secondaryArgb: Int?,
        tertiaryArgb: Int?,
        colorHints: Int?,
    ): WallpaperColorMetrics {
        if (apiLevel < 27 || primaryArgb == null) {
            return UNAVAILABLE_COLOR_METRICS
        }

        val l1 = SystemUiCore.relativeLuminance(toOpaqueArgb(primaryArgb))
        val l2 = secondaryArgb?.let { SystemUiCore.relativeLuminance(toOpaqueArgb(it)) }
        val l3 = tertiaryArgb?.let { SystemUiCore.relativeLuminance(toOpaqueArgb(it)) }

        var weightSum = 0.60
        var weightedAcc = 0.60 * l1
        var minLum = l1
        var maxLum = l1

        if (l2 != null) {
            weightSum += 0.25
            weightedAcc += 0.25 * l2
            minLum = min(minLum, l2)
            maxLum = max(maxLum, l2)
        }
        if (l3 != null) {
            weightSum += 0.15
            weightedAcc += 0.15 * l3
            minLum = min(minLum, l3)
            maxLum = max(maxLum, l3)
        }

        val weightedLum = (weightedAcc / weightSum).coerceIn(0.0, 1.0)
        val spread = (maxLum - minLum).coerceIn(0.0, 1.0)

        if (apiLevel >= 31 && colorHints != null) {
            val supportsDarkText = (colorHints and HINT_SUPPORTS_DARK_TEXT) != 0
            return WallpaperColorMetrics(
                colorSource = WallpaperColorSource.HINTS,
                supportsDarkText = supportsDarkText,
                primaryLuminance = weightedLum,
                luminanceSpread = spread,
            )
        }

        val supportsDarkText = weightedLum >= 0.50 && minLum >= 0.25
        return WallpaperColorMetrics(
            colorSource = WallpaperColorSource.PALETTE,
            supportsDarkText = supportsDarkText,
            primaryLuminance = weightedLum,
            luminanceSpread = spread,
        )
    }

    fun resolveEffectiveTextIsBlack(
        mode: WallpaperTextColorMode,
        supportsDarkText: Boolean?,
    ): Boolean {
        return when (mode) {
            WallpaperTextColorMode.WHITE -> false
            WallpaperTextColorMode.BLACK -> true
            WallpaperTextColorMode.AUTO -> supportsDarkText == true
        }
    }

    /**
     * Web 側 src/launcher/wallpaper.ts の resolveAutoWallpaperOverlayOpacity と完全に同一の算出規則。
     */
    fun resolveAutoOverlayOpacity(
        effectiveTextIsBlack: Boolean,
        metrics: WallpaperColorMetrics,
    ): Int {
        val lum = metrics.primaryLuminance
        val spread = metrics.luminanceSpread
        val hasLuminance = metrics.colorSource != WallpaperColorSource.UNAVAILABLE &&
            lum != null &&
            lum.isFinite()

        if (!hasLuminance) {
            if (metrics.supportsDarkText == true) {
                return if (effectiveTextIsBlack) 28 else UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY
            }
            if (metrics.supportsDarkText == false) {
                return if (!effectiveTextIsBlack) 24 else UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY
            }
            return if (!effectiveTextIsBlack) {
                UNAVAILABLE_WHITE_TEXT_AUTO_OVERLAY_OPACITY
            } else {
                UNAVAILABLE_BLACK_TEXT_AUTO_OVERLAY_OPACITY
            }
        }

        val clampedLum = lum!!.coerceIn(0.0, 1.0)
        val mixedBump = if (spread != null && spread.isFinite() && spread >= 0.35) 8 else 0

        if (!effectiveTextIsBlack) {
            val base = when {
                clampedLum <= 0.12 -> 16
                clampedLum <= 0.35 -> 28
                clampedLum < 0.70 -> 46
                else -> 54
            }
            return min(56, base + mixedBump)
        }

        val base = when {
            clampedLum >= 0.78 -> 18
            clampedLum >= 0.45 -> 32
            clampedLum > 0.15 -> 52
            else -> 58
        }
        return min(62, base + mixedBump)
    }

    /**
     * 起動直後（初回非同期壁紙色情報取得完了前）の暫定システムバー設定を算出する。
     * Web 側 createInitialWallpaperState と同一条件（UNAVAILABLE_COLOR_METRICS）を用いることで
     * コールドスタート時のネイティブ側と Web 側の暫定配色を一致させる。
     */
    fun resolveBootWallpaperUi(
        background: NativeBackgroundPreference,
        metrics: WallpaperColorMetrics = UNAVAILABLE_COLOR_METRICS,
    ): ResolvedBootWallpaperUi {
        val effectiveTextIsBlack = resolveEffectiveTextIsBlack(
            mode = background.wallpaperTextColor,
            supportsDarkText = metrics.supportsDarkText,
        )
        val overlayOpacity = if (background.wallpaperOverlayMode == WallpaperOverlayMode.MANUAL) {
            background.wallpaperOverlayOpacity.coerceIn(0, 100)
        } else {
            resolveAutoOverlayOpacity(effectiveTextIsBlack, metrics)
        }
        return ResolvedBootWallpaperUi(
            effectiveTextIsBlack = effectiveTextIsBlack,
            overlayOpacityPercent = overlayOpacity,
            lightStatusBarIcons = effectiveTextIsBlack,
            lightNavigationBarIcons = effectiveTextIsBlack,
            enforceNavigationBarContrast = overlayOpacity < OVERLAY_NAV_CONTRAST_DISABLE_THRESHOLD,
        )
    }

    /**
     * 任意の壁紙単色に対する文字色・オーバーレイ合成後の WCAG 2.1 コントラスト比を算出する。
     */
    fun computeWallpaperTextContrast(
        effectiveTextIsBlack: Boolean,
        overlayOpacityPercent: Int,
        wallpaperBgArgb: Int,
    ): Double {
        val overlayArgb = if (effectiveTextIsBlack) WALLPAPER_WHITE_OVERLAY_ARGB else WALLPAPER_BLACK_OVERLAY_ARGB
        val textArgb = if (effectiveTextIsBlack) WALLPAPER_BLACK_TEXT_ARGB else WALLPAPER_WHITE_TEXT_ARGB
        val composited = SystemUiCore.compositeOverAlpha(
            fgArgb = overlayArgb,
            alpha = overlayOpacityPercent.coerceIn(0, 100) / 100.0,
            bgArgb = toOpaqueArgb(wallpaperBgArgb),
        )
        return SystemUiCore.contrastRatio(textArgb, composited)
    }

    fun resolveWallpaperPickerDecision(
        setWallpaperAllowed: Boolean,
        hasStandardPicker: Boolean,
        hasLiveChooser: Boolean,
    ): WallpaperPickerDecision {
        if (!setWallpaperAllowed) {
            return WallpaperPickerDecision.DISALLOWED
        }
        if (hasStandardPicker) {
            return WallpaperPickerDecision.LAUNCH_STANDARD
        }
        if (hasLiveChooser) {
            return WallpaperPickerDecision.LAUNCH_LIVE_CHOOSER
        }
        return WallpaperPickerDecision.UNAVAILABLE
    }

    /**
     * seq 以外の全フィールドに変化がある場合のみイベント通知対象とする。
     */
    fun hasMeaningfulChange(
        previous: WallpaperStateSnapshot?,
        next: WallpaperStateSnapshot,
    ): Boolean {
        if (previous == null) {
            return true
        }
        return previous.copy(seq = 0L) != next.copy(seq = 0L)
    }

    private fun toOpaqueArgb(argb: Int): Int {
        return (0xFF shl 24) or (argb and 0x00FFFFFF)
    }
}

/**
 * WallpaperMonitor の世代管理・ライフサイクル・遅延コールバック破棄を司る純粋ステートマシン。
 *
 * - Activity 停止 / 破棄・WebView 切り離し・監視無効化で monitorEpoch / sessionEpoch を更新し、
 *   バックグラウンド I/O や OS からの遅延コールバックが古い世代で発火しても確実に破棄する。
 * - 単調増加する seq を払い出し、Web 側の WallpaperStateGuard と整合させる。
 */
class WallpaperMonitorCoordinator {
    private var disposed: Boolean = false
    private var foreground: Boolean = false
    private var monitoringDesired: Boolean = false
    private var listenerRegistered: Boolean = false

    private var sessionEpoch: Long = 0L
    private var monitorEpoch: Long = 0L
    private var nextRequestGen: Long = 0L
    private var lastAppliedRequestGen: Long = 0L
    private var lastPublishedSeq: Long = 0L
    private var lastPublishedSnapshot: WallpaperStateSnapshot? = null

    fun isDisposed(): Boolean = disposed
    fun isForeground(): Boolean = foreground
    fun isMonitoringDesired(): Boolean = monitoringDesired
    fun isListenerRegistered(): Boolean = listenerRegistered
    fun currentMonitorEpoch(): Long = monitorEpoch
    fun currentSessionEpoch(): Long = sessionEpoch
    fun lastSnapshot(): WallpaperStateSnapshot? = lastPublishedSnapshot

    fun onActivityStart(): WallpaperListenerTransition {
        if (disposed) {
            return WallpaperListenerTransition.NONE
        }
        foreground = true
        return syncListenerState()
    }

    fun onActivityStop(): WallpaperListenerTransition {
        if (disposed) {
            return WallpaperListenerTransition.NONE
        }
        foreground = false
        monitorEpoch += 1L
        return syncListenerState()
    }

    fun setMonitoringDesired(desired: Boolean): WallpaperListenerTransition {
        if (disposed) {
            return WallpaperListenerTransition.NONE
        }
        if (monitoringDesired == desired) {
            return WallpaperListenerTransition.NONE
        }
        monitoringDesired = desired
        if (!desired) {
            monitorEpoch += 1L
        }
        return syncListenerState()
    }

    /**
     * WebView レンダラー終了・切り離し時（復旧・フォールバック遷移）に既存セッションを無効化する。
     */
    fun onWebViewDetached(): WallpaperListenerTransition {
        if (disposed) {
            return WallpaperListenerTransition.NONE
        }
        monitoringDesired = false
        sessionEpoch += 1L
        monitorEpoch += 1L
        return syncListenerState()
    }

    fun dispose(): WallpaperListenerTransition {
        if (disposed) {
            return WallpaperListenerTransition.NONE
        }
        disposed = true
        foreground = false
        monitoringDesired = false
        sessionEpoch += 1L
        monitorEpoch += 1L
        return syncListenerState()
    }

    /**
     * 明示取得（getWallpaperState / 復帰時リフレッシュ）用のトークンを発行する。
     */
    fun beginExplicitFetch(): WallpaperFetchToken? {
        if (disposed) {
            return null
        }
        nextRequestGen += 1L
        return WallpaperFetchToken(
            sessionEpoch = sessionEpoch,
            monitorEpoch = monitorEpoch,
            requestGen = nextRequestGen,
            fromListener = false,
        )
    }

    /**
     * OS 壁紙変更リスナー起点の取得用トークンを発行する。監視無効・バックグラウンド時は null。
     */
    fun beginListenerFetch(): WallpaperFetchToken? {
        if (disposed || !listenerRegistered || !foreground || !monitoringDesired) {
            return null
        }
        nextRequestGen += 1L
        return WallpaperFetchToken(
            sessionEpoch = sessionEpoch,
            monitorEpoch = monitorEpoch,
            requestGen = nextRequestGen,
            fromListener = true,
        )
    }

    /**
     * OS リスナーからの遅延通知・デバウンス完了時、登録時世代と現在状態が一致するか検証する。
     */
    fun isListenerEpochActive(expectedMonitorEpoch: Long): Boolean {
        return !disposed &&
            listenerRegistered &&
            foreground &&
            monitoringDesired &&
            monitorEpoch == expectedMonitorEpoch
    }

    /**
     * 非同期取得結果を検証して採用し、新しい seq を付与したスナップショットを返す。
     * 破棄済み・世代不一致・古いリクエスト完了時は null を返して安全に捨てる。
     */
    fun acceptFetchResult(
        token: WallpaperFetchToken,
        rawSnapshot: WallpaperStateSnapshot,
    ): WallpaperStateSnapshot? {
        if (disposed || token.sessionEpoch != sessionEpoch) {
            return null
        }
        if (token.fromListener) {
            if (!isListenerEpochActive(token.monitorEpoch)) {
                return null
            }
        }
        if (token.requestGen < lastAppliedRequestGen) {
            return null
        }
        lastAppliedRequestGen = token.requestGen
        lastPublishedSeq += 1L
        val published = rawSnapshot.copy(seq = lastPublishedSeq)
        lastPublishedSnapshot = published
        return published
    }

    /**
     * ウィンドウ透過適用失敗等のランタイム状態変化を強制発行する。
     */
    fun recordRuntimeOverride(rawSnapshot: WallpaperStateSnapshot): WallpaperStateSnapshot? {
        if (disposed) {
            return null
        }
        nextRequestGen += 1L
        lastAppliedRequestGen = nextRequestGen
        lastPublishedSeq += 1L
        val published = rawSnapshot.copy(seq = lastPublishedSeq)
        lastPublishedSnapshot = published
        return published
    }

    private fun syncListenerState(): WallpaperListenerTransition {
        val shouldBeRegistered = !disposed && foreground && monitoringDesired
        if (shouldBeRegistered == listenerRegistered) {
            return WallpaperListenerTransition.NONE
        }
        listenerRegistered = shouldBeRegistered
        return if (shouldBeRegistered) {
            WallpaperListenerTransition.REGISTER
        } else {
            WallpaperListenerTransition.UNREGISTER
        }
    }
}

/**
 * Activity 単位の壁紙ランタイム失敗状態（window_error 等）とサポート判定を管理する純粋ステートマシン。
 *
 * - ウィンドウ透過失敗（onWindowError）後は、通常の壁紙状態取得・OS からの壁紙変更通知では
 *   失敗状態を解除せず、一貫して supported=false / WINDOW_ERROR として扱う。
 * - 失敗状態の解除は、Activity のフォアグラウンド復帰（onActivityStart）または
 *   ユーザー操作による明示的な再試行（completeExplicitRetry）に限定する。
 * - 明示的再試行の非同期問い合わせ中に新たな onWindowError が発生した場合は、
 *   世代番号（failureGen）の変化で検出し、古い再試行結果で失敗状態を上書きしない。
 */
class WallpaperRuntimeFailureState {
    private var windowFailed: Boolean = false
    private var bootSupported: Boolean? = null
    private var bootUnavailableReason: WallpaperUnavailableReason? = null
    private var failureGen: Long = 0L
    private var lastNotifiedWindowErrorGen: Long = 0L

    fun isWindowFailed(): Boolean = windowFailed
    fun bootSupported(): Boolean? = bootSupported
    fun bootUnavailableReason(): WallpaperUnavailableReason? = bootUnavailableReason
    fun currentFailureGen(): Long = failureGen

    fun canAttemptWallpaperWindow(): Boolean = !windowFailed && bootSupported != false

    fun effectiveWallpaperSupported(): Boolean = !windowFailed && bootSupported != false

    fun effectiveUnavailableReason(): WallpaperUnavailableReason? {
        return when {
            windowFailed -> bootUnavailableReason ?: WallpaperUnavailableReason.WINDOW_ERROR
            bootSupported == false -> bootUnavailableReason ?: WallpaperUnavailableReason.NOT_SUPPORTED
            else -> null
        }
    }

    fun shouldRunSyncSupportProbe(): Boolean = !windowFailed && bootSupported == null

    fun recordSyncSupportProbe(supported: Boolean, reason: WallpaperUnavailableReason?) {
        if (windowFailed) {
            return
        }
        bootSupported = supported
        bootUnavailableReason = if (supported) {
            null
        } else {
            reason ?: WallpaperUnavailableReason.NOT_SUPPORTED
        }
    }

    fun resetBootProbeForSolidMode() {
        if (!windowFailed) {
            bootSupported = null
            bootUnavailableReason = null
        }
    }

    fun onWindowError(reason: WallpaperUnavailableReason = WallpaperUnavailableReason.WINDOW_ERROR) {
        failureGen += 1L
        windowFailed = true
        bootSupported = false
        bootUnavailableReason = reason
    }

    /**
     * Activity のフォアグラウンド復帰時（onStart）に一度だけ再確認できるよう失敗状態を解除する。
     */
    fun onActivityStart(): Boolean {
        if (!windowFailed) {
            return false
        }
        windowFailed = false
        bootSupported = null
        bootUnavailableReason = null
        return true
    }

    /**
     * 通常の壁紙状態取得（getWallpaperState）結果を現在のランタイム失敗状態と整合させる。
     * windowFailed 中は失敗フラグを解除せず、常に supported=false / WINDOW_ERROR へマスクする。
     */
    fun reconcileNormalReadSnapshot(snapshot: WallpaperStateSnapshot): WallpaperStateSnapshot {
        if (windowFailed) {
            if (lastNotifiedWindowErrorGen < failureGen) {
                lastNotifiedWindowErrorGen = failureGen
            }
            return maskAsWindowError(snapshot)
        }
        if (snapshot.supported) {
            bootSupported = true
            bootUnavailableReason = null
        } else if (snapshot.unavailableReason != null) {
            bootSupported = false
            bootUnavailableReason = snapshot.unavailableReason
        }
        return snapshot
    }

    /**
     * OS 壁紙変更通知・ブート先行取得・ランタイムフォールバック通知を整合させる。
     * - windowFailed 中は失敗フラグを解除しない。
     * - 現在の失敗世代について初回通知（recordRuntimeFallback 等）のみ WINDOW_ERROR として通し、
     *   同一失敗世代中の後続 OS 壁紙変更通知は null を返して冗長通知および再試行競合を抑止する。
     */
    fun reconcileListenerSnapshot(snapshot: WallpaperStateSnapshot): WallpaperStateSnapshot? {
        if (windowFailed) {
            if (lastNotifiedWindowErrorGen < failureGen) {
                lastNotifiedWindowErrorGen = failureGen
                return maskAsWindowError(snapshot)
            }
            return null
        }
        if (snapshot.supported) {
            bootSupported = true
            bootUnavailableReason = null
        } else if (snapshot.unavailableReason != null) {
            bootSupported = false
            bootUnavailableReason = snapshot.unavailableReason
        }
        return snapshot
    }

    /**
     * ユーザー操作による明示的な壁紙表示再試行（retryWallpaperDisplay）の非同期取得結果を確定する。
     * - 問い合わせ中に新たな onWindowError() が発生していない場合（failureGen == expectedFailureGen）のみ
     *   ランタイム失敗状態を解除して再評価結果を反映する。
     * - 問い合わせ中に新たな window_error が発生していた場合は失敗状態を維持し WINDOW_ERROR へマスクする。
     */
    fun completeExplicitRetry(
        expectedFailureGen: Long,
        snapshot: WallpaperStateSnapshot,
    ): WallpaperStateSnapshot {
        if (failureGen != expectedFailureGen) {
            return maskAsWindowError(snapshot)
        }
        windowFailed = false
        if (snapshot.supported) {
            bootSupported = true
            bootUnavailableReason = null
        } else {
            bootSupported = false
            bootUnavailableReason = snapshot.unavailableReason ?: WallpaperUnavailableReason.NOT_SUPPORTED
        }
        return snapshot
    }

    private fun maskAsWindowError(snapshot: WallpaperStateSnapshot): WallpaperStateSnapshot {
        val reason = bootUnavailableReason ?: WallpaperUnavailableReason.WINDOW_ERROR
        return if (!snapshot.supported && snapshot.unavailableReason == reason) {
            snapshot
        } else {
            snapshot.copy(
                supported = false,
                unavailableReason = reason,
            )
        }
    }
}

