package com.mtsgi.vaunch

import java.util.Locale
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SystemUiSurfaceMode {
    SOLID,
    WALLPAPER,
}

enum class DisplayCutoutPolicy {
    NONE,
    SHORT_EDGES,
    ALWAYS,
}

data class RawInsetsPx(
    val left: Int = 0,
    val top: Int = 0,
    val right: Int = 0,
    val bottom: Int = 0,
) {
    fun coercedNonNegative(): RawInsetsPx {
        return RawInsetsPx(
            left = left.coerceAtLeast(0),
            top = top.coerceAtLeast(0),
            right = right.coerceAtLeast(0),
            bottom = bottom.coerceAtLeast(0),
        )
    }

    companion object {
        val ZERO = RawInsetsPx(0, 0, 0, 0)
    }
}

data class CssInsetsDp(
    val left: Double = 0.0,
    val top: Double = 0.0,
    val right: Double = 0.0,
    val bottom: Double = 0.0,
) {
    companion object {
        val ZERO = CssInsetsDp(0.0, 0.0, 0.0, 0.0)
    }
}

data class SystemUiPalette(
    val backgroundColor: Int,
    val surfaceColor: Int,
    val borderColor: Int,
    val textColor: Int,
    val mutedTextColor: Int,
    val accentColor: Int,
    val accentTextColor: Int,
)

/**
 * システムバー・ウィンドウ背景の要求仕様。
 * #6 ではシステム連動の SOLID のみ使用するが、#9（明示的ライト/ダーク）および
 * #10（壁紙透過・バー個別明暗・ナビバーコントラスト強制）へそのまま拡張できる境界を持つ。
 */
data class SystemUiAppearanceSpec(
    val isDark: Boolean,
    val surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID,
    val lightStatusBarIconsOverride: Boolean? = null,
    val lightNavigationBarIconsOverride: Boolean? = null,
    val enforceNavigationBarContrastOverride: Boolean? = null,
)

data class ResolvedSystemUiAppearance(
    val apiLevel: Int,
    val isDark: Boolean,
    val surfaceMode: SystemUiSurfaceMode,
    val decorBackgroundColor: Int,
    val webViewBackgroundColor: Int,
    val statusBarColor: Int,
    val navigationBarColor: Int,
    val shouldApplyLegacyBarColors: Boolean,
    val lightStatusBarIcons: Boolean,
    val lightNavigationBarIcons: Boolean,
    val enforceStatusBarContrast: Boolean,
    val enforceNavigationBarContrast: Boolean,
    val cutoutPolicy: DisplayCutoutPolicy,
)

data class WebViewInsetsPlan(
    val contentBottomPaddingPx: Int,
    val effectiveSafeAreaPx: RawInsetsPx,
    val safeAreaCss: CssInsetsDp,
    val gestureExclusionCss: CssInsetsDp,
    val imeBottomPx: Int,
    val imeBottomCss: Double,
    val imeVisible: Boolean,
    val imeDocked: Boolean,
    val shouldClearChildImeInsets: Boolean,
    val osAlreadyShrunkPx: RawInsetsPx,
    val childInsetsConsumePx: RawInsetsPx = RawInsetsPx.ZERO,
)

data class WindowRectPx(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
    val isValid: Boolean get() = width > 0 && height > 0
}

data class WindowShrinkBaselineKey(
    val decorWidthPx: Int,
    val screenWidthDp: Int,
    val screenHeightDp: Int,
    val orientation: Int,
    val densityDpi: Int,
    val isInMultiWindowMode: Boolean,
)

data class WindowShrinkMeasurementInput(
    val decorWidthPx: Int,
    val decorHeightPx: Int,
    val contentLeftInWindowPx: Int,
    val contentTopInWindowPx: Int,
    val contentWidthPx: Int,
    val contentHeightPx: Int,
    val imeVisible: Boolean,
    val baselineKey: WindowShrinkBaselineKey?,
    val decorScreenRectPx: WindowRectPx? = null,
    val windowBoundsRectPx: WindowRectPx? = null,
)

/**
 * OS 側（API 24〜29 の adjustResize や OEM 実装）による事前縮小量を算出する純粋トラッカー。
 *
 * - DecorView と contentRoot の内部差分に加え、OS が DecorView と contentRoot の双方を
 *   同時に縮小した場合も、API 30+ の WindowMetrics 境界および同一画面構成での IME 非表示基準高さから検出する。
 * - 画面回転・折りたたみ開閉・画面サイズ/密度変更・マルチウィンドウ切替時は baselineKey が変わるため
 *   古い基準高さは自動的に破棄される。
 */
class OsWindowShrinkTracker {
    private var baselineKey: WindowShrinkBaselineKey? = null
    private var baselineDecorHeightPx: Int = 0

    fun reset() {
        baselineKey = null
        baselineDecorHeightPx = 0
    }

    fun measure(input: WindowShrinkMeasurementInput): RawInsetsPx {
        if (
            input.decorWidthPx <= 0 ||
            input.decorHeightPx <= 0 ||
            input.contentWidthPx <= 0 ||
            input.contentHeightPx <= 0
        ) {
            return RawInsetsPx.ZERO
        }

        val innerLeft = input.contentLeftInWindowPx.coerceAtLeast(0)
        val innerTop = input.contentTopInWindowPx.coerceAtLeast(0)
        val innerRight = (input.decorWidthPx - (input.contentLeftInWindowPx + input.contentWidthPx)).coerceAtLeast(0)
        val innerBottom = (input.decorHeightPx - (input.contentTopInWindowPx + input.contentHeightPx)).coerceAtLeast(0)

        var decorFrameLeft = 0
        var decorFrameTop = 0
        var decorFrameRight = 0
        var decorFrameBottom = 0
        val decorScreen = input.decorScreenRectPx
        val windowBounds = input.windowBoundsRectPx
        if (
            decorScreen != null &&
            windowBounds != null &&
            decorScreen.isValid &&
            windowBounds.isValid &&
            decorScreen.width == input.decorWidthPx &&
            decorScreen.height == input.decorHeightPx &&
            decorScreen.left >= windowBounds.left &&
            decorScreen.top >= windowBounds.top &&
            decorScreen.right <= windowBounds.right &&
            decorScreen.bottom <= windowBounds.bottom
        ) {
            decorFrameLeft = decorScreen.left - windowBounds.left
            decorFrameTop = decorScreen.top - windowBounds.top
            decorFrameRight = windowBounds.right - decorScreen.right
            decorFrameBottom = windowBounds.bottom - decorScreen.bottom
        }

        var baselineBottomShrink = 0
        val key = input.baselineKey
        if (key != null) {
            if (baselineKey != key) {
                if (!input.imeVisible) {
                    baselineKey = key
                    baselineDecorHeightPx = input.decorHeightPx
                } else {
                    baselineKey = null
                    baselineDecorHeightPx = 0
                }
            } else if (!input.imeVisible) {
                // 同一画面構成では IME 非表示時の最大高さを維持し、IME 閉鎖直後の 1 フレーム遅延や
                // IME 表示直前の先行レイアウトで基準高さが縮まないようにする
                baselineDecorHeightPx = max(baselineDecorHeightPx, input.decorHeightPx)
            } else if (baselineDecorHeightPx > input.decorHeightPx) {
                baselineBottomShrink = baselineDecorHeightPx - input.decorHeightPx
            }
        }

        val effectiveDecorBottom = max(decorFrameBottom, baselineBottomShrink)
        return RawInsetsPx(
            left = decorFrameLeft + innerLeft,
            top = decorFrameTop + innerTop,
            right = decorFrameRight + innerRight,
            bottom = effectiveDecorBottom + innerBottom,
        )
    }
}

enum class WebViewPageStage {
    DETACHED,
    INITIAL_ATTACH,
    LOADING,
    COMMIT_VISIBLE,
    LOADED,
}

data class InsetsInjectionAttempt(
    val webViewGen: Long,
    val pageGen: Long,
    val attemptId: Long,
    val plan: WebViewInsetsPlan,
)

sealed class InsetsInjectionFollowUp {
    data object None : InsetsInjectionFollowUp()
    data class InjectNow(val attempt: InsetsInjectionAttempt) : InsetsInjectionFollowUp()
    data class ScheduleRetry(val attempt: InsetsInjectionAttempt, val delayMs: Long) : InsetsInjectionFollowUp()
}

private data class InsetsInjectionKey(
    val webViewGen: Long,
    val pageGen: Long,
    val plan: WebViewInsetsPlan,
)

/**
 * WebView 世代・ページ世代・DOM 準備状態・非同期コールバック競合を管理する純粋ステートマシン。
 * - 同一の WebViewInsetsPlan でも新しいページ（pageGen 更新）や復旧後の新 WebView（webViewGen 更新）には
 *   注入を省略せず必ず適用する。
 * - DOM 準備前（"no_dom" / 失敗）の注入は確定扱いとせず、限定回数リトライおよびページ確定時に再適用する。
 * - 古い WebView / ページ世代の遅延コールバックは最新状態を汚染せず破棄する。
 */
class InsetsInjectionCoordinator(
    private val retryDelaysMs: List<Long> = DEFAULT_RETRY_DELAYS_MS,
) {
    private var webViewGen: Long = 0L
    private var pageGen: Long = 0L
    private var nextAttemptId: Long = 0L
    private var lastDispatchedAttemptId: Long = 0L
    private var pageStage: WebViewPageStage = WebViewPageStage.DETACHED
    private var latestPlan: WebViewInsetsPlan? = null
    private var confirmedKey: InsetsInjectionKey? = null
    private var inFlight: InsetsInjectionAttempt? = null
    private var scheduledRetry: InsetsInjectionAttempt? = null
    private var domRetryCount: Int = 0

    fun currentWebViewGen(): Long = webViewGen
    fun currentPageGen(): Long = pageGen
    fun currentStage(): WebViewPageStage = pageStage
    fun latestPlan(): WebViewInsetsPlan? = latestPlan

    fun onWebViewAttached(): InsetsInjectionAttempt? {
        webViewGen += 1L
        pageGen = 0L
        pageStage = WebViewPageStage.INITIAL_ATTACH
        confirmedKey = null
        inFlight = null
        scheduledRetry = null
        domRetryCount = 0
        val plan = latestPlan ?: return null
        return beginAttempt(plan)
    }

    fun onWebViewDetached() {
        webViewGen += 1L
        pageGen = 0L
        pageStage = WebViewPageStage.DETACHED
        confirmedKey = null
        inFlight = null
        scheduledRetry = null
        domRetryCount = 0
    }

    fun onPageStarted() {
        if (pageStage == WebViewPageStage.DETACHED) {
            return
        }
        pageGen += 1L
        pageStage = WebViewPageStage.LOADING
        confirmedKey = null
        inFlight = null
        scheduledRetry = null
        domRetryCount = 0
    }

    fun onPageCommitVisible(): InsetsInjectionAttempt? {
        if (pageStage == WebViewPageStage.DETACHED) {
            return null
        }
        pageStage = WebViewPageStage.COMMIT_VISIBLE
        // 新しい DOM がコミットされたため、前回ページと同一の Insets 値であっても必ず再注入する
        confirmedKey = null
        inFlight = null
        scheduledRetry = null
        domRetryCount = 0
        val plan = latestPlan ?: return null
        return beginAttempt(plan)
    }

    fun onPageLoaded(): InsetsInjectionAttempt? {
        if (pageStage == WebViewPageStage.DETACHED) {
            return null
        }
        pageStage = WebViewPageStage.LOADED
        val plan = latestPlan ?: return null
        val key = InsetsInjectionKey(webViewGen, pageGen, plan)
        if (confirmedKey == key) {
            return null
        }
        if (inFlightMatches(plan)) {
            return null
        }
        scheduledRetry = null
        domRetryCount = 0
        return beginAttempt(plan)
    }

    fun onInsetsUpdated(plan: WebViewInsetsPlan): InsetsInjectionAttempt? {
        latestPlan = plan
        if (pageStage == WebViewPageStage.DETACHED || pageStage == WebViewPageStage.LOADING) {
            return null
        }
        val key = InsetsInjectionKey(webViewGen, pageGen, plan)
        if (confirmedKey == key || inFlightMatches(plan)) {
            return null
        }
        scheduledRetry = null
        domRetryCount = 0
        return beginAttempt(plan)
    }

    fun onInjectionResult(
        attempt: InsetsInjectionAttempt,
        applied: Boolean,
    ): InsetsInjectionFollowUp {
        if (
            pageStage == WebViewPageStage.DETACHED ||
            attempt.webViewGen != webViewGen ||
            attempt.pageGen != pageGen ||
            attempt.attemptId < lastDispatchedAttemptId
        ) {
            return InsetsInjectionFollowUp.None
        }

        if (inFlight?.attemptId == attempt.attemptId) {
            inFlight = null
        }

        val currentLatest = latestPlan
        if (applied) {
            if (currentLatest == attempt.plan) {
                confirmedKey = InsetsInjectionKey(webViewGen, pageGen, attempt.plan)
                scheduledRetry = null
                domRetryCount = 0
                return InsetsInjectionFollowUp.None
            }
            if (currentLatest != null && pageStage != WebViewPageStage.LOADING) {
                if (!inFlightMatches(currentLatest)) {
                    scheduledRetry = null
                    domRetryCount = 0
                    return InsetsInjectionFollowUp.InjectNow(beginAttempt(currentLatest))
                }
            }
            return InsetsInjectionFollowUp.None
        }

        // DOM 未準備（"no_dom" / 失敗）: 確定扱いにせず、同一世代かつ LOADING 以外なら限定リトライ
        if (currentLatest != null && pageStage != WebViewPageStage.LOADING) {
            if (currentLatest != attempt.plan && !inFlightMatches(currentLatest)) {
                scheduledRetry = null
                domRetryCount = 0
                return InsetsInjectionFollowUp.InjectNow(beginAttempt(currentLatest))
            }
            if (domRetryCount < retryDelaysMs.size && inFlight == null) {
                val delayMs = retryDelaysMs[domRetryCount]
                domRetryCount += 1
                nextAttemptId += 1L
                val retryAttempt = InsetsInjectionAttempt(
                    webViewGen = webViewGen,
                    pageGen = pageGen,
                    attemptId = nextAttemptId,
                    plan = currentLatest,
                )
                scheduledRetry = retryAttempt
                return InsetsInjectionFollowUp.ScheduleRetry(retryAttempt, delayMs)
            }
        }
        return InsetsInjectionFollowUp.None
    }

    fun hasInFlightAttempt(): Boolean = inFlight != null

    fun onInjectionException(
        attempt: InsetsInjectionAttempt,
        canRetry: Boolean,
    ): InsetsInjectionFollowUp {
        if (
            pageStage == WebViewPageStage.DETACHED ||
            attempt.webViewGen != webViewGen ||
            attempt.pageGen != pageGen ||
            attempt.attemptId < lastDispatchedAttemptId
        ) {
            return InsetsInjectionFollowUp.None
        }

        if (inFlight?.attemptId == attempt.attemptId) {
            inFlight = null
        }

        if (!canRetry) {
            scheduledRetry = null
            domRetryCount = 0
            return InsetsInjectionFollowUp.None
        }

        // 有効な WebView での一時的な例外: inFlight を解除した上で同期再帰を避け遅延リトライを予約する
        val currentLatest = latestPlan
        if (currentLatest != null && pageStage != WebViewPageStage.LOADING) {
            if (domRetryCount < retryDelaysMs.size && inFlight == null) {
                val delayMs = retryDelaysMs[domRetryCount]
                domRetryCount += 1
                nextAttemptId += 1L
                val retryAttempt = InsetsInjectionAttempt(
                    webViewGen = webViewGen,
                    pageGen = pageGen,
                    attemptId = nextAttemptId,
                    plan = currentLatest,
                )
                scheduledRetry = retryAttempt
                return InsetsInjectionFollowUp.ScheduleRetry(retryAttempt, delayMs)
            }
        }
        return InsetsInjectionFollowUp.None
    }

    fun onScheduledRetryDue(scheduled: InsetsInjectionAttempt): InsetsInjectionAttempt? {
        if (
            pageStage == WebViewPageStage.DETACHED ||
            pageStage == WebViewPageStage.LOADING ||
            scheduled.webViewGen != webViewGen ||
            scheduled.pageGen != pageGen
        ) {
            return null
        }
        if (scheduledRetry?.attemptId != scheduled.attemptId) {
            return null
        }
        scheduledRetry = null
        val currentLatest = latestPlan ?: return null
        val key = InsetsInjectionKey(webViewGen, pageGen, currentLatest)
        if (confirmedKey == key || inFlightMatches(currentLatest)) {
            return null
        }
        return beginAttempt(currentLatest)
    }

    fun onScheduledRetryAborted(scheduled: InsetsInjectionAttempt) {
        if (scheduledRetry?.attemptId == scheduled.attemptId) {
            scheduledRetry = null
        }
    }

    private fun inFlightMatches(plan: WebViewInsetsPlan): Boolean {
        val current = inFlight ?: return false
        return current.webViewGen == webViewGen &&
            current.pageGen == pageGen &&
            current.plan == plan
    }

    private fun beginAttempt(plan: WebViewInsetsPlan): InsetsInjectionAttempt {
        nextAttemptId += 1L
        lastDispatchedAttemptId = nextAttemptId
        // 別計画を送信した時点で以前の確定状態は無効化（IME 開→閉の高速往復で再注入が省略されないようにする）
        confirmedKey = null
        val attempt = InsetsInjectionAttempt(
            webViewGen = webViewGen,
            pageGen = pageGen,
            attemptId = nextAttemptId,
            plan = plan,
        )
        inFlight = attempt
        return attempt
    }

    companion object {
        val DEFAULT_RETRY_DELAYS_MS: List<Long> = listOf(32L, 80L)
    }
}

/**
 * evaluateJavascript の実行・例外処理・遅延リトライ予約を担う純粋ディスパッチャ。
 * 例外発生時も InsetsInjectionCoordinator へ必ず失敗通知を行い、有効な WebView で
 * inFlight が残留して再注入不能になることを防ぎつつ、破棄済み WebView への再試行を抑止する。
 */
internal fun dispatchInsetsInjectionAttempt(
    coordinator: InsetsInjectionCoordinator,
    attempt: InsetsInjectionAttempt,
    isTargetUsable: () -> Boolean,
    evaluateJs: (script: String, onResult: (String?) -> Unit) -> Unit,
    scheduleRetry: (scheduledAttempt: InsetsInjectionAttempt, delayMs: Long) -> Unit,
) {
    if (!isTargetUsable()) {
        coordinator.onInjectionException(attempt, canRetry = false)
        return
    }
    val script = SystemUiCore.buildWebViewInsetsScript(attempt.plan)
    try {
        evaluateJs(script) { rawResult ->
            if (!isTargetUsable()) {
                coordinator.onInjectionException(attempt, canRetry = false)
                return@evaluateJs
            }
            val applied = SystemUiCore.isEvaluateResultApplied(rawResult)
            when (val followUp = coordinator.onInjectionResult(attempt, applied)) {
                is InsetsInjectionFollowUp.None -> Unit
                is InsetsInjectionFollowUp.InjectNow -> {
                    dispatchInsetsInjectionAttempt(
                        coordinator = coordinator,
                        attempt = followUp.attempt,
                        isTargetUsable = isTargetUsable,
                        evaluateJs = evaluateJs,
                        scheduleRetry = scheduleRetry,
                    )
                }
                is InsetsInjectionFollowUp.ScheduleRetry -> {
                    if (isTargetUsable()) {
                        scheduleRetry(followUp.attempt, followUp.delayMs)
                    } else {
                        coordinator.onScheduledRetryAborted(followUp.attempt)
                    }
                }
            }
        }
    } catch (error: Exception) {
        val canRetry = isTargetUsable() && !SystemUiCore.isDestroyedWebViewException(error)
        when (val followUp = coordinator.onInjectionException(attempt, canRetry)) {
            is InsetsInjectionFollowUp.None -> Unit
            is InsetsInjectionFollowUp.InjectNow -> Unit
            is InsetsInjectionFollowUp.ScheduleRetry -> {
                if (isTargetUsable()) {
                    scheduleRetry(followUp.attempt, followUp.delayMs)
                } else {
                    coordinator.onScheduledRetryAborted(followUp.attempt)
                }
            }
        }
    }
}

object SystemUiCore {
    const val LIGHT_BACKGROUND_COLOR: Int = 0xFFF8F9FA.toInt()
    const val DARK_BACKGROUND_COLOR: Int = 0xFF0F1115.toInt()
    const val TRANSPARENT_COLOR: Int = 0x00000000

    /**
     * API 24-25 では OS 制約によりナビゲーションバーアイコンが白固定となる。
     * ライト背景 (#F8F9FA) 上で 70% 白アイコンに対しても WCAG AA (4.58:1) を満たす
     * 保護スクリム (#B30F1115 -> 合成色 #545659, 100% 白アイコンで 7.34:1) を使用する。
     */
    const val API24_LIGHT_NAV_SCRIM_COLOR: Int = 0xB30F1115.toInt()

    /** ライトモード操作シート背景スクリム（#0F1115 @ 25% -> #BEBFC1、60% 黒アイコンで 4.64:1） */
    const val LIGHT_SHEET_SCRIM_COLOR: Int = 0x400F1115

    /** ダークモード操作シート背景スクリム（#000000 @ 56% -> #070709） */
    const val DARK_SHEET_SCRIM_COLOR: Int = 0x8F000000.toInt()

    private val LIGHT_PALETTE = SystemUiPalette(
        backgroundColor = LIGHT_BACKGROUND_COLOR,
        surfaceColor = 0xFFE9ECEF.toInt(),
        borderColor = 0x1F20242A,
        textColor = 0xFF20242A.toInt(),
        mutedTextColor = 0xFF656D76.toInt(),
        accentColor = 0xFF237F60.toInt(),
        accentTextColor = 0xFFFFFFFF.toInt(),
    )

    private val DARK_PALETTE = SystemUiPalette(
        backgroundColor = DARK_BACKGROUND_COLOR,
        surfaceColor = 0xFF20242A.toInt(),
        borderColor = 0x24EEF0F3,
        textColor = 0xFFEEF0F3.toInt(),
        mutedTextColor = 0xFF9CA2AB.toInt(),
        accentColor = 0xFF68C7A1.toInt(),
        accentTextColor = DARK_BACKGROUND_COLOR,
    )

    fun paletteFor(isDark: Boolean): SystemUiPalette {
        return if (isDark) DARK_PALETTE else LIGHT_PALETTE
    }

    /**
     * API 24〜36 および単色／将来の壁紙モードに応じたシステムバー・ウィンドウ外観を決定する。
     */
    fun resolveAppearance(
        apiLevel: Int,
        spec: SystemUiAppearanceSpec,
    ): ResolvedSystemUiAppearance {
        val palette = paletteFor(spec.isDark)
        val isWallpaper = spec.surfaceMode == SystemUiSurfaceMode.WALLPAPER

        val decorBg = if (isWallpaper) TRANSPARENT_COLOR else palette.backgroundColor
        val webViewBg = if (isWallpaper) TRANSPARENT_COLOR else palette.backgroundColor

        val lightStatusBarIcons = spec.lightStatusBarIconsOverride ?: !spec.isDark
        val desiredLightNavIcons = spec.lightNavigationBarIconsOverride ?: !spec.isDark
        val supportsLightNavBarIcons = apiLevel >= 26
        val lightNavBarIcons = if (supportsLightNavBarIcons) desiredLightNavIcons else false

        val needsLegacyNavScrim = !supportsLightNavBarIcons && (isWallpaper || desiredLightNavIcons)
        val navigationBarColor = if (needsLegacyNavScrim) {
            API24_LIGHT_NAV_SCRIM_COLOR
        } else {
            TRANSPARENT_COLOR
        }

        val enforceNavContrast = spec.enforceNavigationBarContrastOverride ?: isWallpaper
        val cutoutPolicy = when {
            apiLevel >= 30 -> DisplayCutoutPolicy.ALWAYS
            apiLevel >= 28 -> DisplayCutoutPolicy.SHORT_EDGES
            else -> DisplayCutoutPolicy.NONE
        }

        return ResolvedSystemUiAppearance(
            apiLevel = apiLevel,
            isDark = spec.isDark,
            surfaceMode = spec.surfaceMode,
            decorBackgroundColor = decorBg,
            webViewBackgroundColor = webViewBg,
            statusBarColor = TRANSPARENT_COLOR,
            navigationBarColor = navigationBarColor,
            shouldApplyLegacyBarColors = apiLevel < 35,
            lightStatusBarIcons = lightStatusBarIcons,
            lightNavigationBarIcons = lightNavBarIcons,
            enforceStatusBarContrast = false,
            enforceNavigationBarContrast = enforceNavContrast,
            cutoutPolicy = cutoutPolicy,
        )
    }

    /**
     * WebView モード向けの安全領域・IME・OS 端ジェスチャー除外計画を算出する。
     *
     * - API 24〜29 や OEM 実装で祖先ビュー／Window 側が既に contentRoot を縮小済みの場合
     *   (`osAlreadyShrunkPx`) は、その分を差し引いて二重パディング・二重安全余白を防止する。
     * - 浮動 IME（`imeVisible == true` かつ `imePx.bottom == 0`）はドック IME 扱いとせず、
     *   下部ナビゲーションバー分の安全領域を維持する。
     */
    fun computeWebViewInsetsPlan(
        systemBarsAndCutoutPx: RawInsetsPx,
        imePx: RawInsetsPx,
        imeVisible: Boolean,
        systemGesturesPx: RawInsetsPx,
        density: Float,
        osAlreadyShrunkPx: RawInsetsPx = RawInsetsPx.ZERO,
    ): WebViewInsetsPlan {
        val safeBars = systemBarsAndCutoutPx.coercedNonNegative()
        val safeIme = imePx.coercedNonNegative()
        val safeGestures = systemGesturesPx.coercedNonNegative()
        val shrunk = osAlreadyShrunkPx.coercedNonNegative()

        val rawImeBottom = if (imeVisible) safeIme.bottom else 0
        val imeDocked = imeVisible && rawImeBottom > 0
        val contentBottomPaddingPx = if (imeDocked) {
            (rawImeBottom - shrunk.bottom).coerceAtLeast(0)
        } else {
            0
        }
        val totalBottomCoveredPx = shrunk.bottom + contentBottomPaddingPx

        val effectiveSafeAreaPx = RawInsetsPx(
            left = (safeBars.left - shrunk.left).coerceAtLeast(0),
            top = (safeBars.top - shrunk.top).coerceAtLeast(0),
            right = (safeBars.right - shrunk.right).coerceAtLeast(0),
            bottom = (safeBars.bottom - totalBottomCoveredPx).coerceAtLeast(0),
        )

        val mergedGesturesPx = RawInsetsPx(
            left = (max(safeBars.left, safeGestures.left) - shrunk.left).coerceAtLeast(0),
            top = (max(safeBars.top, safeGestures.top) - shrunk.top).coerceAtLeast(0),
            right = (max(safeBars.right, safeGestures.right) - shrunk.right).coerceAtLeast(0),
            bottom = (max(safeBars.bottom, safeGestures.bottom) - totalBottomCoveredPx).coerceAtLeast(0),
        )

        val childInsetsConsumePx = RawInsetsPx(
            left = shrunk.left,
            top = shrunk.top,
            right = shrunk.right,
            bottom = totalBottomCoveredPx,
        )

        return WebViewInsetsPlan(
            contentBottomPaddingPx = contentBottomPaddingPx,
            effectiveSafeAreaPx = effectiveSafeAreaPx,
            safeAreaCss = toCssInsets(effectiveSafeAreaPx, density),
            gestureExclusionCss = toCssInsets(mergedGesturesPx, density),
            imeBottomPx = rawImeBottom,
            imeBottomCss = pxToCssDp(rawImeBottom, density),
            imeVisible = imeVisible,
            imeDocked = imeDocked,
            shouldClearChildImeInsets = imeDocked,
            osAlreadyShrunkPx = shrunk,
            childInsetsConsumePx = childInsetsConsumePx,
        )
    }

    /**
     * ネイティブフォールバック画面用の内側パディング（px）を算出する。
     * contentRoot 自体のパディングを 0 に保った上で、コンテナへ 1 回だけ適用する。
     */
    fun computeFallbackPaddingPx(
        baseHorizontalPx: Int,
        baseVerticalPx: Int,
        systemBarsAndCutoutPx: RawInsetsPx,
        imePx: RawInsetsPx,
        imeVisible: Boolean,
        osAlreadyShrunkPx: RawInsetsPx = RawInsetsPx.ZERO,
    ): RawInsetsPx {
        val safeH = baseHorizontalPx.coerceAtLeast(0)
        val safeV = baseVerticalPx.coerceAtLeast(0)
        val bars = systemBarsAndCutoutPx.coercedNonNegative()
        val shrunk = osAlreadyShrunkPx.coercedNonNegative()
        val imeBottom = if (imeVisible) imePx.bottom.coerceAtLeast(0) else 0

        val effectiveLeft = (bars.left - shrunk.left).coerceAtLeast(0)
        val effectiveTop = (bars.top - shrunk.top).coerceAtLeast(0)
        val effectiveRight = (bars.right - shrunk.right).coerceAtLeast(0)
        val effectiveBottom = (max(bars.bottom, imeBottom) - shrunk.bottom).coerceAtLeast(0)

        return RawInsetsPx(
            left = safeH + effectiveLeft,
            top = safeV + effectiveTop,
            right = safeH + effectiveRight,
            bottom = safeV + effectiveBottom,
        )
    }

    fun pxToCssDp(px: Int, density: Float): Double {
        if (px <= 0) {
            return 0.0
        }
        val safeDensity = if (density.isFinite() && density > 0f) density.toDouble() else 1.0
        val raw = px.toDouble() / safeDensity
        return (raw * 100.0).roundToInt() / 100.0
    }

    fun formatCssPx(dpValue: Double): String {
        if (!dpValue.isFinite() || dpValue <= 0.0) {
            return "0px"
        }
        val roundedHundredths = (dpValue * 100.0).roundToInt()
        if (roundedHundredths <= 0) {
            return "0px"
        }
        if (roundedHundredths % 100 == 0) {
            return "${roundedHundredths / 100}px"
        }
        val formatted = String.format(Locale.US, "%.2f", roundedHundredths / 100.0)
            .trimEnd('0')
            .trimEnd('.')
        return "${formatted}px"
    }

    fun formatCssNumber(dpValue: Double): String {
        if (!dpValue.isFinite() || dpValue <= 0.0) {
            return "0"
        }
        val roundedHundredths = (dpValue * 100.0).roundToInt()
        if (roundedHundredths <= 0) {
            return "0"
        }
        if (roundedHundredths % 100 == 0) {
            return (roundedHundredths / 100).toString()
        }
        return String.format(Locale.US, "%.2f", roundedHundredths / 100.0)
            .trimEnd('0')
            .trimEnd('.')
    }

    /**
     * WebView へ安全領域・OS 端ジェスチャー除外領域・ドック IME 状態を注入するスクリプトを生成する。
     * DOM が未準備なら "no_dom" を返し、反映成功時のみ "applied" を返す。
     */
    fun buildWebViewInsetsScript(plan: WebViewInsetsPlan): String {
        val safeTop = formatCssPx(plan.safeAreaCss.top)
        val safeRight = formatCssPx(plan.safeAreaCss.right)
        val safeBottom = formatCssPx(plan.safeAreaCss.bottom)
        val safeLeft = formatCssPx(plan.safeAreaCss.left)

        val gestureTop = formatCssPx(plan.gestureExclusionCss.top)
        val gestureRight = formatCssPx(plan.gestureExclusionCss.right)
        val gestureBottom = formatCssPx(plan.gestureExclusionCss.bottom)
        val gestureLeft = formatCssPx(plan.gestureExclusionCss.left)

        val imeBottomCss = formatCssPx(plan.imeBottomCss)

        val safeTopNum = formatCssNumber(plan.safeAreaCss.top)
        val safeRightNum = formatCssNumber(plan.safeAreaCss.right)
        val safeBottomNum = formatCssNumber(plan.safeAreaCss.bottom)
        val safeLeftNum = formatCssNumber(plan.safeAreaCss.left)

        val gestureTopNum = formatCssNumber(plan.gestureExclusionCss.top)
        val gestureRightNum = formatCssNumber(plan.gestureExclusionCss.right)
        val gestureBottomNum = formatCssNumber(plan.gestureExclusionCss.bottom)
        val gestureLeftNum = formatCssNumber(plan.gestureExclusionCss.left)

        val imeBottomNum = formatCssNumber(plan.imeBottomCss)
        val imeVisibleStr = if (plan.imeVisible) "true" else "false"
        val imeDockedStr = if (plan.imeDocked) "true" else "false"

        return buildString(512) {
            append("(function(){try{var d=document,r=d&&d.documentElement;")
            append("if(!r||!r.style){return\"no_dom\";}")
            append("var s=r.style;")
            append("s.setProperty(\"--vaunch-safe-top\",\"").append(safeTop).append("\");")
            append("s.setProperty(\"--vaunch-safe-right\",\"").append(safeRight).append("\");")
            append("s.setProperty(\"--vaunch-safe-bottom\",\"").append(safeBottom).append("\");")
            append("s.setProperty(\"--vaunch-safe-left\",\"").append(safeLeft).append("\");")
            append("s.setProperty(\"--vaunch-gesture-top\",\"").append(gestureTop).append("\");")
            append("s.setProperty(\"--vaunch-gesture-right\",\"").append(gestureRight).append("\");")
            append("s.setProperty(\"--vaunch-gesture-bottom\",\"").append(gestureBottom).append("\");")
            append("s.setProperty(\"--vaunch-gesture-left\",\"").append(gestureLeft).append("\");")
            append("s.setProperty(\"--vaunch-ime-bottom\",\"").append(imeBottomCss).append("\");")
            append("if(r.dataset){r.dataset.vaunchNativeInsets=\"true\";r.dataset.vaunchImeDocked=\"")
            append(imeDockedStr).append("\";}")
            append("var detail={")
            append("safe:{top:").append(safeTopNum)
            append(",right:").append(safeRightNum)
            append(",bottom:").append(safeBottomNum)
            append(",left:").append(safeLeftNum).append("},")
            append("gesture:{top:").append(gestureTopNum)
            append(",right:").append(gestureRightNum)
            append(",bottom:").append(gestureBottomNum)
            append(",left:").append(gestureLeftNum).append("},")
            append("imeVisible:").append(imeVisibleStr)
            append(",imeDocked:").append(imeDockedStr)
            append(",imeBottom:").append(imeBottomNum)
            append("};")
            append("window.__VAUNCH_INSETS__=detail;")
            append("if(typeof CustomEvent===\"function\"){")
            append("window.dispatchEvent(new CustomEvent(\"vaunch:insets\",{detail:detail}));")
            append("}return\"applied\";}catch(_e){return\"error\";}})();")
        }
    }

    fun isEvaluateResultApplied(rawResult: String?): Boolean {
        return rawResult?.trim() == "\"applied\""
    }

    /**
     * WebView 破棄済みを示す例外（例: "Application attempted to call on a destroyed WebView"）を判定する。
     */
    fun isDestroyedWebViewException(error: Throwable): Boolean {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 4) {
            val message = current.message
            if (
                message != null && (
                    message.contains("destroyed", ignoreCase = true) ||
                        message.contains("after destroy", ignoreCase = true)
                    )
            ) {
                return true
            }
            current = current.cause
            depth += 1
        }
        return false
    }

    /**
     * 前景色 (ARGB) を不透明背景色 (ARGB) へアルファ合成した不透明 ARGB を返す。
     */
    fun compositeOver(fgArgb: Int, bgArgb: Int): Int {
        val alpha = ((fgArgb ushr 24) and 0xFF) / 255.0
        val fgR = (fgArgb ushr 16) and 0xFF
        val fgG = (fgArgb ushr 8) and 0xFF
        val fgB = fgArgb and 0xFF

        val bgR = (bgArgb ushr 16) and 0xFF
        val bgG = (bgArgb ushr 8) and 0xFF
        val bgB = bgArgb and 0xFF

        val outR = (fgR * alpha + bgR * (1.0 - alpha)).roundToInt().coerceIn(0, 255)
        val outG = (fgG * alpha + bgG * (1.0 - alpha)).roundToInt().coerceIn(0, 255)
        val outB = (fgB * alpha + bgB * (1.0 - alpha)).roundToInt().coerceIn(0, 255)

        return (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    /**
     * WCAG 2.1 相対輝度（不透明色として評価）。
     */
    fun relativeLuminance(argb: Int): Double {
        val r = channelToLinear((argb ushr 16) and 0xFF)
        val g = channelToLinear((argb ushr 8) and 0xFF)
        val b = channelToLinear(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /**
     * WCAG 2.1 コントラスト比。前景色が半透明の場合は背景色へ合成してから評価する。
     */
    fun contrastRatio(foregroundArgb: Int, opaqueBackgroundArgb: Int): Double {
        val effectiveFg = if (((foregroundArgb ushr 24) and 0xFF) < 0xFF) {
            compositeOver(foregroundArgb, opaqueBackgroundArgb)
        } else {
            foregroundArgb
        }
        val l1 = relativeLuminance(effectiveFg)
        val l2 = relativeLuminance(opaqueBackgroundArgb)
        val lighter = max(l1, l2)
        val darker = kotlin.math.min(l1, l2)
        return (lighter + 0.05) / (darker + 0.05)
    }

    private fun toCssInsets(raw: RawInsetsPx, density: Float): CssInsetsDp {
        return CssInsetsDp(
            left = pxToCssDp(raw.left, density),
            top = pxToCssDp(raw.top, density),
            right = pxToCssDp(raw.right, density),
            bottom = pxToCssDp(raw.bottom, density),
        )
    }

    private fun channelToLinear(channel: Int): Double {
        val c = channel.coerceIn(0, 255) / 255.0
        return if (c <= 0.04045) {
            c / 12.92
        } else {
            ((c + 0.055) / 1.055).pow(2.4)
        }
    }
}
