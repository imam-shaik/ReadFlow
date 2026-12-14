package com.example.readflow.document.reflow

import android.content.Context
import android.graphics.Bitmap
import androidx.fragment.app.FragmentFactory
import com.example.readflow.document.AnnotationCapabilities
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.HighlightStyle
import com.example.readflow.document.ReaderFragmentHost
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AppError
import com.example.readflow.model.Book
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressMath
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import com.example.readflow.model.SpeedTiming
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.LocatorCollection
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.content.Content
import org.readium.r2.shared.publication.services.content.content
import org.readium.r2.navigator.Decoration
import org.readium.r2.shared.publication.services.coverFitting
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.publication.services.search.SearchError
import org.readium.r2.shared.publication.services.search.search
import org.readium.r2.shared.util.ErrorException
import org.readium.r2.shared.util.FileExtension
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.format.FormatHints
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.shared.util.mediatype.MediaType
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser

/**
 * Reflow engine (spec F4, D4, D7): Readium-backed sessions for EPUB (and the
 * converted DOCX/DOC EPUBs — WS-4.5/4.6).
 *
 * D7: pages for reflowable books are Readium positions — stable across font size
 * changes. N4: the reading location is a serialized Readium Locator
 * ([Locator.toJSON] / `Locator.fromJSON`) persisted through the existing
 * [com.example.readflow.data.repository.BookRepository.savePosition] path.
 *
 * N6: nothing Readium-typed leaves this module; `feature/reader` embeds the
 * navigator through the [ReaderFragmentHost] surface on [DocumentSession].
 */
class ReflowEngineFactory(
    private val context: Context,
) : DocumentEngineFactory {

    override suspend fun open(book: Book, password: String?): Result<DocumentSession> =
        withContext(Dispatchers.IO) {
            runCatching {
                val file = File(book.storedPath)
                if (!file.exists()) throw AppError.NotFound()
                EpubSession(context, book.id, file, password).also { it.prepare() }
            }.recoverCatching { e ->
                when (e) {
                    is AppError -> throw e
                    is CancellationException -> throw e
                    else -> throw AppError.Io(cause = e)
                }
            }
        }
}

internal class EpubSession(
    context: Context,
    override val bookId: String,
    file: File,
    private val password: String?,
) : DocumentSession {

    private val file: File = file
    private val appContext: Context = context.applicationContext
    private val httpClient = DefaultHttpClient()
    private val assetRetriever = AssetRetriever(appContext.contentResolver, httpClient)
    private val publicationOpener = PublicationOpener(
        publicationParser = DefaultPublicationParser(
            context = appContext,
            httpClient = httpClient,
            assetRetriever = assetRetriever,
            pdfFactory = null,
        ),
    )

    lateinit var publication: Publication
        private set

    /**
     * RP-080: the host is only built when the reader actually renders, so
     * [close] must not reach it through the property — that would construct a
     * host (and its listener registration) purely in order to tear it down.
     */
    private val hostDelegate = lazy { ReflowReaderFragmentHost(appContext, this) }

    /** Engine-owned reader host (F4/N6), lazily bound to this live session. */
    internal val host: ReflowReaderFragmentHost by hostDelegate

    override val readerFragmentHost: ReaderFragmentHost? get() = host

    /**
     * F14.1 / ADR-014: Readium owns EPUB/DOCX text selection and renders native
     * fill and underline decorations. The authoring-object capabilities remain
     * false until the locator-attached implementation in Phase 17.
     */
    override val annotationCapabilities: AnnotationCapabilities = AnnotationCapabilities(
        textSelection = true,
        selectedTextAvailable = true,
        nativeHighlight = true,
        nativeUnderline = true,
    )

    private var positionsList: List<Locator> = emptyList()
    private val _progress = MutableStateFlow(ProgressSnapshot.empty())
    override val progress: StateFlow<ProgressSnapshot> = _progress.asStateFlow()

    @Volatile
    private var currentLocator: Locator? = null

    private var navigator: EpubNavigatorFragment? = null

    /**
     * RP-099: whether this session still holds the reader — the navigator
     * fragment, and through it its WebView.
     *
     * [close] must clear every route to it: a session that outlives the reader
     * must neither keep that WebView alive nor push decorations into a
     * navigator it no longer owns. The routes are private, so this probe
     * exists only to make the contract observable to [close]'s test.
     */
    internal val holdsNavigator: Boolean
        get() = navigator != null || listenerNavigator != null || highlights.isPushing

    /** Parse the publication + resolve positions; called once after construction. */
    suspend fun prepare() {
        val hints = FormatHints(listOf(MediaType.EPUB), listOf(FileExtension(EPUB_EXTENSION)))
        val asset = assetRetriever.retrieve(file, hints).fold(
            onSuccess = { it },
            onFailure = { error ->
                // RP-083: the human sentence belongs in `userMessage`, the
                // Readium error in `cause` — they used to be the other way round,
                // so the user saw the generic damage copy while the useful detail
                // was only ever reachable through `cause.message`.
                throw AppError.Corrupt(
                    // RP-089: the sentence is resolved from the engine's own
                    // resources at the throw site; the Readium error still rides
                    // in `cause`.
                    userMessage = appContext.getString(R.string.epub_corrupt_asset),
                    cause = ErrorException(error),
                )
            },
        )
        // RP-083 (N10): ReadFlow does not decrypt DRM — that is out of scope — so
        // a book whose *content* is encrypted is refused up front with the typed
        // DRM message instead of opening into a reader that cannot render it, or
        // of reporting a protected book as a damaged one.
        if (epubProtectsContent(file)) throw AppError.Drm()
        publication = publicationOpener.open(
            asset = asset,
            credentials = password,
            allowUserInteraction = false,
        ).fold(
            onSuccess = { it },
            onFailure = { error ->
                throw when (error) {
                    // RP-083: no toolkit text reaches `userMessage`; the user gets
                    // the damage copy and the full Readium chain rides in `cause`.
                    is PublicationOpener.OpenError.Reading ->
                        AppError.Corrupt(cause = ErrorException(error))
                    is PublicationOpener.OpenError.FormatNotSupported ->
                        AppError.Unsupported()
                }
            },
        )
        if (publication.readingOrder.isEmpty()) {
            throw AppError.Corrupt(appContext.getString(R.string.epub_corrupt_empty))
        }
        positionsList = publication.positions()
        publishProgress(currentLocator)
    }

    override val toc: List<TocItem> by lazy { buildToc(publication.tableOfContents) }

    /**
     * RP-077: the navigation tree is a tree. The old one-liner mapped only the
     * root list, so every nested chapter lost its place under its parent and
     * the reader saw a flat, unreadable list of titles. [Link.children] carries
     * the nesting Readium already parsed out of the EPUB nav — we were simply
     * dropping it on the floor.
     */
    private fun buildToc(links: List<Link>): List<TocItem> = links.map { link ->
        TocItem(
            title = link.title.orEmpty(),
            location = tocLocation(link),
            children = buildToc(link.children),
        )
    }

    /** Location for one nav link: its resolved href plus the media type Readium knows. */
    private fun tocLocation(link: Link): ReadingLocation = ReadingLocation.Reflow(
        locatorJson = Locator(
            href = publication.url(link),
            mediaType = link.mediaType ?: MediaType.XHTML,
        ).toJSON().toString(),
        position = 0,
        totalProgression = 0f,
    )

    override fun currentLocation(): ReadingLocation {
        val locator = currentLocator
            ?: return ReadingLocation.Reflow(locatorJson = "", position = 0, totalProgression = 0f)
        return locator.toReadingLocation()
    }

    override suspend fun goTo(location: ReadingLocation) = withContext(Dispatchers.Default) {
        val reflow = location as? ReadingLocation.Reflow ?: return@withContext
        if (reflow.locatorJson.isEmpty()) return@withContext
        val locator = Locator.fromJSON(JSONObject(reflow.locatorJson)) ?: return@withContext
        navigator?.go(locator)
        currentLocator = locator
        // RP-077: publish only once the target is placed. A table-of-contents
        // entry carries an href (and maybe a fragment) but no position, and
        // publishing it as "page 0 of N" zeroed the bar on every jump until the
        // navigator's own report arrived — a visible reset every time the reader
        // used the TOC. The navigator publishes the real position the moment the
        // jump lands (see onLocatorChanged); until then the last known snapshot
        // stays on screen instead of a wrong one.
        if (locator.locations.position != null || locator.locations.totalProgression != null) {
            publishProgress(locator)
        }
    }

    /**
     * RP-108: reflow "pages" are Readium positions (D7) — the same list
     * [publishProgress] derives `progress.currentPage` from, so a go-to-page
     * lands exactly where the page counter says it should.
     */
    override fun locationForPage(pageIndex: Int): ReadingLocation? =
        positionsList.getOrNull(pageIndex)?.toReadingLocation()

    override suspend fun search(query: String): List<SearchHit> = withContext(Dispatchers.IO) {
        if (query.isBlank()) return@withContext emptyList()
        val iterator = publication.search(query) ?: return@withContext emptyList()
        try {
            val hits = mutableListOf<SearchHit>()
            while (hits.size < SEARCH_MAX_HITS) {
                // RP-097: a page of hits, or — per Readium's own contract —
                // success(null) once the reading order is exhausted. A
                // failure used to look identical to that and silently became
                // "this book has no matches".
                val page = iterator.next()
                page.failureOrNull()?.let { throw searchFailure(it) }
                val collection: LocatorCollection = page.getOrNull() ?: break
                for (locator in collection.locators) {
                    hits += SearchHit(
                        location = locator.toReadingLocation(),
                        excerpt = locator.text?.highlight.orEmpty()
                            .ifEmpty { locator.text?.before.orEmpty() },
                        pageLabel = positionLabel(locator),
                    )
                    if (hits.size >= SEARCH_MAX_HITS) break
                }
            }
            hits
        } finally {
            iterator.close()
        }
    }

    /**
     * RP-097: a [SearchError] is a failure, not an empty result.
     *
     * [DocumentSession.search] has no error channel (N6), so the only honest
     * way to report one is to throw the typed [AppError] the reader's failure
     * matrix already understands. [SearchError.Reading] means a chapter could
     * not be read while the search walked the spine; [SearchError.Engine]
     * wraps whatever the search implementation threw. Both used to be
     * swallowed into an empty hit list, which told the reader "no matches in
     * this book" when the truth was "the search never finished".
     */
    private fun searchFailure(error: SearchError): AppError =
        AppError.Io(cause = ErrorException(error))

    override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
        withContext(Dispatchers.Default) {
            @Suppress("USELESS_ELVIS")
            val start = locatorFromLocation(from)
            val content = publication.content(
                start ?: Locator(href = publication.url(publication.readingOrder.first()), mediaType = MediaType.XHTML),
            ) ?: return@withContext TextWindow("", from, null)
            val builder = StringBuilder()
            // RP-078: `next` is the first element *not* delivered. `content(start)`
            // is inclusive, so pointing it at the last delivered element — as this
            // used to — re-emitted that element on every resume (boundary
            // duplicate), while the builder was then cut at `maxChars` and the
            // rest of that element dropped (tail-skip). Each element now joins
            // the window only when it fits whole, and `next` stays null until
            // the book is genuinely exhausted.
            var next: ReadingLocation? = null
            for (element in content) {
                val text = (element as? Content.TextualElement)?.text ?: continue
                if (text.isEmpty()) continue
                if (builder.isNotEmpty() &&
                    builder.length + text.length + TEXT_BLOCK_SEPARATOR.length > maxChars
                ) {
                    next = element.locator.toReadingLocation()
                    break
                }
                builder.append(text).append(TEXT_BLOCK_SEPARATOR)
            }
            TextWindow(text = builder.toString(), from = from, next = next)
        }

    override suspend fun locationAfterTokens(from: ReadingLocation, tokensRead: Int): ReadingLocation? =
        withContext(Dispatchers.Default) {
            // RP-079: same guards and the same tokenizer as every other engine.
            if (tokensRead < 0) return@withContext null
            val start = locatorFromLocation(from) ?: startContentLocator()
            val content = publication.content(start) ?: return@withContext null
            var index = 0
            for (element in content) {
                val text = (element as? Content.TextualElement)?.text ?: continue
                // SpeedTiming, not `split(Regex("\\s+"))`: the speed screen counts
                // NBSP and friends as separators and Java's `\s` does not, so a
                // book containing them was counted short and the tail of the
                // budget mapped to nothing — including the final token.
                val tokens = SpeedTiming.tokenize(text)
                if (index + tokens.size > tokensRead) {
                    return@withContext element.locator.toReadingLocation()
                }
                index += tokens.size
            }
            null
        }

    override suspend fun renderRegion(page: Int, region: NormRect, scale: Float) = null

    /** F2: EPUB cover from the publication's CoverService (null when it has none). */
    override suspend fun coverBitmap(maxWidthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        val fitting = publication.coverFitting(android.util.Size(maxWidthPx, Int.MAX_VALUE))
        fitting
    }

    /**
     * F9.2: highlight decorations in the `annotations` group. Per the Decorator
     * API the group's **current state** is what gets declared, so additions and
     * removals both work by re-declaring — see [HighlightBuffer] for why the
     * state lives here rather than in the navigator (RP-071).
     */
    private val highlights = HighlightBuffer()

    override suspend fun applyHighlight(
        id: String,
        location: ReadingLocation,
        color: Int,
        style: HighlightStyle,
    ): Boolean {
        val locator = locatorFromLocation(location) ?: return false
        val decorationStyle = when (style) {
            HighlightStyle.FILL -> Decoration.Style.Highlight(tint = color, isActive = true)
            HighlightStyle.UNDERLINE -> Decoration.Style.Underline(tint = color, isActive = true)
            // ADR-006: Readium 3.3.0 ships no strike style (verified against the
            // artifact) — return false rather than drawing an underline under a
            // strike-typed annotation. The reader never asks for this on EPUB.
            HighlightStyle.STRIKE -> return false
        }
        highlights.put(
            id,
            Decoration(
                id = id,
                locator = locator,
                style = decorationStyle,
            ),
        )
        return true
    }

    override suspend fun removeHighlight(id: String) {
        highlights.remove(id)
    }

    /** Restores persisted highlights; safe before the navigator attaches. */
    suspend fun restoreHighlights(items: List<HighlightRestore>) {
        items.forEach { item ->
            applyHighlight(item.id, item.location, item.color, item.style)
        }
    }

    /**
     * Engine-internal restore payload (id + location + tint + style). FILL is
     * the default because everything persisted before RP-109 was a highlight.
     */
    internal class HighlightRestore(
        val id: String,
        val location: ReadingLocation,
        val color: Int,
        val style: HighlightStyle = HighlightStyle.FILL,
    )

    /**
     * F9.2: current text selection as an anchor location (null when none).
     */
    override suspend fun currentSelection(): ReadingLocation? {
        val locator = navigator?.currentSelection()?.locator ?: return null
        return locator.toReadingLocation()
    }

    /**
     * RP-109: the selected string when Readium's selection locator carries one
     * (`text.highlight`), else an honest null — Copy/Share/Search are then not
     * offered (ADR-006) instead of acting on text we do not have.
     */
    override suspend fun selectedText(): String? =
        navigator?.currentSelection()?.locator?.text?.highlight?.takeIf { it.isNotBlank() }

    override fun clearSelection() {
        navigator?.clearSelection()
    }

    /** Stored tap handler; read at event time so re-registration is never needed. */
    @Volatile
    private var decorationListener: ((String) -> Unit)? = null

    /** Navigator the listener is already wired to (avoids duplicate callbacks). */
    private var listenerNavigator: EpubNavigatorFragment? = null

    /**
     * F9.2: surface decoration taps (mini-menu entry point) to the host.
     * RP-071: the listener may be registered before the navigator exists — the
     * host wires it as soon as the session opens — so it is stored here and
     * attached on whichever comes second.
     */
    fun addDecorationActivatedListener(listener: (String) -> Unit) {
        decorationListener = listener
        registerDecorationListener()
    }

    private fun registerDecorationListener() {
        val navigator = navigator ?: return
        if (decorationListener == null || listenerNavigator === navigator) return
        listenerNavigator = navigator
        navigator.addDecorationListener(
            DECORATION_GROUP_ANNOTATIONS,
            object : org.readium.r2.navigator.DecorableNavigator.Listener {
                override fun onDecorationActivated(
                    event: org.readium.r2.navigator.DecorableNavigator.OnActivatedEvent,
                ): Boolean {
                    decorationListener?.invoke(event.decoration.id)
                    return true
                }
            },
        )
    }

    // ---- navigator wiring (engine-internal) -----------------------------

    /** Factory for the engine-owned navigator fragment (restores across process death). */
    fun createFragmentFactory(
        initialLocator: Locator?,
        initialPreferences: org.readium.r2.navigator.epub.EpubPreferences,
    ): FragmentFactory {
        val navigatorFactory = EpubNavigatorFactory(publication)
        val locator = initialLocator ?: currentLocator ?: startLocator()
        // Positional per the 3.3.0 signature: (Locator, List<Link>, EpubPreferences, Listener, …).
        return navigatorFactory.createFragmentFactory(
            locator,
            emptyList(),
            initialPreferences,
            navigatorListener,
        )
    }

    /** D.2: preferences for the navigator factory (initial submit may race attach). */
    fun buildInitialPreferences(): org.readium.r2.navigator.epub.EpubPreferences =
        buildPreferences(typography)

    /** Start-of-book locator for a first open (reading order is non-empty — see prepare). */
    private fun startLocator(): Locator = startContentLocator()

    suspend fun attachNavigator(navigator: EpubNavigatorFragment) {
        this.navigator = navigator
        // D.2: the user's typography applies from the very first rendered page.
        navigator.submitPreferences(buildPreferences(typography))
        registerDecorationListener()
        // RP-071: highlights restored while no navigator existed are declared now.
        highlights.attach { decorations ->
            navigator.applyDecorations(decorations, DECORATION_GROUP_ANNOTATIONS)
        }
    }

    /** D.2: last typography payload received (applied on attach, re-applied live). */
    @Volatile
    var typography: com.example.readflow.document.TypographyValues? = null
        private set

    override fun applyTypography(values: com.example.readflow.document.TypographyValues) {
        typography = values
        navigator?.submitPreferences(buildPreferences(values))
    }

    /** Maps neutral typography onto Readium EPUB preferences (3.3.0: family is a CSS string, hyphens a flag). */
    private fun buildPreferences(values: com.example.readflow.document.TypographyValues?): org.readium.r2.navigator.epub.EpubPreferences {
        if (values == null) return org.readium.r2.navigator.epub.EpubPreferences()
        val family = values.fontFamily
            ?.takeIf { it in com.example.readflow.document.TypographyValues.SUPPORTED_FONT_FAMILIES }
            ?.let { org.readium.r2.navigator.preferences.FontFamily(it) }
        return org.readium.r2.navigator.epub.EpubPreferences(
            fontFamily = family,
            fontSize = values.fontSizePercent?.let {
                it / com.example.readflow.document.TypographyValues.FONT_SIZE_BASE_PERCENT
            },
            lineHeight = values.lineHeight,
            paragraphSpacing = values.paragraphSpacing,
            pageMargins = values.pageMargins,
            textAlign = values.justify?.let { justified ->
                if (justified) {
                    org.readium.r2.navigator.preferences.TextAlign.JUSTIFY
                } else {
                    org.readium.r2.navigator.preferences.TextAlign.START
                }
            },
            hyphens = values.hyphenation,
        )
    }

    fun onLocatorChanged(locator: Locator) {
        currentLocator = locator
        publishProgress(locator)
    }

    /** Initial locator for the navigator handoff (engine-internal). */
    internal fun currentLocatorOrNull(): Locator? = currentLocator

    private val navigatorListener = object : EpubNavigatorFragment.Listener {
        override fun onJumpToLocator(locator: Locator) {
            currentLocator = locator
            publishProgress(locator)
        }

        override fun onExternalLinkActivated(url: org.readium.r2.shared.util.AbsoluteUrl) {
            // N1: the app has no INTERNET permission — surface to the UI, which
            // confirms and hands the link to the system browser (spec F4).
            host.emitExternalLink(url.toString())
        }
    }

    // ---- helpers --------------------------------------------------------

    private fun locatorFromLocation(location: ReadingLocation): Locator? = when (location) {
        is ReadingLocation.Reflow ->
            if (location.locatorJson.isEmpty()) null
            else Locator.fromJSON(JSONObject(location.locatorJson))
        is ReadingLocation.Pdf -> null
    }

    /** Default start locator (reading order non-empty — enforced in prepare). */
    private fun startContentLocator(): Locator =
        Locator(
            href = publication.url(publication.readingOrder.first()),
            mediaType = MediaType.XHTML,
        )

    private fun publishProgress(locator: Locator?) {
        // F6/D7: totalProgression drives both the percent and the derived page —
        // the locator's `position` alone left progress stuck at 0/unknown whenever
        // it was absent (CFI-only locators) or disagreed with the real progression.
        val locations = locator?.locations
        _progress.value = ProgressMath.reflowSnapshot(
            position = locations?.position,
            totalProgression = locations?.totalProgression,
            totalPositions = positionsList.size,
        )
    }

    private fun Locator.toReadingLocation(): ReadingLocation.Reflow =
        ReadingLocation.Reflow(
            locatorJson = toJSON().toString(),
            position = locations.position ?: 0,
            totalProgression = (locations.totalProgression ?: 0.0).toFloat(),
        )

    private fun positionLabel(locator: Locator): String =
        if (positionsList.isEmpty()) {
            POSITION_LABEL_UNKNOWN
        } else {
            "${(locator.locations.position ?: 0) + 1}"
        }

    override fun close() {
        // RP-080: leaving the reader closes the session but nobody removed the
        // wrapper fragment, so its navigator (and WebView) stayed attached to
        // the activity for the rest of the process — one per book opened. The
        // host is torn down first, while the publication it reads from is still
        // open.
        if (hostDelegate.isInitialized()) hostDelegate.value.uninstall()
        runCatching { publication.close() }
        // RP-071/RP-099: stop pushing to a navigator the session no longer owns.
        highlights.detach()
        listenerNavigator = null
        navigator = null
    }

    companion object {
        const val TEXT_BLOCK_SEPARATOR = "\n"
        const val SEARCH_MAX_HITS = 200
        const val EPUB_EXTENSION = "epub"

        /** Decoration group names per spec F9.2/F7/F11. */
        const val DECORATION_GROUP_ANNOTATIONS = "annotations"

        /** Label when positions are unavailable (never a fake page number, F6). */
        const val POSITION_LABEL_UNKNOWN = "—"

    }
}

/**
 * RP-071: highlight decorations as declared state, decoupled from the navigator.
 *
 * The reader restores persisted highlights the moment the session opens, while
 * the navigator only exists once the fragment's view is created — so mutations
 * routinely arrive with no navigator attached. Recording them here and declaring
 * the whole group on [attach] makes both orders converge: restore-then-attach
 * applies everything at attach time, attach-then-restore applies each change
 * live. Nothing is dropped either way.
 */
internal class HighlightBuffer {

    private val decorations = LinkedHashMap<String, Decoration>()

    /** Push target; null while no navigator is attached. */
    private var push: (suspend (List<Decoration>) -> Unit)? = null

    /** Declares the current group state to [sink], then to every later change. */
    suspend fun attach(sink: suspend (List<Decoration>) -> Unit) {
        push = sink
        sink(decorations.values.toList())
    }

    /** Stops pushing (session closed or navigator replaced); state stays authoritative. */
    fun detach() {
        push = null
    }

    /**
     * RP-099: true while there is somewhere to push.
     *
     * The sink closes over the navigator, so a buffer that never detached
     * keeps that fragment — and the WebView it owns — reachable after the
     * session that created it is gone.
     */
    internal val isPushing: Boolean get() = push != null

    suspend fun put(id: String, decoration: Decoration) {
        decorations[id] = decoration
        push?.invoke(decorations.values.toList())
    }

    suspend fun remove(id: String) {
        decorations.remove(id)
        push?.invoke(decorations.values.toList())
    }
}
