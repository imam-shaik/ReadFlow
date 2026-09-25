package com.example.readflow.data.worker

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.repository.AnnotationRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import java.io.File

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
        val annotationsDir = fileStore.annotationsDir
        expired.forEach { entity ->
            val mediaPath = entity.mediaPath ?: return@forEach
            val media = File(mediaPath)
            val insideAppStorage = runCatching {
                media.canonicalPath.startsWith(annotationsDir.canonicalPath + File.separatorChar)
            }.getOrDefault(false)
            if (insideAppStorage) {
                runCatching { media.delete() }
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
