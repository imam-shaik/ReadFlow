package com.example.readflow.feature.annotations

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil.EventListener
import coil.ImageLoader
import coil.compose.LocalImageLoader
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.AppError
import com.example.readflow.model.ResultState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64
import com.example.readflow.feature.annotations.R as AnnotationsR

/**
 * RP-188 (spec 4.1): a failed load must say so - error title + the real
 * reason - instead of borrowing the empty-state copy, and an attached
 * image/crop capture must announce itself to TalkBack instead of staying
 * silent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsErrorStateTest {

    @get:Rule
    val compose = createComposeRule()

    /**
     * Standard, not unconfined: [imageAttachmentRow_announcesItsPreviewToTalkBack]
     * composes Coil's AsyncImage, and an unconfined main dispatcher would let
     * Coil resume *inline on its own background thread* — where
     * `LifecycleRegistry.removeObserver` throws, poisoning the shared test
     * scheduler and failing whichever test enters next with
     * `UncaughtExceptionsBeforeTest`. Queued dispatch puts that completion
     * back on Robolectric's main thread, where Coil expects it.
     */
    private val mainDispatcher = StandardTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var context: Context
    private var viewModel: AnnotationsViewModel? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        annotationRepository = AnnotationRepository(annotationDao = db.annotationDao())
    }

    @After
    fun tearDown() {
        // Stop the VM's collectors before the in-memory DB goes away, so no
        // flow emission races the close and leaks into the next test class.
        viewModel?.viewModelScope?.cancel()
        viewModel = null
        db.close()
        FileStore(context).annotationsDir.deleteRecursively()
        Dispatchers.resetMain()
    }

    @Test
    fun errorState_showsTheErrorTitleAndTheRealReason_notTheEmptyCopy() {
        compose.setContent {
            MaterialTheme {
                AnnotationsResultBody(
                    items = ResultState.Error(AppError.Io(), retryable = false),
                    onJumpToAnnotation = {},
                    onRowDelete = {},
                )
            }
        }
        compose.waitForIdle()

        compose
            .onNodeWithText(context.getString(AnnotationsR.string.annotations_error_title))
            .assertIsDisplayed()
        compose.onNodeWithText(AppError.Io().userMessage).assertIsDisplayed()
        compose
            .onNodeWithText(context.getString(AnnotationsR.string.annotations_empty_title))
            .assertDoesNotExist()
    }

    @Test
    fun unsupportedState_keepsTheErrorTitle_andShowsItsReason() {
        compose.setContent {
            MaterialTheme {
                AnnotationsResultBody(
                    items = ResultState.Unsupported("This book format has no annotations list."),
                    onJumpToAnnotation = {},
                    onRowDelete = {},
                )
            }
        }
        compose.waitForIdle()

        compose
            .onNodeWithText(context.getString(AnnotationsR.string.annotations_error_title))
            .assertIsDisplayed()
        compose
            .onNodeWithText("This book format has no annotations list.")
            .assertIsDisplayed()
    }

    @Test
    fun permissionDeniedState_keepsTheErrorTitle_andTheHonestBody() {
        compose.setContent {
            MaterialTheme {
                AnnotationsResultBody(
                    items = ResultState.PermissionDenied("storage"),
                    onJumpToAnnotation = {},
                    onRowDelete = {},
                )
            }
        }
        compose.waitForIdle()

        compose
            .onNodeWithText(context.getString(AnnotationsR.string.annotations_error_title))
            .assertIsDisplayed()
        compose
            .onNodeWithText(context.getString(AnnotationsR.string.annotations_error_body))
            .assertIsDisplayed()
    }

    /**
     * Coil 2.7's singleton `AsyncImage` has no `ImageLoader` parameter, so the
     * deprecated `LocalImageLoader` provider is the only way to observe the
     * real load result. It is used in this test only; production code keeps
     * the app's single shared loader.
     */
    @Suppress("DEPRECATION")
    @Test
    fun legacyCaptureAndUnreadablePayload_areBothVisibleAndAccessible() {
        val quote = "legacy capture with unreadable payload"
        val preview = context.getString(AnnotationsR.string.annotations_attachment_preview_cd)
        val readOnlyMessage = context.getString(
            AnnotationsR.string.annotations_object_read_only_malformed,
        )
        // A REAL capture: the row points at a valid PNG inside app-private
        // storage, so the preview really loads instead of only exposing the
        // semantics node of a failed request.
        val capture = File(FileStore(context).annotationsDir, "legacy-capture.png").apply {
            parentFile?.mkdirs()
            writeBytes(Base64.getDecoder().decode(VALID_PNG_BASE64))
        }
        assertNotNull(
            "the fixture must be a decodable image",
            BitmapFactory.decodeFile(capture.absolutePath),
        )
        runBlocking {
            db.annotationDao().insert(
                AnnotationEntity(
                    id = "combined",
                    bookId = bookId,
                    type = AnnotationType.IMAGE.name,
                    anchorJson = "{}",
                    sortKey = 1.0,
                    quote = quote,
                    noteText = null,
                    color = null,
                    mediaPath = capture.absolutePath,
                    label = null,
                    createdAt = 1L,
                    updatedAt = 1L,
                    deletedAt = null,
                    objectPayloadJson = "not-json",
                ),
            )
        }
        val vm = AnnotationsViewModel(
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
        viewModel = vm
        // The test loader records the load result, so the assertion proves the
        // preview really decoded the capture.
        val loadResults = java.util.concurrent.CopyOnWriteArrayList<String>()
        val loader = ImageLoader.Builder(context)
            .eventListener(object : EventListener {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    loadResults += "success"
                }

                override fun onError(request: ImageRequest, result: ErrorResult) {
                    loadResults += "error"
                }
            })
            .build()
        try {
            compose.setContent {
                CompositionLocalProvider(LocalImageLoader provides loader) {
                    AnnotationsScreen(onBack = {}, onJumpToAnnotation = {}, viewModel = vm)
                }
            }

            compose.waitUntil(timeoutMillis = 10_000) {
                mainDispatcher.scheduler.advanceUntilIdle()
                compose.onAllNodes(
                    hasContentDescription(preview),
                    useUnmergedTree = true,
                ).fetchSemanticsNodes().isNotEmpty() &&
                    compose.onAllNodesWithText(
                        readOnlyMessage,
                        useUnmergedTree = true,
                    ).fetchSemanticsNodes().isNotEmpty() &&
                    loadResults.isNotEmpty()
            }

            assertEquals(
                "the capture must really load, not fail",
                listOf("success"),
                loadResults.toList(),
            )
            compose.onNodeWithContentDescription(preview, useUnmergedTree = true).assertExists()
            compose.onNodeWithText(readOnlyMessage, useUnmergedTree = true).assertExists()
            compose.onNodeWithText(quote).assertIsDisplayed()
        } finally {
            loader.shutdown()
        }
    }

    @Test
    fun imageAttachmentRow_announcesItsPreviewToTalkBack() {
        // Seed before the VM exists so its first emission already has the row.
        runBlocking {
            annotationRepository.create(
                bookId = bookId,
                type = AnnotationType.IMAGE,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = null,
                mediaPath = "/missing/attachment.png",
            )
        }
        val vm = AnnotationsViewModel(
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
        viewModel = vm
        compose.setContent {
            AnnotationsScreen(onBack = {}, onJumpToAnnotation = {}, viewModel = vm)
        }

        val preview = context.getString(AnnotationsR.string.annotations_attachment_preview_cd)
        // Room's flow emits off the main dispatcher, and the VM's collectors
        // now sit on the queued main test dispatcher, so each wait round pumps
        // that scheduler before the list is inspected again.
        compose.waitUntil(timeoutMillis = 5_000) {
            mainDispatcher.scheduler.advanceUntilIdle()
            compose
                .onAllNodes(
                    hasContentDescription(preview),
                    useUnmergedTree = true,
                )
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        // The Image node keeps its own semantics in the unmerged tree...
        compose.onNodeWithContentDescription(preview, useUnmergedTree = true).assertExists()
        // ...and the merged row label names the attachment for TalkBack.
        compose.onNodeWithContentDescription(preview, substring = true).assertIsDisplayed()
    }

    private companion object {
        /**
         * A real 1x1 PNG. The fixture must be a decodable image, otherwise the
         * capture test would only prove that a failed request still exposes a
         * semantics node.
         */
        const val VALID_PNG_BASE64 =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg=="
    }
}
