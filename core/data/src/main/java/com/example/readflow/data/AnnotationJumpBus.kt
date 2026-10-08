package com.example.readflow.data

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridge for F9.1 jump-and-pulse (RP-150): the Annotation Center's row tap
 * pops back to the already-open reader and leaves the tapped annotation's id
 * in a pending slot the live [com.example.readflow.feature.reader.ReaderViewModel]
 * consumes exactly once — mirrors [com.example.readflow.data.importer.ImportIntentBus]
 * (a pending slot, not a replay event, because the consumer may exist before
 * the post AND the post may land before the reader's session is ready).
 *
 * Only the id crosses; the anchor itself is re-read from Room by the reader,
 * so a stale slot can never point at a deleted row (the lookup misses and the
 * jump is dropped) or at another book (the reader checks the book id).
 */
@Singleton
class AnnotationJumpBus @Inject constructor() {

    private val pending = MutableStateFlow<String?>(null)

    val annotationId: StateFlow<String?> = pending.asStateFlow()

    fun post(id: String) {
        if (id.isBlank()) return
        pending.value = id
    }

    fun consume() {
        pending.value = null
    }
}
