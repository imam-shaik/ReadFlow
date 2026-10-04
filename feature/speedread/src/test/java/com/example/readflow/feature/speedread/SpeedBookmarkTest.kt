package com.example.readflow.feature.speedread

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-114 - F11's "bookmark current word": the token under the reader is written
 * into the same `AnnotationRepository` the Annotation Center reads, so it comes
 * back with the book-wide display number (D9), a decodable F9 anchor and the
 * word as its quote.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedBookmarkTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: BookmarkFakeSession? = null
    private val store = ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            ReadFlowDatabase::class.java,
        )
            .allowMainThreadQueries()
            .build()
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(ApplicationProvider.getApplicationContext()),
        )
        settingsRepository = SettingsRepository(ApplicationProvider.getApplicationContext())
        annotationRepository = AnnotationRepository(db.annotationDao())
        appScope = CoroutineScope(UnconfinedTestDispatcher())
            sessionRecorder = SessionRecorder(
                sessionDao = db.sessionDao(),
                dailyStatDao = db.dailyStatDao(),
                goalDao = db.goalDao(),
                appScope = appScope,
            )
        runBlocking { db.bookDao().insert(seedBook()) }
    }

    @After
    fun tearDown() {
        store.clear()
        db.close()
        Dispatchers.resetMain()
    }

    // ---- RP-114: repo round-trip --------------------------------------------

    @Test
    fun bookmarkCurrentWord_persistsTheWordWithADecodableAnchor() = runBlocking {
        val vm = readyViewModel()
        val word = vm.state.value.words[0]

        vm.bookmarkCurrentWord()
        awaitLiveBookmarks(1)
        val live = annotationRepository.observe(bookId, AnnotationType.BOOKMARK).first()

        assertEquals(1, live.size)
        val bookmark = live.first()
        assertEquals(word, bookmark.quote)
        assertEquals(1, bookmark.displayNumber)
        assertEquals(AnnotationType.BOOKMARK, bookmark.type)
        // F9.8 (RP-126): labelled with the chapter the word sits in - the fake
        // outline starts the book at page 0 with "Intro" - never a page key.
        assertEquals("Intro", bookmark.label)
        assertEquals(0, Mappers.pdfAnchorFromJson(bookmark.anchorJson).page)

        // Single-fetch round-trip: same row, same global number (RP-008).
        val reloaded = annotationRepository.get(bookmark.id)
        assertEquals(bookmark.id, reloaded?.id)
        assertEquals(bookmark.displayNumber, reloaded?.displayNumber)
        assertEquals(word, reloaded?.quote)
    }

    @Test
    fun bookmarkCurrentWord_pressingTheSameWordAgainRemovesIt() = runBlocking {
        val vm = readyViewModel()

        vm.bookmarkCurrentWord()
        awaitLiveBookmarks(1)
        vm.bookmarkCurrentWord()
        awaitLiveBookmarks(0)

        assertTrue(
            "the second press must soft-delete, not leave a live row",
            annotationRepository.observe(bookId, AnnotationType.BOOKMARK).first().isEmpty(),
        )
    }

    @Test
    fun bookmarkCurrentWord_anotherWordIsASecondAnnotationWithItsOwnNumber() = runBlocking {
        val vm = readyViewModel()

        vm.bookmarkCurrentWord()
        awaitLiveBookmarks(1)
        vm.nextWord()
        vm.bookmarkCurrentWord()
        awaitLiveBookmarks(2)

        val live = annotationRepository.observe(bookId, AnnotationType.BOOKMARK).first()
        assertEquals(
            "one contiguous per-book sequence across words (D9)",
            listOf(1, 2),
            live.map { it.displayNumber },
        )
        assertEquals(
            "the two bookmarks hold different tokens",
            listOf(vm.state.value.words[0], vm.state.value.words[1]),
            live.sortedBy { it.displayNumber }.map { it.quote },
        )
    }

    // ---- RP-114: the control's pressed state --------------------------------

    @Test
    fun state_bookmarkedFollowsTheCurrentWord() {
        val vm = readyViewModel()

        vm.bookmarkCurrentWord()
        awaitBookmarked(vm, true)

        vm.nextWord()
        awaitBookmarked(vm, false)

        vm.previousWord()
        awaitBookmarked(vm, true)
    }

    // ---- helpers ------------------------------------------------------------

    private fun readyViewModel(): SpeedViewModel {
        val vm = createViewModel()
        awaitWords(vm)
        return vm
    }

    private fun createViewModel(): SpeedViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                fake = BookmarkFakeSession(
                    bookId,
                    ReadingLocation.Pdf(page = 0),
                    toc = listOf(TocItem("Intro", ReadingLocation.Pdf(page = 0))),
                )
                return SpeedViewModel(
                    savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                    bookRepository = bookRepository,
                    settingsRepository = settingsRepository,
                    annotationRepository = annotationRepository,
                    engineFactory = DocumentEngineFactory { _, _ -> Result.success(fake!!) },
                    sessionRecorder = sessionRecorder,
                    appScope = appScope,
                ) as T
            }
        }
        return ViewModelProvider(store, factory)[SpeedViewModel::class.java]
    }

    private fun awaitWords(vm: SpeedViewModel, timeoutMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (vm.state.value.words.isNotEmpty()) return
            Thread.sleep(25)
        }
        throw AssertionError("speed reader never loaded text: ${vm.state.value.message}")
    }

    private suspend fun awaitLiveBookmarks(expected: Int, timeoutMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (annotationRepository.observe(bookId, AnnotationType.BOOKMARK).first().size == expected) {
                return
            }
            Thread.sleep(25)
        }
        throw AssertionError("expected $expected live bookmarks, the repo never settled")
    }

    private fun awaitBookmarked(vm: SpeedViewModel, expected: Boolean, timeoutMs: Long = 5_000) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (vm.state.value.bookmarked == expected) return
            Thread.sleep(25)
        }
        throw AssertionError("state.bookmarked never became $expected (index=${vm.state.value.index})")
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Bookmark Book",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 100,
        totalWords = 25_000,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    private class BookmarkFakeSession(
        override val bookId: String,
        start: ReadingLocation,
        override val toc: List<TocItem> = emptyList(),
    ) : DocumentSession {
        private var location: ReadingLocation = start
        private val _progress = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = 100, fraction = 0f),
        )

        override val progress: StateFlow<ProgressSnapshot> = _progress

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
        }

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = BOOKMARK_FIXTURE, from = from, next = null)

        override suspend fun renderRegion(
            page: Int,
            region: com.example.readflow.model.NormRect,
            scale: Float,
        ) = null

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: com.example.readflow.document.HighlightStyle,
        ): Boolean = true

        override suspend fun removeHighlight(id: String) = Unit

        override fun close() = Unit
    }

    private companion object {
        const val BOOKMARK_FIXTURE = "One two three. Four five six.\n\nPara two here. End of it."
    }
}
