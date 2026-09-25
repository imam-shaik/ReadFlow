package com.example.readflow.data.importer

import android.net.Uri
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridge for "Open with" / "Share to" entry points (spec F1.1): MainActivity parses
 * inbound intents into document [Uri]s and posts them here; the Library ViewModel
 * consumes them whenever it is active — including the cold-start case where the
 * intent arrives before any ViewModel exists (hence a pending slot, not a replay-0
 * event flow). One slot is enough: a newer intent replaces an older unconsumed one,
 * and the picker path bypasses the bus entirely.
 */
@Singleton
class ImportIntentBus @Inject constructor() {

    private val pending = MutableStateFlow<List<Uri>?>(null)

    val uris: StateFlow<List<Uri>?> = pending.asStateFlow()

    fun post(uris: List<Uri>) {
        if (uris.isNotEmpty()) pending.value = uris
    }

    fun consume() {
        pending.value = null
    }
}
