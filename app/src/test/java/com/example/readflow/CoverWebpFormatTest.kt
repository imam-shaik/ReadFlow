package com.example.readflow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.files.FileStore
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.repository.BookRepository
import com.example.readflow.document.DocumentEngineFactory
import com.example.readflow.document.DocumentSession
import com.example.readflow.document.HighlightStyle
import com.example.readflow.document.SearchHit
import com.example.readflow.document.TextWindow
import com.example.readflow.document.TocItem
import com.example.readflow.model.IndexState
import com.example.readflow.model.NormRect
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.model.ReadingLocation
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-163 (spec F2, BUILD_PLAN L267): thumbnails are WebP at ~360x540 quality
 * ~80 written to `thumbnails/{id}.webp` — not PNG 480x720 q90. Asserts the
 * container magic (RIFF/WEBP), the decoded geometry, and that no PNG slot is
 * ever created.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverWebpFormatTest {

    private val bookId = "b1"

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var bookRepository: BookRepository
    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        bookRepository = BookRepository(
            db.bookDao(),
            db.readingPositionDao(),
            db.annotationDao(),
            db.sessionDao(),
            db.collectionDao(),
            db,
            FileStore(context),
        )
        fileStore = FileStore(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun pdfCoverIsWrittenAsWebpAtSpecGeometry() {
        seedBook(format = "PDF", coverPath = null)
        val page = Bitmap.createBitmap(720, 1080, Bitmap.Config.ARGB_8888)
        page.eraseColor(0xFF336699.toInt())
        val generator = CoverGenerator(
            bookRepository = bookRepository,
            fileStore = fileStore,
            engineFactory = DocumentEngineFactory { _, _ -> Result.success(FakeCoverSession(page)) },
        )

        runBlocking { generator.regenerateFor(bookId) }

        assertIsSpecWebp(fileStore.thumbnailsDir.resolve("$bookId.webp"))
        assertFalse(
            "spec F2: no PNG slot is created",
            fileStore.thumbnailsDir.resolve("$bookId.png").exists(),
        )
    }

    @Test
    fun generatedFallbackIsAlsoWebpAtSpecGeometry() {
        seedBook(format = "DOCX", coverPath = null)
        // DOCX has no source cover: the typographic fallback must land in the
        // same WebP slot. The factory asserts no engine is ever opened for it.
        val generator = CoverGenerator(
            bookRepository = bookRepository,
            fileStore = fileStore,
            engineFactory = DocumentEngineFactory { _, _ ->
                throw AssertionError("DOCX must not open an engine")
            },
        )

        runBlocking { generator.regenerateFor(bookId) }

        assertIsSpecWebp(fileStore.thumbnailsDir.resolve("$bookId.webp"))
        assertFalse(
            "spec F2: no PNG slot is created",
            fileStore.thumbnailsDir.resolve("$bookId.png").exists(),
        )
    }

    private fun assertIsSpecWebp(file: File) {
        assertTrue("spec F2: thumbnails/{id}.webp", file.isFile)
        val header = file.readBytes().copyOf(12)
        assertEquals("RIFF", String(header, 0, 4, Charsets.US_ASCII))
        assertEquals("WEBP", String(header, 8, 4, Charsets.US_ASCII))
        val decoded = BitmapFactory.decodeFile(file.absolutePath)
        assertTrue("webp must decode", decoded != null)
        assertEquals("spec ~360 wide", 360, decoded!!.width)
        assertEquals("spec ~540 tall", 540, decoded.height)
    }

    private fun seedBook(format: String, coverPath: String?) = runBlocking {
        db.bookDao().insert(
            BookEntity(
                id = bookId,
                title = "Format Book",
                author = "Author",
                format = format,
                sha256 = "hash-b1",
                sizeBytes = 1L,
                storedPath = "/b1.bin",
                readablePath = null,
                coverPath = coverPath,
                totalPages = 10,
                totalWords = 1_000,
                status = "READING",
                favorite = false,
                importedAt = 1L,
                lastOpenedAt = null,
                languageTag = null,
                indexState = IndexState.READY.name,
                indexProgress = null,
                indexProgressTotal = null,
            ),
        )
    }

    /** Minimal session that renders one bitmap; everything else is inert. */
    private class FakeCoverSession(
        private val rendered: Bitmap,
    ) : DocumentSession {
        override val bookId: String = "b1"
        override val toc: List<TocItem> = emptyList()
        override val progress: StateFlow<ProgressSnapshot> = MutableStateFlow(
            ProgressSnapshot(currentPage = 1, totalPages = 10, fraction = 0f),
        )

        override fun currentLocation(): ReadingLocation = ReadingLocation.Pdf(page = 0)
        override suspend fun goTo(location: ReadingLocation) = Unit
        override suspend fun search(query: String): List<SearchHit> = emptyList()
        override suspend fun textWindow(from: ReadingLocation, maxChars: Int): TextWindow =
            TextWindow(text = "", from = from, next = null)

        override suspend fun renderRegion(page: Int, region: NormRect, scale: Float): Bitmap = rendered

        override suspend fun applyHighlight(
            id: String,
            location: ReadingLocation,
            color: Int,
            style: HighlightStyle,
        ): Boolean = false

        override suspend fun removeHighlight(id: String) = Unit
        override fun close() = Unit
    }
}
