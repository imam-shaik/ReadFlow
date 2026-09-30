package com.example.readflow

import android.net.Uri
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
 */
@Singleton
class DeepLinkBus @Inject constructor() {

    private val pendingBookId = MutableStateFlow<String?>(null)

    val bookId: StateFlow<String?> = pendingBookId.asStateFlow()

    fun postBook(id: String) {
        pendingBookId.value = id
    }

    fun consumeBook() {
        pendingBookId.value = null
    }
}
