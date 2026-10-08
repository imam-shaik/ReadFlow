package com.example.readflow.feature.annotations

import android.content.Context
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import com.example.readflow.feature.annotations.R as AnnotationsR

/**
 * RP-144 (F9.6): a finished export tells the reader where it went - the
 * screen's `exportReady` effect must put the "Export saved" message on the
 * snackbar host, not stay silent. The destination is a registered shadow
 * stream so the SAF copy succeeds deterministically under Robolectric.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsExportSnackbarTest {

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
    fun exportSaved_showsTheDoneMessageOnTheSnackbar() {
        val destination = Uri.parse("content://readflow.test/export.json")
        shadowOf(context.contentResolver)
            .registerOutputStream(destination, ByteArrayOutputStream())

        // Freeze the compose clock: the effect calls showSnackbar and only
        // consumes exportReady afterwards, and the default snackbar timeout
        // must not tick the bar away before the assertion.
        compose.mainClock.autoAdvance = false
        viewModel.exportJson(destination)
        runBlocking {
            withTimeout(10_000) {
                viewModel.uiState.first { it.exportReady != null }
            }
        }

        compose.mainClock.advanceTimeBy(1_000)
        compose
            .onNodeWithText(context.getString(AnnotationsR.string.annotations_export_done))
            .assertIsDisplayed()

        compose.mainClock.autoAdvance = true
        compose.mainClock.advanceTimeBy(60_000)
        compose.waitForIdle()
    }
}
