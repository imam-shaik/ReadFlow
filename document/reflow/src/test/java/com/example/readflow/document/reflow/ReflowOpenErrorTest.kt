package com.example.readflow.document.reflow

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.reflow.docx.EpubPackager
import com.example.readflow.model.AppError
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-083 (MED / N10): a password-protected or DRM-protected EPUB surfaced as
 * "This document is damaged and can't be opened.", and the `AppError` arguments
 * were mixed up — the human sentence went into `cause` and the toolkit's raw
 * detail went into `userMessage`, both the wrong way round.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowOpenErrorTest {

    // ---- pure: what counts as protecting readable content ------------------

    @Test
    fun `encryption of a readable resource is content encryption`() {
        assertTrue(declaresContentEncryption(encryptionXmlFor("OEBPS/chapter.xhtml")))
        assertTrue(declaresContentEncryption(encryptionXmlFor("OEBPS/content.opf")))
        assertTrue(declaresContentEncryption(encryptionXmlFor("images/cover.jpg")))
    }

    @Test
    fun `font obfuscation alone is not content encryption`() {
        // EPUB 3 lets a book obfuscate its embedded fonts in the very same
        // META-INF/encryption.xml. Blocking that would refuse readable books.
        assertFalse(declaresContentEncryption(encryptionXmlFor("OEBPS/fonts/Body.otf")))
        assertFalse(declaresContentEncryption(encryptionXmlFor("fonts/Body.woff2")))
    }

    @Test
    fun `an encryption manifest without cipher references protects nothing`() {
        assertFalse(
            declaresContentEncryption(
                """<?xml version="1.0"?>
                |<encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"/>
                """.trimMargin(),
            ),
        )
        assertFalse(declaresContentEncryption(""))
    }

    @Test
    fun `a malformed encryption manifest is ignored rather than fatal`() {
        // N10: a hostile or truncated manifest must never crash the open path.
        assertFalse(declaresContentEncryption("<encryption><xenc:EncryptedData"))
        assertFalse(declaresContentEncryption("\u0000\u0001 not xml at all"))
    }

    // ---- fixtures: what the engine actually reports -------------------------

    @Test
    fun `an epub that encrypts its content fails as drm not damaged`() = runBlocking {
        val file = buildEpub(encryptionXmlFor("OEBPS/chapter.xhtml"))
        try {
            val error = prepareFailure(file)
            assertTrue("expected Drm, got $error", error is AppError.Drm)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a font obfuscated epub still opens`() = runBlocking {
        val file = buildEpub(encryptionXmlFor("OEBPS/fonts/Body.otf"))
        try {
            val session = EpubSession(ApplicationProvider.getApplicationContext(), "obf", file, null)
            session.prepare()
            session.close()
        } finally {
            file.delete()
        }
    }

    @Test
    fun `an unreadable file reports the readable message with a real cause`() = runBlocking {
        val file = File.createTempFile("reflow-open-unreadable", ".epub")
        file.writeBytes("this is not a zip".toByteArray())
        try {
            val error = prepareFailure(file)
            assertTrue("expected Corrupt, got $error", error is AppError.Corrupt)
            assertEquals(
                "the human sentence belongs in userMessage, not in cause",
                EpubSession.CORRUPT_ASSET_MESSAGE,
                error.userMessage,
            )
            assertNotNull("the underlying failure must survive for diagnostics", error.cause)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `a damaged epub reports damage with the readium cause`() = runBlocking {
        val file = buildEpub(encryptionXml = null, containerPath = "OEBPS/missing.opf")
        try {
            val error = prepareFailure(file)
            assertTrue("expected Corrupt, got $error", error is AppError.Corrupt)
            assertEquals(
                "damage keeps the default copy; no raw toolkit text for the user",
                AppError.Corrupt().userMessage,
                error.userMessage,
            )
            assertTrue(
                "the Readium error chain must be preserved, not flattened to a string",
                error.cause is org.readium.r2.shared.util.ErrorException,
            )
        } finally {
            file.delete()
        }
    }

    // ---- fixtures ----------------------------------------------------------

    private suspend fun prepareFailure(file: File): AppError {
        val session = EpubSession(ApplicationProvider.getApplicationContext(), "broken", file, null)
        val failure = runCatching { session.prepare() }.exceptionOrNull()
        runCatching { session.close() }
        return requireNotNull(failure as? AppError) {
            "expected a typed AppError, got $failure"
        }
    }

    private suspend fun buildEpub(
        encryptionXml: String?,
        containerPath: String = EpubPackager.CONTAINER_XML,
    ): File {
        val file = File.createTempFile("reflow-open", ".epub")
        EpubPackager.convertTo(
            file,
            "Open errors",
            "open-errors",
            ByteArrayInputStream(minimalDocumentXml.toByteArray()),
            null,
        )
        if (encryptionXml != null) injectEntry(file, "META-INF/encryption.xml", encryptionXml)
        if (containerPath != EpubPackager.CONTAINER_XML) {
            replaceEntry(file, "META-INF/container.xml", containerXmlFor(containerPath))
        }
        return file
    }

    private fun injectEntry(zip: File, name: String, content: String) {
        val rebuilt = File.createTempFile("reflow-rebuilt", ".epub")
        ZipFile(zip).use { source ->
            ZipOutputStream(FileOutputStream(rebuilt)).use { out ->
                val entries = source.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    out.putNextEntry(ZipEntry(entry.name))
                    if (!entry.isDirectory) source.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        replaceWith(zip, rebuilt)
    }

    private fun replaceEntry(zip: File, name: String, content: String) {
        val rebuilt = File.createTempFile("reflow-rebuilt", ".epub")
        ZipFile(zip).use { source ->
            ZipOutputStream(FileOutputStream(rebuilt)).use { out ->
                val entries = source.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name == name) continue
                    out.putNextEntry(ZipEntry(entry.name))
                    if (!entry.isDirectory) source.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
                out.putNextEntry(ZipEntry(name))
                out.write(content.toByteArray())
                out.closeEntry()
            }
        }
        replaceWith(zip, rebuilt)
    }

    private fun replaceWith(target: File, replacement: File) {
        check(target.delete()) { "could not drop the original fixture" }
        check(replacement.renameTo(target)) { "could not install the rebuilt fixture" }
    }

    private fun containerXmlFor(rootFile: String): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
          <rootfiles>
            <rootfile full-path="$rootFile" media-type="application/oebps-package+xml"/>
          </rootfiles>
        </container>
    """.trimIndent()

    private fun encryptionXmlFor(uri: String): String = """
        <?xml version="1.0" encoding="utf-8"?>
        <encryption xmlns="urn:oasis:names:tc:opendocument:xmlns:container"
                    xmlns:xenc="http://www.w3.org/2001/04/xmlenc#">
          <enc:EncryptedData xmlns:enc="http://www.w3.org/2001/04/xmlenc#">
            <xenc:EncryptionMethod Algorithm="http://www.w3.org/2001/04/xmlenc#aes128-cbc"/>
            <xenc:CipherData>
              <xenc:CipherReference URI="$uri"/>
            </xenc:CipherData>
          </enc:EncryptedData>
        </encryption>
    """.trimIndent()

    private companion object {
        private val minimalDocumentXml =
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            |<w:body>
            |<w:p><w:r><w:t>Body copy that gives the positions service something to do.</w:t></w:r></w:p>
            |</w:body>
            |</w:document>
        """.trimMargin()
    }
}
