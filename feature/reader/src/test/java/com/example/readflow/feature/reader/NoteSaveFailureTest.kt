package com.example.readflow.feature.reader

import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.AnnotationJumpBus
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.data.repository.SessionRecorder
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.HighlightStyle
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.IndexState
import com.example.readflow.model.NormRect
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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-157 (F9.3): a failed mark-note write never shows the note as saved —
 * the optimistic UI must roll back so the editor (and its Retry) can tell
 * the truth about persistence.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteSaveFailureTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var sessionRecorder: SessionRecorder
    private lateinit var appScope: CoroutineScope
    private var fake: FakeSession? = null
    private val store = ViewModelStore()

    private val bookId = "b1"

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        annotationRepository = AnnotationRepository(db.annotationDao())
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
        runCatching { db.close() }
        Dispatchers.resetMain()
    }

    @Test
    fun aFailedUpdate_neverShowsTheNoteAsSaved() = runBlocking {
        val mark = annotationRepository.create(
            bookId = bookId,
            type = AnnotationType.HIGHLIGHT,
            anchorJson = "{}",
            sortKey = 1.0,
            quote = "marked words",
        )
        val vm = createViewModel()

        // Every write now fails: the database is gone.
        db.close()
        vm.saveMarkNote(mark, "draft note")

        assertNull(
            "a failed save must roll the optimistic note back, not lie to the editor",
            vm.selectedMark.value?.noteText,
        )
    }

    // ---- harness (ReaderMarkTapTest pattern) -------------------------------

    private fun createViewModel(): ReaderViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T = ReaderViewModel(
                savedStateHandle = androidx.lifecycle.SavedStateHandle(mapOf("bookId" to bookId)),
                appContext = ApplicationProvider.getApplicationContext<Context>(),
                bookRepository = BookRepository(
                    db.bookDao(),
                    db.readingPositionDao(),
                    db.annotationDao(),
                    db.sessionDao(),
                    db.collectionDao(),
                    db,
                    FileStore(ApplicationProvider.getApplicationContext<Context>()),
                ),
                annotationRepository = annotationRepository,
                engineFactory = DocumentEngineFactory { _, _ -> Result.success(fakeSession()) },
                sessionRecorder = sessionRecorder,
                settingsRepository = settingsRepository,
                annotationJumpBus = AnnotationJumpBus(),
                fileStore = FileStore(ApplicationProvider.getApplicationContext<Context>()),
                appScope = appScope,
            ) as T
        }
        return ViewModelProvider(store, factory)[ReaderViewModel::class.java]
    }

    private fun seedBook() = BookEntity(
        id = bookId,
        title = "Note Failure Book",
        author = null,
        format = "PDF",
        sha256 = "hash-b1",
        sizeBytes = 1L,
        storedPath = "/b1.pdf",
        readablePath = null,
        coverPath = null,
        totalPages = 40,
        totalWords = 8_000,
        status = "READING",
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY.name,
        indexProgress = null,
        indexProgressTotal = null,
    )

    /** N6-contract fake: enough of a session for the reader to reach Ready. */
    private class FakeSession(
        override val bookId: String,
    ) : DocumentSession {
        private val _progress = MutableStateFlow(ProgressSnapshot(currentPage = 1, totalPages = 40, fraction = 0f))
        override val progress: StateFlow<ProgressSnapshot> = _progress
        override val toc: List<TocItem> = emptyList()
        override fun currentLocation(): ReadingLocation = ReadingLocation.Pdf(page = 0)
        override suspend fun goTo(location: ReadingLocation) = Unit
        override suspend fun search(query: String): List<SearchHit> = emptyList()
        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "Marked.", from = from, next = null)
        override suspend fun renderRegion(page: Int, region: NormRect, scale: Float) = null
        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: HighlightStyle,
        ): Boolean = true
        override suspend fun removeHighlight(id: String) = Unit
        override fun close() = Unit
    }

    private fun fakeSession(): FakeSession =
        fake ?: FakeSession(bookId).also { fake = it }
}
