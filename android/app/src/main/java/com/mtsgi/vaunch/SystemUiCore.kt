package com.mtsgi.vaunch

import java.util.Locale
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SystemUiSurfaceMode {
    SOLID,
    WALLPAPER,
}

enum class SystemUiThemeMode(val id: String) {
    SYSTEM("system"),
    LIGHT("light"),
    DARK("dark"),
    ;

    companion object {
        fun fromIdOrNull(raw: String?): SystemUiThemeMode? {
            if (raw == null) {
                return null
            }
            return entries.firstOrNull { it.id == raw }
        }

        fun fromId(raw: String?): SystemUiThemeMode {
            return fromIdOrNull(raw) ?: SYSTEM
        }
    }
}

data class NativeAppearancePreference(
    val themeMode: SystemUiThemeMode = SystemUiThemeMode.SYSTEM,
    val accentColorRgb: Int? = null,
    val background: NativeBackgroundPreference = NativeBackgroundPreference(),
)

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
 * #9（明示的ライト/ダーク）および #10（壁紙透過・FLAG_SHOW_WALLPAPER/PixelFormat 分離・
 * バー個別明暗・ナビバーコントラスト強制）を一元表現する。
 */
data class SystemUiAppearanceSpec(
    val isDark: Boolean,
    val surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID,
    val showWallpaperFlagOverride: Boolean? = null,
    val windowFormatTranslucentOverride: Boolean? = null,
    val lightStatusBarIconsOverride: Boolean? = null,
    val lightNavigationBarIconsOverride: Boolean? = null,
    val enforceNavigationBarContrastOverride: Boolean? = null,
)

data class ResolvedSystemUiAppearance(
    val apiLevel: Int,
    val isDark: Boolean,
    val surfaceMode: SystemUiSurfaceMode,
    val showWallpaperFlag: Boolean,
    val windowFormatTranslucent: Boolean,
    val disableWallpaperTouchEvents: Boolean,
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

/**
 * ネイティブ外観反映を UI スレッド上で完了させてから resolve する純粋ディスパッチャ。
 * Activity が利用不可・終了中・破棄済み、または適用時に例外が発生した場合は適切なコードで reject する。
 */
internal fun <T> dispatchNativeAppearanceApply(
    isActivityAvailable: () -> Boolean,
    isOnMainThread: () -> Boolean,
    postToMainThread: (Runnable) -> Unit,
    applyOnMainThread: () -> T,
    onResolve: (T) -> Unit,
    onReject: (message: String, code: String, error: Throwable?) -> Unit,
) {
    if (!isActivityAvailable()) {
        onReject("MainActivity is unavailable.", "ACTIVITY_UNAVAILABLE", null)
        return
    }
    val task = Runnable {
        if (!isActivityAvailable()) {
            onReject("MainActivity is unavailable.", "ACTIVITY_UNAVAILABLE", null)
            return@Runnable
        }
        try {
            val result = applyOnMainThread()
            onResolve(result)
        } catch (error: Throwable) {
            onReject(
                "Failed to apply native appearance (${error.javaClass.simpleName}).",
                "APPEARANCE_APPLY_FAILED",
                error,
            )
        }
    }
    if (isOnMainThread()) {
        task.run()
    } else {
        try {
            postToMainThread(task)
        } catch (error: Throwable) {
            onReject(
                "Failed to dispatch native appearance update (${error.javaClass.simpleName}).",
                "APPEARANCE_APPLY_FAILED",
                error,
            )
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

    const val CURRENT_SETTINGS_SCHEMA_VERSION: Int = 4
    const val DEFAULT_ACCENT_RGB: Int = 0x42B883

    /** WCAG 2.1 AA 通常テキスト基準 */
    const val MIN_ACCENT_CONTRAST_RATIO: Double = 4.5

    /** WCAG 2.1 AA 非テキスト UI 識別基準 */
    const val MIN_NON_TEXT_CONTRAST_RATIO: Double = 3.0

    const val LIGHT_ACCENT_SOFT_ALPHA: Double = 0.10
    const val DARK_ACCENT_SOFT_ALPHA: Double = 0.14

    /** ダークモード操作シート背景スクリム（#000000 @ 56% -> #070709） */
    const val DARK_SHEET_SCRIM_COLOR: Int = 0x8F000000.toInt()

    const val LIGHT_SURFACE_COLOR: Int = 0xFFE9ECEF.toInt()
    const val LIGHT_SURFACE_HOVER_COLOR: Int = 0xFFDEE2E6.toInt()
    const val DARK_SURFACE_COLOR: Int = 0xFF20242A.toInt()
    const val DARK_SURFACE_HOVER_COLOR: Int = 0xFF2A3038.toInt()
    private const val WHITE_COLOR: Int = 0xFFFFFFFF.toInt()

    val LIGHT_ERROR_SURFACE_COLOR: Int = compositeOverAlpha(0xFFB91C1C.toInt(), 0.08, LIGHT_BACKGROUND_COLOR)
    val LIGHT_WARNING_SURFACE_COLOR: Int = compositeOverAlpha(0xFFB45309.toInt(), 0.10, LIGHT_BACKGROUND_COLOR)
    val DARK_ERROR_SURFACE_COLOR: Int = compositeOverAlpha(0xFFF87171.toInt(), 0.14, DARK_BACKGROUND_COLOR)
    val DARK_WARNING_SURFACE_COLOR: Int = compositeOverAlpha(0xFFF59E0B.toInt(), 0.16, DARK_BACKGROUND_COLOR)

    private val LIGHT_TEXT_SURFACES = intArrayOf(
        LIGHT_BACKGROUND_COLOR,
        LIGHT_SURFACE_COLOR,
        LIGHT_ERROR_SURFACE_COLOR,
        LIGHT_WARNING_SURFACE_COLOR,
    )
    private val LIGHT_NON_TEXT_SURFACES = intArrayOf(LIGHT_SURFACE_HOVER_COLOR)

    private val DARK_TEXT_SURFACES = intArrayOf(
        DARK_BACKGROUND_COLOR,
        DARK_SURFACE_COLOR,
        DARK_ERROR_SURFACE_COLOR,
        DARK_WARNING_SURFACE_COLOR,
    )
    private val DARK_NON_TEXT_SURFACES = intArrayOf(DARK_SURFACE_HOVER_COLOR)

    private val LIGHT_PALETTE = SystemUiPalette(
        backgroundColor = LIGHT_BACKGROUND_COLOR,
        surfaceColor = LIGHT_SURFACE_COLOR,
        borderColor = 0x1F20242A,
        textColor = 0xFF20242A.toInt(),
        mutedTextColor = 0xFF656D76.toInt(),
        accentColor = 0xFF276D4E.toInt(),
        accentTextColor = WHITE_COLOR,
    )

    private val DARK_PALETTE = SystemUiPalette(
        backgroundColor = DARK_BACKGROUND_COLOR,
        surfaceColor = DARK_SURFACE_COLOR,
        borderColor = 0x24EEF0F3,
        textColor = 0xFFEEF0F3.toInt(),
        mutedTextColor = 0xFF9CA2AB.toInt(),
        accentColor = 0xFF42B883.toInt(),
        accentTextColor = DARK_BACKGROUND_COLOR,
    )

    fun resolveEffectiveDark(themeMode: SystemUiThemeMode, systemIsDark: Boolean): Boolean {
        return when (themeMode) {
            SystemUiThemeMode.SYSTEM -> systemIsDark
            SystemUiThemeMode.LIGHT -> false
            SystemUiThemeMode.DARK -> true
        }
    }

    /**
     * 厳密な 6 桁 HEX（#RRGGBB）を 24bit RGB 整数（0x00RRGGBB）へ変換する。不正形式は null。
     */
    fun parseHexColorRgb(raw: String?): Int? {
        if (raw == null) {
            return null
        }
        val trimmed = raw.trim()
        if (trimmed.length != 7 || trimmed[0] != '#') {
            return null
        }
        var rgb = 0
        for (i in 1..6) {
            val digit = when (val ch = trimmed[i]) {
                in '0'..'9' -> ch - '0'
                in 'a'..'f' -> ch - 'a' + 10
                in 'A'..'F' -> ch - 'A' + 10
                else -> return null
            }
            rgb = (rgb shl 4) or digit
        }
        return rgb
    }

    /**
     * 24bit RGB 整数（0x00RRGGBB）を大文字の #RRGGBB 形式へ整形する。
     */
    fun formatHexColorRgb(rgb: Int): String {
        return String.format(Locale.US, "#%06X", rgb and 0x00FFFFFF)
    }

    /**
     * WebViewCompat.addDocumentStartJavaScript 向けの許可オリジン一覧を構築する。
     * アプリローカルオリジンのみに限定し、外部 URL へは注入しない。
     */
    fun buildDocumentStartOriginRules(localUrl: String?): Set<String> {
        val rules = linkedSetOf("https://localhost", "http://localhost")
        val trimmed = localUrl?.trim()
        if (!trimmed.isNullOrEmpty()) {
            val schemeEnd = trimmed.indexOf("://")
            if (schemeEnd > 0) {
                val scheme = trimmed.substring(0, schemeEnd).lowercase(Locale.ROOT)
                if (scheme == "https" || scheme == "http") {
                    val rest = trimmed.substring(schemeEnd + 3)
                    val slashIdx = rest.indexOf('/')
                    val authority = (if (slashIdx >= 0) rest.substring(0, slashIdx) else rest).trim()
                    if (authority.isNotEmpty()) {
                        rules.add("$scheme://$authority")
                    }
                }
            }
        }
        return rules
    }

    /**
     * WebView の document-start で実行し、localStorage ミラーの欠損・破損・ズレ時でも
     * index.html の初回描画テーマ・壁紙サーフェスを SharedPreferences 正本と一致させる最小スクリプトを生成する。
     */
    fun buildDocumentStartAppearanceScript(
        pref: NativeAppearancePreference,
        surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID,
        wallpaperSupported: Boolean? = null,
    ): String {
        val payload = buildBootAppearanceJsObject(pref, surfaceMode, wallpaperSupported)
        return "window.__VAUNCH_NATIVE_BOOT_APPEARANCE__=$payload;"
    }

    /**
     * DOCUMENT_START_SCRIPT 非対応の旧 WebView 向けフォールバック注入スクリプト。
     * 既に JS/Vue がハイドレーションまたは更新済みの場合は上書きせずスキップする。
     */
    fun buildLegacyBootAppearanceScript(
        pref: NativeAppearancePreference,
        surfaceMode: SystemUiSurfaceMode = SystemUiSurfaceMode.SOLID,
        wallpaperSupported: Boolean? = null,
    ): String {
        val payload = buildBootAppearanceJsObject(pref, surfaceMode, wallpaperSupported)
        return buildString(480) {
            append("(function(){try{var p=")
            append(payload)
            append(";window.__VAUNCH_NATIVE_BOOT_APPEARANCE__=p;")
            append("if(window.__VAUNCH_APPEARANCE_HYDRATED__){return\"skipped\";}")
            append("var d=document,r=d&&d.documentElement;if(!r||!r.style){return\"no_dom\";}")
            append("if(p.surface===\"wallpaper\"){r.dataset.surface=\"wallpaper\";}else{delete r.dataset.surface;}")
            append("if(p.theme===\"light\"||p.theme===\"dark\"){")
            append("r.dataset.theme=p.theme;r.style.colorScheme=p.theme;")
            append("var m=d.querySelector('meta[name=\"color-scheme\"]');if(m){m.setAttribute(\"content\",p.theme);}")
            append("}else{delete r.dataset.theme;r.style.colorScheme=\"light dark\";")
            append("var m2=d.querySelector('meta[name=\"color-scheme\"]');if(m2){m2.setAttribute(\"content\",\"light dark\");}}")
            append("return\"applied\";}catch(_e){return\"error\";}})();")
        }
    }

    private fun buildBootAppearanceJsObject(
        pref: NativeAppearancePreference,
        surfaceMode: SystemUiSurfaceMode,
        wallpaperSupported: Boolean?,
    ): String {
        val accentJson = pref.accentColorRgb?.let { "\"${formatHexColorRgb(it)}\"" } ?: "null"
        val surfaceId = if (surfaceMode == SystemUiSurfaceMode.WALLPAPER) "wallpaper" else "solid"
        val supportedJson = wallpaperSupported?.toString() ?: "null"
        val bg = pref.background
        val safeOpacity = bg.wallpaperOverlayOpacity.coerceIn(0, 100)
        return "{theme:\"${pref.themeMode.id}\",accentColor:$accentJson,surface:\"$surfaceId\",wallpaperSupported:$supportedJson,background:{mode:\"${bg.mode.id}\",wallpaperTextColor:\"${bg.wallpaperTextColor.id}\",wallpaperOverlayMode:\"${bg.wallpaperOverlayMode.id}\",wallpaperOverlayOpacity:$safeOpacity}}"
    }

    /**
     * Web 側 appearance.ts の resolveThemeAccent と同一の HSL 明度二分探索により、
     * 対象テーマの通常背景・サーフェス背景・押下合成背景（4.5:1 以上）および非テキスト UI（3:1 以上）を
     * 満たす (accentColorArgb, accentTextColorArgb) を返す。
     */
    fun resolveAccentPalette(sourceRgb: Int?, isDark: Boolean): Pair<Int, Int> {
        val baseRgb = (sourceRgb ?: DEFAULT_ACCENT_RGB) and 0x00FFFFFF
        val baseArgb = (0xFF shl 24) or baseRgb

        val appliedArgb = if (meetsAccentContrast(baseArgb, isDark)) {
            baseArgb
        } else {
            val (h, s, l) = rgbToHsl(baseArgb)
            if (isDark) {
                var low = l
                var high = 1.0
                var best = WHITE_COLOR
                for (i in 0 until 18) {
                    val mid = (low + high) / 2.0
                    val candidate = hslToArgb(h, s, mid)
                    if (meetsAccentContrast(candidate, true)) {
                        best = candidate
                        high = mid
                    } else {
                        low = mid
                    }
                }
                best
            } else {
                var low = 0.0
                var high = l
                var best = 0xFF000000.toInt()
                for (i in 0 until 18) {
                    val mid = (low + high) / 2.0
                    val candidate = hslToArgb(h, s, mid)
                    if (meetsAccentContrast(candidate, false)) {
                        best = candidate
                        low = mid
                    } else {
                        high = mid
                    }
                }
                best
            }
        }

        val onAccent = chooseOnAccentColor(appliedArgb)
        return appliedArgb to onAccent
    }

    fun paletteFor(isDark: Boolean, accentColorRgb: Int? = null): SystemUiPalette {
        val base = if (isDark) DARK_PALETTE else LIGHT_PALETTE
        val (accentArgb, accentTextArgb) = resolveAccentPalette(accentColorRgb ?: DEFAULT_ACCENT_RGB, isDark)
        return base.copy(
            accentColor = accentArgb,
            accentTextColor = accentTextArgb,
        )
    }

    /**
     * SharedPreferences 正本 JSON から起動時・フォールバック画面用の外観・背景設定を安全に抽出する。
     * - 空・破損 JSON・不正 schemaVersion・未来バージョン (> CURRENT_SETTINGS_SCHEMA_VERSION) は
     *   安全に既定値（SYSTEM + 既定アクセント + 単色背景）へフォールバックする。
     * - TypeScript (settings.ts) および index.html のスキーマ判定と整合させる
     *   （v1 は既定外観、v2 は appearance のみ、v3/v4 は appearance と background をフィールド単位でサニタイズ抽出）。
     * - Android フレームワーク非依存の純粋パーサのため JVM 単体テストでもそのまま検証可能。
     */
    fun parseNativeAppearanceFromSettingsJson(raw: String?): NativeAppearancePreference {
        if (raw.isNullOrBlank()) {
            return NativeAppearancePreference()
        }
        val root = MinimalJsonParser(raw).parseRootObject() ?: return NativeAppearancePreference()
        val versionNum = parsePositiveIntLong(root["schemaVersion"]) ?: return NativeAppearancePreference()
        if (versionNum < 1L || versionNum > CURRENT_SETTINGS_SCHEMA_VERSION.toLong()) {
            return NativeAppearancePreference()
        }
        if (versionNum == 1L) {
            return NativeAppearancePreference()
        }

        @Suppress("UNCHECKED_CAST")
        val appearance = root["appearance"] as? Map<String, Any?>
        val themeMode = SystemUiThemeMode.fromId(appearance?.get("theme") as? String)
        val accentColorRgb = parseHexColorRgb(appearance?.get("accentColor") as? String)

        val background = if (versionNum >= 3L) {
            @Suppress("UNCHECKED_CAST")
            val bg = root["background"] as? Map<String, Any?>
            if (bg != null) {
                NativeBackgroundPreference(
                    mode = HomeBackgroundMode.fromId(bg["mode"] as? String),
                    wallpaperTextColor = WallpaperTextColorMode.fromId(bg["wallpaperTextColor"] as? String),
                    wallpaperOverlayMode = WallpaperOverlayMode.fromId(bg["wallpaperOverlayMode"] as? String),
                    wallpaperOverlayOpacity = WallpaperCore.sanitizeOverlayOpacity(
                        parseNonNegativeIntLong(bg["wallpaperOverlayOpacity"]),
                    ),
                )
            } else {
                NativeBackgroundPreference()
            }
        } else {
            NativeBackgroundPreference()
        }

        return NativeAppearancePreference(
            themeMode = themeMode,
            accentColorRgb = accentColorRgb,
            background = background,
        )
    }

    /**
     * applyNativeAppearance の bootBackground 引数を厳密検証して NativeBackgroundPreference へ変換する。
     * 1 項目でも不正な型・値・範囲外（0..100 外）があれば null を返す。
     */
    fun parseBootBackgroundFields(
        rawMode: String?,
        rawTextColor: String?,
        rawOverlayMode: String?,
        rawOverlayOpacity: Any?,
    ): NativeBackgroundPreference? {
        val mode = HomeBackgroundMode.fromIdOrNull(rawMode) ?: return null
        val textColor = WallpaperTextColorMode.fromIdOrNull(rawTextColor) ?: return null
        val overlayMode = WallpaperOverlayMode.fromIdOrNull(rawOverlayMode) ?: return null
        val opacityLong = when (rawOverlayOpacity) {
            is Int -> rawOverlayOpacity.toLong()
            is Long -> rawOverlayOpacity
            is Double -> {
                if (
                    rawOverlayOpacity.isFinite() &&
                    rawOverlayOpacity == kotlin.math.floor(rawOverlayOpacity)
                ) {
                    rawOverlayOpacity.toLong()
                } else {
                    null
                }
            }
            else -> null
        } ?: return null
        if (opacityLong < 0L || opacityLong > 100L) {
            return null
        }
        return NativeBackgroundPreference(
            mode = mode,
            wallpaperTextColor = textColor,
            wallpaperOverlayMode = overlayMode,
            wallpaperOverlayOpacity = opacityLong.toInt(),
        )
    }

    /**
     * applyNativeAppearance から渡された保存済み背景設定を NativeAppearancePreference へ反映する。
     * - bootBackground が明示された場合は background 全 4 項目を更新する。
     * - bootBackground が null（初期読込前・読込失敗・未確定状態・未来スキーマ保護中等）の場合は、
     *   既存の background を維持してプレビュードラフトや未確定状態で上書きしない。
     * - 後方互換として bootBackground == null かつ bootBackgroundMode != null の場合のみ mode を更新する。
     */
    fun mergeBootAppearancePreference(
        current: NativeAppearancePreference,
        themeMode: SystemUiThemeMode,
        accentColorRgb: Int?,
        bootBackground: NativeBackgroundPreference? = null,
        bootBackgroundMode: HomeBackgroundMode? = null,
    ): NativeAppearancePreference {
        val nextBackground = when {
            bootBackground != null -> bootBackground.copy(
                wallpaperOverlayOpacity = bootBackground.wallpaperOverlayOpacity.coerceIn(0, 100),
            )
            bootBackgroundMode != null -> current.background.copy(mode = bootBackgroundMode)
            else -> current.background
        }
        return NativeAppearancePreference(
            themeMode = themeMode,
            accentColorRgb = accentColorRgb,
            background = nextBackground,
        )
    }

    private fun parsePositiveIntLong(raw: Any?): Long? {
        val parsed = parseNonNegativeIntLong(raw) ?: return null
        return if (parsed >= 1L) parsed else null
    }

    private fun parseNonNegativeIntLong(raw: Any?): Long? {
        return when (raw) {
            is Long -> if (raw >= 0L) raw else null
            is Double -> {
                if (
                    raw.isFinite() &&
                    raw == kotlin.math.floor(raw) &&
                    raw >= 0.0 &&
                    raw <= Int.MAX_VALUE.toDouble()
                ) {
                    raw.toLong()
                } else {
                    null
                }
            }
            else -> null
        }
    }

    /**
     * API 24〜36 および単色／壁紙モードに応じたシステムバー・ウィンドウ外観・透過フラグを決定する。
     * - API 24〜33 では公開 API でライブ壁紙へのタッチ転送を無効化できないため、
     *   プライバシー優先で SOLID（不透明画面）時には FLAG_SHOW_WALLPAPER を必ず解除する。
     * - API 34+ では setWallpaperTouchEventsEnabled(false) が使えるため、
     *   showWallpaperFlagOverride=true の指定を尊重して遷移時の点滅を防ぎつつタッチ転送を遮断する。
     */
    fun resolveAppearance(
        apiLevel: Int,
        spec: SystemUiAppearanceSpec,
    ): ResolvedSystemUiAppearance {
        val palette = paletteFor(spec.isDark)
        val isWallpaper = spec.surfaceMode == SystemUiSurfaceMode.WALLPAPER

        val requestedShowWallpaper = spec.showWallpaperFlagOverride ?: isWallpaper
        val showWallpaperFlag = if (isWallpaper) {
            true
        } else if (apiLevel >= 34) {
            requestedShowWallpaper
        } else {
            false
        }
        val windowFormatTranslucent = if (isWallpaper) {
            true
        } else {
            spec.windowFormatTranslucentOverride ?: false
        }
        val disableWallpaperTouchEvents = apiLevel >= 34 && showWallpaperFlag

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
            showWallpaperFlag = showWallpaperFlag,
            windowFormatTranslucent = windowFormatTranslucent,
            disableWallpaperTouchEvents = disableWallpaperTouchEvents,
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
     * 前景色 (ARGB) の RGB 成分を指定アルファ (0.0..1.0) で不透明背景色 (ARGB) へ合成した不透明 ARGB を返す。
     * Web 側 appearance.ts の compositeRgbOver と同一の丸め規則を用いる。
     */
    fun compositeOverAlpha(fgArgb: Int, alpha: Double, bgArgb: Int): Int {
        val a = alpha.coerceIn(0.0, 1.0)
        val fgR = (fgArgb ushr 16) and 0xFF
        val fgG = (fgArgb ushr 8) and 0xFF
        val fgB = fgArgb and 0xFF

        val bgR = (bgArgb ushr 16) and 0xFF
        val bgG = (bgArgb ushr 8) and 0xFF
        val bgB = bgArgb and 0xFF

        val outR = (fgR * a + bgR * (1.0 - a)).roundToInt().coerceIn(0, 255)
        val outG = (fgG * a + bgG * (1.0 - a)).roundToInt().coerceIn(0, 255)
        val outB = (fgB * a + bgB * (1.0 - a)).roundToInt().coerceIn(0, 255)

        return (0xFF shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    /**
     * 前景色 (ARGB) を不透明背景色 (ARGB) へアルファ合成した不透明 ARGB を返す。
     */
    fun compositeOver(fgArgb: Int, bgArgb: Int): Int {
        val alpha = ((fgArgb ushr 24) and 0xFF) / 255.0
        return compositeOverAlpha(fgArgb, alpha, bgArgb)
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

    private fun chooseOnAccentColor(accentArgb: Int): Int {
        val whiteContrast = contrastRatio(WHITE_COLOR, accentArgb)
        val darkContrast = contrastRatio(DARK_BACKGROUND_COLOR, accentArgb)
        return if (whiteContrast >= darkContrast) WHITE_COLOR else DARK_BACKGROUND_COLOR
    }

    private fun meetsAccentContrast(candidateArgb: Int, isDark: Boolean): Boolean {
        val textSurfaces = if (isDark) DARK_TEXT_SURFACES else LIGHT_TEXT_SURFACES
        val nonTextSurfaces = if (isDark) DARK_NON_TEXT_SURFACES else LIGHT_NON_TEXT_SURFACES
        val softAlpha = if (isDark) DARK_ACCENT_SOFT_ALPHA else LIGHT_ACCENT_SOFT_ALPHA

        for (surface in textSurfaces) {
            if (contrastRatio(candidateArgb, surface) < MIN_ACCENT_CONTRAST_RATIO) {
                return false
            }
            val pressedSurface = compositeOverAlpha(candidateArgb, softAlpha, surface)
            if (contrastRatio(candidateArgb, pressedSurface) < MIN_ACCENT_CONTRAST_RATIO) {
                return false
            }
        }
        for (surface in nonTextSurfaces) {
            if (contrastRatio(candidateArgb, surface) < MIN_NON_TEXT_CONTRAST_RATIO) {
                return false
            }
        }
        val onAccent = chooseOnAccentColor(candidateArgb)
        return contrastRatio(onAccent, candidateArgb) >= MIN_ACCENT_CONTRAST_RATIO
    }

    private fun rgbToHsl(argb: Int): Triple<Double, Double, Double> {
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val maxVal = max(r, max(g, b))
        val minVal = kotlin.math.min(r, kotlin.math.min(g, b))
        val l = (maxVal + minVal) / 2.0
        if (maxVal == minVal) {
            return Triple(0.0, 0.0, l)
        }
        val d = maxVal - minVal
        val s = if (l > 0.5) d / (2.0 - maxVal - minVal) else d / (maxVal + minVal)
        val h = when (maxVal) {
            r -> (g - b) / d + (if (g < b) 6.0 else 0.0)
            g -> (b - r) / d + 2.0
            else -> (r - g) / d + 4.0
        }
        return Triple(h / 6.0, s, l)
    }

    private fun hueToChannel(p: Double, q: Double, tInput: Double): Double {
        var t = tInput
        if (t < 0.0) t += 1.0
        if (t > 1.0) t -= 1.0
        if (t < 1.0 / 6.0) return p + (q - p) * 6.0 * t
        if (t < 0.5) return q
        if (t < 2.0 / 3.0) return p + (q - p) * (2.0 / 3.0 - t) * 6.0
        return p
    }

    private fun hslToArgb(h: Double, s: Double, l: Double): Int {
        val clampedL = l.coerceIn(0.0, 1.0)
        val clampedS = s.coerceIn(0.0, 1.0)
        if (clampedS == 0.0) {
            val v = (clampedL * 255.0).roundToInt().coerceIn(0, 255)
            return (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        val q = if (clampedL < 0.5) clampedL * (1.0 + clampedS) else clampedL + clampedS - clampedL * clampedS
        val p = 2.0 * clampedL - q
        val r = (hueToChannel(p, q, h + 1.0 / 3.0) * 255.0).roundToInt().coerceIn(0, 255)
        val g = (hueToChannel(p, q, h) * 255.0).roundToInt().coerceIn(0, 255)
        val b = (hueToChannel(p, q, h - 1.0 / 3.0) * 255.0).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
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

/**
 * Android フレームワーク非依存の最小厳密 JSON パーサ（設定 JSON からトップレベル・appearance のみ安全抽出）。
 * 不正構文・未終了文字列・過剰ネスト・末尾ゴミ文字はすべて null として拒否する。
 */
private class MinimalJsonParser(
    private val src: String,
) {
    private var pos: Int = 0
    private var failed: Boolean = false

    fun parseRootObject(): Map<String, Any?>? {
        skipWhitespace()
        if (pos >= src.length || src[pos] != '{') {
            return null
        }
        val obj = parseObject(depth = 0) ?: return null
        skipWhitespace()
        if (failed || pos != src.length) {
            return null
        }
        return obj
    }

    private fun parseValue(depth: Int): Any? {
        if (failed || depth > MAX_DEPTH) {
            failed = true
            return null
        }
        skipWhitespace()
        if (pos >= src.length) {
            failed = true
            return null
        }
        return when (src[pos]) {
            '{' -> parseObject(depth + 1)
            '[' -> parseArray(depth + 1)
            '"' -> parseString()
            't' -> parseLiteral("true", true)
            'f' -> parseLiteral("false", false)
            'n' -> parseLiteral("null", null)
            '-', in '0'..'9' -> parseNumber()
            else -> {
                failed = true
                null
            }
        }
    }

    private fun parseObject(depth: Int): Map<String, Any?>? {
        if (depth > MAX_DEPTH) {
            failed = true
            return null
        }
        pos += 1 // '{'
        skipWhitespace()
        val map = LinkedHashMap<String, Any?>()
        if (pos < src.length && src[pos] == '}') {
            pos += 1
            return map
        }
        while (!failed && pos < src.length) {
            skipWhitespace()
            if (pos >= src.length || src[pos] != '"') {
                failed = true
                return null
            }
            val key = parseString() ?: return null
            skipWhitespace()
            if (pos >= src.length || src[pos] != ':') {
                failed = true
                return null
            }
            pos += 1
            val value = parseValue(depth)
            if (failed) {
                return null
            }
            map[key] = value
            skipWhitespace()
            if (pos >= src.length) {
                failed = true
                return null
            }
            when (src[pos]) {
                ',' -> pos += 1
                '}' -> {
                    pos += 1
                    return map
                }
                else -> {
                    failed = true
                    return null
                }
            }
        }
        failed = true
        return null
    }

    private fun parseArray(depth: Int): List<Any?>? {
        if (depth > MAX_DEPTH) {
            failed = true
            return null
        }
        pos += 1 // '['
        skipWhitespace()
        val list = ArrayList<Any?>()
        if (pos < src.length && src[pos] == ']') {
            pos += 1
            return list
        }
        while (!failed && pos < src.length) {
            val value = parseValue(depth)
            if (failed) {
                return null
            }
            list.add(value)
            skipWhitespace()
            if (pos >= src.length) {
                failed = true
                return null
            }
            when (src[pos]) {
                ',' -> pos += 1
                ']' -> {
                    pos += 1
                    return list
                }
                else -> {
                    failed = true
                    return null
                }
            }
        }
        failed = true
        return null
    }

    private fun parseString(): String? {
        pos += 1 // '"'
        val sb = StringBuilder()
        while (pos < src.length) {
            val ch = src[pos++]
            when (ch) {
                '"' -> return sb.toString()
                '\\' -> {
                    if (pos >= src.length) {
                        failed = true
                        return null
                    }
                    when (val esc = src[pos++]) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 > src.length) {
                                failed = true
                                return null
                            }
                            val code = src.substring(pos, pos + 4).toIntOrNull(16)
                            if (code == null) {
                                failed = true
                                return null
                            }
                            sb.append(code.toChar())
                            pos += 4
                        }
                        else -> {
                            failed = true
                            return null
                        }
                    }
                }
                else -> {
                    if (ch.code < 0x20) {
                        failed = true
                        return null
                    }
                    sb.append(ch)
                }
            }
        }
        failed = true
        return null
    }

    private fun parseLiteral(expected: String, value: Any?): Any? {
        if (!src.regionMatches(pos, expected, 0, expected.length)) {
            failed = true
            return null
        }
        pos += expected.length
        return value
    }

    private fun parseNumber(): Any? {
        val start = pos
        if (src[pos] == '-') {
            pos += 1
            if (pos >= src.length) {
                failed = true
                return null
            }
        }
        if (src[pos] == '0') {
            pos += 1
        } else if (src[pos] in '1'..'9') {
            while (pos < src.length && src[pos] in '0'..'9') {
                pos += 1
            }
        } else {
            failed = true
            return null
        }
        var isFloat = false
        if (pos < src.length && src[pos] == '.') {
            isFloat = true
            pos += 1
            val fracStart = pos
            while (pos < src.length && src[pos] in '0'..'9') {
                pos += 1
            }
            if (pos == fracStart) {
                failed = true
                return null
            }
        }
        if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
            isFloat = true
            pos += 1
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) {
                pos += 1
            }
            val expStart = pos
            while (pos < src.length && src[pos] in '0'..'9') {
                pos += 1
            }
            if (pos == expStart) {
                failed = true
                return null
            }
        }
        val token = src.substring(start, pos)
        if (!isFloat) {
            val asLong = token.toLongOrNull()
            if (asLong != null) {
                return asLong
            }
        }
        val asDouble = token.toDoubleOrNull()
        if (asDouble == null || !asDouble.isFinite()) {
            failed = true
            return null
        }
        return asDouble
    }

    private fun skipWhitespace() {
        while (pos < src.length) {
            when (src[pos]) {
                ' ', '\t', '\r', '\n' -> pos += 1
                else -> return
            }
        }
    }

    companion object {
        private const val MAX_DEPTH = 32
    }
}
