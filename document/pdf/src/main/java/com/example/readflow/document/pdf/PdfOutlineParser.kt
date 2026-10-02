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

    /**
     * Page number (0-based) + title for one outline entry.
     *
     * @param depth RP-077: nesting level inside the outline tree (0 = root).
     *   The walk is a depth-first pre-order traversal, so `depth` is what lets
     *   the caller rebuild the tree the book actually shipped.
     */
    data class OutlineEntry(
        val title: String,
        val pageIndex: Int,
        val depth: Int = 0,
    )

    /** Result of one parse: entries plus whether the trailer used an xref stream. */
    data class Result(val entries: List<OutlineEntry>, val trailerWasModern: Boolean)

    /**
     * Parses an outline from the raw PDF bytes. Best-effort by contract:
     * any structural surprise yields fewer entries, never a crash.
     *
     * @param bytes the raw PDF file bytes.
     * @param pageCount used to validate destination pages into range.
     * @param maxObjects RP-076: objects the single pass may register before it
     * stops — a crafted file with millions of `obj`/`endobj` pairs must not be
     * allowed to fill the heap with bookkeeping.
     * @param maxBytes RP-076: input refused *before* decoding. Decoding turns
     * every byte into a UTF-16 char, so the pass costs ~2x the file size up
     * front; this is the second line of defence behind the caller's read cap.
     */
    fun parse(
        bytes: ByteArray,
        pageCount: Int,
        maxObjects: Int = MAX_PARSE_OBJECTS,
        maxBytes: Int = MAX_PARSE_BYTES,
    ): Result {
        if (bytes.size > maxBytes) return Result(emptyList(), false)
        val latin = decodeLatin(bytes)
        val modernTrailer = latin.contains("/Type/XRef") || latin.contains("/Type /XRef")

        // ---- 1. one pass over all objects: bodies + page order ---------------
        // Retains each object's *range* rather than its text: keeping every
        // body duplicated the whole file on top of `latin` (RP-076). Body text
        // is materialised transiently for page/catalog detection and sliced
        // again on demand while walking the outline chain.
        val bodies = HashMap<Int, IntRange>()
        val pageOrder = HashMap<Int, Int>()
        var pageIndex = 0
        var objects = 0
        var catalogSeen = false
        var outlinesRef: String? = null
        val matches = OBJECT_PATTERN.findAll(latin).iterator()
        while (matches.hasNext() && objects < maxObjects) {
            val match = matches.next()
            objects++
            val num = match.groupValues[OBJECT_GROUP_NUM].toIntOrNull() ?: continue
            val body = match.groupValues[OBJECT_GROUP_BODY]
            match.groups[OBJECT_GROUP_BODY]?.range?.let { bodies[num] = it }
            if (body.contains("/Page") && !body.contains("/Pages")) {
                pageOrder[num] = pageIndex++
            }
            // RP-076: /Outlines is defined on the catalog and nowhere else, so
            // the search is scoped to the first catalog object — a stray
            // "/Outlines N 0 R" anywhere in the byte stream (metadata, a stream
            // comment, a binary run) used to send the walk off into a random
            // object.
            if (!catalogSeen && CATALOG_PATTERN.containsMatchIn(body)) {
                catalogSeen = true
                outlinesRef = findRef(body, "/Outlines")
            }
        }

        // ---- 2. the catalog's /Outlines object and its /First ----------------
        val outlineObj = outlinesRef?.let { refObjNum(it) }
            ?: return Result(emptyList(), modernTrailer)
        val outlinesBody = bodyText(latin, bodies[outlineObj])
            ?: return Result(emptyList(), modernTrailer)
        val firstRef = findRef(outlinesBody, "/First") ?: return Result(emptyList(), modernTrailer)

        // ---- 4. walk the outline tree depth-first, in document order ----------
        // RP-077: only the /First → /Next chain was ever read, which flattened
        // every nested book into one list of siblings and lost the outline the
        // author wrote. The walk now descends into /First (the child) before
        // /Next (the sibling) and records each entry's depth, which is all the
        // caller needs to rebuild the tree.
        val entries = mutableListOf<OutlineEntry>()
        // Sibling is pushed before child so the child pops first (LIFO = pre-order).
        val pending = ArrayDeque<Pair<String, Int>>()
        pending.addLast(firstRef to 0)
        var visited = 0
        while (pending.isNotEmpty() && visited < MAX_OUTLINE_ITEMS) {
            val (ref, depth) = pending.removeLast()
            visited++
            val range = bodies[refObjNum(ref)] ?: continue
            val itemBody = bodyText(latin, range) ?: continue
            val title = parseTitle(itemBody)
            val destPage = parseDestPage(itemBody, pageOrder, pageCount)
            if (title != null && destPage != null) {
                entries += OutlineEntry(title, destPage, depth)
            }
            findRef(itemBody, "/Next")?.let { pending.addLast(it to depth) }
            findRef(itemBody, "/First")?.let { pending.addLast(it to (depth + 1)) }
        }
        return Result(entries, modernTrailer)
    }

    /** Object body text from [latin] for [range]; null when the object is unknown. */
    private fun bodyText(latin: String, range: IntRange?): String? =
        if (range == null || range.first !in 0..latin.length || range.last >= latin.length) null
        else latin.substring(range)

    // ---- internals -----------------------------------------------------------

    private const val OBJECT_GROUP_NUM = 1
    private const val OBJECT_GROUP_BODY = 2

    private val OBJECT_PATTERN = Regex("(\\d+)\\s+\\d+\\s+obj([\\s\\S]*?)endobj")

    /** `/A << … /D [12 0 R …] … >>` action destination (issue #9 form). */
    private val ACTION_DEST_PATTERN =
        Regex("/A\\s*<<[\\s\\S]{0,$MAX_ACTION_BODY_CHARS}?/D\\s*\\[?\\s*(\\d+\\s+\\d+\\s+R)")

    /**
     * `/Type /Catalog` with any spacing — the only object the spec allows to
     * name `/Outlines` (RP-076).
     */
    private val CATALOG_PATTERN = Regex("/Type\\s*/Catalog")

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

    /** "12 0 R" → 12; null when the reference is not a plain object number. */
    private fun refObjNum(ref: String): Int? = ref.trim().split(WHITESPACE_RUN).first().toIntOrNull()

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
    private fun parseDestPage(body: String, pageOrder: Map<Int, Int>, pageCount: Int): Int? {
        val destRef = Regex("/Dest\\s*\\[?\\s*(\\d+\\s+\\d+\\s+R)").find(body)?.groupValues?.get(1)
            ?: ACTION_DEST_PATTERN.find(body)?.groupValues?.get(1)
            ?: return null
        val pageObjNum = refObjNum(destRef) ?: return null
        return pageOrder[pageObjNum]?.takeIf { it < pageCount }
    }

    // ---- named caps (rule 13) -------------------------------------------------

    /** A pathological outline must not stall the pass (10 000-entry books). */
    const val MAX_OUTLINE_ITEMS = 10_000

    /**
     * Objects the single pass may register before it stops (RP-076). Bookkeeping
     * per object is small but unbounded without a cap, so a crafted file built
     * from millions of `obj`/`endobj` pairs would otherwise fill the heap before
     * any outline was found.
     */
    const val MAX_PARSE_OBJECTS = 200_000

    /**
     * Input refused before decoding (RP-076). `decodeLatin` turns every byte
     * into a UTF-16 char, so one pass costs roughly twice the file size up
     * front; this is the second line of defence behind the caller's
     * `OUTLINE_READ_MAX_BYTES` read cap.
     */
    const val MAX_PARSE_BYTES = OUTLINE_READ_MAX_BYTES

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
