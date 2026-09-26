package com.example.readflow.document.reflow.docx

import java.io.File
import java.io.InputStream
import java.util.zip.ZipOutputStream

/**
 * Packages converted DOCX content as a minimal, valid EPUB 3 (spec F5/D5):
 * container.xml, OPF package, nav.xhtml (from headings) and the document chapter.
 * The caller streams the result into the cached `converted/{bookId}.epub`.
 */
class EpubPackager private constructor(
    private val title: String,
    private val xhtmlBody: String,
    private val headings: List<String>,
) {

    /** Zip member name → content (small: text-only EPUBs are well under a MB). */
    private fun buildEntries(): List<Pair<String, String>> {
        val chapter = buildChapter(title, xhtmlBody)
        val nav = buildNav(headings)
        val opf = buildOpf(title)
        val entries = mutableListOf(MIMETYPE to MIMETYPE_CONTENT)
        entries += CONTAINER_PATH to CONTAINER_XML
        entries += CONVERTER_MARKER_PATH to CONVERTER_VERSION
        entries += OPF_PATH to opf
        entries += NAV_PATH to nav
        entries += CHAPTER_PATH to chapter
        return entries
    }

    /** Writes the EPUB zip to [target] (the caller arranges atomicity). */
    fun writeTo(target: File) {
        target.parentFile?.mkdirs()
        ZipOutputStream(target.outputStream().buffered()).use { zip ->
            var first = true
            for ((name, content) in buildEntries()) {
                val entry = java.util.zip.ZipEntry(name)
                if (first) {
                    // OCF requires STORED mimetype first, no extra field.
                    entry.method = java.util.zip.ZipEntry.STORED
                    entry.size = MIMETYPE_CONTENT.toByteArray().size.toLong()
                    entry.compressedSize = entry.size
                    entry.crc = java.util.zip.CRC32().apply {
                        update(MIMETYPE_CONTENT.toByteArray())
                    }.value
                    first = false
                }
                zip.putNextEntry(entry)
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun buildChapter(title: String, body: String): String = """
        |<?xml version="1.0" encoding="utf-8"?>
        |<!DOCTYPE html>
        |<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
        |<head><meta charset="utf-8"/><title>${escape(title)}</title></head>
        |$body
        |</html>
    """.trimMargin()

    private fun buildNav(headings: List<String>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<!DOCTYPE html>\n")
        append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">\n")
        append("<head><meta charset=\"utf-8\"/><title>Table of contents</title></head>\n")
        append("<body>\n<nav epub:type=\"toc\" id=\"toc\">\n<h1>Table of contents</h1>\n")
        if (headings.isEmpty()) {
            append("<ol><li><a href=\"chapter.xhtml\">").append(escape(title)).append("</a></li></ol>\n")
        } else {
            append("<ol>\n")
            headings.forEach { heading ->
                append("<li>").append(escape(heading)).append("</li>\n")
            }
            append("</ol>\n")
        }
        append("</nav>\n</body>\n</html>\n")
    }

    private fun buildOpf(title: String): String = """
        |<?xml version="1.0" encoding="utf-8"?>
        |<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
        |  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
        |    <dc:identifier id="bookid">urn:uuid:readflow-docx-${title.hashCode()}</dc:identifier>
        |    <dc:title>${escape(title)}</dc:title>
        |    <dc:language>und</dc:language>
        |    <meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>
        |  </metadata>
        |  <manifest>
        |    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
        |    <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
        |  </manifest>
        |  <spine>
        |    <itemref idref="chapter"/>
        |  </spine>
        |</package>
    """.trimMargin()

    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;")

    companion object {
        const val MIMETYPE = "mimetype"
        const val MIMETYPE_CONTENT = "application/epub+zip"
        const val CONTAINER_PATH = "META-INF/container.xml"
        const val OPF_PATH = "OEBPS/content.opf"
        const val NAV_PATH = "OEBPS/nav.xhtml"
        const val CHAPTER_PATH = "OEBPS/chapter.xhtml"

        /** Cache-invalidation marker (D5 converterVersion) read back by the engine. */
        const val CONVERTER_MARKER_PATH = "META-INF/readflow-converter-version"

        /** Bump when the converter output changes materially (D5). */
        const val CONVERTER_VERSION = "1"

        val CONTAINER_XML = """
            |<?xml version="1.0" encoding="utf-8"?>
            |<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            |  <rootfiles>
            |    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
            |  </rootfiles>
            |</container>
        """.trimMargin()

        /**
         * Entry point: converts [documentXml] (+ optional [numberingXml]) and writes
         * a complete EPUB 3 to [target]. Thrown AppExceptions pass through (N10).
         */
        fun convertTo(
            target: File,
            title: String,
            documentXml: InputStream,
            numberingXml: InputStream? = null,
        ) {
            val output = DocxConverter(documentXml, numberingXml).convert()
            EpubPackager(title, output.xhtmlBody, output.headings).writeTo(target)
        }
    }
}
