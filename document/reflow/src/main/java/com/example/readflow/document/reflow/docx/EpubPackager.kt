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
    private val headings: List<DocxConverter.Heading>,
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

    private fun buildNav(headings: List<DocxConverter.Heading>): String = buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n")
        append("<!DOCTYPE html>\n")
        append("<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\">\n")
        append("<head><meta charset=\"utf-8\"/><title>Table of contents</title></head>\n")
        append("<body>\n<nav epub:type=\"toc\" id=\"toc\">\n<h1>Table of contents</h1>\n")
        if (headings.isEmpty()) {
            append("<ol><li><a href=\"").append(CHAPTER_FILE).append("\">")
                .append(escape(title)).append("</a></li></ol>\n")
        } else {
            appendNavList(navTree(headings))
        }
        append("</nav>\n</body>\n</html>\n")
    }

    /**
     * RP-070: every entry is `<li><a href="chapter.xhtml#id">title</a>`, nested
     * one `<ol>` per outline level. Readium's `NavigationDocumentParser` takes
     * the first element child of an `<li>` as the link and a nested `<ol>` as
     * its children, so this exact shape is what turns a DOCX-derived EPUB into
     * a walkable table of contents instead of a flat list of dead labels.
     */
    private fun StringBuilder.appendNavList(nodes: List<NavNode>) {
        append("<ol>\n")
        for (node in nodes) {
            append("<li><a href=\"").append(CHAPTER_FILE).append('#').append(node.heading.id)
                .append("\">").append(escape(node.heading.title)).append("</a>")
            if (node.children.isNotEmpty()) appendNavList(node.children)
            append("</li>\n")
        }
        append("</ol>\n")
    }

    /**
     * Flat heading list → forest: each heading becomes the child of the closest
     * preceding heading at a shallower level. A document that skips a level
     * therefore nests by one rather than emitting an empty `<li>` that Readium
     * would surface with a blank title and a `#` href.
     */
    private fun navTree(headings: List<DocxConverter.Heading>): List<NavNode> {
        val roots = mutableListOf<NavNode>()
        val open = ArrayDeque<NavNode>()
        for (heading in headings) {
            while (open.isNotEmpty() && open.last().heading.level >= heading.level) {
                open.removeLast()
            }
            val node = NavNode(heading)
            val parent = open.lastOrNull()
            if (parent == null) roots += node else parent.children += node
            open.addLast(node)
        }
        return roots
    }

    private class NavNode(val heading: DocxConverter.Heading) {
        val children = mutableListOf<NavNode>()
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

        /** Nav hrefs are relative to [NAV_PATH], so anchors use the bare name. */
        const val CHAPTER_FILE = "chapter.xhtml"
        const val CHAPTER_PATH = "OEBPS/chapter.xhtml"

        /** Cache-invalidation marker (D5 converterVersion) read back by the engine. */
        const val CONVERTER_MARKER_PATH = "META-INF/readflow-converter-version"

        /**
         * Bump when the converter output changes materially (D5). Version 2
         * added heading anchors and `<a href>` nav links (RP-070), so cached
         * EPUBs without them must be rebuilt.
         */
        const val CONVERTER_VERSION = "2"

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
