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
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-148: selecting a type chip narrowed the *browsed* list but vanished the
 * moment a query was typed — the search branch ignored `filterFlow`, so
 * search results leaked every type.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsSearchFilterTest {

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
            seed("a1", AnnotationType.NOTE, quote = null, noteText = "first fox note")
            seed("a2", AnnotationType.HIGHLIGHT, quote = "the quick fox", noteText = null)
            seed("a3", AnnotationType.NOTE, quote = null, noteText = "another fox note")
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun queryAndTypeFilterBothApply() = runBlocking {
        val vm = createViewModel()
        vm.setQuery("fox")
        vm.setFilter(AnnotationType.HIGHLIGHT)

        val state = withTimeout(5_000) {
            vm.uiState.first {
                it.items is ResultState.Success || it.items is ResultState.Empty
            }
        }
        val items = (state.items as ResultState.Success).data
        assertEquals(
            "search must keep the selected type filter",
            listOf("a2"),
            items.map { it.id },
        )
        assertEquals(AnnotationType.HIGHLIGHT, state.filter)
        assertEquals("fox", state.query)
    }

    @Test
    fun clearingTheFilterRestoresEveryTypeInTheResults() = runBlocking {
        val vm = createViewModel()
        vm.setQuery("fox")
        vm.setFilter(AnnotationType.HIGHLIGHT)
        withTimeout(5_000) {
            vm.uiState.first { it.items is ResultState.Success }
        }

        vm.setFilter(null)
        val state = withTimeout(5_000) {
            vm.uiState.first {
                it.items is ResultState.Success &&
                    (it.items as ResultState.Success).data.size == 3
            }
        }
        assertEquals(
            listOf("a1", "a2", "a3"),
            (state.items as ResultState.Success).data.map { it.id },
        )
    }

    // ---- helpers ------------------------------------------------------------

    private fun createViewModel() = AnnotationsViewModel(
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
    ) {
        db.annotationDao().insert(
            AnnotationEntity(
                id = id,
                bookId = bookId,
                type = type.name,
                anchorJson = "{}",
                sortKey = id.hashCode().toDouble(),
                quote = quote,
                noteText = noteText,
                color = null,
                mediaPath = null,
                label = null,
                createdAt = 1L,
                updatedAt = 1L,
                deletedAt = null,
            ),
        )
    }
}
