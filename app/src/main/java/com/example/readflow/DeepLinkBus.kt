package com.example.readflow

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.example.readflow.data.DeepLinks
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridge for `readflow://` deep links (E.1/F12.4): MainActivity parses
 * VIEW intents with our scheme into a pending slot the nav graph consumes once
 * it exists - the cold-start case (notification tap before any composition)
 * needs a slot, not a replay event stream. Mirrors [ImportIntentBus].
 *
 * RP-190: [postBook] is the single choke point - an id that cannot be a route
 * segment is dropped, so no caller can push a hostile id into navigation.
 *
 * RP-205 (BUILD_PLAN 140): the slot carries the optional page target of
 * `readflow://book/{id}/page/{page}`; a page outside the routable range
 * drops the whole link rather than silently landing elsewhere.
 *
 * RP-212: an activity-scoped [ViewModel] backed by [SavedStateHandle], so an
 * unconsumed link survives process death - the flow is only the observable
 * mirror, the handle is the source of truth written on every post and cleared
 * on every consume. Restored state is re-validated before exposure.
 */
@HiltViewModel
class DeepLinkBus @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {

    /** A pending book deep link: the validated id plus its optional page. */
    data class PendingBook(val bookId: String, val page: Int? = null)

    private val pending = MutableStateFlow(restoredOrNull())

    val pendingBook: StateFlow<PendingBook?> = pending.asStateFlow()

    fun postBook(id: String, page: Int? = null) {
        if (!DeepLinks.isValidId(id)) return
        if (page != null && !DeepLinks.isValidPage(page)) return
        savedStateHandle[STATE_KEY_BOOK_ID] = id
        if (page != null) {
            savedStateHandle[STATE_KEY_PAGE] = page
        } else {
            savedStateHandle.remove<Int>(STATE_KEY_PAGE)
        }
        pending.value = PendingBook(id, page)
    }

    fun consumeBook() {
        savedStateHandle.remove<String>(STATE_KEY_BOOK_ID)
        savedStateHandle.remove<Int>(STATE_KEY_PAGE)
        pending.value = null
    }

    /**
     * RP-212: hydrate from [SavedStateHandle] (process death) and re-check the
     * rules there too - a tampered or stale bundle never reaches navigation.
     * Clears the handle directly: this runs while [pending] is still being
     * initialized, so [consumeBook] is not reachable from here yet.
     */
    private fun restoredOrNull(): PendingBook? {
        val id: String? = savedStateHandle[STATE_KEY_BOOK_ID]
        if (id == null) {
            savedStateHandle.remove<Int>(STATE_KEY_PAGE)
            return null
        }
        val page: Int? = savedStateHandle[STATE_KEY_PAGE]
        if (!DeepLinks.isValidId(id) || (page != null && !DeepLinks.isValidPage(page))) {
            savedStateHandle.remove<String>(STATE_KEY_BOOK_ID)
            savedStateHandle.remove<Int>(STATE_KEY_PAGE)
            return null
        }
        return PendingBook(id, page)
    }

    companion object {
        /** RP-212: named keys - never bare string literals for saved state. */
        internal const val STATE_KEY_BOOK_ID = "deeplink.pending.bookId"
        internal const val STATE_KEY_PAGE = "deeplink.pending.page"
    }
}
