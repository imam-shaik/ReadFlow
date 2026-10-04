package com.example.readflow.document.reflow.docx

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.robolectric.annotation.Config

/**
 * RP-085: the parts of D5 the converter never implemented.
 *
 * `BUILD_PLAN.md` §D5 requires the DOCX converter to parse `word/document.xml`,
 * `word/styles.xml`, `numbering.xml`, `footnotes.xml`, `_rels` and media and to
 * emit paragraph/run styles as semantic HTML — headings from `Heading n` **or
 * outline level**, sub/sup, footnotes as endnotes and page breaks as section
 * breaks. Before RP-085 only the raw `pStyle` id was ever read, so a document
 * in German (`berschrift1`), French (`Titre1`) or any other locale lost its
 * whole table of contents, `w:vertAlign` rendered as plain text, and footnotes
 * and page breaks vanished.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class DocxFidelityTest {

    private val wNs = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    // ---- fixtures ----------------------------------------------------------

    private fun documentOf(body: String): String = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:document xmlns:w="$wNs">
        |<w:body>
        |$body
        |</w:body>
        |</w:document>
    """.trimMargin()

    private fun paragraph(styleId: String? = null, text: String = "Text"): String {
        val pPr = styleId?.let { "<w:pPr><w:pStyle w:val=\"$it\"/></w:pPr>" }.orEmpty()
        return "<w:p>$pPr<w:r><w:t>$text</w:t></w:r></w:p>"
    }

    private fun style(
        id: String,
        name: String? = null,
        basedOn: String? = null,
        outlineLvl: Int? = null,
    ): String = buildString {
        append("<w:style w:type=\"paragraph\" w:styleId=\"").append(id).append("\">")
        name?.let { append("<w:name w:val=\"").append(it).append("\"/>") }
        basedOn?.let { append("<w:basedOn w:val=\"").append(it).append("\"/>") }
        outlineLvl?.let { append("<w:pPr><w:outlineLvl w:val=\"").append(it).append("\"/></w:pPr>") }
        append("</w:style>")
    }

    private fun stylesOf(vararg styles: String): String = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:styles xmlns:w="$wNs">
        |${styles.joinToString("\n")}
        |</w:styles>
    """.trimMargin()

    private fun footnotesOf(vararg notes: String): String = """
        |<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
        |<w:footnotes xmlns:w="$wNs">
        |<w:footnote w:type="separator" w:id="-1"><w:p><w:r><w:separator/></w:r></w:p></w:footnote>
        |<w:footnote w:type="continuationSeparator" w:id="0"><w:p><w:r><w:continuationSeparator/></w:r></w:p></w:footnote>
        |${notes.joinToString("\n")}
        |</w:footnotes>
    """.trimMargin()

    private fun footnote(id: String, text: String): String =
        "<w:footnote w:id=\"$id\"><w:p><w:r><w:t>$text</w:t></w:r></w:p></w:footnote>"

    private fun convert(
        document: String,
        numbering: String? = null,
        styles: String? = null,
        footnotes: String? = null,
    ): DocxConverter.Output = DocxConverter(
        ByteArrayInputStream(document.toByteArray()),
        numbering?.let { ByteArrayInputStream(it.toByteArray()) },
        null,
        styles?.let { ByteArrayInputStream(it.toByteArray()) },
        footnotes?.let { ByteArrayInputStream(it.toByteArray()) },
    ).convert()

    // ---- styles.xml → semantic headings ------------------------------------

    @Test
    fun `a localized heading style id still produces a toc entry`() {
        // German Word writes `berschrift1`, never `Heading1`; only styles.xml
        // carries the canonical `heading 1` name the spec keys on (D5).
        val out = convert(
            document = documentOf(paragraph(styleId = "berschrift1", text = "Einleitung")),
            styles = stylesOf(style(id = "berschrift1", name = "heading 1")),
        )
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<h1 id=\"sec-1\">Einleitung</h1>"))
        assertEquals(listOf(DocxConverter.Heading("sec-1", 1, "Einleitung")), out.headings)
    }

    @Test
    fun `a style based on a heading style inherits the heading`() {
        val out = convert(
            document = documentOf(paragraph(styleId = "Intro", text = "Chapter")),
            styles = stylesOf(
                style(id = "Heading1", name = "heading 1"),
                style(id = "Intro", basedOn = "Heading1"),
            ),
        )
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<h1 "))
        assertEquals(listOf(1), out.headings.map { it.level })
    }

    @Test
    fun `an outline level declared on the style is used`() {
        val out = convert(
            document = documentOf(paragraph(styleId = "Lead", text = "Section two")),
            styles = stylesOf(style(id = "Lead", outlineLvl = 1)),
        )
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<h2 "))
        assertEquals(listOf(2), out.headings.map { it.level })
    }

    @Test
    fun `a looping basedOn chain terminates instead of hanging`() {
        val out = convert(
            document = documentOf(paragraph(styleId = "A", text = "Cycled")),
            styles = stylesOf(style(id = "A", basedOn = "B"), style(id = "B", basedOn = "A")),
        )
        // No heading is resolvable, so the text stays a paragraph — the pass
        // finished at all, which is the point of the test.
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<p>Cycled</p>"))
        assertTrue(out.headings.isEmpty())
    }

    @Test
    fun `the raw style id still decides when styles xml is absent`() {
        val out = convert(document = documentOf(paragraph(styleId = "Heading1", text = "Plain")))
        assertTrue(out.xhtmlBody.contains("<h1 "))
        assertEquals(listOf(1), out.headings.map { it.level })
    }

    // ---- run properties: sub/sup ------------------------------------------

    @Test
    fun `subscript and superscript become semantic markup`() {
        val body = """
            |<w:p><w:r><w:rPr><w:vertAlign w:val="subscript"/></w:rPr><w:t>H</w:t></w:r>
            |<w:r><w:rPr><w:vertAlign w:val="superscript"/></w:rPr><w:t>2</w:t></w:r>
            |<w:r><w:rPr><w:vertAlign w:val="baseline"/></w:rPr><w:t>O</w:t></w:r></w:p>
        """.trimMargin()
        val out = convert(document = documentOf(body))
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<sub>H</sub>"))
        assertTrue(out.xhtmlBody.contains("<sup>2</sup>"))
        assertTrue(out.xhtmlBody.contains("<p><sub>H</sub><sup>2</sup>O</p>"))
    }

    // ---- page breaks → section breaks -------------------------------------

    @Test
    fun `a manual page break becomes a section break`() {
        val body = """
            |<w:p><w:r><w:t>Before</w:t></w:r>
            |<w:r><w:br w:type="page"/></w:r>
            |<w:r><w:t>After</w:t></w:r></w:p>
        """.trimMargin()
        val out = convert(document = documentOf(body))
        assertTrue(
            "body: ${out.xhtmlBody}",
            out.xhtmlBody.contains("<p>Before</p>\n<hr/>\n<p>After</p>"),
        )
    }

    @Test
    fun `page break before a paragraph opens the new section`() {
        val body = """
            |<w:p><w:r><w:t>First</w:t></w:r></w:p>
            |<w:p><w:pPr><w:pageBreakBefore/></w:pPr><w:r><w:t>Second</w:t></w:r></w:p>
        """.trimMargin()
        val out = convert(document = documentOf(body))
        assertTrue(
            "body: ${out.xhtmlBody}",
            out.xhtmlBody.contains("<p>First</p>\n<hr/>\n<p>Second</p>"),
        )
    }

    @Test
    fun `rendered page break hints do not split the text`() {
        val body = """
            |<w:p><w:r><w:t>One</w:t></w:r>
            |<w:r><w:lastRenderedPageBreak/><w:t> two</w:t></w:r></w:p>
        """.trimMargin()
        val out = convert(document = documentOf(body))
        // Word records where a *printer* broke the page; honouring it would
        // salt a reflowable book with hundreds of rules (D5 wants authored
        // breaks only).
        assertFalse(out.xhtmlBody.contains("<hr/>"))
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<p>One two</p>"))
    }

    // ---- footnotes → endnotes ---------------------------------------------

    @Test
    fun `footnotes become numbered endnotes at the end of the chapter`() {
        val body = """
            |<w:p><w:r><w:t>Claim</w:t></w:r><w:r><w:footnoteReference w:id="2"/></w:r></w:p>
            |<w:p><w:r><w:t>Again</w:t></w:r><w:r><w:footnoteReference w:id="3"/></w:r></w:p>
            |<w:p><w:r><w:t>Repeated</w:t></w:r><w:r><w:footnoteReference w:id="2"/></w:r></w:p>
        """.trimMargin()
        val out = convert(
            document = documentOf(body),
            footnotes = footnotesOf(footnote("2", "First note"), footnote("3", "Second note")),
        )
        val bodyText = out.xhtmlBody
        assertTrue("body: $bodyText", bodyText.contains("<sup><a id=\"fnref-1\" href=\"#fn-1\">1</a></sup>"))
        assertTrue(bodyText.contains("<sup><a id=\"fnref-2\" href=\"#fn-2\">2</a></sup>"))
        // The same footnote referenced twice keeps one number and one entry.
        assertEquals(2, Regex("<a id=\"fnref-").findAll(bodyText).count())
        assertTrue(bodyText.contains("<h2 id=\"endnotes\">Notes</h2>"))
        assertTrue(bodyText.contains("<p id=\"fn-1\"><sup>1.</sup> First note "))
        assertTrue(bodyText.contains("<p id=\"fn-2\"><sup>2.</sup> Second note "))
        assertTrue(bodyText.contains("href=\"#fnref-1\""))
    }

    @Test
    fun `footnote separators are never rendered`() {
        val body = """
            |<w:p><w:r><w:t>Claim</w:t></w:r><w:r><w:footnoteReference w:id="2"/></w:r></w:p>
        """.trimMargin()
        val out = convert(document = documentOf(body), footnotes = footnotesOf(footnote("2", "Only note")))
        assertFalse(out.xhtmlBody.contains("separator"))
        assertEquals(1, Regex("<p id=\"fn-").findAll(out.xhtmlBody).count())
    }

    @Test
    fun `a reference to a reserved separator note emits nothing`() {
        // A hostile or broken document can point a body reference at Word's
        // reserved entries (ids -1 and 0). They carry no author text, so the
        // reference must collapse rather than produce an empty endnote.
        val body = """
            |<w:p><w:r><w:t>Claim</w:t></w:r><w:r><w:footnoteReference w:id="-1"/></w:r></w:p>
        """.trimMargin()
        val out = convert(document = documentOf(body), footnotes = footnotesOf())
        assertFalse("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<sup><a"))
        assertFalse(out.xhtmlBody.contains("<h2 id=\"endnotes\">"))
        assertTrue("body: ${out.xhtmlBody}", out.xhtmlBody.contains("<p>Claim</p>"))
    }

    @Test
    fun `footnote text is escaped exactly once`() {
        val body = """
            |<w:p><w:r><w:t>Claim</w:t></w:r><w:r><w:footnoteReference w:id="2"/></w:r></w:p>
        """.trimMargin()
        val out = convert(
            document = documentOf(body),
            footnotes = footnotesOf(footnote("2", "A &amp; B &lt;C&gt;")),
        )
        assertTrue(
            "body: ${out.xhtmlBody}",
            out.xhtmlBody.contains("A &amp; B &lt;C&gt;"),
        )
        assertFalse(out.xhtmlBody.contains("A &amp;amp;"))
    }

    @Test
    fun `more footnotes than the budget fail typed instead of growing memory`() {
        // Word numbers real footnotes from 1 — ids -1 and 0 are reserved for
        // the separators, which are dropped before the budget is counted.
        val notes = Array(DocxConverter.MAX_FOOTNOTES + 1) { index ->
            footnote((index + 1).toString(), "note ${index + 1}")
        }
        try {
            convert(document = documentOf(paragraph()), footnotes = footnotesOf(*notes))
            throw AssertionError("expected the footnote budget to stop the pass")
        } catch (expected: DocxConverterException) {
            assertEquals(DocxConverter.CONTENT_LIMIT_MESSAGE, expected.message)
        }
    }

    @Test
    fun `more styles than the budget fail typed instead of growing memory`() {
        val styles = Array(DocxConverter.MAX_STYLES + 1) { index ->
            style(id = "S$index", name = "style $index")
        }
        try {
            convert(document = documentOf(paragraph()), styles = stylesOf(*styles))
            throw AssertionError("expected the style budget to stop the pass")
        } catch (expected: DocxConverterException) {
            assertEquals(DocxConverter.CONTENT_LIMIT_MESSAGE, expected.message)
        }
    }
}
