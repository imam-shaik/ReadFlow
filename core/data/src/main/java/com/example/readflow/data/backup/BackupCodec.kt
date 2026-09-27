package com.example.readflow.data.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * F13 backup container (spec: single `.readflowbackup`, zip, integrity hash, versioned).
 *
 * Pure JDK + kotlinx.serialization — no Android types — so the format round-trip
 * and its tamper defences are unit-tested on the JVM (DoD rule 7). The manager
 * layers database/settings snapshots and SAF I/O on top.
 *
 * Industry pattern for untrusted archives (§7.3): the caller streams the same
 * bytes twice — [verify] walks the archive once validating entry names, size caps
 * and the payload hash without extracting anything; [extract] re-streams into
 * `.tmp` staging files while re-hashing the payload bytes, and atomically renames
 * them only after the recomputed hash matches the verified manifest. A corrupted
 * or truncated archive therefore never leaves partial data behind.
 *
 * Entry-name policy: only the exact fixed names this codec writes are accepted
 * (`manifest.json`, `database.json`, `settings.json`, `media/<safe-name>`), which
 * structurally rules out zip-slip traversal. Per-entry and total uncompressed
 * sizes are capped (zip-bomb guard) and newer format versions are refused
 * (forward-compat refusal beats silently mis-parsing a newer schema).
 *
 * Integrity model: [BackupManifest.payloadHash] is SHA-256 over the data entries
 * in archive order (name ‖ 0x00 ‖ 8-byte big-endian length ‖ payload bytes). It
 * detects corruption and accidental truncation; it is not authentication (an
 * attacker who can rewrite the archive can recompute an unkeyed hash) — trust
 * comes from the archive living in user-chosen storage between export and import.
 */
object BackupCodec {

    const val FORMAT_ID = "readflow-backup"

    /** v1: manifest + database.json + settings.json + media/<file>. Bump on schema change. */
    const val FORMAT_VERSION = 1

    const val ENTRY_MANIFEST = "manifest.json"
    const val ENTRY_DATABASE = "database.json"
    const val ENTRY_SETTINGS = "settings.json"
    const val ENTRY_MEDIA_PREFIX = "media/"

    /** Per-entry uncompressed ceiling — mirrors the F1.3 import cap (largest realistic entry). */
    const val MAX_ENTRY_BYTES = 1L * 1024 * 1024 * 1024

    /** Total uncompressed ceiling across all data entries (zip-bomb guard). */
    const val MAX_TOTAL_BYTES = 2L * 1024 * 1024 * 1024

    /** Media file-name charset inside media/ — no separators, no traversal, no dotfiles. */
    private val MEDIA_NAME_PATTERN = Regex("[A-Za-z0-9._-]+")

    private val json = Json { ignoreUnknownKeys = true }

    /** One media file carried in the archive, streamed (never fully materialised). */
    interface MediaSource {
        val name: String
        fun openStream(): InputStream
    }

    /** In-memory media (unit tests, small files). */
    class BytesMedia(override val name: String, private val bytes: ByteArray) : MediaSource {
        override fun openStream(): InputStream = bytes.inputStream()
    }

    /** On-device media file (annotation images/crops — F9). */
    class FileMedia(override val name: String, private val file: File) : MediaSource {
        override fun openStream(): InputStream = file.inputStream()
    }

    /**
     * Writes a complete backup archive. The manifest's [BackupManifest.payloadHash]
     * is computed by streaming every data entry once, and the finished manifest is
     * written first, matching the read order of [verify]/[extract].
     */
    fun encode(
        output: OutputStream,
        manifest: BackupManifest,
        databaseJson: String,
        settingsJson: String,
        media: List<MediaSource>,
    ) {
        val dataEntries: List<Pair<String, () -> InputStream>> = buildList {
            add(ENTRY_DATABASE to { databaseJson.byteInputStream(StandardCharsets.UTF_8) })
            add(ENTRY_SETTINGS to { settingsJson.byteInputStream(StandardCharsets.UTF_8) })
            media.sortedBy { it.name }.forEach { source ->
                validateMediaName(source.name)
                add(mediaEntryName(source.name) to { source.openStream() })
            }
        }
        val hash = RunningHash()
        val payloadBytes = HashMap<String, Long>()
        dataEntries.forEach { (name, open) ->
            hash.begin(name)
            val length = open().use { stream -> hash.consume(stream, sink = null) }
            hash.end(length)
            payloadBytes[name] = length
        }
        val manifestBytes = json.encodeToString(
            manifest.copy(payloadHash = hash.hex()),
        ).toByteArray(StandardCharsets.UTF_8)

        ZipOutputStream(output).use { zip ->
            putEntry(zip, ENTRY_MANIFEST, manifestBytes)
            dataEntries.forEach { (name, open) ->
                zip.putNextEntry(ZipEntry(name))
                open().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * First pass: validates the archive without extracting. Returns the verified
     * manifest (payload hash included) for [extract].
     */
    fun verify(input: InputStream): BackupManifest {
        var manifest: BackupManifest? = null
        val hash = RunningHash()
        walk(input) { name, stream ->
            if (name == ENTRY_MANIFEST) {
                if (manifest != null) throw BackupDamagedException("duplicate manifest")
                manifest = parseManifest(stream)
            } else {
                hash.begin(name)
                val length = hash.consume(stream, sink = null)
                hash.end(length)
            }
        }
        val verified = manifest ?: throw BackupDamagedException("missing manifest")
        if (!hash.matches(verified.payloadHash)) {
            throw BackupDamagedException("integrity check failed")
        }
        return verified
    }

    /**
     * Second pass over the same bytes: writes database/settings/media into `.tmp`
     * staging files while re-hashing the payload bytes, then renames atomically.
     * On any mismatch or failure the staging files are deleted and the targets are
     * untouched. [manifest] must come from [verify] of the same archive.
     */
    fun extract(
        input: InputStream,
        manifest: BackupManifest,
        databaseTarget: File,
        settingsTarget: File,
        mediaDir: File,
    ): ExtractedBackup {
        val staged = mutableListOf<File>()
        var mediaFiles = 0
        val hash = RunningHash()
        try {
            walk(input) { name, stream ->
                when {
                    name == ENTRY_MANIFEST -> Unit // header re-read; already verified
                    name == ENTRY_DATABASE -> {
                        hash.begin(name)
                        val stagedFile = stagingFor(databaseTarget)
                        staged += stagedFile
                        val length = stagedFile.outputStream().use { out ->
                            hash.consume(stream, sink = out)
                        }
                        hash.end(length)
                    }
                    name == ENTRY_SETTINGS -> {
                        hash.begin(name)
                        val stagedFile = stagingFor(settingsTarget)
                        staged += stagedFile
                        val length = stagedFile.outputStream().use { out ->
                            hash.consume(stream, sink = out)
                        }
                        hash.end(length)
                    }
                    else -> {
                        val target = mediaDir.resolve(name.removePrefix(ENTRY_MEDIA_PREFIX))
                        hash.begin(name)
                        val stagedFile = stagingFor(target)
                        staged += stagedFile
                        val length = stagedFile.outputStream().use { out ->
                            hash.consume(stream, sink = out)
                        }
                        hash.end(length)
                        mediaFiles++
                    }
                }
            }
            if (!hash.matches(manifest.payloadHash)) throw BackupDamagedException("integrity check failed")
            staged.forEach { file ->
                val target = File(file.path.removeSuffix(STAGING_SUFFIX))
                if (!file.renameTo(target)) throw BackupDamagedException("couldn't finalise ${target.name}")
            }
            staged.clear()
        } finally {
            staged.forEach { it.delete() }
        }
        return ExtractedBackup(mediaFiles = mediaFiles)
    }

    // ---- hashing -------------------------------------------------------------

    /**
     * Running SHA-256 over name ‖ 0x00 ‖ payload ‖ big-endian length per data
     * entry, in archive order. [consume] optionally mirrors the payload into a
     * file sink so the extract pass hashes exactly the bytes it writes.
     */
    private class RunningHash {
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
        var totalBytes = 0L
            private set

        fun begin(name: String) {
            digest.update(name.toByteArray(StandardCharsets.UTF_8))
            digest.update(byteArrayOf(0))
        }

        /** Streams [stream], updating the digest (and [sink] when present). */
        fun consume(stream: InputStream, sink: OutputStream?): Long {
            val buffer = ByteArray(BUFFER_SIZE)
            var length = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read == -1) break
                length += read
                totalBytes += read
                if (length > MAX_ENTRY_BYTES) throw BackupDamagedException("entry too large")
                if (totalBytes > MAX_TOTAL_BYTES) throw BackupDamagedException("backup too large")
                digest.update(buffer, 0, read)
                sink?.write(buffer, 0, read)
            }
            return length
        }

        fun end(length: Long) {
            var value = length
            repeat(8) {
                digest.update(((value ushr 56) and 0xFF).toByte())
                value = value shl 8
            }
        }

        fun hex(): String = digest.digest().joinToString("") { "%02x".format(it) }

        fun matches(expected: String): Boolean = hex() == expected
    }

    // ---- internals -----------------------------------------------------------

    private inline fun walk(input: InputStream, onEntry: (String, InputStream) -> Unit) {
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                validateEntryName(name)
                onEntry(name, zip)
                zip.closeEntry()
            }
        }
    }

    private fun parseManifest(stream: InputStream): BackupManifest =
        runCatching {
            json.decodeFromString<BackupManifest>(stream.readBytes().toString(StandardCharsets.UTF_8))
        }.getOrElse { throw BackupDamagedException("unreadable manifest", it) }
            .also {
                if (it.formatId != FORMAT_ID) throw BackupDamagedException("not a ReadFlow backup")
                if (it.version > FORMAT_VERSION) throw BackupDamagedException("backup from a newer app version")
            }

    private fun validateEntryName(name: String) {
        val ok = name == ENTRY_MANIFEST ||
            name == ENTRY_DATABASE ||
            name == ENTRY_SETTINGS ||
            (name.startsWith(ENTRY_MEDIA_PREFIX) &&
                MEDIA_NAME_PATTERN.matches(name.removePrefix(ENTRY_MEDIA_PREFIX)) &&
                !name.removePrefix(ENTRY_MEDIA_PREFIX).startsWith("."))
        if (!ok) throw BackupDamagedException("illegal entry name")
    }

    private fun validateMediaName(name: String) {
        if (!MEDIA_NAME_PATTERN.matches(name) || name.startsWith(".")) {
            throw BackupDamagedException("illegal media name")
        }
    }

    private fun mediaEntryName(name: String): String = ENTRY_MEDIA_PREFIX + name

    private fun putEntry(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(bytes)
        zip.closeEntry()
    }

    private fun stagingFor(target: File): File {
        if (!target.parentFile.exists()) target.parentFile.mkdirs()
        return File(target.parentFile, target.name + STAGING_SUFFIX)
    }

    private const val STAGING_SUFFIX = ".tmp"
    private const val BUFFER_SIZE = DEFAULT_BUFFER_SIZE
}

/** Self-describing header entry — also what the restore preview shows the user. */
@Serializable
data class BackupManifest(
    val formatId: String = BackupCodec.FORMAT_ID,
    val version: Int = BackupCodec.FORMAT_VERSION,
    val createdAt: Long,
    val appVersion: String? = null,
    val books: Int = 0,
    val annotations: Int = 0,
    val mediaFiles: Int = 0,
    val payloadHash: String = "",
)

/** Result of a verified extraction. */
data class ExtractedBackup(val mediaFiles: Int)

/** Every parse/tamper/version failure maps to this; callers surface a human message. */
class BackupDamagedException(message: String, cause: Throwable? = null) : Exception(message, cause)
