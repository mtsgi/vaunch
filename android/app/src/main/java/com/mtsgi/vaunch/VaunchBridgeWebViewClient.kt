package com.mtsgi.vaunch

import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import com.getcapacitor.Bridge
import com.getcapacitor.BridgeWebViewClient
import java.io.ByteArrayInputStream

/**
 * Capacitor 8.6.2 の BridgeWebViewClient を最小拡張し、
 * アプリ同一 Origin の仮想ルート (/_vaunch_icon_/<hash32>.webp?g=<epoch>&r=<rev>) のみ
 * ネイティブアイコンキャッシュから直接配信する。
 *
 * - scheme / host / port / userInfo / method / isForMainFrame / encodedPath / encodedQuery (g, r) を厳密検証する。
 * - /_vaunch_icon_/ 配下の不正パス・不正世代・リビジョン不一致・キャッシュ不在は 404 (Cache-Control: no-store) を返し、
 *   意図しないローカルファイルアクセスや古い世代画像の誤配信、Capacitor 側への誤フォールスルーを防ぐ。
 * - それ以外の全リクエスト・ライフサイクル通知 (onRenderProcessGone 等) はすべて親クラスへ委譲する。
 */
class VaunchBridgeWebViewClient(
    bridge: Bridge,
) : BridgeWebViewClient(bridge) {
    private val appContext: Context = bridge.context.applicationContext
    private val expectedOrigin: IconRouteOrigin? = IconRouteMatcher.parseOrigin(bridge.localUrl)

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val uri = request.url
        val matchResult = IconRouteMatcher.match(
            expectedOrigin = expectedOrigin,
            method = request.method,
            isForMainFrame = request.isForMainFrame,
            requestScheme = uri.scheme,
            requestHost = uri.host,
            requestPort = uri.port,
            requestUserInfo = uri.userInfo,
            encodedPath = uri.encodedPath,
            encodedQuery = uri.encodedQuery,
        )

        return when (matchResult) {
            is IconRouteMatchResult.NotIconRoute -> {
                super.shouldInterceptRequest(view, request)
            }
            is IconRouteMatchResult.InvalidIconRoute -> {
                createNotFoundResponse()
            }
            is IconRouteMatchResult.Matched -> {
                val bytes = IconCacheManager.openVerifiedIconBytes(
                    context = appContext,
                    hash = matchResult.hash,
                    expectedEpoch = matchResult.requestedEpoch,
                    expectedRevision = matchResult.requestedRevision,
                )
                if (bytes != null) {
                    WebResourceResponse(
                        "image/webp",
                        null,
                        200,
                        "OK",
                        SUCCESS_HEADERS,
                        ByteArrayInputStream(bytes),
                    )
                } else {
                    createNotFoundResponse()
                }
            }
        }
    }

    private fun createNotFoundResponse(): WebResourceResponse {
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            404,
            "Not Found",
            NOT_FOUND_HEADERS,
            ByteArrayInputStream(ByteArray(0)),
        )
    }

    companion object {
        private val SUCCESS_HEADERS = mapOf(
            "Cache-Control" to "private, max-age=86400",
            "X-Content-Type-Options" to "nosniff",
        )
        private val NOT_FOUND_HEADERS = mapOf(
            "Cache-Control" to "no-store",
            "X-Content-Type-Options" to "nosniff",
        )
    }
}
