package com.example.readflow

import com.example.readflow.data.DeepLinks
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridge for `readflow://book/{id}` deep links (E.1/F12.4): MainActivity parses
 * VIEW intents with our scheme into a pending slot the nav graph consumes once
 * it exists — the cold-start case (notification tap before any composition)
 * needs a slot, not a replay event stream. Mirrors [ImportIntentBus].
 *
 * RP-190: [postBook] is the single choke point — an id that cannot be a route
 * segment is dropped, so no caller can push a hostile id into navigation.
 */
@Singleton
class DeepLinkBus @Inject constructor() {

    private val pendingBookId = MutableStateFlow<String?>(null)

    val bookId: StateFlow<String?> = pendingBookId.asStateFlow()

    fun postBook(id: String) {
        if (!DeepLinks.isValidId(id)) return
        pendingBookId.value = id
    }

    fun consumeBook() {
        pendingBookId.value = null
    }
}
