package com.example.readflow.data.backup

import com.example.readflow.data.files.AnnotationMediaPath
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Publishes media extracted from a backup into the app-private annotations
 * directory with failure-atomic replacement.
 *
 * Every file is first copied to a sibling temporary file and fsynced. Only
 * then is the live target replaced by an atomic rename, so a reader never
 * observes a half-written image. The previous bytes stay in a sibling backup
 * file until the surrounding database transaction commits: if a later copy or
 * the transaction itself fails, [RestoreMediaPublication.rollback] puts the
 * exact previous bytes back.
 *
 * The publisher never writes outside the app-private annotations root — the
 * portable reference validator rejects absolute paths, traversal, dotfiles,
 * and over-deep paths before any file operation happens.
 */
internal class RestoreMediaPublisher(
    private val annotationsRoot: File,
    private val copyFile: (source: File, target: File) -> Unit = ::copyDurably,
) {

    /**
     * Copies every staged file into the live annotations directory.
     *
     * @param overwriteExisting when false, an existing live file is kept. The
     * caller uses that policy while an object payload with unknown media
     * ownership survives, or while a same-id conflict preserved the local
     * payload and the discarded incoming layout may still own the file.
     */
    fun publish(
        stagedRoot: File,
        overwriteExisting: Boolean,
    ): RestoreMediaPublication {
        val entries = mutableListOf<PublishedMediaFile>()
        try {
            collectStagedFiles(stagedRoot).forEach { source ->
                val ref = source.relativeTo(stagedRoot).invariantSeparatorsPath
                val target = AnnotationMediaPath.resolve(annotationsRoot, ref) ?: return@forEach
                if (target.exists() && !overwriteExisting) return@forEach
                entries += replaceAtomically(source, target)
            }
        } catch (failure: Throwable) {
            // A partial publication must never survive its own failure.
            runCatching { rollbackEntries(entries) }
                .onFailure { rollbackFailure -> failure.addSuppressed(rollbackFailure) }
            throw failure
        }
        return RestoreMediaPublication(entries)
    }

    /**
     * Replaces one live file atomically. The previous bytes are copied to a
     * sibling backup file first, so a failed rename leaves the live file
     * untouched and a failed later step can still roll back.
     */
    private fun replaceAtomically(source: File, target: File): PublishedMediaFile {
        val token = UUID.randomUUID().toString()
        val temp = File(target.parentFile, target.name + TEMP_FILE_SUFFIX + token)
        val backup = if (target.exists()) {
            File(target.parentFile, target.name + BACKUP_FILE_SUFFIX + token)
        } else {
            null
        }
        var backupReady = false
        try {
            copyFile(source, temp)
            if (backup != null) {
                copyFile(target, backup)
                backupReady = true
            }
            moveReplacing(temp, target)
            return PublishedMediaFile(target = target, backup = backup)
        } catch (failure: Throwable) {
            temp.delete()
            if (backup != null) {
                if (backupReady) {
                    // Put the previous bytes back. If this fails too, the
                    // backup file stays on disk as a recoverable copy.
                    runCatching { moveReplacing(backup, target) }
                        .onFailure { rollbackFailure -> failure.addSuppressed(rollbackFailure) }
                } else {
                    backup.delete()
                }
            }
            throw failure
        }
    }

    companion object {
        /** Suffix of the not-yet-published temporary copy. */
        const val TEMP_FILE_SUFFIX: String = ".readflow-restore-tmp-"

        /** Suffix of the previous-bytes copy kept until the restore commits. */
        const val BACKUP_FILE_SUFFIX: String = ".readflow-restore-backup-"
    }
}

/**
 * One published media file. [backup] holds the previous bytes and is null
 * when the live file did not exist before the publication.
 */
internal data class PublishedMediaFile(
    val target: File,
    val backup: File?,
)

/**
 * The undo record of one restore publication.
 *
 * [commit] drops the previous-bytes copies after the database transaction
 * committed. [rollback] restores them, undoing the publication completely.
 */
internal class RestoreMediaPublication internal constructor(
    private val entries: List<PublishedMediaFile>,
) {
    private var state: State = State.PENDING

    /** The database transaction committed: the previous bytes are no longer needed. */
    fun commit() {
        if (state != State.PENDING) return
        state = State.COMMITTED
        entries.forEach { entry -> entry.backup?.delete() }
    }

    /** The restore failed: put every previous file back exactly as it was. */
    fun rollback() {
        if (state != State.PENDING) return
        state = State.ROLLED_BACK
        rollbackEntries(entries)
    }

    private enum class State { PENDING, COMMITTED, ROLLED_BACK }
}

/** Restores the previous bytes of every published file, newest first. */
private fun rollbackEntries(entries: List<PublishedMediaFile>) {
    var firstFailure: Throwable? = null
    entries.asReversed().forEach { entry ->
        try {
            val backup = entry.backup
            if (backup == null) {
                // The file did not exist before the publication.
                entry.target.delete()
            } else if (backup.exists()) {
                moveReplacing(backup, entry.target)
            } else {
                throw IOException("Missing restore rollback copy for ${entry.target.name}")
            }
        } catch (failure: Throwable) {
            if (firstFailure == null) firstFailure = failure
        }
    }
    firstFailure?.let { failure ->
        throw IOException("Couldn't roll back restored media", failure)
    }
}

/** Lists staged files without following symlinks out of the staging tree. */
private fun collectStagedFiles(stagedRoot: File): List<File> {
    val files = mutableListOf<File>()
    fun visit(directory: File) {
        val children = directory.listFiles() ?: return
        children.forEach { child ->
            if (Files.isSymbolicLink(child.toPath())) return@forEach
            when {
                child.isDirectory -> visit(child)
                child.isFile -> files += child
            }
        }
    }
    if (stagedRoot.isDirectory) visit(stagedRoot)
    return files
}

/**
 * Copies a file and fsyncs it, so the bytes survive a crash before the
 * atomic rename publishes them.
 */
private fun copyDurably(source: File, target: File) {
    target.parentFile?.mkdirs()
    source.inputStream().use { input ->
        FileOutputStream(target).use { output ->
            input.copyTo(output)
            output.fd.sync()
        }
    }
}

/**
 * Moves [source] over [target] atomically when the file system supports it.
 * The fallback still replaces the target in one rename operation, so the
 * live file is never observed half-written.
 */
private fun moveReplacing(source: File, target: File) {
    target.parentFile?.mkdirs()
    try {
        Files.move(
            source.toPath(),
            target.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    } catch (_: java.nio.file.FileAlreadyExistsException) {
        Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}
