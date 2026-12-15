package com.example.readflow.feature.annotations

import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.AnnotationEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.AnnotationPdfExporter
import com.example.readflow.data.repository.AnnotationRepository
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.model.AnnotationType
import com.example.readflow.model.NormRect
import com.example.readflow.model.ResultState
import com.example.readflow.model.annotation.AnnotationObjectCodec
import com.example.readflow.model.annotation.AnnotationObjectEnvelope
import com.example.readflow.model.annotation.ShapeKind
import com.example.readflow.model.annotation.ShapeObject
import com.example.readflow.model.annotation.ShapeStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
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
import com.example.readflow.feature.annotations.R as AnnotationsR

/**
 * Phase 15: unusable OBJECT payloads must remain visible in the Annotation
 * Center as clearly read-only rows. The core codec distinguishes missing,
 * malformed, and newer-schema data; each outcome gets a distinct explanation.
 * A supported object stays an ordinary row with its existing D9 number.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsObjectPayloadReadOnlyTest {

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
            seedAnnotation(
                id = "object-missing",
                type = AnnotationType.OBJECT,
                quote = "object with missing payload",
                payload = null,
                sortKey = 1.0,
            )
            seedAnnotation(
                id = "object-malformed",
                type = AnnotationType.OBJECT,
                quote = "object with malformed payload",
                payload = "not-json",
                sortKey = 2.0,
            )
            seedAnnotation(
                id = "object-v2",
                type = AnnotationType.OBJECT,
                quote = "object with newer payload",
                payload = """{"schemaVersion":2,"objects":[]}""",
                sortKey = 3.0,
            )
            seedAnnotation(
                id = "object-supported",
                type = AnnotationType.OBJECT,
                quote = "object with supported payload",
                payload = supportedPayload,
                sortKey = 4.0,
                noteText = "ordinary object note",
            )
            seedAnnotation(
                id = "legacy-image-unsupported",
                type = AnnotationType.IMAGE,
                quote = "legacy image with newer payload",
                payload = """{"schemaVersion":99,"objects":[]}""",
                sortKey = 5.0,
            )
            seedAnnotation(
                id = "legacy-image-malformed",
                type = AnnotationType.IMAGE,
                quote = "legacy image with malformed payload",
                payload = "not-json",
                sortKey = 6.0,
            )
            seedAnnotation(
                id = "image-without-payload",
                type = AnnotationType.IMAGE,
                quote = "ordinary image without payload",
                payload = null,
                sortKey = 7.0,
            )
            seedAnnotation(
                id = "legacy-image-supported",
                type = AnnotationType.IMAGE,
                quote = "legacy image with supported payload",
                payload = supportedPayload,
                sortKey = 8.0,
            )
            seedAnnotation(
                id = "object-too-large",
                type = AnnotationType.OBJECT,
                quote = "object with oversized payload",
                payload = "x".repeat(AnnotationObjectCodec.MAX_RAW_JSON_BYTES + 1),
                sortKey = 9.0,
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
        viewModel.viewModelScope.cancel()
        compose.waitForIdle()
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun missingPayload_isVisibleAsReadOnlyWithAMissingDataExplanation() {
        assertReadOnlyRow(
            quote = "object with missing payload",
            message = context.getString(AnnotationsR.string.annotations_object_read_only_missing),
        )
    }

    @Test
    fun malformedPayload_isVisibleAsReadOnlyWithAMalformedDataExplanation() {
        assertReadOnlyRow(
            quote = "object with malformed payload",
            message = context.getString(AnnotationsR.string.annotations_object_read_only_malformed),
        )
    }

    @Test
    fun unsupportedV2Payload_isVisibleAsReadOnlyWithANewerFormatExplanation() {
        assertReadOnlyRow(
            quote = "object with newer payload",
            message = context.getString(AnnotationsR.string.annotations_object_read_only_unsupported),
        )
    }

    @Test
    fun oversizedPayload_isVisibleAsReadOnlyWithASizeExplanation() {
        assertReadOnlyRow(
            quote = "object with oversized payload",
            message = context.getString(AnnotationsR.string.annotations_object_read_only_too_large),
        )
    }

    @Test
    fun legacyImageWithUnsupportedPayload_isVisibleAsReadOnly() {
        assertReadOnlyRow(
            quote = "legacy image with newer payload",
            message = context.getString(AnnotationsR.string.annotations_object_read_only_unsupported),
        )
    }

    @Test
    fun legacyImageWithMalformedPayload_isVisibleAsReadOnly() {
        assertReadOnlyRow(
            quote = "legacy image with malformed payload",
            message = context.getString(AnnotationsR.string.annotations_object_read_only_malformed),
        )
    }

    @Test
    fun ordinaryImageWithoutPayload_hasNoReadOnlyState() {
        assertNoReadOnlyState("ordinary image without payload")
    }

    @Test
    fun legacyImageWithSupportedPayload_hasNoReadOnlyState() {
        assertNoReadOnlyState("legacy image with supported payload")
    }

    @Test
    fun viewModel_hoistsPayloadClassificationIntoImmutableUiState() = runBlocking {
        val state = viewModel.uiState.first { it.items is ResultState.Success }

        assertEquals(
            ObjectPayloadReadOnlyReason.MALFORMED,
            state.objectReadOnlyReasons["object-malformed"],
        )
        assertEquals(
            ObjectPayloadReadOnlyReason.UNSUPPORTED_VERSION,
            state.objectReadOnlyReasons["object-v2"],
        )
        assertEquals(
            ObjectPayloadReadOnlyReason.MALFORMED,
            state.objectReadOnlyReasons["legacy-image-malformed"],
        )
        assertEquals(
            ObjectPayloadReadOnlyReason.TOO_LARGE,
            state.objectReadOnlyReasons["object-too-large"],
        )
        assertEquals(null, state.objectReadOnlyReasons["object-supported"])
    }

    @Test
    fun supportedPayload_remainsAnOrdinaryObjectRowWithItsD9Number() {
        awaitRowDisplayed("object with supported payload")

        val readOnlyLabel = context.getString(
            AnnotationsR.string.annotations_object_read_only_state,
        )
        val readOnlyMessages = listOf(
            context.getString(AnnotationsR.string.annotations_object_read_only_missing),
            context.getString(AnnotationsR.string.annotations_object_read_only_malformed),
            context.getString(AnnotationsR.string.annotations_object_read_only_unsupported),
        )

        // The normal note remains visible, and the object group still receives
        // exactly one book-wide D9 number (the fourth seeded row).
        compose.onNodeWithText("ordinary object note", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("#4", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("object with supported payload").assert(
            SemanticsMatcher("supported row has no read-only state or warning") { node ->
                val descriptions = node.config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty()
                descriptions.none { description ->
                    description.contains(readOnlyLabel) ||
                        readOnlyMessages.any { message -> description.contains(message) }
                } && node.config
                    .getOrNull(SemanticsProperties.StateDescription)
                    .isNullOrBlank()
            },
        )
    }

    private fun assertReadOnlyRow(quote: String, message: String) {
        awaitRowDisplayed(quote)
        val readOnlyLabel = context.getString(
            AnnotationsR.string.annotations_object_read_only_state,
        )

        // The shared label can be present on more than one invalid row, so it
        // is deliberately not queried with a singular matcher.
        compose
            .onAllNodesWithText(readOnlyLabel, useUnmergedTree = true)
            .fetchSemanticsNodes()
            .let { labels ->
                check(labels.isNotEmpty()) { "read-only label was not rendered" }
            }
        compose.onNodeWithText(message, useUnmergedTree = true).assertExists()

        // The explanation node carries the read-only state, and the shared
        // merged row exposes the same state to TalkBack.
        compose
            .onNodeWithText(message, useUnmergedTree = true)
            .assert(hasStateDescription(readOnlyLabel))
        compose.onNodeWithText(quote).assert(hasStateDescription(readOnlyLabel))
    }

    /** A normal row must not inherit a read-only state from another row. */
    private fun assertNoReadOnlyState(quote: String) {
        awaitRowDisplayed(quote)
        val readOnlyLabel = context.getString(
            AnnotationsR.string.annotations_object_read_only_state,
        )

        compose.onNodeWithText(quote).assert(
            SemanticsMatcher("row has no read-only state or warning") { node ->
                val descriptions = node.config
                    .getOrNull(SemanticsProperties.ContentDescription)
                    .orEmpty()
                descriptions.none { description -> description.contains(readOnlyLabel) } &&
                    node.config
                    .getOrNull(SemanticsProperties.StateDescription)
                    .isNullOrBlank()
            },
        )
    }

    /** Scrolls a row into the visible part of the Annotation Center list. */
    private fun awaitRowDisplayed(quote: String) {
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(verticalList).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(verticalList).performScrollToNode(hasText(quote))
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(quote).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
    }

    /** The main list — the filter LazyRows are horizontal scrollables. */
    private val verticalList =
        SemanticsMatcher("VerticalList") { node ->
            node.config.contains(SemanticsProperties.VerticalScrollAxisRange)
        }

    private suspend fun seedAnnotation(
        id: String,
        type: AnnotationType,
        quote: String,
        payload: String?,
        sortKey: Double,
        noteText: String? = null,
        mediaPath: String? = null,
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
                mediaPath = mediaPath,
                label = null,
                createdAt = sortKey.toLong(),
                updatedAt = sortKey.toLong(),
                deletedAt = null,
                objectPayloadJson = payload,
            ),
        )
    }

    private companion object {
        val supportedPayload: String = AnnotationObjectCodec.encode(
            AnnotationObjectEnvelope(
                objects = listOf(
                    ShapeObject(
                        id = "shape-1",
                        kind = ShapeKind.RECTANGLE,
                        bounds = NormRect(0.1f, 0.1f, 0.2f, 0.2f),
                        style = ShapeStyle(
                            strokeColorArgb = 0xFF000000.toInt(),
                            fillColorArgb = null,
                            strokeWidthDp = 1f,
                            opacity = 1f,
                        ),
                    ),
                ),
            ),
        )
    }
}
