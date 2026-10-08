package com.example.readflow.feature.annotations

import android.content.Context
import android.net.Uri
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * RP-149: book-level export must honour the type tab the user is looking at —
 * `export()` used `observe(bookId, null)`, so a Notes-tab export happily wrote
 * the highlights too (and vice versa).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsExportFilterTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        annotationRepository = AnnotationRepository(annotationDao = db.annotationDao())
        fileStore = FileStore(context)
        runBlocking {
            seed("a1", AnnotationType.NOTE, quote = null, noteText = "first note body")
            seed("a2", AnnotationType.HIGHLIGHT, quote = "the quick fox", noteText = null)
            seed("a3", AnnotationType.NOTE, quote = null, noteText = "second note body")
        }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun exportHonoursTheActiveTypeTab() = runBlocking {
        val vm = createViewModel()
        vm.setFilter(AnnotationType.HIGHLIGHT)

        // RP-187: the SAF destination is shadow-registered so the copy step
        // succeeds end to end — the staged app-private file is what the
        // filter must have shaped.
        val destination = Uri.parse("content://readflow.test/dest.json")
        registerDestination(destination)
        vm.exportJson(destination)
        val done = withTimeout(10_000) {
            vm.uiState.first { it.exportReady != null || it.exportFailed }
        }
        assertTrue("export should have completed", done.exportReady != null || done.exportFailed)

        val staged = File(fileStore.annotationsDir, "$bookId-annotations.json")
        assertTrue("staged export missing: $staged", staged.exists())
        val payload = staged.readText()

        assertTrue(
            "the highlighted quote must be exported",
            payload.contains("the quick fox"),
        )
        assertFalse(
            "notes are not on the Highlights tab and must not be exported",
            payload.contains("first note body"),
        )
        assertFalse(
            "notes are not on the Highlights tab and must not be exported",
            payload.contains("second note body"),
        )
    }

    @Test
    fun exportWithoutATabExportsEverything() = runBlocking {
        val vm = createViewModel()
        val destination = Uri.parse("content://readflow.test/dest-all.json")
        registerDestination(destination)
        vm.exportJson(destination)
        withTimeout(10_000) {
            vm.uiState.first { it.exportReady != null || it.exportFailed }
        }

        val payload = File(fileStore.annotationsDir, "$bookId-annotations.json").readText()
        assertTrue(payload.contains("the quick fox"))
        assertTrue(payload.contains("first note body"))
        assertTrue(payload.contains("second note body"))
    }

    // ---- helpers ------------------------------------------------------------

    /**
     * RP-187: registers an in-memory SAF stream for [uri] on the shadow
     * ContentResolver, so `openOutputStream` succeeds and the export reaches
     * its success path (the failure path now cleans the staged copy up).
     */
    private fun registerDestination(uri: Uri) {
        shadowOf(ApplicationProvider.getApplicationContext<Context>().contentResolver)
            .registerOutputStream(uri, ByteArrayOutputStream())
    }

    private fun createViewModel() = AnnotationsViewModel(
        savedStateHandle = SavedStateHandle(mapOf("bookId" to bookId)),
        appContext = ApplicationProvider.getApplicationContext(),
        repository = annotationRepository,
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            fileStore,
        ),
        fileStore = fileStore,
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
