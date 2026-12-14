package com.example.readflow.feature.annotations

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.annotations.R as AnnotationsR

/**
 * RP-176: annotation type labels must come from resources — the screen used
 * to derive them from `AnnotationType.name` (English-only, untranslatable).
 * One annotation per type is seeded; each row must show its resource label.
 *
 * Robolectric's window only composes the first row until the list scrolls
 * (see AnnotationsDeleteConfirmFlowTest.awaitRowDisplayed), so every
 * assertion scrolls its row into view and is scoped to that row's merged
 * node via the unique quote.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsTypeLabelTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var viewModel: AnnotationsViewModel
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val annotationRepository = AnnotationRepository(annotationDao = db.annotationDao())
        val bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        runBlocking {
            var sortKey = 1.0
            AnnotationType.entries.forEach { type ->
                db.annotationDao().insert(
                    AnnotationEntity(
                        id = "row_${type.name}",
                        bookId = bookId,
                        type = type.name,
                        anchorJson = "{}",
                        sortKey = sortKey,
                        quote = "quote for ${type.name}",
                        noteText = null,
                        color = null,
                        mediaPath = null,
                        label = null,
                        createdAt = sortKey.toLong(),
                        updatedAt = sortKey.toLong(),
                        deletedAt = null,
                    ),
                )
                sortKey += 1.0
            }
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
    fun everyTypeRowShowsItsResourceLabel() {
        AnnotationType.entries.forEach { type ->
            val label = context.getString(labelRes(type))
            val quote = "quote for ${type.name}"
            compose.onNode(verticalList).performScrollToNode(hasText(quote))
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText(quote).fetchSemanticsNodes().isNotEmpty()
            }
            compose.waitForIdle()
            // Scope to the row's merged node so the singular label cannot
            // collide with anything else in the tree.
            val row = compose.onNodeWithText(quote)
            row.assertIsDisplayed()
            row.assert(hasText(label))
        }
    }

    private fun labelRes(type: AnnotationType): Int = when (type) {
        AnnotationType.HIGHLIGHT -> AnnotationsR.string.annotations_type_highlight
        AnnotationType.UNDERLINE -> AnnotationsR.string.annotations_type_underline
        AnnotationType.STRIKE -> AnnotationsR.string.annotations_type_strike
        AnnotationType.NOTE -> AnnotationsR.string.annotations_type_note
        AnnotationType.IMAGE -> AnnotationsR.string.annotations_type_image
        AnnotationType.CROP -> AnnotationsR.string.annotations_type_crop
        AnnotationType.BOOKMARK -> AnnotationsR.string.annotations_type_bookmark
        AnnotationType.OBJECT -> AnnotationsR.string.annotations_type_object
    }

    /** The main list — the filter LazyRows are horizontal scrollables. */
    private val verticalList =
        SemanticsMatcher("VerticalList") { node ->
            node.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        }
}
