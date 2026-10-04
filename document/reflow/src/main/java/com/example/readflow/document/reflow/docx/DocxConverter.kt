package com.example.readflow.document.reflow.docx

import java.io.InputStream
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory

/**
 * Streaming DOCX → XHTML converter (spec F5, D5, §7.3).
 *
 * Single-pass state machine over `word/document.xml` (XmlPullParser, constant
 * memory — a 300-page document never materialises as a DOM). Never re-enters
 * the parser from a helper: all context (pPr/numPr/run/hyperlink) is tracked
 * as state and consumed exactly once by the main loop.
 *
 * Emits sanitised, semantic XHTML:
 * - headings from `Heading N` styles / outline levels → h1..h6, each carrying a
 *   `sec-N` anchor so the EPUB nav can link to it (RP-070, drives the TOC);
 * - numbered/bulleted lists via word/numbering.xml (numFmt decimal-family → ol);
 * - tables → table/tr/th|td;
 * - runs: bold/italic/underline/strike; internal-anchor hyperlinks stay links;
 * - external hyperlink targets are stripped to plain text (§7.3 — no live
 *   external references in converted documents);
 * - embedded pictures (RP-084) become `<img>` plus an [ImageRef] the packager
 *   copies into the EPUB, resolved through `word/_rels/document.xml.rels`.
 *
 * RP-069: both accumulators — the per-paragraph text buffer and the class-level
 * output buffer — are capped at [MAX_BODY_CHARS] so a hostile archive fails
 * typed instead of exhausting the heap.
 */
internal class DocxConverterException(message: String, cause: Throwable? = null) :
    Exception(message, cause)

class DocxConverter(
    private val documentXml: InputStream,
    private val numberingXml: InputStream? = null,
    private val relationshipsXml: InputStream? = null,
    private val imageExists: (String) -> Boolean = { true },
) {

    /**
     * Result of a conversion pass. [images] lists the picture parts the body
     * now references, so the packager writes exactly what the chapter points at.
     */
    data class Output(
        val xhtmlBody: String,
        val headings: List<Heading>,
        val images: List<ImageRef> = emptyList(),
    )

    /**
     * RP-084: one embedded picture carried into the EPUB. [source] is its entry
     * inside the DOCX (`word/media/image1.png`), [path] the entry it becomes in
     * the package (`OEBPS/` + [path]) — which is also the `<img src>` the
     * chapter resolves, since the chapter itself lives at `OEBPS/chapter.xhtml`.
     */
    data class ImageRef(val source: String, val path: String)

    /**
     * RP-070: one TOC entry. [id] is the anchor emitted on the heading element
     * in the chapter, [level] the original outline level (used to nest the EPUB
     * nav) and [title] the heading's **raw** text — no markup, no entities — so
     * the packager escapes it exactly once.
     */
    data class Heading(val id: String, val level: Int, val title: String)

    /** numId → ordered? resolved from numbering.xml; unknown ids default to unordered. */
    private val orderedLists: MutableSet<String> = HashSet()

    /** RP-084: relationship id → package part, for image relationships only. */
    private val imageTargets: MutableMap<String, String> = HashMap()

    /** RP-084: EPUB path → DOCX part, in first-reference order (dedupes hrefs). */
    private val images: MutableMap<String, String> = LinkedHashMap()

    private val body = StringBuilder()
    private val headings = mutableListOf<Heading>()

    fun convert(): Output {
        numberingXml?.use { parseNumbering(it) }
        relationshipsXml?.use { parseRelationships(it) }
        documentXml.use { parseDocument(it) }
        return Output(
            body.toString(),
            headings.toList(),
            images.map { (path, source) -> ImageRef(source = source, path = path) },
        )
    }

    // ---- numbering.xml: which list ids are ordered -----------------------

    private fun parseNumbering(input: InputStream) {
        val parser = newParser(input)
        var currentAbstract: String? = null
        var currentNum: String? = null
        var abstractOrdered = false
        val abstractToOrdered = HashMap<String, Boolean>()
        val numToAbstract = HashMap<String, String>()

        loop@ while (true) {
            when (val event = parser.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.START_TAG -> when (parser.elementName) {
                    TAG_ABSTRACT_NUM -> {
                        currentAbstract = parser.attrValue(ATTR_ABSTRACT_NUM_ID)
                        abstractOrdered = false
                    }
                    TAG_NUM_FMT -> if (currentAbstract != null && !abstractOrdered) {
                        abstractOrdered = ORDERED_FORMATS.contains(parser.attrValue(ATTR_VAL))
                    }
                    TAG_NUM -> currentNum = parser.attrValue(ATTR_NUM_ID)
                    TAG_ABSTRACT_ID_REF -> if (currentNum != null) {
                        val target = parser.attrValue(ATTR_VAL)
                        val numId = currentNum
                        if (!target.isNullOrEmpty() && numId != null) numToAbstract[numId] = target
                    }
                }
                XmlPullParser.END_TAG -> when (parser.elementName) {
                    TAG_ABSTRACT_NUM -> {
                        currentAbstract?.let { abstractToOrdered[it] = abstractOrdered }
                        currentAbstract = null
                    }
                    TAG_NUM -> currentNum = null
                }
            }
        }
        numToAbstract.forEach { (numId, abstract) ->
            if (abstractToOrdered[abstract] == true) orderedLists += numId
        }
    }

    // ---- _rels/document.xml.rels: which rIds name a package picture --------

    /**
     * RP-084: relationship id → target for **image** relationships only. The
     * map is the only per-document structure this pass retains, so it is capped
     * at [MAX_IMAGE_RELATIONSHIPS] — a rels part listing a million pictures
     * fails typed instead of allocating a million entries (rule 13, N10).
     *
     * External relationships (`TargetMode`) are skipped here: §7.3 forbids the
     * converted document from carrying a live reference to anything outside the
     * package, which is also what keeps a hostile `Target` from becoming a
     * network fetch in the reader.
     */
    private fun parseRelationships(input: InputStream) {
        val parser = newParser(input)
        loop@ while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.START_TAG -> if (parser.elementName == TAG_RELATIONSHIP) {
                    val id = parser.attrValue(ATTR_REL_ID)
                    val target = parser.attrValue(ATTR_TARGET)
                    val type = parser.attrValue(ATTR_TYPE)
                    val internal = parser.attrValue(ATTR_TARGET_MODE) == null
                    if (id != null && target != null && internal &&
                        type != null && type.endsWith(REL_TYPE_IMAGE_SUFFIX)
                    ) {
                        if (imageTargets.size >= MAX_IMAGE_RELATIONSHIPS) {
                            throw DocxConverterException(CONTENT_LIMIT_MESSAGE)
                        }
                        imageTargets[id] = target
                    }
                }
            }
        }
    }

    // ---- document.xml: body emission -------------------------------------

    private fun parseDocument(input: InputStream) {
        val parser = newParser(input)
        body.append(BODY_OPEN)

        var paragraph = Paragraph()
        var inRun = false
        var runFormat = RunFormat()
        val textBuf = StringBuilder()
        var inPPr = false
        var inNumPr = false
        var tableDepth = 0
        var tableRows: MutableList<MutableList<String>>? = null
        var currentRow: MutableList<String>? = null
        var cellParagraphs: MutableList<String>? = null
        val listState = ArrayDeque<String>() // open <ol>/<ul> tags
        var linkStart = -1
        var linkTarget: String? = null
        // RP-084: depth of open w:drawing/w:pict/w:object groups. The ids a
        // group collects are consumed exactly once, at that group's END_TAG.
        var imageGroupDepth = 0
        val imageRelIds = mutableListOf<String>()

        loop@ while (true) {
            when (val event = parser.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.START_TAG -> when (parser.elementName) {
                    TAG_PARAGRAPH -> if (tableDepth == 0) {
                        paragraph = Paragraph()
                    }
                    TAG_PARAGRAPH_PROPERTIES -> inPPr = true
                    TAG_PARAGRAPH_STYLE -> if (inPPr) {
                        paragraph.style = parser.attrValue(ATTR_VAL)
                    }
                    TAG_OUTLINE_LEVEL -> if (inPPr) {
                        paragraph.outline = parser.attrValue(ATTR_VAL)?.toIntOrNull() ?: -1
                    }
                    TAG_NUMBERING_PROPERTIES -> if (inPPr) inNumPr = true
                    TAG_NUM_ID -> if (inNumPr) {
                        paragraph.numId = parser.attrValue(ATTR_VAL)
                        inNumPr = false
                    }
                    TAG_RUN -> {
                        inRun = true
                        runFormat = RunFormat()
                    }
                    TAG_BOLD -> if (inRun) runFormat.bold = !parser.isFalseVal()
                    TAG_ITALIC -> if (inRun) runFormat.italic = !parser.isFalseVal()
                    TAG_UNDERLINE -> if (inRun) runFormat.underline = true
                    TAG_STRIKE -> if (inRun) runFormat.strike = !parser.isFalseVal()
                    TAG_TEXT -> {
                        val raw = parser.nextText()
                        // Input-side bound first (before escaping can multiply a
                        // hostile payload), then the output-side bound (escaping
                        // turns ' into &#39; — up to 6 chars per source char).
                        spend(textBuf, raw.length)
                        val escaped = escape(raw)
                        val content = if (runFormat.any) runFormat.wrap(escaped) else escaped
                        spend(textBuf, content.length)
                        textBuf.append(content)
                    }
                    TAG_TAB -> textBuf.append(SPACE)
                    TAG_BREAK -> textBuf.append(BR)
                    TAG_HYPERLINK -> {
                        // §7.3: only internal anchors (w:anchor) become links; runs
                        // inside the hyperlink append text normally and the slice is
                        // wrapped at the hyperlink's END_TAG below.
                        linkTarget = parser.attrValue(ATTR_ANCHOR)?.let { "#$it" }
                        linkStart = if (linkTarget != null) textBuf.length else -1
                    }
                    TAG_TABLE -> {
                        tableDepth++
                        if (tableDepth == 1) {
                            closeLists(body, listState)
                            flushParagraph(paragraph, textBuf, listState)
                            tableRows = mutableListOf()
                        }
                    }
                    TAG_TABLE_ROW -> if (tableDepth == 1) {
                        currentRow = mutableListOf()
                        cellParagraphs = null
                    }
                    TAG_TABLE_CELL -> if (tableDepth == 1) {
                        cellParagraphs = mutableListOf()
                    }
                    TAG_DRAWING, TAG_PICT, TAG_OBJECT -> if (imageGroupDepth == 0) {
                        // RP-084: the outermost picture group owns the ids below.
                        imageGroupDepth = 1
                        imageRelIds.clear()
                    } else imageGroupDepth++
                    TAG_IMAGE_REFERENCE, TAG_IMAGE_REFERENCE_VML -> if (imageGroupDepth > 0) {
                        // DrawingML names the part in r:embed, legacy VML in r:id.
                        parser.attrValue(ATTR_EMBED)?.let(imageRelIds::add)
                        parser.attrValue(ATTR_IMAGE_REF)?.let(imageRelIds::add)
                    }
                }
                XmlPullParser.END_TAG -> when (parser.elementName) {
                    TAG_PARAGRAPH_PROPERTIES -> inPPr = false
                    TAG_RUN -> inRun = false
                    TAG_HYPERLINK -> {
                        if (linkTarget != null && linkStart in 0 until textBuf.length) {
                            val slice = textBuf.substring(linkStart)
                            if (slice.isNotEmpty()) {
                                textBuf.replace(
                                    linkStart,
                                    textBuf.length,
                                    "<a href=\"${escape(linkTarget!!)}\">$slice</a>",
                                )
                            }
                        }
                        linkTarget = null
                        linkStart = -1
                    }
                    TAG_PARAGRAPH -> {
                        if (tableDepth > 0) {
                            val text = textBuf.toString().trim()
                            textBuf.setLength(0)
                            if (text.isNotEmpty()) cellParagraphs?.add(text)
                        } else {
                            flushParagraph(paragraph, textBuf, listState)
                            paragraph = Paragraph()
                        }
                    }
                    TAG_TABLE_CELL -> if (tableDepth == 1) {
                        currentRow?.add(cellParagraphs?.joinToString(CELL_BREAK).orEmpty())
                        cellParagraphs = null
                    }
                    TAG_TABLE_ROW -> if (tableDepth == 1) {
                        currentRow?.let { row -> tableRows?.add(row.toMutableList()) }
                        currentRow = null
                    }
                    TAG_TABLE -> {
                        tableDepth--
                        if (tableDepth == 0) emitTable(tableRows)
                    }
                    TAG_DRAWING, TAG_PICT, TAG_OBJECT -> if (imageGroupDepth > 0) {
                        imageGroupDepth--
                        if (imageGroupDepth == 0) emitImage(imageRelIds, textBuf)
                    }
                }
            }
        }
        closeLists(body, listState)
        body.append(BODY_CLOSE)
    }

    // ---- embedded pictures (RP-084) ---------------------------------------

    /**
     * Turns the relationship ids collected inside one `w:drawing`/`w:pict`/
     * `w:object` into a single `<img>` in the paragraph buffer. A drawing
     * carries at most one real picture part — the rest are fallbacks — so the
     * first id that resolves to a supported, present part wins and the others
     * are ignored rather than stacked in the text flow.
     */
    private fun emitImage(relIds: List<String>, textBuf: StringBuilder) {
        val markup = imageMarkup(relIds) ?: return
        spend(textBuf, markup.length)
        textBuf.append(markup)
    }

    private fun imageMarkup(relIds: List<String>): String? {
        for (id in relIds) {
            val target = imageTargets[id] ?: continue
            val source = packagePart(target) ?: continue
            if (!DocxImage.isSupported(source)) continue
            if (!imageExists(source)) continue
            images[source.removePrefix(PACKAGE_WORD_PREFIX)] = source
            return IMG_OPEN + escape(source.removePrefix(PACKAGE_WORD_PREFIX)) + IMG_CLOSE
        }
        return null
    }

    /**
     * RP-084 (§7.3): resolves a relationship `Target` against the `word/` part
     * directory into the entry name inside the DOCX. A target that would climb
     * out of the archive — `..`, a URI scheme, a drive letter — returns null,
     * so neither the copy step nor the `<img src>` it emits can ever point
     * outside the package (and, in the EPUB, outside `OEBPS/`).
     */
    private fun packagePart(target: String): String? {
        val slashed = target.replace('\\', '/')
        val absolute = slashed.startsWith('/')
        val normalized = slashed.removePrefix("/")
        if (normalized.isEmpty() || normalized.contains(':')) return null
        val segments = normalized.split('/').filter { it.isNotEmpty() && it != "." }
        if (segments.isEmpty() || segments.any { it == ".." }) return null
        val relative = segments.joinToString("/")
        return if (absolute) relative else PACKAGE_WORD_PREFIX + relative
    }

    private fun flushParagraph(
        paragraph: Paragraph,
        textBuf: StringBuilder,
        listState: ArrayDeque<String>,
    ) {
        val text = textBuf.toString().trim()
        textBuf.setLength(0)
        if (text.isEmpty()) return
        // RP-069: the output buffer is the memory a conversion actually keeps.
        spend(body, text.length + MARKUP_SLACK)
        val level = paragraph.headingLevel()
        // RP-084: a heading whose whole label is markup — a picture (RP-084) or
        // a lone <br/> — has nothing to print in the TOC, so it falls through
        // to body text and the nav never gains a blank entry (RP-070).
        val headingTitle = if (level == null) "" else rawHeadingTitle(text)
        when {
            level != null && headingTitle.isNotEmpty() -> {
                closeLists(body, listState)
                // RP-070: without a stable anchor the nav can only print a
                // label, and Readium reports an empty table of contents.
                val id = HEADING_ID_PREFIX + (headings.size + 1)
                body.append("<h").append(level)
                    .append(" id=\"").append(id).append("\">")
                    .append(text)
                    .append("</h").append(level).append(">\n")
                headings += Heading(id = id, level = level, title = headingTitle)
            }
            paragraph.numId != null -> {
                val ordered = orderedLists.contains(paragraph.numId)
                val tag = if (ordered) OL else UL
                if (listState.lastOrNull() != tag) {
                    closeLists(body, listState)
                    body.append('<').append(tag).append(">\n")
                    listState.addLast(tag)
                }
                body.append("<li>").append(text).append("</li>\n")
            }
            else -> {
                closeLists(body, listState)
                body.append("<p>").append(text).append("</p>\n")
            }
        }
    }

    private fun emitTable(rows: MutableList<MutableList<String>>?) {
        val table = rows ?: return
        if (table.isEmpty()) return
        // RP-069: whole table at once — cells were buffered outside `body`.
        var contentChars = 0
        table.forEach { row -> row.forEach { cell -> contentChars += cell.length + CELL_TAG_SLACK } }
        spend(body, contentChars)
        body.append("<table>\n")
        table.forEachIndexed { index, row ->
            body.append("<tr>")
            row.forEach { cell ->
                val tag = if (index == 0) "th" else "td"
                // RP-072: `cell` already carries exactly one escaping pass from
                // TAG_TEXT plus literal markup (<br/>, runs, links); escaping it
                // again would render "&amp;amp;" to the user.
                body.append('<').append(tag).append('>').append(cell)
                    .append("</").append(tag).append('>')
            }
            body.append("</tr>\n")
        }
        body.append("</table>\n")
    }

    private fun closeLists(out: StringBuilder, listState: ArrayDeque<String>) {
        while (listState.isNotEmpty()) {
            out.append("</").append(listState.removeLast()).append(">\n")
        }
    }

    /**
     * RP-069: refuses to push [buf] past [MAX_BODY_CHARS]. Both accumulators go
     * through here — the in-flight paragraph buffer and the retained output — so
     * a zip-bomb raises a typed [DocxConverterException] instead of an OOM.
     */
    private fun spend(buf: StringBuilder, incoming: Int) {
        if (buf.length.toLong() + incoming > MAX_BODY_CHARS) {
            throw DocxConverterException(CONTENT_LIMIT_MESSAGE)
        }
    }

    // ---- model ------------------------------------------------------------

    private class Paragraph {
        var style: String? = null
        var outline: Int = -1
        var numId: String? = null

        fun headingLevel(): Int? {
            val fromStyle = style?.let { HEADING_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
            val level = fromStyle ?: if (outline in 0..5) outline + 1 else null
            return level?.coerceIn(1, 6)
        }
    }

    private class RunFormat {
        var bold = false
        var italic = false
        var underline = false
        var strike = false

        val any: Boolean get() = bold || italic || underline || strike

        fun wrap(content: String): String = buildString {
            if (bold) append("<b>")
            if (italic) append("<i>")
            if (underline) append("<u>")
            if (strike) append("<s>")
            append(content)
            if (strike) append("</s>")
            if (underline) append("</u>")
            if (italic) append("</i>")
            if (bold) append("</b>")
        }
    }

    // ---- XmlPullParser helpers (no re-entrant consumption) -----------------

    private fun newParser(input: InputStream): XmlPullParser =
        XmlPullParserFactory.newInstance().apply {
            isNamespaceAware = true
            // §7.3 XXE hardening: never process DTDs or external entities.
            setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
            setFeature(FEATURE_DTD_VALIDATE, false)
        }.newPullParser().also { it.setInput(input, null) }

    /** Element name without namespace prefix (kxml2 exposes local names via name). */
    private val XmlPullParser.elementName: String
        get() = name ?: ""

    private fun XmlPullParser.attrValue(name: String): String? {
        for (i in 0 until attributeCount) {
            if (getAttributeName(i) == name) return getAttributeValue(i)
        }
        return null
    }

    private fun XmlPullParser.isFalseVal(): Boolean = attrValue(ATTR_VAL) == FALSE_VAL

    private fun escape(value: String): String = buildString(value.length) {
        value.forEach { c ->
            when (c) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(c)
            }
        }
    }

    private fun stripTags(value: String): String = AND_TAG_REGEX.replace(value, "")

    /**
     * RP-070: the heading label as the author typed it. The paragraph buffer
     * holds escaped XHTML (plus run-format tags), so the title is the buffer
     * with markup stripped and entities decoded — decoding `&amp;` last keeps a
     * literal `&amp;` in the source from collapsing to `&`.
     */
    private fun rawHeadingTitle(value: String): String = unescape(stripTags(value))

    private fun unescape(value: String): String = value
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&amp;", "&")

    companion object {
        const val FEATURE_DTD_VALIDATE = "http://xmlpull.org/v1/doc/features/validate.dtd"
        const val BODY_OPEN = "<body>\n"
        const val BODY_CLOSE = "</body>\n"
        const val SPACE = " "
        const val BR = "<br/>"
        const val CELL_BREAK = "<br/>"
        const val OL = "ol"
        const val UL = "ul"
        const val FALSE_VAL = "false"

        /**
         * RP-070: prefix of the anchor on every emitted heading. Numbered from
         * 1 in document order, so `sec-1` is always the first heading and the
         * nav href (`chapter.xhtml#sec-1`) resolves without a lookup table.
         */
        const val HEADING_ID_PREFIX = "sec-"

        /**
         * RP-069: char budget for one conversion — 8 M chars ≈ 16 MB of UTF-16,
         * comfortably above any real book and far below the heap. Covers both the
         * retained XHTML body and the in-flight paragraph buffer.
         */
        const val MAX_BODY_CHARS = 8 * 1024 * 1024

        /** Opening/closing tags of one emitted element (named, rule 13). */
        const val MARKUP_SLACK = 64

        /** `<td>`/`</td>` (9) plus row markup, per table cell. */
        const val CELL_TAG_SLACK = 16

        /**
         * RP-084: relationship map cap. Word writes a handful of relationships
         * per picture; 4096 is far above any real document and keeps a hostile
         * rels part from turning into an unbounded table (rule 13).
         */
        const val MAX_IMAGE_RELATIONSHIPS = 4096

        /**
         * RP-084: where a relationship `Target` that is not package-absolute
         * resolves from (`word/document.xml`'s own directory).
         */
        const val PACKAGE_WORD_PREFIX = "word/"

        /** RP-084: the `<img>` emitted into the paragraph buffer. */
        const val IMG_OPEN = "<img src=\""
        const val IMG_CLOSE = "\"/>"

        /** User-facing text when the conversion budget is exceeded (N10). */
        const val CONTENT_LIMIT_MESSAGE = "This document is too large to convert."

        const val TAG_PARAGRAPH = "p"
        const val TAG_PARAGRAPH_PROPERTIES = "pPr"
        const val TAG_PARAGRAPH_STYLE = "pStyle"
        const val TAG_RUN = "r"
        const val TAG_TEXT = "t"
        const val TAG_BOLD = "b"
        const val TAG_ITALIC = "i"
        const val TAG_UNDERLINE = "u"
        const val TAG_STRIKE = "strike"
        const val TAG_TAB = "tab"
        const val TAG_BREAK = "br"
        const val TAG_HYPERLINK = "hyperlink"
        const val TAG_TABLE = "tbl"
        const val TAG_TABLE_ROW = "tr"
        const val TAG_TABLE_CELL = "tc"
        const val TAG_NUMBERING_PROPERTIES = "numPr"
        const val TAG_NUM_ID = "numId"
        const val TAG_OUTLINE_LEVEL = "outlineLvl"
        const val TAG_ABSTRACT_NUM = "abstractNum"
        const val TAG_ABSTRACT_ID_REF = "abstractNumId"
        const val TAG_NUM = "num"
        const val TAG_NUM_FMT = "numFmt"

        /** RP-084: elements that open one embedded-picture group. */
        const val TAG_DRAWING = "drawing"
        const val TAG_PICT = "pict"
        const val TAG_OBJECT = "object"

        /** RP-084: the leaf that names the picture part (DrawingML and VML). */
        const val TAG_IMAGE_REFERENCE = "blip"
        const val TAG_IMAGE_REFERENCE_VML = "imagedata"

        /** RP-084: `_rels/document.xml.rels` shapes. */
        const val TAG_RELATIONSHIP = "Relationship"
        const val REL_TYPE_IMAGE_SUFFIX = "/image"

        const val ATTR_ABSTRACT_NUM_ID = "abstractNumId"
        const val ATTR_NUM_ID = "numId"
        const val ATTR_ANCHOR = "anchor"
        const val ATTR_VAL = "val"

        /** RP-084: relationship attributes — `r:embed`, `r:id`, and the rels part's. */
        const val ATTR_EMBED = "embed"
        const val ATTR_IMAGE_REF = "id"
        const val ATTR_REL_ID = "Id"
        const val ATTR_TARGET = "Target"
        const val ATTR_TARGET_MODE = "TargetMode"
        const val ATTR_TYPE = "Type"

        val ORDERED_FORMATS = listOf("decimal", "lowerLetter", "upperLetter", "lowerRoman", "upperRoman")

        val HEADING_REGEX = Regex("(?i)^heading ?(\\d)$")
        val AND_TAG_REGEX = Regex("<[^>]+>")
    }
}
