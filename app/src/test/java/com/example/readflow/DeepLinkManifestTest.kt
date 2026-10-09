package com.example.readflow

import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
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

    /** RP-205 (BUILD_PLAN 140): deep link #2 resolves on the same book host. */
    @Test
    fun manifestResolvesReadflowBookPageDeepLink_toMainActivity() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(
            Intent.ACTION_VIEW,
            DeepLinks.bookPageUri("abc-123", page = 12),
        ).apply {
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

    /** RP-205 (BUILD_PLAN 140): deep link #3 resolves on the annotation host. */
    @Test
    fun manifestResolvesReadflowAnnotationDeepLink_toMainActivity() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val intent = Intent(Intent.ACTION_VIEW, DeepLinks.annotationUri("ann-1")).apply {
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
        assertEquals("annotation", DeepLinks.ANNOTATION_HOST)
        assertEquals("readflow://book/{bookId}", DeepLinks.BOOK_PATTERN)
        assertEquals("readflow://book/{bookId}/page/{page}", DeepLinks.BOOK_PAGE_PATTERN)
        assertEquals("readflow://annotation/{annotationId}", DeepLinks.ANNOTATION_PATTERN)
    }

    @Test
    fun deepLinkBus_slotRoundTrip() {
        val bus = DeepLinkBus(SavedStateHandle())
        assertNull(bus.pendingBook.value)

        bus.postBook("b1")
        assertEquals("b1", bus.pendingBook.value?.bookId)
        assertNull(bus.pendingBook.value?.page)

        bus.consumeBook()
        assertNull(bus.pendingBook.value)
    }

    /** RP-205: the page rides the slot; a non-routable page drops the link. */
    @Test
    fun deepLinkBus_pageRoundTrip_andInvalidPageIsDropped() {
        val bus = DeepLinkBus(SavedStateHandle())

        bus.postBook("b1", page = 12)
        assertEquals("b1", bus.pendingBook.value?.bookId)
        assertEquals(12, bus.pendingBook.value?.page)

        bus.consumeBook()
        bus.postBook("b1", page = 0)
        assertNull(bus.pendingBook.value)

        bus.postBook("a/b", page = 3)
        assertNull(bus.pendingBook.value)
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
