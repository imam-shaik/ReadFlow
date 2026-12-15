package com.example.readflow.data.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.readflow.data.files.AnnotationMediaOwnership
import com.example.readflow.data.files.AnnotationMediaReferences
import com.example.readflow.data.files.AnnotationMediaFiles
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.repository.AnnotationRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

/**
 * Physically purges soft-deleted annotations and their media (spec F9.6):
 * soft delete keeps rows for the Undo window; this worker — enqueued on cold
 * start — removes rows older than [PURGE_DELAY_MS] and cleans up media files.
 *
 * Security (§7.3): media deletion is refused for any path outside the
 * app-private annotations directory, so a tampered DB row can never make the
 * app delete files outside its own storage (N2/N3).
 */
@HiltWorker
class AnnotationPurgeWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: AnnotationRepository,
    private val fileStore: FileStore,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val cutoff = System.currentTimeMillis() - PURGE_DELAY_MS
        val expired = repository.purgeExpired(olderThan = cutoff)
        val mediaStore = AnnotationMediaFiles(fileStore)

        // A media file can be referenced by more than one row. Delete it only
        // when no remaining annotation owns the same portable reference.
        val ownershipRows = repository.remainingMediaOwnershipRows()
        val hasUnknownOwner = AnnotationMediaOwnership.hasUnknownOwnership(ownershipRows)
        val refsInUse = buildSet {
            repository.remainingMediaPaths().forEach { path ->
                mediaStore.relativeRefFor(path)?.let(::add)
            }
            ownershipRows.forEach { row ->
                addAll(AnnotationMediaReferences.fromPayload(row.objectPayloadJson))
            }
        }

        // An unsupported, malformed, oversized, or missing payload may own any
        // app-private media reference. Retain all media until a newer build can
        // interpret it; an orphan is safer than deleting unknown user content.
        if (!hasUnknownOwner) {
            expired.forEach { entity ->
                entity.mediaPath?.let { path ->
                    mediaStore.relativeRefFor(path)?.let { ref ->
                        if (ref !in refsInUse) mediaStore.deleteOwned(ref)
                    }
                }
                AnnotationMediaReferences.fromPayload(entity.objectPayloadJson).forEach { ref ->
                    if (ref !in refsInUse) mediaStore.deleteOwned(ref)
                }
            }
        }
        return Result.success()
    }

    companion object {
        /** Undo window (F9.6): soft-deleted rows purge 24 h after deletion. */
        const val PURGE_DELAY_MS = 24L * 60 * 60 * 1000

        /** Unique-work name so cold starts never stack duplicate purge jobs. */
        const val UNIQUE_NAME = "annotation_purge"
    }
}
