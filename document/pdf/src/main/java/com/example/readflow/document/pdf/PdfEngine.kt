package com.example.readflow.document.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresExtension
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.HighlightStyle
import com.example.readflow.document.InkRenderer
import com.example.readflow.document.PdfTextHit
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.InkStroke
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.RenderBudget
import com.example.readflow.model.SpeedTiming
import java.io.File
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * PDF engine (spec §4.3 / §5.4, N6, WS-7): platform PdfRenderer-backed session.
 *
 * WS-7.3: every renderer call is serialised by the session mutex on a background
 * dispatcher — `PdfRenderer` is not thread-safe and only one page may be open
 * at a time; the previous Main-thread render was a jank violation (§7.4).
 *
 * Issue #3 (root cause of "highlights never appear" on many devices): the text
 * APIs live on `PdfRenderer.Page` only from API 35, but the SAME surface ships
 * for API 31–34 on the separate `PdfRendererPreV` class (SDK extension 13).
 * The factory opens whichever renderer the device supports, so word selection,
 * search rects and highlight anchoring work on API 31+ instead of only API 35+;
 * genuinely scanned pages still degrade honestly (edgecase §111).
 *
 * WS-7.2: passwords use the API 35+ `LoadParams` path (typed error below that).
 *
 * Pages are not cached as bitmaps here: the reader composable owns a small
 * in-memory window (WS-7.3 UI cache); this session streams renders so memory
 * stays bounded for 500-page books.
 */
class PdfEngineFactory(private val context: Context) : DocumentEngineFactory {
    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(book.storedPath)
                if (!file.exists()) throw AppError.NotFound()
                // Issue #3: the backport renderer needs its own descriptor — the
                // two renderer classes do not share file state, so the factory
                // opens one descriptor per renderer it may create.
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                // RP-100: kept so a failure *after* the renderer exists can close
                // it too — the session constructor, a rejected page count or an
                // outline parse can all throw with the native document live.
                var created: Any? = null
                try {
                    val renderer = openRenderer(pfd, password)
                    created = renderer
                    // RP-073: reject a zero-page renderer here, before the
                    // session's `coerceIn(0, pageCount - 1)` can hit an empty
                    // range and crash on a malformed/empty PDF.
                    requirePages(pageCountOf(renderer))
                    // Issue #6/#9: outline parsed once, off the main thread, while
                    // the factory still runs on IO; the session hands it out as-is.
                    val toc = readOutlineToc(file, renderer)
                    PdfSession(book.id, renderer, toc, pfd)
                } catch (e: Throwable) {
                    // RP-100/RP-101: one owner on every failed path — the renderer
                    // first (it may itself hold the descriptor), the descriptor
                    // second, and neither skipped because the other threw.
                    releaseAll({ closeRenderer(created) }, { pfd.close() })
                    throw e
                }
            }.recoverCatching { e ->
                when (e) {
                    is AppError -> throw e
                    is CancellationException -> throw e
                    // RP-067: the platform reports "needs a password" and "wrong
                    // password" as SecurityException (both renderer constructors
                    // document it). It used to fall through to AppError.Io and tell
                    // the user the file was unreadable instead of asking for the
                    // password — so password retry was unreachable.
                    is SecurityException -> throw passwordErrorFor(
                        password,
                        PdfCapabilities.passwordCapable(),
                        context.getString(R.string.pdf_password_unsupported),
                    )
                    else -> throw AppError.Io(cause = e)
                }
            }
        }


    /**
     * Opens the renderer this device supports, in priority order:
     * 1. Platform `PdfRenderer` with text APIs (API 35+) — the maintained surface.
     * 2. Extension-13 backport `PdfRendererPreV` (API 31–34 + ext 13) — supplies
     *    the text APIs issue #3 needs on those devices **and** the `LoadParams`
     *    password constructor (RP-067), so a protected file opens there exactly
     *    as it does on API 35+.
     * 3. Plain `PdfRenderer` (API 28–30, or 31–34 without the extension) —
     *    renders fine everywhere from API 28; only text and password loading
     *    degrade, and the latter fails typed at the factory boundary.
     *
     * Ownership (RP-101): this method never closes [pfd]. On success the
     * session owns both handles and closes them in [PdfSession.close]; on any
     * failure the factory's catch releases both through [releaseAll] —
     * including a renderer it opened and then could not hand over (RP-100),
     * which used to leak one native document per failed open.
     */
    private fun openRenderer(pfd: ParcelFileDescriptor, password: String?): Any =
        when {
            PdfCapabilities.textOnPlatformRenderer() -> {
                if (password != null) {
                    // Platform branch implies API 35+, where password loading exists.
                    PdfCapabilities.openRenderer(pfd, password)
                } else {
                    PdfRenderer(pfd)
                }
            }
            PdfCapabilities.textOnPreVRenderer() -> {
                if (password != null) {
                    openPreVRenderer(pfd, password)
                } else {
                    openPreVRenderer(pfd)
                }
            }
            // API 28–30 (and 31–34 without the extension): PdfRenderer renders
            // fine everywhere from API 28 — only the TEXT APIs need more. Before
            // this fallback a missing extension threw for every PDF, even pure
            // rendering (lint-flagged regression).
            else -> PdfRenderer(pfd)
        }

    /** Extension-13 backport constructor for API 31–34 devices (probe-gated call sites). */
    @RequiresExtension(
        extension = Build.VERSION_CODES.S,
        version = PdfCapabilities.TEXT_EXTENSION_VERSION,
    )
    private fun openPreVRenderer(pfd: ParcelFileDescriptor): PdfRendererPreV =
        PdfRendererPreV(pfd)

    /**
     * RP-067: the backport's password constructor — official docs mark it
     * "Added in API level 35 Also in S Extensions 13", so devices already
     * gated by [PdfCapabilities.textOnPreVRenderer] honour it.
     */
    @RequiresExtension(
        extension = Build.VERSION_CODES.S,
        version = PdfCapabilities.TEXT_EXTENSION_VERSION,
    )
    private fun openPreVRenderer(pfd: ParcelFileDescriptor, password: String): PdfRendererPreV {
        val params = android.graphics.pdf.LoadParams.Builder()
            .setPassword(password)
            .build()
        return PdfRendererPreV(pfd, params)
    }

    /**
     * Issue #9 (TOC always "empty"): two outline sources, tried in order, each
     * guarded **independently** so a failure of the raw scan still leaves the
     * goto-link fallback reachable (the previous single `runCatching` swallowed
     * the fallback whenever the first source threw).
     *
     * 1. The raw-bytes [PdfOutlineParser] scan, reading through a descriptor the
     *    scan opens itself — no reflection into the renderer's private fields
     *    (RP-066: `mFd` does not exist on the shipping classes). It decodes BOTH
     *    destination forms real outlines use — the bare `/Dest [pageRef …]`
     *    array AND the `/A << /S /GoTo /D … >>` action — which is why ordinary
     *    books used to show "This book has no table of contents".
     * 2. `PdfPageGotoLinkContent` from the platform text APIs (API 35+) when the
     *    raw scan finds nothing — real destinations recovered from goto links,
     *    labelled by target page, never fabricated titles (N7).
     *
     * Any surprise degrades to an empty TOC and the honest empty state (N7).
     */
    private fun readOutlineToc(file: File, renderer: Any): List<TocItem> = resolveOutlineToc(
        rawScan = { rawScanToc(file, renderer) },
        gotoLink = {
            if (renderer is PdfRenderer && PdfCapabilities.textOnPlatformRenderer()) {
                gotoLinkToc(renderer)
            } else {
                emptyList()
            }
        },
    )

    /** Outline entries from the raw-bytes parser (plain + action destinations). */
    private fun rawScanToc(file: File, renderer: Any): List<TocItem> {
        val pageCount = pageCountOf(renderer)
        if (pageCount <= 0) return emptyList()
        val bytes = readOutlineBytes(file) ?: return emptyList()
        return outlineTocFromBytes(bytes, pageCount)
    }

    /**
     * Outline entries from the platform's goto-link content (API 35+). The link
     * content carries no title text, so entries are labelled by their target
     * page — real destinations, honest labels (N7).
     */
    @ChecksSdkIntAtLeast(api = PdfCapabilities.TEXT_PLATFORM_MIN_SDK)
    private fun gotoLinkToc(renderer: PdfRenderer): List<TocItem> {
        // Guard in-body (the call-site check is invisible to lint here); a literal
        // comparison so constant propagation can prove the @RequiresApi(35)
        // adapter call below.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return emptyList()
        val pageCount = renderer.pageCount
        // RP-075: bounded prefix window, not one openPage per page of the book.
        val targets = scanGotoTargets(pageCount, GOTO_TOC_SCAN_MAX_PAGES) { pageIndex ->
            renderer.openPage(pageIndex).use { page ->
                PdfCapabilities.platformPage(page).gotoLinks().map { it.pageNumber }
            }
        }
        return targets.map { target ->
            TocItem(
                title = context.getString(R.string.pdf_page_label, target + 1),
                location = ReadingLocation.Pdf(page = target),
            )
        }
    }
}

/**
 * Outline parsing reads at most this many bytes (rule 13; 16 MB cap) — a 500 MB
 * "PDF" must never be materialised just to look for bookmarks (RP-076/RP-066).
 */
internal const val OUTLINE_READ_MAX_BYTES = 16 * 1024 * 1024

/**
 * RP-075: pages the goto-link TOC fallback is allowed to open.
 *
 * The fallback only runs when the raw `/Outlines` scan found nothing, and it
 * pays one `openPage` per page — unbounded, so a 2 000-page book cost 2 000
 * page opens before the reader appeared. The prefix window keeps that cost
 * flat: every destination inside the window is found (navigation links are
 * front-loaded), and past it the TOC is honestly partial (N7) rather than slow.
 * Destinations are de-duplicated, so a target linked from a thousand pages is
 * still published once — and the whole result is computed once at `open()` and
 * handed to `PdfSession.toc`, never recomputed per read.
 */
internal const val GOTO_TOC_SCAN_MAX_PAGES = 512

/**
 * RP-075: bounded scan policy for the goto-link fallback.
 *
 * Opens at most `maxScanPages` pages (a prefix window), keeps every in-range
 * destination exactly once in first-seen order, and drops targets outside
 * `0 until pageCount`.
 *
 * Pure: [targetsOnPage] is the only thing that can open a page, which is what
 * makes the policy testable without a renderer — the API-level guard and the
 * `openPage` call stay in the caller.
 */
internal fun scanGotoTargets(
    pageCount: Int,
    maxScanPages: Int,
    targetsOnPage: (Int) -> List<Int>,
): List<Int> {
    val seen = LinkedHashSet<Int>()
    val scanLimit = pageCount.coerceAtMost(maxScanPages)
    for (pageIndex in 0 until scanLimit) {
        for (target in targetsOnPage(pageIndex)) {
            if (target in 0 until pageCount) seen.add(target)
        }
    }
    return seen.toList()
}

/**
 * RP-078: one `textWindow` result, cut on **page** boundaries.
 *
 * @property text whole pages joined by [PdfSession.TEXT_BLOCK_SEPARATOR]. A
 *   page is never split, because a [ReadingLocation.Pdf] can only resume at a
 *   page start — splitting one would lose or repeat its tail on the next call.
 * @property nextPage the first page *not* in [text]; equal to `pageCount` when
 *   the document is exhausted, which is what makes `next` null exactly at the end.
 * @property pageStartOffsets char offset of each delivered page's text inside
 *   [text] — the input `tokenPageLocations` maps tokens back through.
 */
internal data class TextWindowPlan(
    val text: String,
    val nextPage: Int,
    val pageStartOffsets: List<Pair<Int, Int>> = emptyList(),
)

/**
 * RP-078: assembles one window without losing or repeating a character.
 *
 * The old loop appended pages until the builder reached `maxChars` and then cut
 * the builder at `maxChars`, while `next` pointed at the page *after* the last
 * appended one — so the tail of that page was delivered to no window at all.
 * Here a page joins the window only when it fits **whole** (the first one
 * always does, so the walk always makes progress), and `next` is precisely the
 * first page left out. Concatenating successive windows therefore reproduces
 * the document text byte for byte.
 *
 * A page that yields no text is passed over: resuming a caller on a page that
 * will never yield text would loop forever, and there is nothing to lose.
 *
 * `inline` so the caller can hand in a suspend page reader.
 */
internal inline fun buildTextWindow(
    startPage: Int,
    pageCount: Int,
    maxChars: Int,
    textOf: (Int) -> String?,
): TextWindowPlan {
    val builder = StringBuilder()
    val pageStartOffsets = mutableListOf<Pair<Int, Int>>()
    var page = startPage.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    while (page < pageCount) {
        val text = textOf(page)
        if (text.isNullOrEmpty()) {
            page++
            continue
        }
        if (builder.isNotEmpty() &&
            builder.length + text.length + PdfSession.TEXT_BLOCK_SEPARATOR.length > maxChars
        ) {
            break
        }
        pageStartOffsets += page to builder.length
        builder.append(text).append(PdfSession.TEXT_BLOCK_SEPARATOR)
        page++
    }
    return TextWindowPlan(builder.toString(), page, pageStartOffsets)
}

/**
 * RP-079: page location for every token of one window.
 *
 * The tokens come from [SpeedTiming.tokenizeStructured] — the *same* tokenizer
 * the speed screen displays with — so the count and the order here can never
 * drift from the tokens it shows. The old implementation split the window with
 * `Regex("\\s+")`, whose rule disagrees with `SpeedTiming` on NBSP (U+00A0),
 * the narrow no-break space and friends: a book containing them was counted
 * short, the tail of the budget mapped to nothing, and the **final** token was
 * the one most often left without a location (it is emitted by the trailing
 * branch rather than by a whitespace match).
 *
 * Pure: [pageStartOffsets] is `page -> char offset of that page's text in
 * [windowText]`, which is what makes the mapping unit-testable without a
 * renderer.
 */
internal fun tokenPageLocations(
    windowText: String,
    pageStartOffsets: List<Pair<Int, Int>>,
): List<ReadingLocation> {
    if (windowText.isEmpty() || pageStartOffsets.isEmpty()) return emptyList()
    val tokens = SpeedTiming.tokenizeStructured(windowText)
    if (tokens.isEmpty()) return emptyList()
    val locations = ArrayList<ReadingLocation>(tokens.size)
    // Offsets are monotonically increasing, so the cursor only ever moves on.
    var pageCursor = 0
    for (token in tokens) {
        val offset = token.locatorOrOffset
        while (
            pageCursor + 1 < pageStartOffsets.size &&
            pageStartOffsets[pageCursor + 1].second <= offset
        ) {
            pageCursor++
        }
        locations += ReadingLocation.Pdf(page = pageStartOffsets[pageCursor].first)
    }
    return locations
}

/**
 * RP-066: both outline sources are guarded **independently**. The previous
 * single `runCatching` around the whole chain meant a throw in the raw scan
 * skipped the goto-link fallback entirely — the fallback was unreachable
 * exactly when it was needed.
 */
internal fun resolveOutlineToc(
    rawScan: () -> List<TocItem>,
    gotoLink: () -> List<TocItem>,
): List<TocItem> {
    val entries = runCatching { rawScan() }.getOrElse { emptyList() }
    if (entries.isNotEmpty()) return entries
    return runCatching { gotoLink() }.getOrElse { emptyList() }
}

/**
 * RP-066: reads the raw outline bytes through a stream this parse owns — the
 * renderer's descriptor is never borrowed (no reflection, no shared offset).
 * Returns null when the file is empty or exceeds [OUTLINE_READ_MAX_BYTES].
 */
internal fun readOutlineBytes(file: File): ByteArray? {
    val size = file.length()
    if (size <= 0 || size > OUTLINE_READ_MAX_BYTES) return null
    val buffer = ByteArray(size.toInt())
    file.inputStream().use { input ->
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read < 0) break
            offset += read
        }
        if (offset <= 0) return null
        return if (offset == buffer.size) buffer else buffer.copyOf(offset)
    }
}

/**
 * Maps parser entries onto the public [TocItem] shape (pure, unit-testable).
 *
 * RP-077: the parser walks the outline depth-first and reports each entry's
 * depth; a mutable ancestor stack re-attaches every entry to its nearest
 * shallower ancestor, so a book that indents its chapters keeps that nesting
 * in the TOC instead of being flattened into one list of siblings.
 */
internal fun outlineTocFromBytes(bytes: ByteArray, pageCount: Int): List<TocItem> {
    val roots = mutableListOf<OutlineNode>()
    // ancestors[d] is the still-open node at depth d; a deeper entry attaches
    // to the last one. Entries whose parent was dropped (no title / no valid
    // destination) simply become roots — never a crash, never a fabricated node.
    val ancestors = mutableListOf<OutlineNode>()
    PdfOutlineParser.parse(bytes, pageCount).entries.forEach { entry ->
        while (ancestors.size > entry.depth) ancestors.removeAt(ancestors.lastIndex)
        val node = OutlineNode(
            TocItem(
                title = entry.title,
                location = ReadingLocation.Pdf(page = entry.pageIndex),
            ),
        )
        if (ancestors.isEmpty()) roots += node else ancestors.last().children += node
        ancestors += node
    }
    return roots.map { it.toTocItem() }
}

/** Mutable build-time tree — [TocItem] itself is immutable and value-typed. */
private class OutlineNode(val item: TocItem) {
    val children = mutableListOf<OutlineNode>()

    fun toTocItem(): TocItem = TocItem(
        title = item.title,
        location = item.location,
        children = children.map { it.toTocItem() },
    )
}

/** Page count from whichever renderer handle backs a factory/session (RP-073 guard input). */
internal fun pageCountOf(renderer: Any): Int = when {
    renderer is PdfRenderer -> renderer.pageCount
    PdfCapabilities.textOnPreVRenderer() -> (renderer as PdfRendererPreV).pageCount
    else -> 0
}

/**
 * RP-073: the session clamps every page access with
 * `page.coerceIn(0, pageCount - 1)`. On a renderer that reports no pages that
 * range is `0..-1`, and the stdlib throws
 * "Cannot coerce value to an empty range" — a crash on a malformed or empty
 * PDF. The factory runs this check immediately after opening the renderer, so
 * such a file fails typed at the boundary instead of deep inside the session.
 */
internal fun requirePages(pageCount: Int): Int {
    if (pageCount <= 0) throw AppError.Corrupt()
    return pageCount
}

/**
 * RP-100/RP-101: releases everything an unfinished open acquired, in order.
 *
 * The factory opens a descriptor and then a renderer, and only hands either
 * over once `PdfSession` exists. A failure anywhere in between must give both
 * back, so [actions] run in sequence and **none of them can stop the next**: a
 * renderer whose `close()` throws must not strand the descriptor, and a
 * descriptor whose `close()` throws must not escape on top of the original
 * failure the caller is about to see. Every action is contained individually —
 * the exception being handled is always the one that propagates.
 */
internal fun releaseAll(vararg actions: () -> Unit) {
    for (action in actions) runCatching { action() }
}

/**
 * RP-100: closes the renderer of a failed open, whichever handle backs it.
 * Null (the renderer was never created — `openRenderer` itself threw) and
 * unknown types are deliberate no-ops, so a failed renderer construction never
 * trips over this on its way out.
 */
private fun closeRenderer(renderer: Any?) {
    when {
        renderer is PdfRenderer -> renderer.close()
        // Same shape as PdfSession.close: the capability probe is what proves
        // this branch runs on a device where PdfRendererPreV exists (API 31–34
        // with S extension 13), which is the only place openRenderer ever
        // hands one back — and the only thing lint accepts as an SDK guard.
        PdfCapabilities.textOnPreVRenderer() && renderer is PdfRendererPreV ->
            renderer.close()
        else -> Unit
    }
}

/**
 * RP-067: `SecurityException` from a renderer constructor → typed password error.
 * - no password supplied → [AppError.PasswordRequired] (ask the user);
 * - password supplied where a renderer has `LoadParams` → [AppError.WrongPassword];
 * - password supplied where no renderer accepts one (API 28–30, or 31–34 without
 *   S extension 13) → [AppError.Unsupported], because retrying can never succeed.
 *
 * Pure: the device capability **and the sentence** are inputs, so the mapping
 * is unit-testable (RP-089: this file holds no user copy of its own).
 *
 * RP-067: the last case is the only genuinely incapable one, and its sentence
 * used to claim "Android 15 or newer" - false, because every API 31+ device
 * with S extension 13 opens passwords through `PdfRendererPreV`.
 */
internal fun passwordErrorFor(
    password: String?,
    passwordCapable: Boolean,
    unsupportedMessage: String,
): AppError = when {
    password == null -> AppError.PasswordRequired()
    passwordCapable -> AppError.WrongPassword()
    else -> AppError.Unsupported(unsupportedMessage)
}

/**
 * RP-094: the page's canonical text — the exact string the platform's
 * `textStartIndex` indexes into.
 *
 * Every consumer has to build it identically. The cache used to hold the
 * **trimmed** text (it was produced by `pageText`) while search measured its
 * window against indices the platform counted over the untrimmed join, so any
 * page that began with whitespace reported an excerpt shifted by those leading
 * characters — and a search that reached a page first left the cache holding
 * untrimmed text for every later reader.
 */
internal fun canonicalPageText(contents: List<PdfCapabilities.PdfTextContent>): String =
    contents.joinToString(PdfSession.TEXT_BLOCK_SEPARATOR) { it.text }

/**
 * RP-094: the excerpt around a match at [start], [context] characters of lead
 * and trail.
 *
 * [text] must be [canonicalPageText]'s output: [start] counts characters the
 * platform saw, including leading whitespace that trimming removes, so a
 * trimmed string opens the window late and shows text from the wrong place.
 * The result is display text (newlines flattened, edges trimmed) and is never
 * used for indexing.
 */
internal fun excerptAround(text: String, start: Int, queryLength: Int, context: Int): String {
    val at = start.coerceIn(0, text.length)
    val begin = (at - context).coerceAtLeast(0)
    val end = (at + queryLength + context).coerceAtMost(text.length)
    return text.substring(begin, end).replace('\n', ' ').trim()
}

/**
 * RP-095: the text each candidate line box carries, paired with its rectangle.
 *
 * Platform bounds are **line** boxes only when their count matches the `'\n'`
 * splits of the block's text. When it does not, the list is block-level, and
 * the old fallback paired the whole block's text with `bounds.first()` — a tap
 * below the first line then failed `rect.contains`, so `wordAt` reported no
 * word at all for most of a block whose counts disagreed. The fallback now
 * pairs *every* line with the union of all the bounds: the union covers the
 * block vertically, so any line can be hit, while each candidate still carries
 * its own line's text, so the proportional word estimate is taken from the
 * line the user actually tapped.
 *
 * No bounds → no candidates: there is nothing to hit.
 */
internal fun lineBoxes(
    text: String,
    bounds: List<android.graphics.RectF>,
): List<Pair<String, android.graphics.RectF>> {
    if (bounds.isEmpty()) return emptyList()
    val lines = text.split('\n')
    if (bounds.size == lines.size) return lines.zip(bounds)
    val block = android.graphics.RectF(bounds.first())
    for (index in 1 until bounds.size) block.union(bounds[index])
    return lines.map { it to block }
}

/** The word under a tap inside one line box: text plus its proportional edges. */
internal data class WordBox(val word: String, val left: Float, val right: Float)

/**
 * RP-068: word text and 0..1-agnostic rect edges for [x] inside a line box of
 * width [rectWidth] starting at [rectLeft].
 *
 * The range from [wordRangeAt] is half-open `[first, last]` where `last` is the
 * index BEFORE the end, so both consumers must add 1: the substring end bound
 * (`substring(first, last + 1)`) and the right edge (`(last + 1) * charWidth`).
 * The previous code used `last` for both, dropping the final glyph from the
 * word and drawing the highlight one character narrow.
 */
internal fun wordBoxAt(lineText: String, x: Float, rectLeft: Float, rectWidth: Float): WordBox? {
    if (lineText.isEmpty()) return null
    val charWidth = rectWidth / lineText.length.coerceAtLeast(1)
    val index = (((x - rectLeft) / charWidth).toInt()).coerceIn(0, lineText.length - 1)
    val range = wordRangeAt(lineText, index) ?: return null
    return WordBox(
        word = lineText.substring(range.first, range.last + 1),
        left = rectLeft + range.first * charWidth,
        right = rectLeft + (range.last + 1) * charWidth,
    )
}

/** [start, end) char range of the word containing [index]; null on whitespace. */
internal fun wordRangeAt(text: String, index: Int): IntRange? {
    if (index !in text.indices) return null
    if (text[index].isWhitespace()) return null
    var start = index
    while (start > 0 && !text[start - 1].isWhitespace()) start--
    var end = index + 1
    while (end < text.length && !text[end].isWhitespace()) end++
    return start until end
}

/**
 * RP-074: bounded, access-ordered per-page text cache behind a dedicated lock.
 *
 * `searchPage` only ever touched this map while holding the session's
 * `rendererMutex`, but `pageText` reads and writes it from IO coroutines with
 * no lock at all — and an access-ordered `LinkedHashMap` rewrites its linked
 * list on *every* `get`, not just on `put`. Racing readers could therefore
 * corrupt the structure (a cycle hangs the reader; a torn write returns the
 * wrong page's text).
 *
 * Locking rules: every section is short and non-suspending, and this lock is
 * never held while waiting on `rendererMutex` (`pageText` releases it before it
 * calls `extractPageText`), so the two locks can never form a cycle.
 */
internal class PageTextCache {

    private val lock = Any()

    private val map = object : LinkedHashMap<Int, String>(
        TEXT_CACHE_INITIAL_CAPACITY, TEXT_CACHE_LOAD_FACTOR, true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>): Boolean =
            size > TEXT_CACHE_MAX_ENTRIES
    }

    fun get(pageIndex: Int): String? = synchronized(lock) { map[pageIndex] }

    fun put(pageIndex: Int, text: String) {
        synchronized(lock) { map[pageIndex] = text }
    }

    fun getOrPut(pageIndex: Int, compute: () -> String): String =
        synchronized(lock) { map.getOrPut(pageIndex, compute) }

    /** Entry count; never exceeds [TEXT_CACHE_MAX_ENTRIES]. */
    fun size(): Int = synchronized(lock) { map.size }

    internal companion object {
        /** Bounded page-text cache: a 2 000-page PDF must not cache every page's text (§7.4). */
        const val TEXT_CACHE_MAX_ENTRIES = 64
        const val TEXT_CACHE_INITIAL_CAPACITY = 16
        const val TEXT_CACHE_LOAD_FACTOR = 0.75f
    }
}

internal class PdfSession(
    override val bookId: String,
    /** `PdfRenderer` (API 35+) or `PdfRendererPreV` (API 31–34, extension 13). */
    private val renderer: Any,
    /** Issue #6/#9: parsed once by the factory on IO; empty when none/unsupported. */
    override val toc: List<TocItem> = emptyList(),
    /** The file descriptor backing [renderer]; closed with the session. */
    private val pfd: ParcelFileDescriptor,
) : DocumentSession {

    private val platform: Boolean = renderer is PdfRenderer

    private val rendererMutex = Mutex()

    private val pageCount: Int = pageCountOf(renderer)

    private val _progress = MutableStateFlow(ProgressSnapshot(0, pageCount, 0f))

    private var current: ReadingLocation.Pdf = ReadingLocation.Pdf(page = 0)

    /** Cached per-page text (WS-7.4 speed reading / search); see [PageTextCache] (RP-074). */
    private val pageTextCache = PageTextCache()

    /** Set once a probe finds the document has no text layer at all (edgecase §111). */
    @Volatile
    private var textLayerAbsent: Boolean = false

    override val progress: StateFlow<ProgressSnapshot> = _progress.asStateFlow()

    override fun currentLocation(): ReadingLocation = current

    override suspend fun goTo(location: ReadingLocation) = withContext(Dispatchers.Default) {
        val pdf = location as? ReadingLocation.Pdf ?: return@withContext
        val page = pdf.page.coerceIn(0, pageCount - 1)
        // A different page always starts at its top — a carried-over scroll offset
        // would report progress inside a page the reader has not scrolled yet.
        val clamped = if (page != pdf.page) pdf.copy(page = page, yFraction = 0f) else pdf.copy(page = page)
        current = clamped
        publishProgress()
    }

    /**
     * Runs [block] with one open page through the correct renderer, text APIs
     * adapted; on render-only paths (extension missing) width/height still work
     * so rendering never degrades, only text does.
     */
    private suspend fun <T> withTextPage(index: Int, block: (PdfCapabilities.TextPage) -> T): T =
        rendererMutex.withLock {
            withContext(Dispatchers.IO) {
                when {
                    // Sole-probe branch conditions: the factory opens the platform
                    // renderer exactly when the first probe is true, and the backport
                    // exactly when the second is — the casts below are invariant-safe.
                    PdfCapabilities.textOnPlatformRenderer() -> {
                        check(platform) { "platform renderer expected" }
                        val page = (renderer as PdfRenderer).openPage(index)
                        try {
                            block(PdfCapabilities.platformPage(page))
                        } finally {
                            page.close()
                        }
                    }
                    PdfCapabilities.textOnPreVRenderer() -> {
                        check(!platform) { "backport renderer expected" }
                        val page = (renderer as PdfRendererPreV).openPage(index)
                        try {
                            block(PdfCapabilities.preVPage(page))
                        } finally {
                            page.close()
                        }
                    }
                    else -> {
                        // Render-only device: honest empty text surface.
                        val (w, h) = rawPageDims(index)
                        block(PdfCapabilities.dimsOnlyPage(w, h))
                    }
                }
            }
        }

    /** Page dimensions without text APIs (render-only fallback path). */
    private fun rawPageDims(index: Int): Pair<Int, Int> = when {
        renderer is PdfRenderer -> (renderer as PdfRenderer).openPage(index).use { it.width to it.height }
        PdfCapabilities.textOnPreVRenderer() -> (renderer as PdfRendererPreV)
            .openPage(index)
            .use { it.width to it.height }
        // Unreachable: the factory always installs one of the two handles above.
        else -> throw IllegalStateException("PDF session has no usable renderer")
    }

    private suspend fun extractPageText(pageIndex: Int): String? {
        if (!PdfCapabilities.supportsText()) return null
        return withTextPage(pageIndex) { page -> canonicalPageText(page.textContents) }
    }

    /** Returns the page text or null when the platform/text layer cannot provide it. */
    private suspend fun pageText(pageIndex: Int): String? {
        pageTextCache.get(pageIndex)?.let { return it.trim() }
        // RP-074: the cache lock is deliberately *not* held across this suspend
        // call — extractPageText needs the renderer mutex, and holding both
        // would let the two locks form a cycle.
        val extracted = extractPageText(pageIndex) ?: return null
        // RP-094: the cache holds canonical (untrimmed) text; only the value
        // handed to a reader is trimmed, so search indices stay aligned.
        pageTextCache.put(pageIndex, extracted)
        if (pageIndex == 0 && extracted.isBlank()) textLayerAbsent = true
        return extracted.trim()
    }

    private suspend fun searchPage(pageIndex: Int, query: String): List<SearchHit> {
        if (!PdfCapabilities.supportsText()) return emptyList()
        val hits = mutableListOf<SearchHit>()
        withTextPage(pageIndex) { page ->
            val pageW = page.width.toFloat()
            val pageH = page.height.toFloat()
            for (match in page.searchText(query)) {
                // RP-094: canonical (untrimmed) text only — `match.textStartIndex`
                // counts characters the platform saw over that exact string, so
                // anything trimmed here shifts every excerpt on the page. The
                // cache must therefore never hold a normalised variant, or a
                // later reader of this page would disagree with search.
                val text = pageTextCache.getOrPut(pageIndex) { canonicalPageText(page.textContents) }
                val excerpt = excerptAround(
                    text,
                    match.textStartIndex,
                    query.length,
                    SEARCH_CONTEXT_CHARS,
                )
                // Issue #8: glyph-accurate rects ship with every hit so the
                // reader can draw live markers over the page itself.
                val rects = match.bounds.map { b ->
                    NormRect(
                        l = (b.left / pageW).coerceIn(0f, 1f),
                        t = (b.top / pageH).coerceIn(0f, 1f),
                        r = (b.right / pageW).coerceIn(0f, 1f),
                        b = (b.bottom / pageH).coerceIn(0f, 1f),
                    )
                }
                hits += SearchHit(
                    location = ReadingLocation.Pdf(page = pageIndex),
                    excerpt = excerpt,
                    pageLabel = (pageIndex + 1).toString(),
                    rects = rects,
                    textStartIndex = match.textStartIndex,
                )
            }
        }
        return hits
    }

    override suspend fun search(query: String): List<SearchHit> {
        if (query.isBlank() || !PdfCapabilities.supportsText() || textLayerAbsent) return emptyList()
        return withContext(Dispatchers.IO) {
            val all = mutableListOf<SearchHit>()
            for (pageIndex in 0 until pageCount) {
                if (all.size >= SEARCH_MAX_HITS) break
                all += searchPage(pageIndex, query)
            }
            all.take(SEARCH_MAX_HITS)
        }
    }

    override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow {
        val startPage = (from as? ReadingLocation.Pdf)?.page ?: current.page
        if (textLayerAbsent) {
            return TextWindow(text = "", from = from, next = null)
        }
        // RP-078: the plan is cut on page boundaries, so `next` resumes exactly
        // where this window stopped — no duplicated and no skipped text.
        val plan = buildTextWindow(startPage, pageCount, maxChars) { pageText(it) }
        return TextWindow(
            text = plan.text,
            from = from,
            next = if (plan.nextPage < pageCount) ReadingLocation.Pdf(plan.nextPage) else null,
            tokenLocations = tokenPageLocations(plan.text, plan.pageStartOffsets),
        )
    }

    /**
     * F11 exit mapping: whitespace-token index → page. The window text is tokenized
     * with the same whitespace rule as `SpeedTiming.tokenize` and each token's start
     * offset is mapped to the page whose text contains it, so the normal reader
     * resumes within ±1 sentence of where speed reading stopped.
     */
    override suspend fun locationAfterTokens(from: ReadingLocation, tokensRead: Int): ReadingLocation? {
        if (textLayerAbsent || tokensRead < 0) return null
        var windowFrom: ReadingLocation = from
        var remaining = tokensRead
        var guard = 0
        while (guard < EXIT_WINDOW_MAX_PAGES) {
            guard++
            val window = textWindow(windowFrom, EXIT_WINDOW_CHARS)
            val tokens = window.tokenLocations
            if (tokens.isEmpty()) return null
            if (remaining < tokens.size) return tokens[remaining]
            val nextLocation = window.next ?: return tokens.last()
            remaining -= tokens.size
            windowFrom = nextLocation
        }
        return null
    }

    override suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap? =
        rendererMutex.withLock {
            withContext(Dispatchers.Default) {
                val target = page.coerceIn(0, pageCount - 1)
                openRawPage(target) { pdfPage ->
                    // Audit fix (P2): a degenerate normalised rect (l or t == 1,
                    // e.g. an area selection collapsed to the page edge) put x/y at
                    // the page bounds and the width/height coerce crashed with
                    // IllegalArgumentException (1 into a 0-wide range). Anchoring
                    // x/y inside the page keeps every coerce range non-empty.
                    val x = (region.l.coerceIn(0f, 1f) * pdfPage.width).toInt()
                        .coerceIn(0, (pdfPage.width - 1).coerceAtLeast(0))
                    val y = (region.t.coerceIn(0f, 1f) * pdfPage.height).toInt()
                        .coerceIn(0, (pdfPage.height - 1).coerceAtLeast(0))
                    val w = ((region.r - region.l).coerceIn(0f, 1f) * pdfPage.width).toInt()
                        .coerceIn(1, pdfPage.width - x)
                    val h = ((region.b - region.t).coerceIn(0f, 1f) * pdfPage.height).toInt()
                        .coerceIn(1, pdfPage.height - y)
                    // WS-7.3: density-driven scales produced 70 MB page bitmaps —
                    // clamp into the pixel budget before allocating anything.
                    val outScale = RenderBudget.clampScale(w, h, scale)
                    val outW = (w * outScale).toInt().coerceAtLeast(1)
                    val outH = (h * outScale).toInt().coerceAtLeast(1)
                    val bitmap = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    // `destClip` is a clip in BITMAP pixel bounds, not page coords —
                    // passing the page-unit region rect made the clip fall outside
                    // the bitmap and the platform rendered only the intersecting
                    // half (user issue #4). The transform already maps the page-unit
                    // region onto the full bitmap, so the clip is the whole bitmap.
                    val clip = android.graphics.Rect(0, 0, outW, outH)
                    val transform = android.graphics.Matrix().apply {
                        setScale(outW.toFloat() / w, outH.toFloat() / h)
                        postTranslate(-x * outW.toFloat() / w, -y * outH.toFloat() / h)
                    }
                    pdfPage.doRender(bitmap, clip, transform)
                    bitmap
                }
            }
        }

    /** A page as pure render surface — both platform classes funnel here. */
    private class RawRenderPage(
        val width: Int,
        val height: Int,
        val doRender: (Bitmap, android.graphics.Rect, android.graphics.Matrix) -> Unit,
    ) : AutoCloseable {
        override fun close() = Unit
    }

    /** Opens a raw page from whichever renderer backs this session. */
    private suspend fun <T> openRawPage(index: Int, block: (RawRenderPage) -> T): T = when {
        platform -> {
            val page = (renderer as PdfRenderer).openPage(index)
            try {
                block(
                    RawRenderPage(page.width, page.height) { b, clip, transform ->
                        page.render(b, clip, transform, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    },
                )
            } finally {
                page.close()
            }
        }
        PdfCapabilities.textOnPreVRenderer() -> {
            check(!platform) { "backport renderer expected" }
            val page = (renderer as PdfRendererPreV).openPage(index)
            try {
                block(
                    RawRenderPage(page.width, page.height) { b, clip, transform ->
                        page.render(
                            b,
                            clip,
                            transform,
                            android.graphics.pdf.RenderParams.Builder(
                                android.graphics.pdf.RenderParams.RENDER_MODE_FOR_DISPLAY,
                            ).build(),
                        )
                    },
                )
            } finally {
                page.close()
            }
        }
        // Unreachable: the factory always installs one of the two handles above.
        else -> throw IllegalStateException("PDF session has no usable renderer")
    }

    /**
     * RP-109: PDF annotations are painted by the reader's own Compose overlay
     * (the platform `PdfRenderer` surface is app-owned), so the engine renders
     * nothing here for any [HighlightStyle] and returns false.
     */
    override suspend fun applyHighlight(
        id: String,
        location: ReadingLocation,
        color: Int,
        style: HighlightStyle,
    ): Boolean = false

    override suspend fun removeHighlight(id: String) = Unit

    /**
     * Issue #8: the word under a tap, with its 0..1 page-space rect, from the
     * platform page-text bounds. Platform bounds are line boxes (one per '\n'
     * segment when counts line up — verified against the reference docs), so the
     * word rect inside a line is a proportional-character estimate; documented
     * approximation, not pixel-exact. Null without a text layer (scanned PDFs) —
     * the UI degrades honestly instead of inventing a hit.
     */
    override suspend fun wordAt(page: Int, normX: Float, normY: Float): PdfTextHit? {
        if (!PdfCapabilities.supportsText()) return null
        val target = page.coerceIn(0, pageCount - 1)
        return withTextPage(target) { pdfPage ->
            val pageW = pdfPage.width.toFloat()
            val pageH = pdfPage.height.toFloat()
            val x = normX.coerceIn(0f, 1f) * pageW
            val y = normY.coerceIn(0f, 1f) * pageH
            for (content in pdfPage.textContents) {
                val text = content.text
                val bounds = content.bounds
                if (text.isBlank() || bounds.isEmpty()) continue
                val lineRects = lineBoxes(text, bounds)
                for ((lineText, rect) in lineRects) {
                    if (lineText.isBlank() || !rect.contains(x, y)) continue
                    // RP-068: slicing and edges come from the same [start, end)
                    // range — `substring(first, last)` dropped the final glyph and
                    // `left + last * charWidth` stopped one character short.
                    val box = wordBoxAt(lineText, x, rect.left, rect.width()) ?: continue
                    val wordRect = android.graphics.RectF(box.left, rect.top, box.right, rect.bottom)
                    return@withTextPage PdfTextHit(
                        word = box.word,
                        rect = NormRect(
                            l = (wordRect.left / pageW).coerceIn(0f, 1f),
                            t = (wordRect.top / pageH).coerceIn(0f, 1f),
                            r = (wordRect.right / pageW).coerceIn(0f, 1f),
                            b = (wordRect.bottom / pageH).coerceIn(0f, 1f),
                        ),
                        lineRect = NormRect(
                            l = (rect.left / pageW).coerceIn(0f, 1f),
                            t = (rect.top / pageH).coerceIn(0f, 1f),
                            r = (rect.right / pageW).coerceIn(0f, 1f),
                            b = (rect.bottom / pageH).coerceIn(0f, 1f),
                        ),
                    )
                }
            }
            null // tap landed on whitespace/margins — no word there
        }
    }

    /**
     * Audit gap fix + issue #3: exact word rects via the platform's glyph-accurate
     * search bounds. [occurrence] picks the Nth match of [query] on the page so a
     * repeated word anchors each of its instances — the selection refinement picks
     * the occurrence nearest the pressed point.
     */
    override suspend fun wordRectsFor(page: Int, query: String, occurrence: Int): PdfTextHit? {
        if (!PdfCapabilities.supportsText() || query.isBlank()) return null
        val target = page.coerceIn(0, pageCount - 1)
        return withTextPage(target) { pdfPage ->
            val pageW = pdfPage.width.toFloat()
            val pageH = pdfPage.height.toFloat()
            val match = pdfPage.searchText(query).getOrNull(occurrence) ?: return@withTextPage null
            val rects = match.bounds.map { bounds ->
                NormRect(
                    l = (bounds.left / pageW).coerceIn(0f, 1f),
                    t = (bounds.top / pageH).coerceIn(0f, 1f),
                    r = (bounds.right / pageW).coerceIn(0f, 1f),
                    b = (bounds.bottom / pageH).coerceIn(0f, 1f),
                )
            }
            if (rects.isEmpty()) return@withTextPage null
            PdfTextHit(word = query, rect = rects.first(), lineRect = rects.first(), rects = rects)
        }
    }

    /**
     * Issue #9: bakes freehand ink into the page bitmap — the platform API has
     * no annotation writing, so the ink is composited with Canvas over a fresh
     * ≥ 2× render. Used by the reader for on-page ink overlays and by the
     * "export annotated PDF" flow.
     */
    override suspend fun renderFlattenedPage(page: Int, scale: Float, ink: List<InkStroke>): Bitmap? {
        val base = renderRegion(page, FULL_PAGE_RECT, scale) ?: return null
        return InkRenderer.drawInk(base, ink)
    }

    override fun close() {
        runCatching {
            when {
                renderer is PdfRenderer -> renderer.close()
                PdfCapabilities.textOnPreVRenderer() -> (renderer as PdfRendererPreV).close()
                else -> Unit
            }
        }
        runCatching { pfd.close() }
    }

    private fun publishProgress() {
        val page = current.page
        // F6/WS-7: pages read before this one + how far down this page we are.
        // Top of page 107/254 → 41 %, and the value advances while scrolling.
        _progress.value = ProgressSnapshot(
            currentPage = page + 1,
            totalPages = pageCount,
            fraction = ProgressMath.pdfFraction(
                pageIndex = page,
                yFraction = current.yFraction,
                totalPages = pageCount,
            ),
            yFraction = current.yFraction,
        )
    }

    init {
        publishProgress()
    }

    companion object {
        /** Separator inserted between extracted text blocks / pages. */
        const val TEXT_BLOCK_SEPARATOR = "\n"

        /** Context characters shown around each search hit (§7.1 snippets). */
        const val SEARCH_CONTEXT_CHARS = 40

        /** Hard cap on returned hits so a common word cannot stall the UI (§7.3). */
        const val SEARCH_MAX_HITS = 200

        /** Window size for exit-mapping walks (matches the speed screen's window contract). */
        const val EXIT_WINDOW_CHARS = 20_000

        /** Exit-mapping walk guard: one window advances ≥ 1 page, so pageCount bounds it. */
        const val EXIT_WINDOW_MAX_PAGES = 4_000

        /** Full-page region for flatten renders (named, rule 13). */
        val FULL_PAGE_RECT = NormRect(l = 0f, t = 0f, r = 1f, b = 1f)
    }
}
