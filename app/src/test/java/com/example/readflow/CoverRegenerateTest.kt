package com.example.readflow

import android.content.Context
import android.graphics.Bitmap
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
import org.junit.Assert.assertArrayEquals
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
 * RP-159 (spec F2): regeneration used to `clearCover` BEFORE rendering, so
 * any render failure left a previously covered book coverless — the old
 * cover was destroyed by a "cosmetic" operation. Render-then-swap: the DB
 * row and the file stay untouched until the new bytes are atomically in
 * place.
 *
 * RP-163 (spec F2): the slot format is WebP — an already-WebP cover swaps
 * bytes in place, and a legacy PNG slot is superseded (and removed) only
 * after the WebP is written.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CoverRegenerateTest {

    private val bookId = "b1"
    private val oldCoverBytes = "OLD-COVER-BYTES".toByteArray()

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
        runBlocking {
            db.bookDao().insert(
                BookEntity(
                    id = bookId,
                    title = "Covered Book",
                    author = "Author",
                    format = "PDF",
                    sha256 = "hash-b1",
                    sizeBytes = 1L,
                    storedPath = "/b1.pdf",
                    readablePath = null,
                    coverPath = null,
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
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** Writes [bytes] to the named thumbnail slot and points the book at it. */
    private fun seedCover(fileName: String, bytes: ByteArray = oldCoverBytes): File {
        val file = fileStore.thumbnailsDir.resolve(fileName)
        file.writeBytes(bytes)
        runBlocking { bookRepository.setCover(bookId, file.absolutePath) }
        return file
    }

    private fun replacementGenerator(): CoverGenerator {
        val replacement = Bitmap.createBitmap(60, 90, Bitmap.Config.ARGB_8888)
        replacement.eraseColor(0xFF224466.toInt())
        return CoverGenerator(
            bookRepository = bookRepository,
            fileStore = fileStore,
            engineFactory = DocumentEngineFactory { _, _ ->
                Result.success(FakeCoverSession(rendered = replacement))
            },
        )
    }

    @Test
    fun failedRenderKeepsTheExistingCover() {
        val slot = seedCover("$bookId.webp")
        val generator = CoverGenerator(
            bookRepository = bookRepository,
            fileStore = fileStore,
            engineFactory = DocumentEngineFactory { _, _ -> throw IllegalStateException("engine exploded") },
        )

        runBlocking { generator.regenerateFor(bookId) }

        val stored = runBlocking { bookRepository.get(bookId) }
        assertEquals(
            "a failed render must not clear the stored cover",
            slot.absolutePath,
            stored?.coverPath,
        )
        assertArrayEquals(
            "a failed render must not touch the cover file",
            oldCoverBytes,
            slot.readBytes(),
        )
    }

    @Test
    fun successfulRenderSwapsWebpBytesInPlace() {
        val slot = seedCover("$bookId.webp")

        runBlocking { replacementGenerator().regenerateFor(bookId) }

        val stored = runBlocking { bookRepository.get(bookId) }
        assertEquals(
            "the thumbnail is a single slot — the path never moves",
            slot.absolutePath,
            stored?.coverPath,
        )
        assertTrue("the new bytes landed in the slot", slot.isFile)
        assertFalse(
            "the new bytes replaced the old ones",
            oldCoverBytes.contentEquals(slot.readBytes()),
        )
    }

    @Test
    fun legacyPngSlotIsReplacedAndRemoved() {
        val legacy = seedCover("$bookId.png")
        assertTrue(legacy.isFile)

        runBlocking { replacementGenerator().regenerateFor(bookId) }

        val stored = runBlocking { bookRepository.get(bookId) }
        val webp = fileStore.thumbnailsDir.resolve("$bookId.webp")
        assertEquals(
            "the book now points at the WebP slot",
            webp.absolutePath,
            stored?.coverPath,
        )
        assertTrue("the WebP slot exists", webp.isFile)
        assertFalse(
            "the superseded legacy PNG is removed (no orphan)",
            legacy.exists(),
        )
    }

    /** Minimal session: renders one bitmap; everything else is inert. */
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
