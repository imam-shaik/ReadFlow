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
 * - runs: bold/italic/underline/strike plus **sub/sup** (`w:vertAlign`, D5);
 *   internal-anchor hyperlinks stay links;
 * - external hyperlink targets are stripped to plain text (§7.3 — no live
 *   external references in converted documents);
 * - embedded pictures (RP-084) become `<img>` plus an [ImageRef] the packager
 *   copies into the EPUB, resolved through `word/_rels/document.xml.rels`;
 * - headings resolve through **`word/styles.xml`** (RP-085): a localized
 *   `pStyle` id (`berschrift1`, `Titre1`) reaches its canonical `heading N`
 *   name via `w:name`/`w:basedOn`, so non-English documents keep their TOC;
 * - **`word/footnotes.xml`** references become numbered endnotes appended to
 *   the chapter (D5 "footnotes as endnotes"), and an authored page break
 *   (`w:br w:type="page"` / `w:pageBreakBefore`) becomes a visible section
 *   break (D5 "page breaks → section breaks").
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
    private val stylesXml: InputStream? = null,
    private val footnotesXml: InputStream? = null,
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

    /** RP-085: styleId → canonical name / inherited base / outline level. */
    private val styleDefinitions: MutableMap<String, StyleDefinition> = LinkedHashMap()

    /** RP-085: footnote id → its text, escaped once, in document order. */
    private val footnotes: MutableMap<String, String> = LinkedHashMap()

    /**
     * RP-085: footnote id → endnote number, assigned in **reference** order so
     * the first note the reader meets is `1` however Word numbered the part.
     * Doubly-referenced notes keep their first number.
     */
    private val footnoteNumbers: MutableMap<String, Int> = LinkedHashMap()

    /** RP-085: retained footnote text (all of it is re-emitted as endnotes). */
    private var footnoteChars = 0

    private val body = StringBuilder()
    private val headings = mutableListOf<Heading>()

    fun convert(): Output {
        numberingXml?.use { parseNumbering(it) }
        relationshipsXml?.use { parseRelationships(it) }
        stylesXml?.use { parseStyles(it) }
        footnotesXml?.use { parseFootnotes(it) }
        documentXml.use { parseDocument(it) }
        return Output(
            body.toString(),
            headings.toList(),
            images.map { (path, source) -> ImageRef(source = source, path = path) },
        )
    }

    // ---- styles.xml: which style id means a heading (RP-085) ---------------

    /**
     * RP-085 (D5): `word/styles.xml` is the only place a non-English document
     * names its headings — Word localizes the `w:styleId` (`berschrift1`,
     * `Titre1`, `Rubriek1`) but keeps `w:name w:val="heading 1"`. Reading just
     * `document.xml` (as this pass did before RP-085) therefore produced an
     * empty table of contents for every such document.
     *
     * Only the three fields that change output are kept; the rest of the style
     * record is ignored. The map is capped at [MAX_STYLES] so a hostile part
     * fails typed instead of growing without bound (rule 13, N10).
     */
    private fun parseStyles(input: InputStream) {
        val parser = newParser(input)
        var styleId: String? = null
        var name: String? = null
        var basedOn: String? = null
        var outline = -1

        loop@ while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.START_TAG -> when (parser.elementName) {
                    TAG_STYLE -> {
                        styleId = parser.attrValue(ATTR_STYLE_ID)
                        name = null
                        basedOn = null
                        outline = -1
                    }
                    TAG_STYLE_NAME -> if (styleId != null) name = parser.attrValue(ATTR_VAL)
                    TAG_BASED_ON -> if (styleId != null) basedOn = parser.attrValue(ATTR_VAL)
                    TAG_OUTLINE_LEVEL -> if (styleId != null) {
                        outline = parser.attrValue(ATTR_VAL)?.toIntOrNull() ?: -1
                    }
                }
                XmlPullParser.END_TAG -> if (parser.elementName == TAG_STYLE && styleId != null) {
                    if (styleDefinitions.size >= MAX_STYLES) {
                        throw DocxConverterException(CONTENT_LIMIT_REASON)
                    }
                    styleDefinitions[styleId] = StyleDefinition(name, basedOn, outline)
                    styleId = null
                }
            }
        }
    }

    /**
     * RP-085: walks `w:basedOn` from [styleId] to the first name and outline
     * level it inherits. The chain is bounded by [MAX_STYLE_CHAIN_DEPTH], which
     * is what keeps a document whose styles reference each other in a circle
     * from spinning forever — a malformed but perfectly reachable input.
     */
    private fun resolveStyle(styleId: String?): StyleDefinition? {
        if (styleId.isNullOrEmpty() || styleDefinitions.isEmpty()) return null
        var id: String? = styleId
        var name: String? = null
        var outline = -1
        var depth = 0
        while (id != null && depth < MAX_STYLE_CHAIN_DEPTH) {
            val definition = styleDefinitions[id] ?: break
            if (name == null && !definition.name.isNullOrEmpty()) name = definition.name
            if (outline < 0 && definition.outlineLvl in 0..5) outline = definition.outlineLvl
            id = definition.basedOn
            depth++
        }
        return if (name == null && outline < 0) null else StyleDefinition(name, null, outline)
    }

    /** RP-085: heading level for [paragraph], resolved through styles.xml when present. */
    private fun headingLevel(paragraph: Paragraph): Int? {
        val resolved = resolveStyle(paragraph.style)
        val name = resolved?.name ?: paragraph.style
        val fromStyle = name?.let { HEADING_REGEX.find(it)?.groupValues?.get(1)?.toIntOrNull() }
        val outline = if (paragraph.outline in 0..5) paragraph.outline else resolved?.outlineLvl
        val level = fromStyle ?: if (outline != null && outline in 0..5) outline + 1 else null
        return level?.coerceIn(1, 6)
    }

    // ---- footnotes.xml: D5 "footnotes as endnotes" (RP-085) ----------------

    /**
     * RP-085: collects the note text (escaped once, paragraph breaks kept as
     * `<br/>`) for every footnote body in [footnotes]. Word's two reserved
     * entries — the separator and continuation separator, always ids -1 and 0
     * with a `w:type` — are dropped so they can never reach the page.
     *
     * Retained text is bounded twice: per note by the shared
     * [MAX_BODY_CHARS] budget and in count by [MAX_FOOTNOTES].
     */
    private fun parseFootnotes(input: InputStream) {
        val parser = newParser(input)
        var footnoteId: String? = null
        var skip = false
        val text = StringBuilder()

        loop@ while (true) {
            when (parser.next()) {
                XmlPullParser.END_DOCUMENT -> break@loop
                XmlPullParser.START_TAG -> when (parser.elementName) {
                    TAG_FOOTNOTE -> {
                        val id = parser.attrValue(ATTR_ID)
                        footnoteId = id
                        skip = parser.attrValue(ATTR_W_TYPE) != null ||
                            id == SEPARATOR_ID_NEGATIVE ||
                            id == SEPARATOR_ID_ZERO
                        text.setLength(0)
                    }
                    TAG_TEXT -> if (footnoteId != null) {
                        val raw = parser.nextText()
                        if (!skip) {
                            spendFootnotes(raw.length)
                            text.append(escape(raw))
                        }
                    }
                    TAG_PARAGRAPH -> if (footnoteId != null && !skip && text.isNotEmpty()) {
                        // Multi-paragraph notes are joined as one endnote block.
                        spendFootnotes(CELL_BREAK.length)
                        text.append(CELL_BREAK)
                    }
                }
                XmlPullParser.END_TAG -> if (parser.elementName == TAG_FOOTNOTE) {
                    footnoteId?.let { id ->
                        if (!skip) {
                            if (footnotes.size >= MAX_FOOTNOTES) {
                                throw DocxConverterException(CONTENT_LIMIT_REASON)
                            }
                            footnotes[id] = text.toString().removeSuffix(CELL_BREAK)
                        }
                    }
                    footnoteId = null
                }
            }
        }
    }

    /**
     * RP-085: the superscript marker in the body. The very first reference to a
     * note also carries the anchor the endnote's back-link points at — later
     * repetitions of the same note must not emit a second `id` (a document
     * citing one footnote twice would otherwise produce invalid XHTML).
     */
    private fun footnoteMark(number: Int, firstReference: Boolean): String {
        val anchor = if (firstReference) " id=\"fnref-$number\"" else ""
        return "<sup><a$anchor href=\"#fn-$number\">$number</a></sup>"
    }

    /** RP-085: the endnote section, appended once at the end of the chapter. */
    private fun appendEndnotes() {
        if (footnoteNumbers.isEmpty()) return
        val notes = StringBuilder()
        notes.append("<h2 id=\"").append(ENDNOTES_ANCHOR).append("\">")
            .append(ENDNOTES_HEADING).append("</h2>\n")
        footnoteNumbers.forEach { (id, number) ->
            notes.append("<p id=\"fn-").append(number).append("\"><sup>")
                .append(number).append(".</sup> ").append(footnotes[id].orEmpty())
                .append(" <a href=\"#fnref-").append(number).append("\">")
                .append(BACKLINK).append("</a></p>\n")
        }
        // RP-069: the endnotes are retained output like everything else.
        spend(body, notes.length)
        body.append(notes)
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
                            throw DocxConverterException(CONTENT_LIMIT_REASON)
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
                    TAG_PAGE_BREAK_BEFORE -> if (inPPr) paragraph.pageBreakBefore = true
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
                    TAG_VERT_ALIGN -> if (inRun) when (parser.attrValue(ATTR_VAL)) {
                        // RP-085 (D5): sub/superscript are semantics, not decoration —
                        // H2O and m2 must read as sub/sup, not as plain "H2O".
                        SUBSCRIPT_VALUE -> runFormat.sub = true
                        SUPERSCRIPT_VALUE -> runFormat.sup = true
                    }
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
                    TAG_BREAK -> if (tableDepth == 0 &&
                        parser.attrValue(ATTR_W_TYPE) == PAGE_BREAK_VALUE
                    ) {
                        // RP-085 (D5 "page breaks → section breaks"): the author asked
                        // for a break here, so close the block it sits in, close any
                        // open list (a `<hr/>` may not nest inside `<ul>`), then drop
                        // the rule at body level. The list reopens on the next
                        // paragraph through the existing listState check.
                        flushParagraph(paragraph, textBuf, listState)
                        closeLists(body, listState)
                        spend(body, PAGE_BREAK_MARKUP.length)
                        body.append(PAGE_BREAK_MARKUP)
                    } else {
                        textBuf.append(BR)
                    }
                    TAG_FOOTNOTE_REFERENCE -> {
                        val id = parser.attrValue(ATTR_ID)
                        // Only notes that really exist get a number, so an
                        // endnote number is never spent on a dangling reference.
                        if (id != null && footnotes.containsKey(id)) {
                            val firstReference = !footnoteNumbers.containsKey(id)
                            val number = footnoteNumbers.getOrPut(id) {
                                footnoteNumbers.size + 1
                            }
                            val mark = footnoteMark(number, firstReference)
                            spend(textBuf, mark.length)
                            textBuf.append(mark)
                        }
                    }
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
                        parser.attrValue(ATTR_ID)?.let(imageRelIds::add)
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
        // RP-085 (D5): notes read at the end of the chapter, not as pop-ups.
        appendEndnotes()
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
        if (paragraph.pageBreakBefore) {
            // RP-085: consumed on first sight — a paragraph flushed twice (once
            // when a table follows it, once at its own end tag) emits one rule.
            paragraph.pageBreakBefore = false
            spend(body, PAGE_BREAK_MARKUP.length)
            body.append(PAGE_BREAK_MARKUP)
        }
        if (text.isEmpty()) return
        // RP-069: the output buffer is the memory a conversion actually keeps.
        spend(body, text.length + MARKUP_SLACK)
        val level = headingLevel(paragraph)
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
            throw DocxConverterException(CONTENT_LIMIT_REASON)
        }
    }

    /**
     * RP-085: footnote text is retained before it is ever referenced, so a
     * `footnotes.xml` nobody cites must still be held to a budget — otherwise
     * it is the one part of the archive the caps never reach.
     */
    private fun spendFootnotes(incoming: Int) {
        if (footnoteChars.toLong() + incoming > MAX_BODY_CHARS) {
            throw DocxConverterException(CONTENT_LIMIT_REASON)
        }
        footnoteChars += incoming
    }

    // ---- model ------------------------------------------------------------

    /** RP-085: one `w:style` record — everything that can change the output. */
    private data class StyleDefinition(
        val name: String?,
        val basedOn: String?,
        val outlineLvl: Int,
    )

    private class Paragraph {
        var style: String? = null
        var outline: Int = -1
        var numId: String? = null
        var pageBreakBefore = false
    }

    private class RunFormat {
        var bold = false
        var italic = false
        var underline = false
        var strike = false
        var sub = false
        var sup = false

        val any: Boolean
            get() = bold || italic || underline || strike || sub || sup

        fun wrap(content: String): String = buildString {
            if (bold) append("<b>")
            if (italic) append("<i>")
            if (underline) append("<u>")
            if (strike) append("<s>")
            if (sub) append("<sub>")
            if (sup) append("<sup>")
            append(content)
            if (sup) append("</sup>")
            if (sub) append("</sub>")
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
         * RP-085: `word/styles.xml` cap. A real document defines tens to a few
         * hundred styles; 1024 leaves room for imported templates while keeping
         * a hostile part from turning into an unbounded map (rule 13).
         */
        const val MAX_STYLES = 1024

        /**
         * RP-085: `word/footnotes.xml` cap, and the depth a `w:basedOn` chain
         * may walk before it is treated as malformed (a cycle such as
         * A→B→A would otherwise never terminate).
         */
        const val MAX_FOOTNOTES = 1024
        const val MAX_STYLE_CHAIN_DEPTH = 16

        /**
         * RP-085: the section break an authored Word page break becomes (D5).
         * `<hr/>` is block-level content, so it is always written between
         * blocks — never inside a `<p>` or a `<ul>`.
         */
        const val PAGE_BREAK_MARKUP = "<hr/>\n"

        /** RP-085: the endnote section heading and its back-link glyph. */
        const val ENDNOTES_ANCHOR = "endnotes"
        const val ENDNOTES_HEADING = "Notes"
        const val BACKLINK = "\u21A9"

        /**
         * RP-084: where a relationship `Target` that is not package-absolute
         * resolves from (`word/document.xml`'s own directory).
         */
        const val PACKAGE_WORD_PREFIX = "word/"

        /** RP-084: the `<img>` emitted into the paragraph buffer. */
        const val IMG_OPEN = "<img src=\""
        const val IMG_CLOSE = "\"/>"

        /**
         * RP-089: stable reason token for the conversion-budget refusal. Pure
         * code holds no "Context", so DocxEngineFactory maps this onto the
         * translatable sentence in res/values/strings.xml at the throw boundary.
         */
        const val CONTENT_LIMIT_REASON = "content-limit"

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

        /** RP-085: sub/superscript, authored page breaks, `word/styles.xml`. */
        const val TAG_VERT_ALIGN = "vertAlign"
        const val TAG_PAGE_BREAK_BEFORE = "pageBreakBefore"
        const val TAG_STYLE = "style"
        const val TAG_STYLE_NAME = "name"
        const val TAG_BASED_ON = "basedOn"

        /** RP-085: `word/footnotes.xml` shapes. */
        const val TAG_FOOTNOTE = "footnote"
        const val TAG_FOOTNOTE_REFERENCE = "footnoteReference"

        /** RP-085: `w:vertAlign`/`w:br` values that change the output. */
        const val SUBSCRIPT_VALUE = "subscript"
        const val SUPERSCRIPT_VALUE = "superscript"
        const val PAGE_BREAK_VALUE = "page"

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
        const val ATTR_REL_ID = "Id"
        const val ATTR_TARGET = "Target"
        const val ATTR_TARGET_MODE = "TargetMode"
        const val ATTR_TYPE = "Type"

        /**
         * RP-085: the local name `id` — `r:id` on a VML picture reference and
         * `w:id` on a footnote / its reference.
         */
        const val ATTR_ID = "id"

        /** RP-085: `w:styleId` on a `w:style`, and the OOXML `w:type` attribute. */
        const val ATTR_STYLE_ID = "styleId"
        const val ATTR_W_TYPE = "type"

        /** RP-085: the two reserved footnote entries Word always writes. */
        const val SEPARATOR_ID_NEGATIVE = "-1"
        const val SEPARATOR_ID_ZERO = "0"

        val ORDERED_FORMATS = listOf("decimal", "lowerLetter", "upperLetter", "lowerRoman", "upperRoman")

        val HEADING_REGEX = Regex("(?i)^heading ?(\\d)$")
        val AND_TAG_REGEX = Regex("<[^>]+>")
    }
}
