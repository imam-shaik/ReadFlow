package com.example.readflow.data.files

import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import android.content.Context

/**
 * App-private file store (spec §5, D6): books/, thumbnails/, annotations/, converted/.
 * All writes are atomic: temp file → fsync → rename (spec §7.7 crash recovery).
 * Never touches files outside app-private storage (N2/N3).
 */
@Singleton
class FileStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    val booksDir: File get() = context.filesDir.resolve("books")
    val thumbnailsDir: File get() = context.filesDir.resolve("thumbnails")
    val annotationsDir: File get() = context.filesDir.resolve("annotations")
    val convertedDir: File get() = context.filesDir.resolve("converted")

    init {
        listOf(booksDir, thumbnailsDir, annotationsDir, convertedDir).forEach { it.mkdirs() }
    }

    fun bookFile(id: String, extension: String): File = booksDir.resolve("$id.$extension")

    /** Stream [source] into an app-private file while computing SHA-256. Atomic. */
    fun copyWithHash(source: java.io.InputStream, target: File): Pair<String, Long> {
        val tmp = File(target.parentFile, target.name + ".tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            source.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        digest.update(buffer, 0, read)
                        out.write(buffer, 0, read)
                        total += read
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
        val tmp = File(target.parentFile, target.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            if (!tmp.renameTo(target)) throw java.io.IOException("Couldn't finalise ${target.name}")
        }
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

    suspend fun deleteQuietly(file: File?) {
        if (file?.exists() == true) runCatching { file.delete() }
    }

    fun freeSpaceBytes(): Long = context.filesDir.usableSpace

    companion object {
        const val BOOK_SUBDIR = "books"
        const val THUMBNAIL_SUBDIR = "thumbnails"
        const val ANNOTATION_SUBDIR = "annotations"
        const val CONVERTED_SUBDIR = "converted"
    }
}
