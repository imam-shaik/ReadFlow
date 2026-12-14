package com.example.readflow.data.backup

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F13 codec round-trip + tamper defences (DoD: pure logic is test-first on the JVM).
 * The restore *transaction* itself is instrumented-only (AC: backup → wipe → restore),
 * but the archive format and its integrity checks are fully verified here.
 */
class BackupCodecTest {

    private fun manifest(hash: String = "", version: Int = BackupCodec.FORMAT_VERSION) = BackupManifest(
        createdAt = 1_700_000_000_000L,
        appVersion = "0.1.0",
        books = 1,
        annotations = 2,
        mediaFiles = 1,
        payloadHash = hash,
        version = version,
    )

    private fun encode(
        databaseJson: String = """{"books":[{"id":"b1"}]}""",
        settingsJson: String = """{"theme":"DARK"}""",
        media: List<BackupCodec.MediaSource> = emptyList(),
        version: Int = BackupCodec.FORMAT_VERSION,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        BackupCodec.encode(out, manifest(version = version), databaseJson, settingsJson, media)
        return out.toByteArray()
    }

    @Test
    fun `round trip preserves database, settings and media`() {
        val bytes = encode(
            media = listOf(BackupCodec.BytesMedia("crop-b1-a1.png", byteArrayOf(1, 2, 3))),
        )

        val verified = BackupCodec.verify(ByteArrayInputStream(bytes))
        assertEquals(64, verified.payloadHash.length) // SHA-256 hex
        assertEquals(BackupCodec.FORMAT_VERSION, verified.version)

        val dbDir = kmkdirs("db")
        val settingsDir = kmkdirs("settings")
        val mediaDir = kmkdirs("media")
        val extracted = BackupCodec.extract(
            ByteArrayInputStream(bytes),
            verified,
            databaseTarget = java.io.File(dbDir, "database.json"),
            settingsTarget = java.io.File(settingsDir, "settings.json"),
            mediaDir = mediaDir,
        )
        assertEquals(1, extracted.mediaFiles)
        assertEquals("""{"books":[{"id":"b1"}]}""", java.io.File(dbDir, "database.json").readText())
        assertEquals("""{"theme":"DARK"}""", java.io.File(settingsDir, "settings.json").readText())
        assertEquals(byteArrayOf(1, 2, 3).toList(), mediaDir.resolve("crop-b1-a1.png").readBytes().toList())
    }

    @Test
    fun `nested object media keeps its relative path`() {
        val bytes = encode(
            media = listOf(
                BackupCodec.BytesMedia("book-1/group-1/image.webp", byteArrayOf(4, 5, 6)),
            ),
        )
        val verified = BackupCodec.verify(ByteArrayInputStream(bytes))
        val mediaDir = kmkdirs("nested-media")

        BackupCodec.extract(
            ByteArrayInputStream(bytes),
            verified,
            databaseTarget = java.io.File(kmkdirs("nested-db"), "database.json"),
            settingsTarget = java.io.File(kmkdirs("nested-settings"), "settings.json"),
            mediaDir = mediaDir,
        )

        val extracted = mediaDir.resolve("book-1/group-1/image.webp")
        assertTrue(extracted.exists())
        assertEquals(byteArrayOf(4, 5, 6).toList(), extracted.readBytes().toList())
    }

    @Test
    fun `version one archives remain readable`() {
        val bytes = encode(version = 1)

        val verified = BackupCodec.verify(ByteArrayInputStream(bytes))

        assertEquals(1, verified.version)
    }

    @Test
    fun `legacy manifest without version field is read as version one`() {
        val bytes = archiveWithoutManifestVersion(encode())

        val verified = BackupCodec.verify(ByteArrayInputStream(bytes))

        assertEquals(BackupCodec.LEGACY_FORMAT_VERSION, verified.version)
    }

    @Test
    fun `new manifest always serializes its current format version`() {
        val text = manifestText(encode())

        assertTrue("new archive declares version 2", text.contains("\"version\":2"))
    }

    @Test
    fun `nested media traversal is rejected`() {
        assertThrows(BackupDamagedException::class.java) {
            encode(media = listOf(BackupCodec.BytesMedia("book/../outside.webp", byteArrayOf(1))))
        }
    }

    @Test
    fun `dotfile media is rejected`() {
        assertThrows(BackupDamagedException::class.java) {
            encode(media = listOf(BackupCodec.BytesMedia(".hidden", byteArrayOf(1))))
        }
        assertThrows(BackupDamagedException::class.java) {
            encode(media = listOf(BackupCodec.BytesMedia("book/.hidden/image.webp", byteArrayOf(1))))
        }
    }

    @Test
    fun `verify rejects archive whose payload hash does not match manifest`() {
        // Hand-built archive in the codec's entry order, but the manifest records a
        // hash of different content — exactly what an edited/truncated payload yields.
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry(BackupCodec.ENTRY_MANIFEST))
            zip.write(manifestJson(payloadHash = "0".repeat(64)).toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry(BackupCodec.ENTRY_DATABASE))
            zip.write("{}".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(java.util.zip.ZipEntry(BackupCodec.ENTRY_SETTINGS))
            zip.write("{}".toByteArray())
            zip.closeEntry()
        }
        assertThrows(BackupDamagedException::class.java) {
            BackupCodec.verify(ByteArrayInputStream(out.toByteArray()))
        }
    }

    @Test
    fun `verify detects truncated archive`() {
        val bytes = encode()
        val truncated = bytes.copyOfRange(0, bytes.size / 2)
        assertThrows(Exception::class.java) { BackupCodec.verify(ByteArrayInputStream(truncated)) }
    }

    @Test
    fun `extract with mismatching manifest hash extracts nothing`() {
        val bytes = encode()
        val wrongHash = BackupCodec.verify(ByteArrayInputStream(bytes))
            .copy(payloadHash = "0".repeat(64))

        val dbDir = kmkdirs("db2")
        val settingsDir = kmkdirs("settings2")
        val mediaDir = kmkdirs("media2")
        assertThrows(BackupDamagedException::class.java) {
            BackupCodec.extract(
                ByteArrayInputStream(bytes),
                wrongHash,
                databaseTarget = java.io.File(dbDir, "database.json"),
                settingsTarget = java.io.File(settingsDir, "settings.json"),
                mediaDir = mediaDir,
            )
        }
        // No partial data: targets absent, staging cleaned up.
        assertTrue(java.io.File(dbDir, "database.json").let { !it.exists() })
        assertTrue(dbDir.listFiles().isNullOrEmpty())
        assertTrue(mediaDir.listFiles().isNullOrEmpty())
    }

    @Test
    fun `illegal entry name (zip slip) is rejected`() {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("../evil.txt"))
            zip.write("nope".toByteArray())
            zip.closeEntry()
        }
        assertThrows(BackupDamagedException::class.java) {
            BackupCodec.verify(ByteArrayInputStream(out.toByteArray()))
        }
    }

    @Test
    fun `missing manifest is rejected`() {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry(BackupCodec.ENTRY_DATABASE))
            zip.write("{}" .toByteArray())
            zip.closeEntry()
        }
        assertThrows(BackupDamagedException::class.java) {
            BackupCodec.verify(ByteArrayInputStream(out.toByteArray()))
        }
    }

    @Test
    fun `newer format version is refused`() {
        val out = ByteArrayOutputStream()
        BackupCodec.encode(out, manifest().copy(version = BackupCodec.FORMAT_VERSION + 1), "{}", "{}", emptyList())

        val error = assertThrows(BackupDamagedException::class.java) {
            BackupCodec.verify(ByteArrayInputStream(out.toByteArray()))
        }

        assertTrue("newer format has a specific classification", error is BackupUnsupportedException)
    }

    @Test
    fun `not-a-backup bytes are rejected`() {
        assertThrows(Exception::class.java) { BackupCodec.verify(ByteArrayInputStream("definitely not a zip".toByteArray())) }
    }

    private fun manifestJson(payloadHash: String): String {
        val json = kotlinx.serialization.json.Json
        return json.encodeToString(manifest(hash = payloadHash))
    }

    /** Returns the manifest text from an encoded archive. */
    private fun manifestText(bytes: ByteArray): String {
        java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == BackupCodec.ENTRY_MANIFEST) {
                    return zip.readBytes().toString(Charsets.UTF_8)
                }
            }
        }
        error("manifest entry missing")
    }

    /** Rewrites an archive with the legacy manifest shape that omitted version. */
    private fun archiveWithoutManifestVersion(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
            java.util.zip.ZipOutputStream(out).use { output ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    output.putNextEntry(java.util.zip.ZipEntry(entry.name))
                    if (entry.name == BackupCodec.ENTRY_MANIFEST) {
                        val root = Json.parseToJsonElement(input.readBytes().toString(Charsets.UTF_8))
                            as JsonObject
                        val legacy = JsonObject(root.filterKeys { key -> key != "version" })
                        output.write(Json.encodeToString(JsonObject.serializer(), legacy).toByteArray())
                    } else {
                        input.copyTo(output)
                    }
                    output.closeEntry()
                }
            }
        }
        return out.toByteArray()
    }

    private fun kmkdirs(name: String): java.io.File =
        java.io.File(kotlin.io.path.createTempDirectory(name).toString()).apply { mkdirs() }
}
