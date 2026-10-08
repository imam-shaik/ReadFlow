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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.File

/**
 * RP-187: a failed export must not swallow its cause — the exception is
 * logged under [EXPORT_LOG_TAG] — and must not leave the staged app-private
 * copy behind as orphan data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationsExportFailureTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val bookId = "b1"

    private lateinit var db: ReadFlowDatabase
    private lateinit var annotationRepository: AnnotationRepository
    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        ShadowLog.clear()
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        annotationRepository = AnnotationRepository(annotationDao = db.annotationDao())
        fileStore = FileStore(context)
        runBlocking { seed() }
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun aFailedExport_logsTheCauseUnderTheExportTag() = runBlocking {
        val vm = createViewModel()
        vm.exportJson(failingDestination())
        val failed = withTimeout(10_000) { vm.uiState.first { it.exportFailed } }
        assertTrue("the export must report the failure to the UI", failed.exportFailed)

        val logged = ShadowLog.getLogsForTag(EXPORT_LOG_TAG)
        assertTrue(
            "a failed export must log its cause (got ${logged.size} entries)",
            logged.any { it.throwable != null },
        )
    }

    @Test
    fun aFailedExport_leavesNoStagedFileBehind() = runBlocking {
        val vm = createViewModel()
        vm.exportJson(failingDestination())
        withTimeout(10_000) { vm.uiState.first { it.exportFailed } }

        val staged = File(fileStore.annotationsDir, "$bookId-annotations.json")
        assertFalse(
            "the failed export's staged copy must be cleaned up: $staged",
            staged.exists(),
        )
    }

    // ---- helpers ------------------------------------------------------------

    /** SAF has no provider for this authority, so the copy step fails. */
    private fun failingDestination(): Uri = Uri.parse("content://readflow.test/fail.json")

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

    private suspend fun seed() {
        db.annotationDao().insert(
            AnnotationEntity(
                id = "a1",
                bookId = bookId,
                type = AnnotationType.NOTE.name,
                anchorJson = "{}",
                sortKey = 1.0,
                quote = null,
                noteText = "a note",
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
