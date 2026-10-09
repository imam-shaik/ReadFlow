package com.example.readflow

import com.example.readflow.data.DeepLinks
import javax.inject.Inject
import javax.inject.Singleton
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
 * RP-205 (BUILD_PLAN 140): the slot now carries the optional page target of
 * `readflow://book/{id}/page/{page}`; a page outside the routable range
 * drops the whole link rather than silently landing elsewhere.
 */
@Singleton
class DeepLinkBus @Inject constructor() {

    /** A pending book deep link: the validated id plus its optional page. */
    data class PendingBook(val bookId: String, val page: Int? = null)

    private val pending = MutableStateFlow<PendingBook?>(null)

    val pendingBook: StateFlow<PendingBook?> = pending.asStateFlow()

    fun postBook(id: String, page: Int? = null) {
        if (!DeepLinks.isValidId(id)) return
        if (page != null && !DeepLinks.isValidPage(page)) return
        pending.value = PendingBook(id, page)
    }

    fun consumeBook() {
        pending.value = null
    }
}
