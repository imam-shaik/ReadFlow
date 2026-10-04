package com.example.readflow.document.reflow

import android.net.Uri
import android.view.KeyEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import java.io.ByteArrayInputStream

/**
 * RP-082 (N1 / spec §7.2): every reader WebView is locked down before it can
 * fetch anything ReadFlow did not put in the publication.
 *
 * Two independent controls, both required by the remediation plan:
 *
 * 1. `blockNetworkLoads = true`. `WebSettings` only defaults that flag to `true`
 *    while the app holds no `android.permission.INTERNET`, so the ban is implicit
 *    today and would silently flip the moment a permission (or a library manifest
 *    merge) brings `INTERNET` in. ReadFlow declares `INTERNET` in no manifest, and
 *    the toolkit's content is served from memory through `WebViewAssetLoader`
 *    (absolute URLs on [SERVED_HOSTNAMES]) which never reaches the network — so
 *    setting the flag explicitly changes no behaviour and removes the dependency
 *    on manifest contents.
 * 2. [DenyingWebViewClient]. A deny-list in front of the toolkit's own client, so
 *    a remote URL is rejected in-process and never reaches the platform network
 *    stack at all.
 *
 * The deny decision is pure ([isNetworkRequest]) so it can be exhaustively tested.
 */
internal object ReflowWebViewHardening {

    /**
     * Hosts Readium serves its own content from, mirrored from
     * `WebViewServer.PACKAGE_HOSTNAME` / `WebViewServer.ASSETS_HOSTNAME` in
     * readium-navigator 3.3.0 (base hrefs `https://readium_package/` and
     * `https://readium_assets/`).
     *
     * `WebViewServer` is `internal` to the toolkit, so the values are redeclared
     * here and pinned to it by
     * `ReflowWebViewHardeningTest.the_served_hostnames_still_match_the_toolkit`,
     * which fails loudly if a toolkit upgrade renames them. Without the
     * allow-list the deny-list would refuse the reader's own pages.
     */
    private val SERVED_HOSTNAMES = setOf("readium_package", "readium_assets")

    /** Schemes that can only ever be satisfied from the network. Everything else is local. */
    private val NETWORK_SCHEMES = setOf("http", "https", "ws", "wss", "ftp", "ftps")

    private const val DENIED_STATUS_CODE = 403
    private const val DENIED_REASON_PHRASE = "Forbidden"
    private const val DENIED_MIME_TYPE = "text/plain"
    private const val DENIED_ENCODING = "UTF-8"

    /**
     * `true` when [url] can only be satisfied from the network.
     *
     * The toolkit serves its publication content from memory through the AndroidX
     * `WebViewAssetLoader`, whose URLs are absolute `https://` URLs on
     * [SERVED_HOSTNAMES]. They look like remote URLs to anything that only reads
     * the scheme, so the host decides.
     */
    fun isNetworkRequest(url: String): Boolean {
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme !in NETWORK_SCHEMES) return false
        val host = uri.host ?: return true
        return SERVED_HOSTNAMES.none { it.equals(host, ignoreCase = true) }
    }

    /** Empty `403` body: the page sees a failed subresource, the network nothing. */
    fun deniedResponse(): WebResourceResponse = WebResourceResponse(
        DENIED_MIME_TYPE,
        DENIED_ENCODING,
        DENIED_STATUS_CODE,
        DENIED_REASON_PHRASE,
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

    /**
     * Applies both controls to [webView]. Idempotent: a client that is already
     * wrapped is never wrapped again, so repeated hardening of the same view (or
     * hardening a view the toolkit already served) is a no-op for the client.
     *
     * [WebView.getWebViewClient] can return `null` when no client was ever set
     * (Robolectric's `ShadowWebView` starts with `null`), so the delegate is
     * never allowed to be `null`.
     */
    fun harden(webView: WebView) {
        webView.settings.blockNetworkLoads = true
        val current = webView.webViewClient ?: WebViewClient()
        if (current !is DenyingWebViewClient) {
            webView.webViewClient = DenyingWebViewClient(current)
        }
    }
}

/**
 * Sits in front of the toolkit's own `WebViewClient` and denies every request
 * that can only come from the network.
 *
 * readium-navigator 3.3.0 overrides exactly four methods — verified against the
 * bytecode of `R2EpubPageFragment$onCreateView$3` in `readium-navigator-3.3.0.jar`:
 * `shouldOverrideUrlLoading(WebView, WebResourceRequest)`,
 * `shouldOverrideKeyEvent(WebView, KeyEvent)`, `onPageFinished(WebView, String)`
 * and `shouldInterceptRequest(WebView, WebResourceRequest)`. All four are
 * forwarded unchanged, so content interception (the asset loader), key handling
 * and page-completion tracking behave exactly as they do without this wrapper;
 * the two URL-bearing methods are the only ones with a policy attached.
 *
 * The deprecated `String` overloads are deliberately not overridden: `minSdk = 28`
 * and the framework dispatches the `WebResourceRequest` variants from API 24 up.
 */
internal class DenyingWebViewClient(
    internal val delegate: WebViewClient,
) : WebViewClient() {

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        if (ReflowWebViewHardening.isNetworkRequest(request.url.toString())) {
            return ReflowWebViewHardening.deniedResponse()
        }
        return delegate.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        if (ReflowWebViewHardening.isNetworkRequest(request.url.toString())) return true
        return delegate.shouldOverrideUrlLoading(view, request)
    }

    override fun shouldOverrideKeyEvent(view: WebView, event: KeyEvent): Boolean =
        delegate.shouldOverrideKeyEvent(view, event)

    override fun onPageFinished(view: WebView, url: String) = delegate.onPageFinished(view, url)
}
