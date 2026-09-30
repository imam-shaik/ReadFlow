package com.example.readflow

import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.DeepLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * E.1 (F12.4): the manifest's merged intent filters must resolve
 * `readflow://book/{id}` to [MainActivity] — a scheme/host drift between
 * [DeepLinks] and AndroidManifest.xml silently breaks every notification tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeepLinkManifestTest {

    @Test
    fun manifestResolvesReadflowBookDeepLink_toMainActivity() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(Intent.ACTION_VIEW, DeepLinks.bookUri("abc-123")).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addCategory(Intent.CATEGORY_BROWSABLE)
            setPackage(context.packageName)
        }

        val resolved = context.packageManager.resolveActivity(
            intent,
            android.content.pm.PackageManager.MATCH_DEFAULT_ONLY,
        )

        assertEquals(MainActivity::class.java.name, resolved?.activityInfo?.name)
    }

    @Test
    fun deepLinkConstants_matchManifestFilter() {
        assertEquals("readflow", DeepLinks.SCHEME)
        assertEquals("book", DeepLinks.BOOK_HOST)
        assertEquals("readflow://book/{bookId}", DeepLinks.BOOK_PATTERN)
    }

    @Test
    fun deepLinkBus_slotRoundTrip() {
        val bus = DeepLinkBus()
        assertNull(bus.bookId.value)

        bus.postBook("b1")
        assertEquals("b1", bus.bookId.value)

        bus.consumeBook()
        assertNull(bus.bookId.value)
    }

    @Test
    fun bookUri_buildsTheRoutedShape() {
        // Book ids are UUIDs (no separators) — the routed shape is scheme+host+id.
        val uri: Uri = DeepLinks.bookUri("abc-123")
        assertEquals("readflow", uri.scheme)
        assertEquals("book", uri.host)
        assertEquals("abc-123", uri.lastPathSegment)
        assertTrue(uri.toString().startsWith("readflow://book/"))
    }
}
