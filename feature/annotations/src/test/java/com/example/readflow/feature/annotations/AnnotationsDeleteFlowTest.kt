package com.example.readflow.feature.annotations

import android.content.Context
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-156 (spec F9.6): "Delete all in tab" must soft-delete exactly the
 * currently displayed rows under one batched undo window, and deleting a
 * highlight that carries a note must be able to keep that writing as a
 * standalone note (the UI confirms both — see
 * [AnnotationsDeleteConfirmFlowTest]).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsDeleteFlowTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var annotationRepository: AnnotationRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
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
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun deleteAllInTheCurrentViewSoftDeletesTheTabAndOneUndoBringsAllBack() = runBlocking {
        val vm = createViewModel()
        vm.setFilter(AnnotationType.HIGHLIGHT)
        vm.await { it.items is ResultState.Success && (it.items as ResultState.Success).data.size == 2 }

        vm.deleteAllInCurrentView()
        vm.await { it.pendingUndoIds.isNotEmpty() }

        assertEquals(
            "the whole displayed tab is in one undo window",
            setOf("h_note", "h_plain"),
            vm.uiState.value.pendingUndoIds.toSet(),
        )
        assertEquals(
            "only the untouched note stays live",
            setOf("n1"),
            liveIds(),
        )

        vm.undoDelete()
        vm.await { it.pendingUndoIds.isEmpty() }
        assertEquals(setOf("h_note", "h_plain", "n1"), liveIds().toSet())
    }

    @Test
    fun deleteAllInTheCurrentViewOnlyTouchesWhatTheQueryShows() = runBlocking {
        val vm = createViewModel()
        vm.setQuery("plain passage")
        vm.await {
            it.items is ResultState.Success && (it.items as ResultState.Success).data.map { a -> a.id } == listOf("h_plain")
        }

        vm.deleteAllInCurrentView()
        vm.await { it.pendingUndoIds.isNotEmpty() }

        assertEquals(listOf("h_plain"), vm.uiState.value.pendingUndoIds)
        assertEquals("the other rows are untouched", setOf("h_note", "n1"), liveIds().toSet())

        vm.undoDelete()
        vm.await { it.pendingUndoIds.isEmpty() }
        assertEquals(setOf("h_note", "h_plain", "n1"), liveIds().toSet())
    }

    @Test
    fun deleteKeepingNotePreservesTheWritingAndUndoRevertsBothSides() = runBlocking {
        val vm = createViewModel()
        val original = vm.await {
            it.items is ResultState.Success &&
                (it.items as ResultState.Success).data.any { a -> a.id == "h_note" }
        }.let { state ->
            (state.items as ResultState.Success).data.first { it.id == "h_note" }
        }

        vm.deleteKeepingNote(original)
        vm.await { it.pendingUndoIds.isNotEmpty() }

        assertTrue("the highlight row is soft-deleted", "h_note" !in liveIds())
        val detached = annotationRepository.observe(bookId, AnnotationType.NOTE).first()
            .filter { it.id != "n1" && it.noteText == "my thought" }
        assertEquals("the note survives as a standalone NOTE", 1, detached.size)

        vm.undoDelete()
        vm.await { it.pendingUndoIds.isEmpty() }
        assertEquals("undo restores the original and re-removes the detached note", 3, liveIds().size)
        assertTrue("h_note is back", "h_note" in liveIds())
        val stillDetached = annotationRepository.observe(bookId, AnnotationType.NOTE).first()
            .filter { it.id != "n1" && it.noteText == "my thought" }
        assertTrue("the detached duplicate is gone", stillDetached.isEmpty())
    }

    @Test
    fun deleteAllOnAnEmptyViewOpensNoUndoWindow() = runBlocking {
        val vm = createViewModel()
        vm.setFilter(AnnotationType.BOOKMARK)
        vm.await { it.items is ResultState.Empty }

        vm.deleteAllInCurrentView()

        assertEquals("nothing displayed ⇒ nothing to confirm", 0, vm.uiState.value.undoRevision)
        assertTrue(vm.uiState.value.pendingUndoIds.isEmpty())
        assertEquals(3, liveIds().size)
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun AnnotationsViewModel.await(
        predicate: (AnnotationsUiState) -> Boolean,
    ): AnnotationsUiState = withTimeout(5_000) { uiState.first(predicate) }

    private suspend fun liveIds(): Set<String> =
        annotationRepository.observe(bookId, null).first().map { it.id }.toSet()

    private fun createViewModel(): AnnotationsViewModel = AnnotationsViewModel(
        savedStateHandle = SavedStateHandle(mapOf("bookId" to bookId)),
        appContext = ApplicationProvider.getApplicationContext(),
        repository = annotationRepository,
        bookRepository = bookRepository,
        fileStore = FileStore(ApplicationProvider.getApplicationContext()),
        pdfExporter = AnnotationPdfExporter(),
    )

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
