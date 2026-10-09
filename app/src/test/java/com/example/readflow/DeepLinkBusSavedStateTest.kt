package com.example.readflow

import androidx.lifecycle.SavedStateHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-212: the pending `readflow://` slot must survive process death - the
 * [SavedStateHandle] is the source of truth, a fresh [DeepLinkBus] over the
 * restored state is exactly what the framework builds after death.
 */
class DeepLinkBusSavedStateTest {

    private val uuid = "3f8a2c1e-7b64-4d9a-9c21-0f5e2b8a1d77"

    @Test
    fun pendingLink_survivesProcessDeath() {
        val handle = SavedStateHandle()
        DeepLinkBus(handle).postBook(uuid, page = 42)

        // Process death: the in-memory flow is gone, only saved state remains.
        val restored = DeepLinkBus(handle)
        assertEquals(DeepLinkBus.PendingBook(uuid, page = 42), restored.pendingBook.value)
    }

    @Test
    fun consumeClearsSavedState_noLinkResurfacesAfterDeath() {
        val handle = SavedStateHandle()
        val bus = DeepLinkBus(handle)
        bus.postBook(uuid, page = 7)
        bus.consumeBook()

        val restored = DeepLinkBus(handle)
        assertNull(restored.pendingBook.value)
    }

    /** RP-190 rules apply on restore too - a tampered bundle never navigates. */
    @Test
    fun tamperedSavedState_isDroppedAndCleared() {
        val handle = SavedStateHandle(
            mapOf(
                DeepLinkBus.STATE_KEY_BOOK_ID to "a/b",
                DeepLinkBus.STATE_KEY_PAGE to 3,
            ),
        )

        val restored = DeepLinkBus(handle)
        assertNull(restored.pendingBook.value)
        assertNull(handle.get<String>(DeepLinkBus.STATE_KEY_BOOK_ID))
        assertNull(handle.get<Int>(DeepLinkBus.STATE_KEY_PAGE))
    }

    @Test
    fun postPageWithoutLink_neverPersistsAPartialState() {
        val handle = SavedStateHandle()
        val bus = DeepLinkBus(handle)

        bus.postBook("a/b", page = 5)
        bus.postBook(uuid, page = 0)

        assertTrue(bus.pendingBook.value == null)
        assertNull(handle.get<String>(DeepLinkBus.STATE_KEY_BOOK_ID))
        assertNull(handle.get<Int>(DeepLinkBus.STATE_KEY_PAGE))
    }
}
