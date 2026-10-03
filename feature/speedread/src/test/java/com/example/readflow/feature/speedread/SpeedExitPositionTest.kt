package com.example.readflow.feature.speedread

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.Mappers
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionEntity
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The fake maps every token stop onto this fixed 1-based page. */
private const val MAPPED_PAGE1 = 51

/**
 * RP-105 (exit position end-to-end) + RP-142 (format-correct default start):
 * the speed reader persists the stop point through the awaiting flush, through
 * teardown with a dead `viewModelScope`, and it opens at the engine's own start
 * position when the book has never been opened before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SpeedExitPositionTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: SpeedFakeSession? = null
    private val store = ViewModelStore()


    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        settingsRepository = SettingsRepository(context)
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

    @Test
    fun flushExitPositionNow_persistsTheMappedStopPoint() {
        seedPosition(page0 = 10, updatedAt = 1L)
        val vm = createViewModel()
        awaitWords(vm)

        runBlocking { vm.flushExitPositionNow() }

        val row = awaitRow { it.currentPage == MAPPED_PAGE1 }
        assertNotNull("the awaiting flush must write the stop point (RP-105)", row)
        assertEquals(
            MAPPED_PAGE1,
            runBlocking { db.readingPositionDao().get(bookId) }!!.currentPage,
        )
    }

    @Test
    fun onCleared_persistsTheStopPoint_withADeadViewModelScope() {
        seedPosition(page0 = 10, updatedAt = 1L)
        createViewModel().let { vm ->
            awaitWords(vm)
            store.clear()
        }

        val row = awaitRow(timeoutMs = 5_000) { it.currentPage == MAPPED_PAGE1 }
        assertNotNull("teardown must land the stop point (RP-105)", row)
        awaitCondition("the session must be closed (RP-105)") { session().closed }
    }

    @Test
    fun opensAtTheSavedLocation_whenOneExists() {
        seedPosition(page0 = 10, updatedAt = 1L)
        createViewModel().let { vm -> awaitWords(vm) }

        assertEquals(
            "speed reading must start where the reader stopped (RP-105)",
            ReadingLocation.Pdf(page = 10),
            session().textWindowFrom,
        )
    }

    @Test
    fun opensAtTheEngineStart_whenTheBookWasNeverOpened() {
        // No position row at all — the engine's own start is the only
        // format-correct default (RP-142: never assume Pdf(0) for an EPUB).
        val vm = createViewModel(reflowStart = true)
        awaitWords(vm)

        assertEquals(
            "a reflowable book must start at its own locator, not at a PDF page",
            session().engineStart,
            session().textWindowFrom,
        )
    }

    // ---- helpers ------------------------------------------------------------

    private fun session(): SpeedFakeSession =
        fake ?: error("the engine session was never opened")

    private fun createViewModel(reflowStart: Boolean = false): SpeedViewModel {
        val start: ReadingLocation =
            if (reflowStart) ReadingLocation.Reflow(locatorJson = "{}", position = 0, totalProgression = 0f)
            else ReadingLocation.Pdf(page = 0)
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                fake = SpeedFakeSession(bookId, start)
                return SpeedViewModel(
                    savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                    bookRepository = bookRepository,
                    settingsRepository = settingsRepository,
                    annotationRepository = AnnotationRepository(db.annotationDao()),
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

    private fun awaitCondition(message: String, timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(25)
        }
        throw AssertionError(message)
    }

    private fun awaitRow(
        timeoutMs: Long = 3_000,
        predicate: (ReadingPositionEntity) -> Boolean,
    ): ReadingPositionEntity? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var row: ReadingPositionEntity? = null
        while (System.currentTimeMillis() < deadline) {
            row = runBlocking { db.readingPositionDao().get(bookId) }
            if (row != null && predicate(row)) return row
            Thread.sleep(25)
        }
        return row
    }

    private fun seedPosition(page0: Int, updatedAt: Long) {
        runBlocking {
            db.readingPositionDao().upsert(
                ReadingPositionEntity(
                    bookId = bookId,
                    locationJson = Mappers.locationToJson(ReadingLocation.Pdf(page = page0)),
                    currentPage = page0 + 1,
                    fraction = 0f,
                    furthestPage = page0 + 1,
                    updatedAt = updatedAt,
                ),
            )
        }
    }

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Speed Book",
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

    /** N6-contract fake: records where the window started and maps stops. */
    private class SpeedFakeSession(
        override val bookId: String,
        val engineStart: ReadingLocation,
    ) : DocumentSession {
        var closed: Boolean = false
        var textWindowFrom: ReadingLocation? = null

        private var location: ReadingLocation = engineStart
        private val _progress = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = 100, fraction = 0f),
        )

        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()

        override fun currentLocation(): ReadingLocation = location

        override suspend fun goTo(location: ReadingLocation) {
            this.location = location
        }

        override suspend fun search(query: String): List<SearchHit> = emptyList()

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow {
            textWindowFrom = from
            return TextWindow(text = SAMPLE_TEXT, from = from, next = null)
        }

        override suspend fun locationAfterTokens(from: ReadingLocation, tokensRead: Int): ReadingLocation =
            when (from) {
                is ReadingLocation.Pdf -> ReadingLocation.Pdf(page = MAPPED_PAGE1 - 1)
                is ReadingLocation.Reflow -> from
            }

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

        override fun close() {
            closed = true
        }

        private companion object {
            const val SAMPLE_TEXT = "One two three four five six seven."
        }
    }
}
