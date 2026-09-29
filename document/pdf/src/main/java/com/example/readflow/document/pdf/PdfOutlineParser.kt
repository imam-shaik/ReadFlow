package com.example.readflow.document.pdf

/**
 * Issue #6: minimal, strictly-guarded PDF outline (bookmark) parser.
 *
 * The platform `PdfRenderer` exposes no outline API and androidx.pdf pdf-core
 * 1.0.0-beta01 has none either, so `toc` was permanently empty and PDF readers
 * always saw "no table of contents". This parser recovers the common case:
 * **plainly-stored** outlines (`/Type /Catalog → /Outlines → /First /Next`
 * chains, `/Dest [pageRef …]` arrays). Anything else — object streams, cross-
 * reference streams, encrypted or unusual encodings — returns empty and the
 * UI keeps its honest empty state (N7: no fabricated entries).
 *
 * Pure Kotlin + regex so it is unit-testable (AGENTS rule 7); the only Android
 * dependency is the file it reads, injected as a byte provider by the session.
 */
internal object PdfOutlineParser {

    /** Page number (0-based) + title for one outline entry. */
    data class OutlineEntry(val title: String, val pageIndex: Int)

    /** Result of one parse: entries plus whether the trailer used an xref stream. */
    data class Result(val entries: List<OutlineEntry>, val trailerWasModern: Boolean)

    /**
     * Parses an outline from the raw PDF bytes. Best-effort by contract:
     * any structural surprise yields fewer entries, never a crash.
     *
     * @param bytes the raw PDF file bytes.
     * @param pageCount used to validate destination pages into range.
     */
    fun parse(bytes: ByteArray, pageCount: Int): Result {
        val latin = decodeLatin(bytes)
        val modernTrailer = latin.contains("/Type/XRef") || latin.contains("/Type /XRef")

        // ---- 1. one pass over all objects: bodies + page order ---------------
        // Body per object number; the 0-based order of /Page objects is the page
        // index the platform renderer uses (document order).
        val bodies = HashMap<String, String>()
        val pageOrder = HashMap<String, Int>()
        var pageIndex = 0
        OBJECT_PATTERN.findAll(latin).forEach { match ->
            val num = match.groupValues[OBJECT_GROUP_NUM]
            val body = match.groupValues[OBJECT_GROUP_BODY]
            bodies[num] = body
            if (body.contains("/Page") && !body.contains("/Pages")) {
                pageOrder[num] = pageIndex++
            }
        }

        // ---- 2. locate the catalog's /Outlines object and its /First ----------
        val outlinesRef = findRef(latin, "/Outlines") ?: return Result(emptyList(), modernTrailer)
        val outlinesBody = bodies[refObjNum(outlinesRef)]
            ?: return Result(emptyList(), modernTrailer)
        val firstRef = findRef(outlinesBody, "/First") ?: return Result(emptyList(), modernTrailer)

        // ---- 4. walk the /First → /Next chain --------------------------------
        val entries = mutableListOf<OutlineEntry>()
        var visited = 0
        var cursorRef: String? = firstRef
        while (cursorRef != null && visited < MAX_OUTLINE_ITEMS) {
            visited++
            val body = bodies[refObjNum(cursorRef)] ?: break
            val title = parseTitle(body)
            val destPage = parseDestPage(body, pageOrder, pageCount)
            if (title != null && destPage != null) {
                entries += OutlineEntry(title, destPage)
            }
            cursorRef = findRef(body, "/Next")
        }
        return Result(entries, modernTrailer)
    }

    // ---- internals -----------------------------------------------------------

    private const val OBJECT_GROUP_NUM = 1
    private const val OBJECT_GROUP_BODY = 2

    private val OBJECT_PATTERN = Regex("(\\d+)\\s+\\d+\\s+obj([\\s\\S]*?)endobj")

    /** `/A << … /D [12 0 R …] … >>` action destination (issue #9 form). */
    private val ACTION_DEST_PATTERN =
        Regex("/A\\s*<<[\\s\\S]{0,$MAX_ACTION_BODY_CHARS}?/D\\s*\\[?\\s*(\\d+\\s+\\d+\\s+R)")

    /**
     * ISO 8859-1 maps every byte to a code point, so offsets stay consistent
     * with the raw bytes regardless of the file's binary sections.
     */
    private fun decodeLatin(bytes: ByteArray): String = buildString(bytes.size) {
        bytes.forEach { append((it.toInt() and 0xFF).toChar()) }
    }

    /** `/Key 12 0 R` reference following [key], normalised to "12 0 R". */
    private fun findRef(text: String, key: String): String? {
        val escaped = Regex.escape(key)
        val match = Regex("$escaped\\s+(\\d+\\s+\\d+\\s+R)").find(text) ?: return null
        return match.groupValues[1].replace(WHITESPACE_RUN, " ").trim()
    }

    /** "12 0 R" → "12". */
    private fun refObjNum(ref: String): String = ref.trim().split(WHITESPACE_RUN).first()

    /**
     * /Title (…) — literal string with PDF escapes decoded. The pattern consumes
     * escape pairs (`\\.`) so a title containing `\\)` or `\\(` does not truncate
     * at the first closing paren (regression: "Escaped \\ (title)" cut short).
     * Hex strings and UTF-16 payloads are skipped (honest gap, N7).
     */
    private fun parseTitle(body: String): String? {
        val match = Regex("/Title\\s*\\(((?:\\\\.|[^)]){1,$MAX_TITLE_CHARS})\\)").find(body) ?: return null
        val raw = decodePdfString(match.groupValues[1])
        if (raw.isEmpty()) return null
        // A UTF-16BE payload starts with the 0xFE 0xFF BOM — not a plain title.
        if (raw[0].code == UTF16BE_BOM_FIRST) return null
        return raw.trim().takeIf { it.isNotEmpty() }
    }

    /** PDF literal-string escapes: \\( \\) \\\\ \\r \\n \\t \\b \\f and \\ddd octal. */
    private fun decodePdfString(raw: String): String {
        if (!raw.contains('\\')) return raw
        return buildString(raw.length) {
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                if (c != '\\' || i == raw.lastIndex) {
                    append(c)
                    i++
                    continue
                }
                when (val next = raw[i + 1]) {
                    'n' -> append('\n')
                    'r' -> append('\r')
                    't' -> append('\t')
                    'b' -> append('\b')
                    'f' -> append('\u000C')
                    '(', ')' -> append(next)
                    else -> {
                        // Octal escape \\ddd (1–3 digits), else a stray backslash.
                        val digits = raw.drop(i + 1).takeWhile { it in '0'..'7' }.take(OCTAL_MAX_DIGITS)
                        if (digits.isNotEmpty()) {
                            append(digits.toInt(OCTAL_RADIX).toChar())
                            i += digits.length
                        } else {
                            append(next)
                        }
                    }
                }
                i += 2
            }
        }
    }

    /**
     * Page index from the entry's destination, in either form real outlines use:
     * - `/Dest [12 0 R /XYZ …]` (bare array) or `/Dest 12 0 R`, or
     * - `/A << /S /GoTo /D [12 0 R …] >>` (action dictionary) — the form most
     *   writers (and most books) emit; it previously fell through and made every
     *   such book report "no table of contents" (issue #9).
     * The reference must be a page object, validated via [pageOrder].
     */
    private fun parseDestPage(body: String, pageOrder: Map<String, Int>, pageCount: Int): Int? {
        val destRef = Regex("/Dest\\s*\\[?\\s*(\\d+\\s+\\d+\\s+R)").find(body)?.groupValues?.get(1)
            ?: ACTION_DEST_PATTERN.find(body)?.groupValues?.get(1)
            ?: return null
        val pageObjNum = refObjNum(destRef)
        return pageOrder[pageObjNum]?.takeIf { it < pageCount }
    }

    // ---- named caps (rule 13) -------------------------------------------------

    /** A pathological outline must not stall the pass (10 000-entry books). */
    const val MAX_OUTLINE_ITEMS = 10_000

    /** Titles longer than this are treated as corrupt rather than trusted. */
    const val MAX_TITLE_CHARS = 500

    /** Bounded look-behind window when locating the /D inside an action dict. */
    const val MAX_ACTION_BODY_CHARS = 400

    /** Longest octal escape accepted (PDF spec: exactly three digits max). */
    const val OCTAL_MAX_DIGITS = 3

    /** Radix of PDF octal string escapes. */
    const val OCTAL_RADIX = 8

    /** First byte of the UTF-16BE byte-order mark — marks non-plain titles. */
    const val UTF16BE_BOM_FIRST = 0xFE

    private val WHITESPACE_RUN = Regex("\\s+")
}
