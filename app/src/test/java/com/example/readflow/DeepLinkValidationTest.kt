package com.example.readflow

import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import com.example.readflow.data.DeepLinks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-190: deep-link ids are validated in BOTH directions — outbound URIs keep
 * the id to a single path segment ([DeepLinks.bookUri] encodes it), inbound
 * URIs are rejected before the id can reach `navigate(reader/{bookId})`, where
 * a `%2F`/slash id would be a route-argument mismatch (nav crash).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeepLinkValidationTest {

    private val uuid = "3f8a2c1e-7b64-4d9a-9c21-0f5e2b8a1d77"

    @Test
    fun validBookId_roundTrips_bothDirections() {
        assertEquals(uuid, DeepLinks.bookIdFrom(DeepLinks.bookUri(uuid)))
        assertTrue(DeepLinks.isValidId("abc-123_x"))
        assertTrue(DeepLinks.isValidId("b1"))
    }

    @Test
    fun hostileIds_areRejected_neverReachNavigation() {
        // %2F decodes to a second path segment inside one route argument.
        assertNull(DeepLinks.bookIdFrom("readflow://book/a%2Fb".toUri()))
        assertNull(DeepLinks.bookIdFrom("readflow://book/a/b".toUri()))
        assertNull(DeepLinks.bookIdFrom("readflow://book/..".toUri()))
        assertNull(DeepLinks.bookIdFrom("readflow://book/.".toUri()))
        assertNull(DeepLinks.bookIdFrom("readflow://book/".toUri()))
        assertNull(DeepLinks.bookIdFrom("readflow://book/has space".toUri()))
        // Wrong scheme/host is not ours at all.
        assertNull(DeepLinks.bookIdFrom("https://book/$uuid".toUri()))
        assertNull(DeepLinks.bookIdFrom("readflow://other/$uuid".toUri()))
        assertNull(DeepLinks.bookIdFrom(null))
        assertFalse(DeepLinks.isValidId(null))
        assertFalse(DeepLinks.isValidId(""))
        assertFalse(DeepLinks.isValidId("a/b"))
        assertFalse(DeepLinks.isValidId("a b"))
    }

    @Test
    fun bus_dropsHostileId_slotStaysEmpty() {
        val bus = DeepLinkBus(SavedStateHandle())

        bus.postBook("a/b")
        assertNull(bus.pendingBook.value)
        bus.postBook("../etc")
        assertNull(bus.pendingBook.value)

        // A valid id still posts — validation must not be a denial of service.
        bus.postBook(uuid)
        assertEquals(uuid, bus.pendingBook.value?.bookId)
        bus.consumeBook()
        assertNull(bus.pendingBook.value)
    }

    @Test
    fun outboundUri_keepsHostileIdToOnePathSegment() {
        val uri = DeepLinks.bookUri("a/b")

        // Uri.encode on the way out: the slash cannot split the path.
        assertEquals(listOf("a/b"), uri.pathSegments)
        assertTrue(uri.toString().contains("%2F"))
        assertEquals("readflow", uri.scheme)
        assertEquals("book", uri.host)
    }

    /** RP-205 (BUILD_PLAN 140): deep link #2 round-trips a valid page. */
    @Test
    fun bookPageLink_roundTrips_validPage() {
        val target = DeepLinks.bookPageFrom(DeepLinks.bookPageUri(uuid, page = 42))
        assertEquals(uuid, target?.bookId)
        assertEquals(42, target?.page)
        assertTrue(DeepLinks.isValidPage(1))
        assertFalse(DeepLinks.isValidPage(0))
        assertFalse(DeepLinks.isValidPage(-3))
    }

    /** RP-205: hostile page links never reach navigation. */
    @Test
    fun hostileBookPageLinks_areRejected() {
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/page/0".toUri()))
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/page/-2".toUri()))
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/page/".toUri()))
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/page/12x".toUri()))
        // Overflow: does not parse to an Int.
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/page/99999999999999999999".toUri()))
        // Wrong segment names or extra segments are not our shape.
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/p/3".toUri()))
        assertNull(DeepLinks.bookPageFrom("readflow://book/$uuid/page/3/extra".toUri()))
        // Hostile id inside an otherwise valid page link.
        assertNull(DeepLinks.bookPageFrom("readflow://book/a%2Fb/page/3".toUri()))
        // Wrong scheme/host.
        assertNull(DeepLinks.bookPageFrom("https://book/$uuid/page/3".toUri()))
        assertNull(DeepLinks.bookPageFrom("readflow://other/$uuid/page/3".toUri()))
        assertNull(DeepLinks.bookPageFrom(null))
    }

    /** RP-205 (BUILD_PLAN 140): deep link #3 follows the id rules. */
    @Test
    fun annotationLink_roundTripsAndRejectsHostileIds() {
        assertEquals(uuid, DeepLinks.annotationIdFrom(DeepLinks.annotationUri(uuid)))

        assertNull(DeepLinks.annotationIdFrom("readflow://annotation/a%2Fb".toUri()))
        assertNull(DeepLinks.annotationIdFrom("readflow://annotation/a/b".toUri()))
        assertNull(DeepLinks.annotationIdFrom("readflow://annotation/..".toUri()))
        assertNull(DeepLinks.annotationIdFrom("readflow://annotation/".toUri()))
        assertNull(DeepLinks.annotationIdFrom("https://annotation/$uuid".toUri()))
        assertNull(DeepLinks.annotationIdFrom("readflow://book/$uuid".toUri()))
        assertNull(DeepLinks.annotationIdFrom(null))
    }

    /** RP-205: a non-routable page drops the whole bus slot, not just the page. */
    @Test
    fun bus_dropsInvalidPage_neverLandsElsewhere() {
        val bus = DeepLinkBus(SavedStateHandle())

        bus.postBook(uuid, page = 0)
        assertNull(bus.pendingBook.value)

        bus.postBook(uuid, page = -1)
        assertNull(bus.pendingBook.value)
    }
}
