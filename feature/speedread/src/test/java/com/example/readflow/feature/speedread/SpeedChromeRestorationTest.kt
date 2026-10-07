package com.example.readflow.feature.speedread

import android.content.Context
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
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
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.example.readflow.feature.speedread.R as SpeedR

/**
 * RP-131 — the `rememberSaveable` half of the row.
 *
 * The speed screen's only composition-local chrome is the comprehension dialog:
 * whether it is open, and where the reader has left the slider before deciding
 * to save. Neither is ViewModel state, so an activity recreation throws both
 * away unless they are in the saved instance state. [StateRestorationTester]
 * does exactly what rotation does — save the instance state, dispose the
 * composition, compose it again from the saved bundle — against the real
 * [SpeedReadingScreen] and a real [SpeedViewModel].
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SpeedChromeRestorationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val restorationTester = StateRestorationTester(composeRule)

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var appScope: CoroutineScope
    private lateinit var sessionRecorder: SessionRecorder
    private var fake: ChromeFakeSession? = null
    private val store = ViewModelStore()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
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

    // ---- RP-131: chrome across a rotation ----------------------------------

    @Test
    fun anOpenComprehensionDialog_keepsItsHalfRatedDraftAcrossARotation() {
        val vm = readyViewModel()
        restorationTester.setContent { SpeedReadingScreen(onBack = {}, viewModel = vm) }

        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_rate))
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_title))
            .assertIsDisplayed()

        // Move the draft off its default (100 is the top of the range, so the
        // drag has to run leftward) — a draft that never leaves the default
        // would make the assertions below pass whether it survived or not.
        // Coordinates are spelled out rather than left to swipeLeft(), whose
        // defaults start the gesture on top of the thumb at the far right.
        composeRule
            .onNode(hasContentDescription(string(SpeedR.string.speed_comprehension_slider_desc)))
            .performTouchInput {
                down(center)
                moveTo(Offset(center.x - DRAG_PX_LEFT, center.y))
                up()
            }
        composeRule.waitForIdle()

        val draftBefore = draftText()
        assertNotEquals(
            "the drag must move the draft off its default, or this test proves nothing",
            string(SpeedR.string.speed_comprehension_format, DEFAULT_COMPREHENSION_PERCENT),
            draftBefore,
        )

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_title))
            .assertIsDisplayed()
        assertEquals(
            "the reader's half-rated draft is what comes back, not the default",
            draftBefore,
            draftText(),
        )
        assertNotEquals(
            "and it is still not the default the dialog opens with",
            string(SpeedR.string.speed_comprehension_format, DEFAULT_COMPREHENSION_PERCENT),
            draftText(),
        )
    }

    @Test
    fun aClosedComprehensionDialog_staysClosedAcrossARotation() {
        val vm = readyViewModel()
        restorationTester.setContent { SpeedReadingScreen(onBack = {}, viewModel = vm) }

        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_rate))
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_title))
            .assertIsDisplayed()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_cancel))
            .performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_title))
            .assertDoesNotExist()
        composeRule
            .onNodeWithText(string(SpeedR.string.speed_comprehension_rate))
            .assertIsDisplayed()
    }

    // ---- helpers ------------------------------------------------------------

    private fun string(id: Int, vararg args: Any): String = context.getString(id, *args)

    /**
     * The dialog's own draft line — "Comprehension 73%". It is the only node in
     * the tree matching that shape: the honesty row behind the dialog still
     * reads "Comprehension not rated" until a rating is saved, and nothing else
     * on the screen prints a bare percentage.
     */
    private fun draftText(): String {
        val matcher = SemanticsMatcher("draft percent") { node ->
            node.config.getOrElseNullable(SemanticsProperties.Text) { null }
                ?.any { it.text.matches(Regex("""Comprehension \d+%""")) } == true
        }
        composeRule.onAllNodes(matcher).assertCountEquals(1)
        return composeRule.onAllNodes(matcher)[0].fetchSemanticsNode()
            .config[SemanticsProperties.Text][0].text
    }

    private fun readyViewModel(): SpeedViewModel {
        val vm = createViewModel()
        awaitWords(vm)
        vm.clockMs = { mainDispatcher.scheduler.currentTime }
        return vm
    }

    private fun createViewModel(): SpeedViewModel {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                fake = ChromeFakeSession(bookId, ReadingLocation.Pdf(page = 0))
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

    private fun seedBook() = com.example.readflow.data.local.BookEntity(
        id = bookId,
        title = "Chrome Book",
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

    private class ChromeFakeSession(
        override val bookId: String,
        start: ReadingLocation,
    ) : DocumentSession {
        private var location: ReadingLocation = start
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

        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = CHROME_FIXTURE, from = from, next = null)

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
        const val CHROME_FIXTURE = "One two three. Four five six."

        /**
         * How far the draft slider is dragged off its default (100, the top of
         * the range). Large enough to land away from 100 whether the track is a
         * few hundred pixels wide or Robolectric renders it narrower — the drag
         * simply clamps at the left end if it overshoots, and any value other
         * than the default proves the draft is the composition's to keep.
         */
        const val DRAG_PX_LEFT = 300f
    }
}
