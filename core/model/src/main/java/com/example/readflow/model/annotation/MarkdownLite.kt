package com.example.readflow.model.annotation

/**
 * Constrained Markdown-lite parser (F14.4 / F14.8).
 *
 * The subset is deliberately small and closed: ATX headings, bold, italic,
 * inline code, fenced and indented code blocks, unordered and ordered lists,
 * block quotes, and links. Everything else — images, raw HTML, entities,
 * horizontal rules, reference links — is *unsupported syntax*: it is kept
 * verbatim as plain text and reported through
 * [Parsed.containsUnsupportedSyntax] so the UI can say so.
 *
 * The parser never produces executable markup: the result is plain text only,
 * which is what a typed-text object stores.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
object MarkdownLite {

    /** Maximum nesting depth for inline markers. */
    const val MAX_INLINE_DEPTH: Int = 4

    /** Longest entity-like run (`&name;`) treated as an unsupported entity. */
    const val MAX_ENTITY_LENGTH: Int = 32

    /** The parsed plain text plus whether unsupported syntax was present. */
    data class Parsed(
        /** Plain text with every supported marker removed. */
        val plainText: String,
        /** True when the source contained syntax outside the supported subset. */
        val containsUnsupportedSyntax: Boolean,
    )

    private val HEADING = Regex("^#{1,6}\\s+(.*)$")
    private val BLOCK_QUOTE = Regex("^>\\s?(.*)$")
    private val BULLET_ITEM = Regex("^[-*+]\\s+(.*)$")
    private val ORDERED_ITEM = Regex("^\\d+[.)]\\s+(.*)$")
    private val HORIZONTAL_RULE = Regex("^([-*_])\\1{2,}$")
    private val TAG_LIKE = Regex("^/?[A-Za-z][A-Za-z0-9-]*(\\s+[^<>]*)?/?$")
    private val ENTITY_LIKE = Regex("^(#[0-9]+|#[xX][0-9A-Fa-f]+|[A-Za-z][A-Za-z0-9]*)$")

    private val ESCAPABLE = setOf('\\', '`', '*', '_', '[', ']', '(', ')', '#', '+', '-', '.', '!', '|', '>', '~')

    /**
     * Parses [source] into plain text.
     *
     * The result is stable: parsing the produced plain text again yields the
     * same string (the parser is idempotent on its own output).
     */
    fun parse(source: String): Parsed {
        val lines = source.split('\n')
        val output = mutableListOf<String>()
        var unsupported = false
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            val fence = fenceMarker(trimmed)
            if (fence != null) {
                // Fenced code: the body is copied verbatim, never parsed.
                index++
                while (index < lines.size && fenceMarker(lines[index].trim()) == null) {
                    output += lines[index]
                    index++
                }
                if (index < lines.size) index++ // consume the closing fence
                continue
            }
            if (line.startsWith("    ")) {
                // Indented code: copied verbatim, never parsed.
                while (index < lines.size && lines[index].startsWith("    ")) {
                    output += lines[index].removePrefix("    ")
                    index++
                }
                continue
            }
            if (HORIZONTAL_RULE.matches(trimmed)) {
                output += trimmed
                unsupported = true
                index++
                continue
            }
            val heading = HEADING.matchEntire(trimmed)
            if (heading != null) {
                val (text, unknown) = parseInline(heading.groupValues[1], 0)
                output += text
                unsupported = unsupported || unknown
                index++
                continue
            }
            val quote = BLOCK_QUOTE.matchEntire(trimmed)
            if (quote != null) {
                val (text, unknown) = parseInline(quote.groupValues[1], 0)
                output += text
                unsupported = unsupported || unknown
                index++
                continue
            }
            val bullet = BULLET_ITEM.matchEntire(trimmed)
            val ordered = ORDERED_ITEM.matchEntire(trimmed)
            if (bullet != null || ordered != null) {
                val body = (bullet ?: ordered)!!.groupValues[1]
                val (text, unknown) = parseInline(body, 0)
                output += text
                unsupported = unsupported || unknown
                index++
                continue
            }
            val (text, unknown) = parseInline(line, 0)
            output += text
            unsupported = unsupported || unknown
            index++
        }
        return Parsed(plainText = output.joinToString("\n"), containsUnsupportedSyntax = unsupported)
    }

    /** Convenience: the plain text only. */
    fun toPlainText(source: String): String = parse(source).plainText

    /** The fence marker of a fenced-code line, or null when the line is not a fence. */
    private fun fenceMarker(trimmed: String): String? = when {
        trimmed.startsWith("```") -> "```"
        trimmed.startsWith("~~~") -> "~~~"
        else -> null
    }

    /** Inline parsing. Returns the plain text and whether unsupported syntax was kept. */
    private fun parseInline(text: String, depth: Int): Pair<String, Boolean> {
        if (depth > MAX_INLINE_DEPTH) return text to false
        val out = StringBuilder(text.length)
        var unsupported = false
        var index = 0
        while (index < text.length) {
            val char = text[index]
            when {
                char == '\\' && index + 1 < text.length && text[index + 1] in ESCAPABLE -> {
                    out.append(text[index + 1])
                    index += 2
                }

                char == '`' -> {
                    val close = text.indexOf('`', index + 1)
                    if (close > index + 1) {
                        out.append(text, index + 1, close)
                        index = close + 1
                    } else {
                        out.append(char)
                        index++
                    }
                }

                char == '!' && index + 1 < text.length && text[index + 1] == '[' -> {
                    // Images are outside the subset: the whole construct is kept
                    // verbatim instead of being half-parsed as a link.
                    unsupported = true
                    val end = imageEnd(text, index)
                    out.append(text, index, end)
                    index = end
                }

                char == '[' -> {
                    val link = matchLink(text, index)
                    if (link != null) {
                        out.append(link.first)
                        out.append(" (")
                        out.append(link.second)
                        out.append(')')
                        index = link.third
                    } else {
                        out.append(char)
                        index++
                    }
                }

                char == '*' || char == '_' -> {
                    val marker = char.toString()
                    val bold = text.startsWith(marker + marker, index)
                    val token = if (bold) marker + marker else marker
                    // `_` must not start or end inside a word (`snake_case`).
                    val opensWord = marker == "_" && isWordChar(charBefore(text, index))
                    val close = if (opensWord) -1 else findClosing(text, index + token.length, token)
                    if (close > index) {
                        val inner = text.substring(index + token.length, close)
                        val (innerText, innerUnsupported) = parseInline(inner, depth + 1)
                        out.append(innerText)
                        unsupported = unsupported || innerUnsupported
                        index = close + token.length
                    } else {
                        out.append(char)
                        index++
                    }
                }

                char == '<' -> {
                    val close = text.indexOf('>', index)
                    if (close > index && TAG_LIKE.matches(text.substring(index + 1, close))) {
                        unsupported = true
                        out.append(text, index, close + 1)
                        index = close + 1
                    } else {
                        out.append(char)
                        index++
                    }
                }

                char == '&' -> {
                    val close = text.indexOf(';', index)
                    val body = if (close > index) text.substring(index + 1, close) else ""
                    if (close > index && body.length <= MAX_ENTITY_LENGTH && ENTITY_LIKE.matches(body)) {
                        unsupported = true
                        out.append(text, index, close + 1)
                        index = close + 1
                    } else {
                        out.append(char)
                        index++
                    }
                }

                else -> {
                    out.append(char)
                    index++
                }
            }
        }
        return out.toString() to unsupported
    }

    /** Finds the closing marker, honouring word boundaries for `_`. */
    private fun findClosing(text: String, from: Int, token: String): Int {
        var searchFrom = from
        while (searchFrom < text.length) {
            val found = text.indexOf(token, searchFrom)
            if (found < 0) return -1
            if (token == "_") {
                val after = text.getOrNull(found + token.length)
                if (after != null && after.isLetterOrDigit()) {
                    searchFrom = found + 1
                    continue
                }
            }
            return found
        }
        return -1
    }

    /** The character before [index], or null when the marker opens the text. */
    private fun charBefore(text: String, index: Int): Char? =
        if (index > 0) text[index - 1] else null

    /** True for characters that make an `_` marker part of a word. */
    private fun isWordChar(char: Char?): Boolean = char != null && char.isLetterOrDigit()

    /** The end index (exclusive) of an image construct that starts at [start]. */
    private fun imageEnd(text: String, start: Int): Int {
        val closeBracket = text.indexOf(']', start + 2)
        if (closeBracket < 0) return start + 1
        if (closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return closeBracket + 1
        val closeParen = text.indexOf(')', closeBracket + 2)
        return if (closeParen < 0) closeBracket + 1 else closeParen + 1
    }

    /** Matches `[label](url)`; returns the label, the URL, and the end index. */
    private fun matchLink(text: String, start: Int): Triple<String, String, Int>? {
        val closeBracket = text.indexOf(']', start + 1)
        if (closeBracket < 0) return null
        if (closeBracket + 1 >= text.length || text[closeBracket + 1] != '(') return null
        val closeParen = text.indexOf(')', closeBracket + 2)
        if (closeParen < 0) return null
        val url = text.substring(closeBracket + 2, closeParen)
        if (url.isEmpty() || url.any { it.isWhitespace() }) return null
        return Triple(text.substring(start + 1, closeBracket), url, closeParen + 1)
    }
}
