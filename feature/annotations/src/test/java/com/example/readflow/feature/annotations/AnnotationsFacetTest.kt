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
 * RP-151 (spec F9.1): the Annotation Center must filter by colour and date
 * and sort by reading order (default) or date, with the type tabs reaching
 * every type — Images and Crops had no tab at all.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsFacetTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private val now = System.currentTimeMillis()
    private val dayMs = 24L * 60 * 60 * 1000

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
            seed("h1", AnnotationType.HIGHLIGHT, color = COLOUR_YELLOW, createdAt = now - 1_000, sortKey = 1.0)
            seed("h2", AnnotationType.HIGHLIGHT, color = COLOUR_BLUE, createdAt = now - 2_000, sortKey = 2.0)
            seed("img1", AnnotationType.IMAGE, color = null, createdAt = now - 500, sortKey = 3.0)
            seed("old", AnnotationType.HIGHLIGHT, color = COLOUR_YELLOW, createdAt = now - 40 * dayMs, sortKey = 4.0)
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun imageTabFiltersToImagesAndCountsThem() = runBlocking {
        val vm = createViewModel()
        vm.setFilter(AnnotationType.IMAGE)

        val state = vm.await { it.filter == AnnotationType.IMAGE && it.items is ResultState.Success }
        assertEquals(listOf("img1"), (state.items as ResultState.Success).data.map { it.id })
        assertEquals(1, state.counts[AnnotationType.IMAGE])
    }

    @Test
    fun colourFilterNarrowsToThatColour() = runBlocking {
        val vm = createViewModel()
        vm.setColourFilter(COLOUR_YELLOW)

        val state = vm.await { it.colourFilter == COLOUR_YELLOW }
        assertEquals(
            listOf("h1", "old"),
            (state.items as ResultState.Success).data.map { it.id },
        )
    }

    @Test
    fun dateFilterDropsItemsOutsideTheWindow() = runBlocking {
        val vm = createViewModel()
        vm.setDateFilter(AnnotationDateFilter.LAST_7_DAYS)

        val state = vm.await {
            it.dateFilter == AnnotationDateFilter.LAST_7_DAYS && it.items is ResultState.Success
        }
        assertEquals(
            listOf("h1", "h2", "img1"),
            (state.items as ResultState.Success).data.map { it.id },
        )
    }

    @Test
    fun dateSortPutsNewestFirstAndDefaultKeepsReadingOrder() = runBlocking {
        val vm = createViewModel()
        vm.setSort(AnnotationSort.DATE)
        val byDate = vm.await {
            it.sort == AnnotationSort.DATE && it.items is ResultState.Success
        }
        assertEquals(
            "newest first (img1 → h1 → h2 → old)",
            listOf("img1", "h1", "h2", "old"),
            (byDate.items as ResultState.Success).data.map { it.id },
        )

        vm.setSort(AnnotationSort.READING_ORDER)
        val byReading = vm.await {
            it.sort == AnnotationSort.READING_ORDER && it.items is ResultState.Success
        }
        assertEquals(
            "reading order is sortKey order",
            listOf("h1", "h2", "img1", "old"),
            (byReading.items as ResultState.Success).data.map { it.id },
        )
    }

    @Test
    fun emptyAfterAFacetNarrowsToNothingIsNoResults() = runBlocking {
        val vm = createViewModel()
        vm.setColourFilter(COLOUR_GREEN_NO_MATCHES)

        val state = vm.await { it.colourFilter == COLOUR_GREEN_NO_MATCHES }
        val empty = state.items as ResultState.Empty
        assertEquals(
            "a colour with no matches is 'no results', not 'no annotations yet'",
            com.example.readflow.model.EmptyReason.NO_RESULTS,
            empty.reason,
        )
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun AnnotationsViewModel.await(
        predicate: (AnnotationsUiState) -> Boolean,
    ): AnnotationsUiState = withTimeout(5_000) { uiState.first(predicate) }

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
        color: Int?,
        createdAt: Long,
        sortKey: Double,
    ) {
        db.annotationDao().insert(
            AnnotationEntity(
                id = id,
                bookId = bookId,
                type = type.name,
                anchorJson = "{}",
                sortKey = sortKey,
                quote = null,
                noteText = null,
                color = color,
                mediaPath = null,
                label = null,
                createdAt = createdAt,
                updatedAt = createdAt,
                deletedAt = null,
            ),
        )
    }

    private companion object {
        const val COLOUR_YELLOW = 0xFFFFEB3B.toInt()
        const val COLOUR_BLUE = 0xFF64B5F6.toInt()
        const val COLOUR_GREEN_NO_MATCHES = 0xFF81C784.toInt()
    }
}
