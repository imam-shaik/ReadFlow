package com.example.readflow

import androidx.core.net.toUri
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
        val bus = DeepLinkBus()

        bus.postBook("a/b")
        assertNull(bus.bookId.value)
        bus.postBook("../etc")
        assertNull(bus.bookId.value)

        // A valid id still posts — validation must not be a denial of service.
        bus.postBook(uuid)
        assertEquals(uuid, bus.bookId.value)
        bus.consumeBook()
        assertNull(bus.bookId.value)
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
}
