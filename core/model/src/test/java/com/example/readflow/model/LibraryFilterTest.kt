package com.example.readflow.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F1.4 sort / filter acceptance: every rule tested against deterministic fixtures. */
class LibraryFilterTest {

    private fun book(
        id: String,
        title: String,
        author: String? = null,
        format: BookFormat = BookFormat.PDF,
        favorite: Boolean = false,
        status: BookStatus = BookStatus.READING,
        lastOpenedAt: Long? = null,
        importedAt: Long = 0L,
        fraction: Float = 0f,
    ): Book = Book(
        id = id,
        title = title,
        author = author,
        format = format,
        sha256 = id,
        sizeBytes = 1L,
        storedPath = "/$id",
        readablePath = null,
        coverPath = null,
        totalPages = 100,
        totalWords = null,
        status = status,
        favorite = favorite,
        importedAt = importedAt,
        lastOpenedAt = lastOpenedAt,
        languageTag = null,
        indexState = IndexState.READY,
        progress = ProgressSnapshot(currentPage = (fraction * 100).toInt(), totalPages = 100, fraction = fraction),
    )

    @Test
    fun `recent sorts by last opened with never opened last`() {
        val books = listOf(
            book("a", "A", lastOpenedAt = 100L),
            book("b", "B", lastOpenedAt = 300L),
            book("c", "C", lastOpenedAt = null),
        )
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection())
        assertEquals(listOf("b", "a", "c"), sorted.map { it.id })
    }

    @Test
    fun `added sorts by import time descending`() {
        val books = listOf(
            book("old", "Old", importedAt = 10L),
            book("new", "New", importedAt = 20L),
        )
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection(sort = LibraryFilter.Sort.ADDED))
        assertEquals(listOf("new", "old"), sorted.map { it.id })
    }

    @Test
    fun `title sort is case insensitive`() {
        val books = listOf(book("b", "banana"), book("a", "Apple"), book("c", "cherry"))
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection(sort = LibraryFilter.Sort.TITLE))
        assertEquals(listOf("a", "b", "c"), sorted.map { it.id })
    }

    @Test
    fun `author sort falls back to title when author missing`() {
        val books = listOf(
            book("x", "Zeta", author = "Brown"),
            book("y", "Alpha", author = null),
        )
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection(sort = LibraryFilter.Sort.AUTHOR))
        assertEquals(listOf("y", "x"), sorted.map { it.id })
    }

    @Test
    fun `progress sort puts most advanced first`() {
        val books = listOf(
            book("low", "Low", fraction = 0.1f),
            book("high", "High", fraction = 0.9f),
        )
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection(sort = LibraryFilter.Sort.PROGRESS))
        assertEquals(listOf("high", "low"), sorted.map { it.id })
    }

    @Test
    fun `status filters bucket correctly`() {
        val reading = book("r", "R", status = BookStatus.READING)
        val notStarted = book("n", "N", status = BookStatus.NOT_STARTED)
        val finished = book("f", "F", status = BookStatus.COMPLETED)
        val books = listOf(reading, notStarted, finished)

        val readingOnly = LibraryFilter.appliedTo(books, LibraryFilter.Selection(status = LibraryFilter.StatusFilter.READING))
        assertEquals(listOf("r"), readingOnly.map { it.id })

        val notStartedOnly = LibraryFilter.appliedTo(books, LibraryFilter.Selection(status = LibraryFilter.StatusFilter.NOT_STARTED))
        assertEquals(listOf("n"), notStartedOnly.map { it.id })

        val finishedOnly = LibraryFilter.appliedTo(books, LibraryFilter.Selection(status = LibraryFilter.StatusFilter.FINISHED))
        assertEquals(listOf("f"), finishedOnly.map { it.id })
    }

    @Test
    fun `favorites filter keeps only favorites`() {
        val books = listOf(book("f", "F", favorite = true), book("p", "P", favorite = false))
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection(status = LibraryFilter.StatusFilter.FAVORITES))
        assertEquals(listOf("f"), sorted.map { it.id })
    }

    @Test
    fun `format filter intersects with status filter`() {
        val books = listOf(
            book("pf", "Pf", format = BookFormat.PDF, favorite = true),
            book("ef", "Ef", format = BookFormat.EPUB, favorite = true),
            book("pn", "Pn", format = BookFormat.PDF, favorite = false),
        )
        val sorted = LibraryFilter.appliedTo(
            books,
            LibraryFilter.Selection(
                status = LibraryFilter.StatusFilter.FAVORITES,
                formats = setOf(BookFormat.PDF),
            ),
        )
        assertEquals(listOf("pf"), sorted.map { it.id })
    }

    @Test
    fun `selection reports filtering state`() {
        val plain = LibraryFilter.Selection()
        assertFalse(plain.isFiltering)
        val filtering = LibraryFilter.Selection(formats = setOf(BookFormat.EPUB))
        assertTrue(filtering.isFiltering)
    }

    @Test
    fun `toggle adds removes and clear works`() {
        var selected = setOf("a")
        selected = LibraryFilter.toggled(selected, "b")
        assertEquals(setOf("a", "b"), selected)
        selected = LibraryFilter.toggled(selected, "a")
        assertEquals(setOf("b"), selected)
        selected = LibraryFilter.toggled(selected, null)
        assertEquals(setOf("b"), selected)
    }

    @Test
    fun `sort is stable for equal keys`() {
        val books = listOf(book("a", "Same"), book("b", "Same"), book("c", "Same"))
        val sorted = LibraryFilter.appliedTo(books, LibraryFilter.Selection(sort = LibraryFilter.Sort.RECENT))
        assertEquals(listOf("a", "b", "c"), sorted.map { it.id })
    }

    // ---- RP-059: query / collection are first-class facets ------------------

    @Test
    fun `query and collection count as filtering, blank query does not`() {
        assertTrue(LibraryFilter.Selection(query = "atomic").isFiltering)
        assertTrue(LibraryFilter.Selection(collectionId = "c1").isFiltering)
        assertFalse(LibraryFilter.Selection(query = "   ").isFiltering)
        assertFalse(LibraryFilter.Selection().isFiltering)
    }

    @Test
    fun `collection facet scopes to the supplied member ids`() {
        val books = listOf(book("a", "A"), book("b", "B"), book("c", "C"))
        val scoped = LibraryFilter.appliedTo(
            books,
            LibraryFilter.Selection(collectionId = "c1"),
            collectionMemberIds = setOf("b", "c"),
        )
        assertEquals(listOf("b", "c"), scoped.map { it.id })
    }

    /** The library screen scopes membership in the repository: members omitted = no-op here. */
    @Test
    fun `collection facet is a no-op when membership was not supplied`() {
        val books = listOf(book("a", "A"), book("b", "B"))
        val scoped = LibraryFilter.appliedTo(books, LibraryFilter.Selection(collectionId = "c1"))
        assertEquals(listOf("a", "b"), scoped.map { it.id })
    }

    /** Facets intersect: a collection scope still honours the status filter. */
    @Test
    fun `collection scope intersects with the status filter`() {
        val books = listOf(
            book("af", "Af", favorite = true),
            book("an", "An", favorite = false),
            book("bf", "Bf", favorite = true),
        )
        val scoped = LibraryFilter.appliedTo(
            books,
            LibraryFilter.Selection(
                status = LibraryFilter.StatusFilter.FAVORITES,
                collectionId = "c1",
            ),
            collectionMemberIds = setOf("af", "an"),
        )
        assertEquals(listOf("af"), scoped.map { it.id })
    }

    // ---- RP-154: F1.4 "Continue reading" section ---------------------------

    @Test
    fun `continue reading keeps reading books newest first and excludes other statuses`() {
        val books = listOf(
            book("old", "Old", status = BookStatus.READING, lastOpenedAt = 100L),
            book("new", "New", status = BookStatus.READING, lastOpenedAt = 300L),
            book("done", "Done", status = BookStatus.COMPLETED, lastOpenedAt = 900L),
            book("fresh", "Fresh", status = BookStatus.READING, lastOpenedAt = null),
        )
        val section = LibraryFilter.continueReading(books)
        assertEquals(listOf("new", "old", "fresh"), section.map { it.id })
    }

    @Test
    fun `continue reading caps the section at its limit`() {
        val books = (1..(LibraryFilter.CONTINUE_READING_LIMIT + 2)).map { i ->
            book("b$i", "B$i", lastOpenedAt = i.toLong())
        }
        assertEquals(
            LibraryFilter.CONTINUE_READING_LIMIT,
            LibraryFilter.continueReading(books).size,
        )
    }
}
