package com.example.readflow.data.files

import com.example.readflow.data.di.ApplicationScope
import com.example.readflow.data.local.BookDao
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * RP-002 cold-start storage sweep (spec §7.7 crash recovery): process death
 * mid-import can leave atomic-write `*.tmp` temps and stored copies that no
 * book row references. Both are deleted — but only once older than
 * [SWEEP_MIN_AGE_MS], so a concurrent in-flight import (copy → rename →
 * insert, all inside that window) is never disturbed.
 */
@Singleton
class StorageSweeper @Inject constructor(
    private val fileStore: FileStore,
    private val bookDao: BookDao,
    @ApplicationScope private val appScope: CoroutineScope,
) {
    /** Launches the sweep on the IO dispatcher; call once per cold start. */
    fun sweepOnStartup() {
        appScope.launch(Dispatchers.IO) { sweep() }
    }

    /** Deletes stale temp files everywhere and unreferenced files in books/. */
    suspend fun sweep() {
        val now = System.currentTimeMillis()
        listOf(
            fileStore.booksDir,
            fileStore.thumbnailsDir,
            fileStore.annotationsDir,
            fileStore.convertedDir,
        ).forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(TMP_SUFFIX)) deleteIfStale(file, now)
            }
        }

        // Unreferenced: no book row — live or soft-deleted, purge pending —
        // points at the file. Soft-deleted books keep their files for Undo.
        val referenced = bookDao.allStoredPaths()
            .flatMap { row -> listOfNotNull(row.storedPath, row.readablePath) }
            .map { path -> File(path).absolutePath }
            .toSet()
        fileStore.booksDir.listFiles()?.forEach { file ->
            if (file.isFile && file.absolutePath !in referenced) deleteIfStale(file, now)
        }
    }

    private fun deleteIfStale(file: File, nowMs: Long) {
        if (nowMs - file.lastModified() >= SWEEP_MIN_AGE_MS) runCatching { file.delete() }
    }

    companion object {
        /** Temp suffix used by [FileStore] atomic writes. */
        const val TMP_SUFFIX = ".tmp"

        /** Age gate: files younger than this may belong to an in-flight import. */
        const val SWEEP_MIN_AGE_MS = 60L * 60 * 1000
    }
}
