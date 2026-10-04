package com.example.readflow.document.reflow

import android.net.Uri
import android.view.KeyEvent
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowWebViewHardeningTest {

    private fun newWebView(): WebView =
        WebView(ApplicationProvider.getApplicationContext())

    private fun request(url: String): WebResourceRequest = FakeRequest(url)

    @Test
    fun remote_urls_are_denied_while_everything_readflow_serves_itself_is_allowed() {
        listOf(
            "http://example.org/a",
            "https://example.org/a",
            "ws://example.org/socket",
            "wss://example.org/socket",
            "ftp://example.org/file",
            "ftps://example.org/file",
            "HTTPS://EXAMPLE.ORG/a",
            "https:///no-host",
        ).forEach { url ->
            assertTrue("$url must be denied", ReflowWebViewHardening.isNetworkRequest(url))
        }

        listOf(
            "file:///android_asset/page.xhtml",
            "content://com.example.readflow.provider/1",
            "data:text/css,body%7B%7D",
            "about:blank",
            "blob:https://example.org/uuid",
            "relative/path.xhtml",
            // The toolkit serves its own content from memory through the AndroidX
            // asset loader, whose URLs are absolute https URLs on these hosts.
            "https://readium_package/spine.xhtml",
            "https://readium_assets/style.css",
            "HTTPS://Readium_Assets/style.css",
            "http://readium_package/spine.xhtml",
        ).forEach { url ->
            assertFalse("$url must be allowed", ReflowWebViewHardening.isNetworkRequest(url))
        }
    }

    @Test
    fun the_served_hostnames_still_match_the_toolkit() {
        // WebViewServer is `internal` to readium-navigator, so ReflowWebViewHardening
        // mirrors its two host constants instead of importing them. Pin them: a
        // toolkit upgrade that renames a host must fail here, not by refusing to
        // render the reader's own pages.
        val toolkit = Class.forName("org.readium.r2.navigator.epub.WebViewServer")
        val packageHost = toolkit.getDeclaredField("PACKAGE_HOSTNAME").get(null) as String
        val assetsHost = toolkit.getDeclaredField("ASSETS_HOSTNAME").get(null) as String

        assertFalse(
            "https://$packageHost/ must stay servable",
            ReflowWebViewHardening.isNetworkRequest("https://$packageHost/spine.xhtml"),
        )
        assertFalse(
            "https://$assetsHost/ must stay servable",
            ReflowWebViewHardening.isNetworkRequest("https://$assetsHost/style.css"),
        )
    }

    @Test
    fun a_denied_subresource_never_reaches_the_toolkit_client() {
        val delegate = RecordingWebViewClient()
        val response = DenyingWebViewClient(delegate)
            .shouldInterceptRequest(newWebView(), request("https://example.org/secret.png"))

        assertNotNull(response)
        assertEquals(403, response!!.statusCode)
        assertEquals("Forbidden", response.reasonPhrase)
        assertEquals(0, delegate.intercepts.get())
    }

    @Test
    fun an_allowed_subresource_is_forwarded_to_the_toolkit_client_unchanged() {
        val marker = WebResourceResponse(
            "text/css",
            "UTF-8",
            ByteArrayInputStream(ByteArray(0)),
        )
        val delegate = RecordingWebViewClient(onIntercept = { _, _ -> marker })

        val response = DenyingWebViewClient(delegate)
            .shouldInterceptRequest(newWebView(), request("https://readium_assets/style.css"))

        assertSame(marker, response)
        assertEquals(1, delegate.intercepts.get())
    }

    @Test
    fun navigation_to_a_remote_url_is_claimed_and_local_navigation_is_forwarded() {
        val delegate = RecordingWebViewClient()
        val client = DenyingWebViewClient(delegate)

        assertTrue(client.shouldOverrideUrlLoading(newWebView(), request("https://example.org/")))
        assertEquals(0, delegate.navigations.get())

        assertFalse(client.shouldOverrideUrlLoading(newWebView(), request("about:blank")))
        assertEquals(1, delegate.navigations.get())
    }

    @Test
    fun the_toolkit_callbacks_are_forwarded_unchanged() {
        val delegate = RecordingWebViewClient()
        val client = DenyingWebViewClient(delegate)
        val view = newWebView()

        client.onPageFinished(view, "https://readium_package/spine.xhtml")
        assertEquals(listOf("https://readium_package/spine.xhtml"), delegate.finished)

        assertFalse(client.shouldOverrideKeyEvent(view, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)))
        assertEquals(1, delegate.keys.get())
    }

    @Test
    fun harden_blocks_the_network_and_wraps_the_toolkit_client_exactly_once() {
        val view = newWebView()
        val toolkit = WebViewClient()
        view.webViewClient = toolkit
        assertFalse(view.settings.blockNetworkLoads)

        ReflowWebViewHardening.harden(view)
        assertTrue(view.settings.blockNetworkLoads)
        val once = view.webViewClient as DenyingWebViewClient
        assertSame(toolkit, once.delegate)

        // Second pass must not stack a wrapper on the first one.
        ReflowWebViewHardening.harden(view)
        val twice = view.webViewClient as DenyingWebViewClient
        assertSame(toolkit, twice.delegate)
    }

    @Test
    fun harden_survives_a_webview_that_has_no_client_set_yet() {
        val view = newWebView()
        // Robolectric's ShadowWebView starts with no client; harden must not leak
        // that null into the wrapper, which would NPE on the first callback.
        assertNull(view.webViewClient)

        ReflowWebViewHardening.harden(view)
        val wrapped = view.webViewClient as DenyingWebViewClient
        assertNull(
            wrapped.shouldInterceptRequest(view, request("https://readium_assets/style.css")),
        )
    }

    private class FakeRequest(private val url: String) : WebResourceRequest {
        override fun getUrl(): Uri = Uri.parse(url)
        override fun isForMainFrame(): Boolean = false
        override fun isRedirect(): Boolean = false
        override fun hasGesture(): Boolean = false
        override fun getMethod(): String = "GET"
        override fun getRequestHeaders(): Map<String, String> = emptyMap()
    }

    private class RecordingWebViewClient(
        private val onIntercept: (WebView, WebResourceRequest) -> WebResourceResponse? = { _, _ -> null },
        private val onNavigate: (WebView, WebResourceRequest) -> Boolean = { _, _ -> false },
    ) : WebViewClient() {
        val intercepts = AtomicInteger()
        val navigations = AtomicInteger()
        val keys = AtomicInteger()
        val finished = mutableListOf<String>()

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            intercepts.incrementAndGet()
            return onIntercept(view, request)
        }

        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean {
            navigations.incrementAndGet()
            return onNavigate(view, request)
        }

        override fun shouldOverrideKeyEvent(view: WebView, event: KeyEvent): Boolean {
            keys.incrementAndGet()
            return false
        }

        override fun onPageFinished(view: WebView, url: String) {
            finished += url
        }
    }
}
