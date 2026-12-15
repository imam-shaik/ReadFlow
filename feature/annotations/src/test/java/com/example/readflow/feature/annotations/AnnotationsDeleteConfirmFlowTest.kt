package com.example.readflow.feature.annotations

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.ResultState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.annotations.R as AnnotationsR

/**
 * RP-156 (spec F9.6): both destructive confirmations are dialog flows —
 * deleting an annotation that carries a note/image asks first (default
 * "Delete all", and a "Keep note" escape hatch), and "Delete all in tab"
 * only executes after an explicit confirmation. Cancel must never delete.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsDeleteConfirmFlowTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var viewModel: AnnotationsViewModel
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        annotationRepository = AnnotationRepository(annotationDao = db.annotationDao())
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        runBlocking {
            seed(
                id = "h_note",
                type = AnnotationType.HIGHLIGHT,
                quote = "a quotable passage",
                noteText = "my thought",
                sortKey = 1.0,
            )
            seed(
                id = "h_plain",
                type = AnnotationType.HIGHLIGHT,
                quote = "another plain passage",
                noteText = null,
                sortKey = 2.0,
            )
            seed(
                id = "n1",
                type = AnnotationType.NOTE,
                quote = null,
                noteText = "standalone note",
                sortKey = 3.0,
            )
        }
        viewModel = AnnotationsViewModel(
            savedStateHandle = SavedStateHandle(mapOf("bookId" to bookId)),
            appContext = context,
            repository = annotationRepository,
            bookRepository = bookRepository,
            fileStore = FileStore(context),
            pdfExporter = AnnotationPdfExporter(),
        )
        compose.setContent {
            AnnotationsScreen(onBack = {}, onJumpToAnnotation = {}, viewModel = viewModel)
        }
        compose.waitForIdle()
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun rowWithAttachmentsAsksFirstAndCancelDeletesNothing() {
        awaitTag("${ANNOTATION_DELETE_TAG_PREFIX}h_note")
        compose.onNodeWithTag("${ANNOTATION_DELETE_TAG_PREFIX}h_note").performClick()

        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_attachments_title))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_cancel))
            .performClick()
        compose.waitForIdle()
        awaitRowDisplayed("a quotable passage")
        runBlocking { awaitLive("h_note") }
    }

    @Test
    fun defaultDeleteAllRemovesTheAttachmentBearingRow() {
        awaitTag("${ANNOTATION_DELETE_TAG_PREFIX}h_note")
        compose.onNodeWithTag("${ANNOTATION_DELETE_TAG_PREFIX}h_note").performClick()
        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_attachments_title))
            .assertIsDisplayed()

        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_all_confirm))
            .performClick()

        runBlocking { awaitGone("h_note") }
        compose.waitForIdle()
        compose.onNodeWithText("a quotable passage").assertDoesNotExist()
        // The default only deleted the asked-for row.
        runBlocking { awaitLive("h_plain") }
    }

    @Test
    fun keepNoteDetachesTheWritingInsteadOfDestroyingIt() {
        awaitTag("${ANNOTATION_DELETE_TAG_PREFIX}h_note")
        compose.onNodeWithTag("${ANNOTATION_DELETE_TAG_PREFIX}h_note").performClick()
        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_attachments_title))
            .assertIsDisplayed()

        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_keep_note))
            .performClick()

        // Wait for BOTH sides of the transition: the row is gone AND the
        // detached note is in the list (softDelete emits before create()).
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { st ->
                    (st.items as? ResultState.Success)?.data?.let { list ->
                        list.none { it.id == "h_note" } &&
                            list.any { it.noteText == "my thought" && it.id != "n1" }
                    } == true
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("a quotable passage").assertDoesNotExist()
        // The detached standalone note is still on screen.
        awaitRowDisplayed("my thought")
        runBlocking {
            withTimeout(5_000) {
                annotationRepository.observe(bookId, AnnotationType.NOTE).first()
                    .any { it.id != "n1" && it.noteText == "my thought" }
            }
        }
    }

    @Test
    fun deleteAllInTheTabNeedsConfirmationAndUndoBringsEveryRowBack() {
        // The destructive action is disabled until the Room-backed list has
        // produced rows. Wait for that state before clicking so the test
        // exercises the confirmation rather than a transient disabled button.
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first {
                    (it.items as? ResultState.Success)?.data?.size == 3
                }
            }
        }
        awaitTag(ANNOTATION_DELETE_ALL_TAG)
        compose.onNodeWithTag(ANNOTATION_DELETE_ALL_TAG).performClick()
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(
                context.getString(AnnotationsR.string.annotations_delete_all_title),
            ).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_all_title))
            .assertIsDisplayed()
        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_cancel))
            .performClick()
        compose.waitForIdle()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first {
                    (it.items as? ResultState.Success)?.data?.size == 3
                }
            }
        }
        awaitRowDisplayed("another plain passage")

        compose.onNodeWithTag(ANNOTATION_DELETE_ALL_TAG).performClick()
        compose.onNodeWithText(context.getString(AnnotationsR.string.annotations_delete_all_confirm))
            .performClick()

        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first { it.items is ResultState.Empty || (it.items as? ResultState.Success)?.data.isNullOrEmpty() == true }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("standalone note").assertDoesNotExist()

        viewModel.undoDelete()
        runBlocking {
            withTimeout(5_000) {
                viewModel.uiState.first {
                    (it.items as? ResultState.Success)?.data?.size == 3
                }
            }
        }
        compose.waitForIdle()
        awaitRowDisplayed("standalone note")
    }

    // ---- helpers ------------------------------------------------------------

    /**
     * The seeded rows reach the list via Room → VM → combine → compose; under
     * full-suite load the first row can miss `waitForIdle()` in setUp, so the
     * initial delete click raced a not-yet-composed control (failed once in a
     * 23-test module run, passed every isolated repeat). Poll until the exact
     * node exists before clicking — same await convention as RP-171.
     */
    private fun awaitTag(tag: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    /**
     * Robolectric's window is ~470 dp tall and this screen's chrome eats
     * ~300 dp of it, so only the first row is composed until the list
     * scrolls — assert rows by scrolling them into view first, then polling
     * until composition AND layout have settled (a dialog transition can
     * re-compose a beat before bounds are assigned).
     */
    private fun awaitRowDisplayed(text: String) {
        compose.onNode(verticalList).performScrollToNode(hasText(text))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        compose.onNodeWithText(text).assertIsDisplayed()
    }

    /** The main list — the two filter LazyRows are horizontal scrollables. */
    private val verticalList =
        androidx.compose.ui.test.SemanticsMatcher("VerticalList") { node ->
            node.config.contains(
                androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange,
            )
        }

    private suspend fun awaitLive(id: String) {
        withTimeout(5_000) {
            annotationRepository.observe(bookId, null).first().any { it.id == id }
        }
    }

    private suspend fun awaitGone(id: String) {
        withTimeout(5_000) {
            viewModel.uiState.first { state ->
                (state.items as? ResultState.Success)?.data?.none { it.id == id } == true
            }
        }
    }

    private suspend fun seed(
        id: String,
        type: AnnotationType,
        quote: String?,
        noteText: String?,
        sortKey: Double,
    ) {
        db.annotationDao().insert(
            AnnotationEntity(
                id = id,
                bookId = bookId,
                type = type.name,
                anchorJson = "{}",
                sortKey = sortKey,
                quote = quote,
                noteText = noteText,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = sortKey.toLong(),
                updatedAt = sortKey.toLong(),
                deletedAt = null,
            ),
        )
    }
}
