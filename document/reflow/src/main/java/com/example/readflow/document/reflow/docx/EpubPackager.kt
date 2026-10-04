package com.example.readflow.document.reflow.docx

import com.example.readflow.document.ConversionStage
import java.io.File
import java.io.InputStream
import java.util.zip.ZipOutputStream

/**
 * Packages converted DOCX content as a minimal, valid EPUB 3 (spec F5/D5):
 * container.xml, OPF package, nav.xhtml (from headings), the document chapter
 * and — RP-084 — every picture the chapter references. The caller streams the
 * result into the cached `converted/{bookId}.epub`.
 */
class EpubPackager private constructor(
    private val title: String,
    /** RP-098: the book's own id — the OPF identifier, never a title hash. */
    private val bookId: String,
    private val xhtmlBody: String,
    private val headings: List<DocxConverter.Heading>,
    private val images: List<DocxConverter.ImageRef>,
    private val mediaSource: File?,
    private val runningTotal: LongArray,
) {

    /** Zip member name → content (small: text-only EPUBs are well under a MB). */
    private fun buildEntries(pictures: List<DocxConverter.ImageRef>): List<Pair<String, String>> {
        val chapter = buildChapter(title, xhtmlBody)
        val nav = buildNav(headings)
        val opf = buildOpf(pictures)
        val entries = mutableListOf(MIMETYPE to MIMETYPE_CONTENT)
        entries += CONTAINER_PATH to CONTAINER_XML
        entries += CONVERTER_MARKER_PATH to CONVERTER_VERSION
        entries += OPF_PATH to opf
        entries += NAV_PATH to nav
        entries += CHAPTER_PATH to chapter
        return entries
    }

    /**
     * Writes the EPUB zip to [target] (the caller arranges atomicity).
     *
     * RP-084: the manifest is built from the pictures that really exist in the
     * DOCX, so a relationship pointing at a missing part degrades to no manifest
     * item instead of an EPUB that declares an entry it never wrote.
     */
    fun writeTo(target: File) {
        target.parentFile?.mkdirs()
        val reader = mediaSource?.let { SafeZipReader(it) }
        val source = reader?.open()
        try {
            val pictures = if (source == null) {
                emptyList()
            } else {
                images.filter { source.getEntry(it.source) != null }
            }
            ZipOutputStream(target.outputStream().buffered()).use { zip ->
                var first = true
                for ((name, content) in buildEntries(pictures)) {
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
                writePictures(zip, reader, source, pictures)
            }
        } finally {
            source?.close()
        }
    }

    /**
     * RP-084: streams each picture out of the DOCX into `OEBPS/` under the
     * conversion's shared byte counter (RP-069), so a media-heavy document is
     * held to the same budget as `document.xml` instead of bypassing it.
     */
    private fun writePictures(
        zip: ZipOutputStream,
        reader: SafeZipReader?,
        source: java.util.zip.ZipFile?,
        pictures: List<DocxConverter.ImageRef>,
    ) {
        if (reader == null || source == null) return
        for (picture in pictures) {
            reader.openEntryBounded(source, picture.source, runningTotal)?.use { input ->
                zip.putNextEntry(java.util.zip.ZipEntry(OEBPS_PREFIX + picture.path))
                input.copyTo(zip, COPY_BUFFER_BYTES)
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

    /**
     * RP-098: `<dc:identifier>` is [bookId] — the book row's primary key, a UUID
     * in production — not `title.hashCode()`, which collided for equal titles
     * and changed whenever the document was renamed, so two different books
     * could claim the same publication identity. `dcterms:modified` is the real
     * conversion time instead of a frozen `2026-01-01` that never moved.
     */
    private fun buildOpf(pictures: List<DocxConverter.ImageRef>): String = """
        |<?xml version="1.0" encoding="utf-8"?>
        |<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="bookid">
        |  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
        |    <dc:identifier id="bookid">${escape(bookId)}</dc:identifier>
        |    <dc:title>${escape(title)}</dc:title>
        |    <dc:language>und</dc:language>
        |    <meta property="dcterms:modified">${modifiedStamp(System.currentTimeMillis())}</meta>
        |  </metadata>
        |  <manifest>
        |    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
        |    <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>${imageManifestItems(pictures)}
        |  </manifest>
        |  <spine>
        |    <itemref idref="chapter"/>
        |  </spine>
        |</package>
    """.trimMargin()

    /**
     * RP-084: one `<item>` per picture, in first-reference order. Without it the
     * OPF declares no resource for the `<img>` in the chapter and a validating
     * reader refuses the publication (or, worse, renders a placeholder).
     */
    private fun imageManifestItems(pictures: List<DocxConverter.ImageRef>): String = buildString {
        pictures.forEachIndexed { index, picture ->
            append("\n    <item id=\"image-").append(index)
                .append("\" href=\"").append(escape(picture.path))
                .append("\" media-type=\"").append(DocxImage.mediaType(picture.path))
                .append("\"/>")
        }
    }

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
         * EPUBs without them must be rebuilt. Version 3 carries the pictures
         * the chapter references (RP-084) — a cache built without them would
         * keep showing a document full of holes. Version 4 resolves headings
         * through styles.xml, adds endnotes, sub/sup and section breaks
         * (RP-085) — a v3 cache would keep a localized document's empty TOC.
         * Version 5 identifies the package by `bookId` and stamps the real
         * conversion time (RP-098) — a v4 cache keeps a title-hash identity
         * and a frozen date forever.
         */
        const val CONVERTER_VERSION = "5"

        /**
         * RP-098: `dcterms:modified` shape, per EPUB 3 —
         * `YYYY-MM-DDTHH:mm:ssZ`, always UTC.
         */
        const val MODIFIED_PATTERN = "yyyy-MM-dd'T'HH:mm:ss'Z'"

        /** RP-098: [epochMillis] in the EPUB-mandated UTC form. */
        internal fun modifiedStamp(epochMillis: Long): String =
            java.time.format.DateTimeFormatter
                .ofPattern(MODIFIED_PATTERN, java.util.Locale.ROOT)
                .withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.ofEpochMilli(epochMillis))

        /** Every converted part lives beside the chapter, so `<img src>` resolves. */
        const val OEBPS_PREFIX = "OEBPS/"

        /** RP-069: copy chunk for picture parts (rule 13 — no magic number). */
        const val COPY_BUFFER_BYTES = 8 * 1024

        val CONTAINER_XML = """
            |<?xml version="1.0" encoding="utf-8"?>
            |<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
            |  <rootfiles>
            |    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
            |  </rootfiles>
            |</container>
        """.trimMargin()

        /**
         * Entry point: converts [documentXml] (plus optional [numberingXml],
         * [relationshipsXml], [stylesXml] and [footnotesXml]) and writes a
         * complete EPUB 3 to [target], carrying every picture out of
         * [mediaSource] (RP-084). [runningTotal] is the conversion's shared byte
         * counter (RP-069). [bookId] becomes the package identifier (RP-098) —
         * the caller passes the book row's id, never a derived guess. Thrown
         * AppExceptions pass through (N10).
         *
         * RP-086: [onProgress] is told when each of this method's three real
         * steps starts — reading the media list, parsing, writing — so the
         * caller can put a bar on a conversion that otherwise looks frozen.
         * It is called on the converting thread, never on the main one.
         */
        fun convertTo(
            target: File,
            title: String,
            bookId: String,
            documentXml: InputStream,
            numberingXml: InputStream? = null,
            relationshipsXml: InputStream? = null,
            stylesXml: InputStream? = null,
            footnotesXml: InputStream? = null,
            mediaSource: File? = null,
            runningTotal: LongArray = LongArray(1),
            onProgress: (ConversionStage) -> Unit = {},
        ) {
            onProgress(ConversionStage.READING)
            val available = mediaSource?.let { availableMedia(it) }.orEmpty()
            onProgress(ConversionStage.CONVERTING)
            val output = DocxConverter(
                documentXml,
                numberingXml,
                relationshipsXml,
                stylesXml,
                footnotesXml,
                imageExists = { it in available },
            ).convert()
            onProgress(ConversionStage.WRITING)
            EpubPackager(
                title,
                bookId,
                output.xhtmlBody,
                output.headings,
                output.images,
                mediaSource,
                runningTotal,
            ).writeTo(target)
        }

        /**
         * RP-084: the DOCX entries that could become `<img>`. Read **before** the
         * chapter is written, so a relationship with no part behind it never
         * reaches the body — the converted EPUB cannot reference media it does
         * not contain. An archive holding no supported parts yields no names,
         * which leaves the document text-only rather than failing the
         * conversion; an archive that cannot be opened at all propagates and is
         * reported typed by the caller (N10).
         */
        private fun availableMedia(source: File): Set<String> {
            val zip = SafeZipReader(source).open()
            try {
                val names = HashSet<String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (DocxImage.isSupported(name)) names += name
                }
                return names
            } finally {
                zip.close()
            }
        }
    }
}
