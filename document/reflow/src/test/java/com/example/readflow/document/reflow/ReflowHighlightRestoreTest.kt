package com.example.readflow.document.reflow

import android.content.Context
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.HighlightStyle
import com.example.readflow.model.ReadingLocation
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.readium.r2.navigator.Decoration
import org.readium.r2.shared.publication.Locator
import org.robolectric.annotation.Config

/**
 * RP-071: the reader restores persisted highlights the moment the session opens,
 * but the navigator only exists once the fragment's view is created. Both attach
 * orders — restore-then-attach and attach-then-restore — must converge on the
 * same decorations being declared to the navigator, and a close must stop the
 * push rather than keep a dead navigator alive.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowHighlightRestoreTest {

    private val locator: Locator = requireNotNull(
        Locator.fromJSON(JSONObject("""{"href":"chapter.xhtml","type":"application/xhtml+xml"}""")),
    ) { "fixture locator must parse" }

    private val location = ReadingLocation.Reflow(
        locatorJson = locator.toJSON().toString(),
        position = 0,
        totalProgression = 0f,
    )

    private fun decoration(id: String) = Decoration(
        id = id,
        locator = locator,
        style = Decoration.Style.Highlight(tint = Color.YELLOW, isActive = true),
    )

    // ---- attach order 1: restore first, navigator later --------------------

    @Test
    fun `highlights buffered before attach are declared when the navigator appears`(): Unit =
        runBlocking {
            val buffer = HighlightBuffer()
            buffer.put("a", decoration("a"))
            buffer.put("b", decoration("b"))

            val declared = mutableListOf<List<Decoration>>()
            buffer.attach { declared += it }

            assertEquals(1, declared.size)
            assertEquals(listOf("a", "b"), declared.last().map { it.id })
        }

    // ---- attach order 2: navigator first, restore later --------------------

    @Test
    fun `highlights applied after attach are declared live`(): Unit = runBlocking {
        val buffer = HighlightBuffer()
        val declared = mutableListOf<List<Decoration>>()
        buffer.attach { declared += it }
        assertEquals(emptyList<String>(), declared.last().map { it.id })

        buffer.put("a", decoration("a"))

        assertEquals(listOf("a"), declared.last().map { it.id })
    }

    @Test
    fun `a highlight removed before attach never reaches the navigator`(): Unit = runBlocking {
        val buffer = HighlightBuffer()
        buffer.put("a", decoration("a"))
        buffer.remove("a")

        val declared = mutableListOf<List<Decoration>>()
        buffer.attach { declared += it }

        assertTrue(declared.last().isEmpty())
    }

    @Test
    fun `a removed highlight is declared gone to an attached navigator`(): Unit = runBlocking {
        val buffer = HighlightBuffer()
        val declared = mutableListOf<List<Decoration>>()
        buffer.attach { declared += it }
        buffer.put("a", decoration("a"))
        buffer.remove("a")

        val ids = declared.map { entry -> entry.map { it.id } }
        assertEquals(listOf(emptyList<String>(), listOf("a"), emptyList<String>()), ids)
    }

    // ---- close -------------------------------------------------------------

    @Test
    fun `closing stops pushing to a navigator the session no longer owns`(): Unit = runBlocking {
        val buffer = HighlightBuffer()
        val declared = mutableListOf<List<Decoration>>()
        buffer.attach { declared += it }

        buffer.detach()
        buffer.put("a", decoration("a"))

        assertEquals(1, declared.size)
    }

    // ---- session contract --------------------------------------------------

    @Test
    fun `highlights commit while no navigator is attached`(): Unit = runBlocking {
        val session = EpubSession(
            context = ApplicationProvider.getApplicationContext<Context>(),
            bookId = "book",
            file = File("unused.epub"),
            password = null,
        )
        try {
            // Before RP-071 every one of these returned early and dropped the
            // highlight: the restore path runs before the fragment's view exists.
            assertTrue(session.applyHighlight("h1", location, Color.YELLOW))
            session.restoreHighlights(
                listOf(EpubSession.HighlightRestore("h2", location, Color.BLUE)),
            )
            session.removeHighlight("h1")
        } finally {
            session.close()
        }
    }

    /**
     * F14.1 / ADR-014: the reflow session reports the behaviours Readium can
     * already honour. Page-space authoring remains closed until Phase 16, and
     * locator-attached objects remain closed until Phase 17.
     */
    @Test
    fun `session reports truthful selection and decoration capabilities`(): Unit = runBlocking {
        val session = EpubSession(
            context = ApplicationProvider.getApplicationContext<Context>(),
            bookId = "book",
            file = File("unused.epub"),
            password = null,
        )
        try {
            val capabilities = session.annotationCapabilities

            assertTrue(capabilities.textSelection)
            assertTrue(capabilities.selectedTextAvailable)
            assertTrue(capabilities.nativeHighlight)
            assertTrue(capabilities.nativeUnderline)
            assertFalse(capabilities.pageSpaceVectorAuthoring)
            assertFalse(capabilities.locatorAttachedText)
            assertFalse(capabilities.locatorAttachedMedia)
            assertFalse(capabilities.objectExport)
        } finally {
            session.close()
        }
    }

    /**
     * RP-109 (F9.2 / ADR-006): Readium 3.3.0 ships `Highlight` and `Underline`
     * decoration styles only, so the engine renders both and honestly refuses
     * strike — returning false instead of drawing an underline under a
     * strike-typed annotation. The toolbar never sends STRIKE to EPUB, but the
     * refusal is the contract the reader relies on.
     */
    @Test
    fun `fill and underline are rendered but strike is refused`(): Unit = runBlocking {
        val session = EpubSession(
            context = ApplicationProvider.getApplicationContext<Context>(),
            bookId = "book",
            file = File("unused.epub"),
            password = null,
        )
        try {
            assertTrue(session.applyHighlight("fill", location, Color.YELLOW, HighlightStyle.FILL))
            assertTrue(
                session.applyHighlight("line", location, Color.BLUE, HighlightStyle.UNDERLINE),
            )
            assertFalse(
                "strike must be refused while Readium cannot draw it",
                session.applyHighlight("strike", location, Color.RED, HighlightStyle.STRIKE),
            )
        } finally {
            session.close()
        }
    }
}
