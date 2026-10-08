package com.example.readflow.feature.annotations

import android.content.Context
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.model.AnnotationType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-150 (F9.1): a row tap is the "jump to this mark" gesture — it reports
 * the tapped annotation's id, and the row's delete chip keeps its own action
 * (clicking it must NOT jump).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsJumpTest {

    @get:Rule
    val compose = createComposeRule()

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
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
        viewModel = AnnotationsViewModel(
            savedStateHandle = SavedStateHandle(mapOf("bookId" to bookId)),
            appContext = context,
            repository = annotationRepository,
            bookRepository = BookRepository(
                db.bookDao(),
                db.readingPositionDao(),
                db.annotationDao(),
                db.sessionDao(),
                db.collectionDao(),
                db,
                FileStore(context),
            ),
            fileStore = FileStore(context),
            pdfExporter = AnnotationPdfExporter(),
        )
        runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.HIGHLIGHT,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = "quotable passage",
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun rowTap_reportsTheTappedAnnotationId() {
        val jumped = mutableListOf<String>()
        compose.setContent {
            AnnotationsScreen(
                onBack = {},
                onJumpToAnnotation = { jumped += it },
                viewModel = viewModel,
            )
        }
        compose.waitForIdle()

        compose.onNodeWithText("quotable passage").performClick()

        assertEquals("exactly one jump with the row's id", 1, jumped.size)
        val rowId = jumped.single()
        assertEquals(
            "the id must be the displayed row's",
            "quotable passage",
            runBlocking { annotationRepository.get(rowId)?.quote },
        )
    }

    @Test
    fun deleteChip_deletesWithoutJumping() {
        val jumped = mutableListOf<String>()
        compose.setContent {
            AnnotationsScreen(
                onBack = {},
                onJumpToAnnotation = { jumped += it },
                viewModel = viewModel,
            )
        }
        compose.waitForIdle()
        val rowId = runBlocking { annotationRepository.observeAllTypes(bookId).first().first().id }

        compose.onNodeWithTag(ANNOTATION_DELETE_TAG_PREFIX + rowId).performClick()

        assertEquals("the delete chip must not report a jump", emptyList<String>(), jumped)
    }
}
