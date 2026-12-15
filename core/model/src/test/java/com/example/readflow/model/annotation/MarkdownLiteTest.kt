package com.example.readflow.model.annotation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F14.4/F14.8: the constrained Markdown-lite subset parses to plain text. */
class MarkdownLiteTest {

    @Test
    fun `headings lose their marker`() {
        assertEquals("Title", MarkdownLite.toPlainText("# Title"))
        assertEquals("Deep", MarkdownLite.toPlainText("###### Deep"))
    }

    @Test
    fun `bold and italic markers are removed`() {
        assertEquals("bold", MarkdownLite.toPlainText("**bold**"))
        assertEquals("bold", MarkdownLite.toPlainText("__bold__"))
        assertEquals("italic", MarkdownLite.toPlainText("*italic*"))
        assertEquals("italic", MarkdownLite.toPlainText("_italic_"))
    }

    @Test
    fun `underscores inside a word stay literal`() {
        assertEquals("snake_case_name", MarkdownLite.toPlainText("snake_case_name"))
    }

    @Test
    fun `inline code keeps its content verbatim`() {
        assertEquals("a code sample", MarkdownLite.toPlainText("a `code` sample"))
        assertEquals("**not bold**", MarkdownLite.toPlainText("`**not bold**`"))
    }

    @Test
    fun `fenced code blocks are copied verbatim`() {
        val source = """
            ```kotlin
            val **x** = 1
            ```
        """.trimIndent()

        assertEquals("val **x** = 1", MarkdownLite.toPlainText(source))
    }

    @Test
    fun `indented code blocks are copied verbatim`() {
        val source = "text\n    val **x** = 1"

        assertEquals("text\nval **x** = 1", MarkdownLite.toPlainText(source))
    }

    @Test
    fun `lists lose their marker but keep their order`() {
        val source = "- first\n- second\n1. third\n2. fourth"

        assertEquals("first\nsecond\nthird\nfourth", MarkdownLite.toPlainText(source))
    }

    @Test
    fun `block quotes lose the quote marker`() {
        assertEquals("quoted", MarkdownLite.toPlainText("> quoted"))
    }

    @Test
    fun `links become label and url`() {
        assertEquals("ReadFlow (https://example.test)", MarkdownLite.toPlainText("[ReadFlow](https://example.test)"))
    }

    @Test
    fun `escaped markers are literal`() {
        assertEquals("*not italic*", MarkdownLite.toPlainText("\\*not italic\\*"))
    }

    @Test
    fun `unknown syntax is kept verbatim and reported`() {
        val parsed = MarkdownLite.parse("![alt](image.png)")

        assertEquals("![alt](image.png)", parsed.plainText)
        assertTrue("image syntax reported as unsupported", parsed.containsUnsupportedSyntax)
    }

    @Test
    fun `html tags are kept verbatim and reported`() {
        val parsed = MarkdownLite.parse("<script>alert(1)</script>")

        assertTrue("html reported as unsupported", parsed.containsUnsupportedSyntax)
        assertTrue("html kept verbatim", parsed.plainText.contains("<script>"))
    }

    @Test
    fun `entities are kept verbatim and reported`() {
        // "a & b" — written with an escape so the source stays readable.
        val parsed = MarkdownLite.parse("a \u0026amp; b")

        assertEquals("a \u0026amp; b", parsed.plainText)
        assertTrue("entity reported as unsupported", parsed.containsUnsupportedSyntax)
    }

    @Test
    fun `horizontal rules are reported as unsupported`() {
        val parsed = MarkdownLite.parse("---")

        assertTrue(parsed.containsUnsupportedSyntax)
    }

    @Test
    fun `supported syntax is not reported as unsupported`() {
        val parsed = MarkdownLite.parse("# Title\n**bold** and *italic* and `code`")

        assertFalse(parsed.containsUnsupportedSyntax)
    }

    @Test
    fun `the parser is idempotent on its own output`() {
        val source = "# Title\n- **bold** item\n> quote `x`\n[link](https://example.test)"
        val once = MarkdownLite.toPlainText(source)
        val twice = MarkdownLite.toPlainText(once)

        assertEquals(once, twice)
    }

    @Test
    fun `plain text without markers is unchanged`() {
        val source = "just a sentence"

        val parsed = MarkdownLite.parse(source)

        assertEquals(source, parsed.plainText)
        assertFalse(parsed.containsUnsupportedSyntax)
    }

    @Test
    fun `unterminated markers stay literal`() {
        assertEquals("**open", MarkdownLite.toPlainText("**open"))
        assertEquals("[label](", MarkdownLite.toPlainText("[label]("))
    }
}
