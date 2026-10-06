package com.example.readflow.data.files

import android.annotation.SuppressLint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import android.content.Context
import android.os.storage.StorageManager

/**
 * App-private file store (spec §5, D6): books/, thumbnails/, annotations/, converted/.
 * All writes are atomic: temp file → fsync → rename (spec §7.7 crash recovery).
 * Never touches files outside app-private storage (N2/N3).
 */
@Singleton
class FileStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    // RP-025: `by lazy` — construction (Hilt injection) does no disk I/O;
    // each directory is materialised on first access, which for every writer
    // happens on its IO dispatcher. Read paths are null-safe without it.
    val booksDir: File by lazy { dirFor(BOOK_SUBDIR) }
    val thumbnailsDir: File by lazy { dirFor(THUMBNAIL_SUBDIR) }
    val annotationsDir: File by lazy { dirFor(ANNOTATION_SUBDIR) }
    val convertedDir: File by lazy { dirFor(CONVERTED_SUBDIR) }

    private fun dirFor(name: String): File =
        context.filesDir.resolve(name).apply { if (!isDirectory) mkdirs() }

    fun bookFile(id: String, extension: String): File = booksDir.resolve("$id.$extension")

    /** Thrown by [copyWithHash] when the stream crosses the caller's byte cap (RP-003). */
    class SizeLimitExceededException : IOException("stream exceeded size limit")

    /** Thrown by [copyWithHash] when free space drops below the caller's floor (RP-003). */
    class InsufficientSpaceException : IOException("insufficient free space")

    /**
     * Stream [source] into an app-private file while computing SHA-256. Atomic.
     *
     * [maxBytes] aborts the copy the moment it would be crossed — an oversize
     * stream is never materialised on disk. [minFreeBytes] is checked before the
     * first byte and then every [FREE_SPACE_CHECK_INTERVAL_BYTES], so streams
     * whose size the provider won't report still can't fill the disk.
     */
    fun copyWithHash(
        source: java.io.InputStream,
        target: File,
        maxBytes: Long? = null,
        minFreeBytes: Long = 0L,
    ): Pair<String, Long> {
        // RP-025: the writer owns parent creation (runs on the caller's IO
        // thread) — a target outside the lazy dir getters still lands safely.
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        // Prime the interval so every copy checks free space at least once.
        var sinceSpaceCheck = FREE_SPACE_CHECK_INTERVAL_BYTES
        try {
            source.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        val next = total + read
                        if (maxBytes != null && next > maxBytes) throw SizeLimitExceededException()
                        if (minFreeBytes > 0 && sinceSpaceCheck >= FREE_SPACE_CHECK_INTERVAL_BYTES) {
                            sinceSpaceCheck = 0
                            if (freeSpaceBytes() < minFreeBytes) throw InsufficientSpaceException()
                        }
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                        total = next
                        sinceSpaceCheck += read
                    }
                    out.fd.sync()
                }
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw java.io.IOException("Couldn't finalise ${target.name}")
            }
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        return hash to total
    }

    /** Atomic write of bytes (thumbnails, converted files, exports staged in private storage). */
    fun writeAtomic(target: File, bytes: ByteArray) {
        stageAtomically(target) { out -> out.write(bytes) }
    }

    fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * N3 guard (shared by purge [RP-015] and REPLACE restore [RP-011]): deletes
     * a file ONLY when its canonical path lies inside app-private filesDir —
     * DB rows can point anywhere (the user's original picked file included),
     * deletion must never follow them outside. Returns true if the file was
     * inside the root and is now gone.
     */
    fun deleteOwned(path: String): Boolean {
        val root = runCatching { context.filesDir.canonicalFile.path }.getOrNull() ?: return false
        val file = runCatching { File(path).canonicalFile }.getOrNull() ?: return false
        if (!file.path.startsWith(root + File.separator)) return false
        return runCatching { file.delete() }.getOrDefault(false)
    }

    /**
     * Bytes still writable on the volume holding [Context.getFilesDir].
     * RP-030: `StorageManager.getAllocatableBytes` is the cache-aware API
     * (considers data the system may clear on our behalf). This is a
     * best-effort metric that must always answer: any volume-lookup failure
     * (documented `IOException`; the platform also surfaces NPEs when the
     * volume list is unavailable) falls back to the plain usable-space figure.
     */
    @SuppressLint("UsableSpace") // applies to the fallback line only
    fun freeSpaceBytes(): Long {
        val storage = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        return try {
            storage.getAllocatableBytes(storage.getUuidForPath(context.filesDir))
        } catch (_: Exception) {
            context.filesDir.usableSpace
        }
    }

    companion object {
        const val BOOK_SUBDIR = "books"
        const val THUMBNAIL_SUBDIR = "thumbnails"
        const val ANNOTATION_SUBDIR = "annotations"
        const val CONVERTED_SUBDIR = "converted"

        /** Free-space re-check cadence during a copy (RP-003; 16 MB of stream). */
        const val FREE_SPACE_CHECK_INTERVAL_BYTES = 16L * 1024 * 1024
    }
}

/**
 * RP-133: stage [write] into `target`'s sibling `.tmp`, fsync, then rename
 * atomically (spec §7.7 crash recovery). Any failure — the write itself
 * (disk full) or the rename — deletes the staged temp before rethrowing, so a
 * failed export/write never leaves an orphan for the RP-002 cold-start sweep
 * to find. Shared by [FileStore.writeAtomic] and the annotation PDF exporter.
 */
internal fun stageAtomically(target: File, write: (FileOutputStream) -> Unit) {
    target.parentFile?.mkdirs()
    val tmp = File(target.parentFile, target.name + ".tmp")
    try {
        FileOutputStream(tmp).use { out ->
            write(out)
            out.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Couldn't finalise ${target.name}")
        }
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
}
