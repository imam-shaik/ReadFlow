package com.example.readflow.document.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-100: the factory must release **both** handles when an open fails after
 * the renderer exists.
 *
 * This is an architecture test, and it is deliberate. The release itself cannot
 * be observed behaviourally on the JVM test host:
 *
 * - `PdfRenderer` and `ParcelFileDescriptor` are Android framework types whose
 *   host stubs do nothing observable, so no assertion can tell "the renderer
 *   was closed" from "it was never closed";
 * - [PdfOpenFailureTest] already pins what `releaseAll` does with the actions
 *   it is given — order, containment, and that the original failure is what
 *   propagates. The only link left unproven is that the factory *invokes* it
 *   with both handles, and that link has no observable effect to assert on.
 *
 * Deleting that one call is exactly the leak this issue exists to fix, so the
 * wiring itself is asserted here against the source — the same trade-off
 * ArchUnit/Konsist make for resource-ownership rules. Chain: this test proves
 * the factory schedules the renderer release and the descriptor release;
 * `PdfOpenFailureTest` proves a scheduled release runs, in that order, and
 * cannot be stopped by the other one throwing.
 */
class PdfOpenReleaseWiringTest {

    @Test
    fun `a failed open releases the renderer it created and the descriptor with it`() {
        val factory = factoryBody()
        val catchAt = factory.indexOf(CATCH_MARKER)
        assertTrue(
            "`PdfEngineFactory.open` must guard the handle-owning block with $CATCH_MARKER",
            catchAt >= 0,
        )
        val releaseAt = factory.indexOf(RELEASE_CALL)
        assertTrue(
            "`PdfEngineFactory.open` must release both handles through releaseAll",
            releaseAt >= 0,
        )
        assertTrue(
            "the release must happen inside the catch, not before the handles can fail",
            releaseAt > catchAt,
        )
        assertTrue(
            "the renderer must be tracked from the moment it exists, or the catch has nothing to close",
            factory.contains("created = renderer"),
        )
    }

    @Test
    fun `the renderer is released before the descriptor, and it is the only release site`() {
        val factory = factoryBody()
        val release = factory.indexOf(RELEASE_CALL)
        assertTrue("factory must call releaseAll exactly once", release >= 0)
        assertEquals(
            "releaseAll must be the factory's only release path (one owner)",
            1,
            factory.windowed(RELEASE_CALL.length).count { it == RELEASE_CALL },
        )
        val rendererAt = factory.indexOf("closeRenderer(created)", release)
        val descriptorAt = factory.indexOf("pfd.close()", release)
        assertTrue("releaseAll must receive the renderer release", rendererAt > release)
        assertTrue("releaseAll must receive the descriptor release", descriptorAt > release)
        assertTrue(
            "the renderer is released first: it may itself hold the descriptor",
            rendererAt < descriptorAt,
        )
    }

    /** The `class PdfEngineFactory { … }` body, source-accurate and indented-code aware. */
    private fun factoryBody(): String {
        val source = EngineSource.text()
        val start = source.indexOf(CLASS_MARKER)
        assertTrue("$CLASS_MARKER not found in PdfEngine.kt", start >= 0)
        // Only a top-level declaration ends the factory: its members are
        // indented, so none of these markers can match inside the class.
        val end = TOP_LEVEL_DECLARATIONS
            .map { source.indexOf(it, start + CLASS_MARKER.length) }
            .filter { it >= 0 }
            .minOrNull() ?: source.length
        return source.substring(start, end)
    }

    private companion object {
        const val CLASS_MARKER = "class PdfEngineFactory"
        const val CATCH_MARKER = "catch (e: Throwable)"
        const val RELEASE_CALL =
            "releaseAll({ closeRenderer(created) }, { pfd.close() })"

        /** Column-0 declaration keywords that can only sit between top-level members. */
        val TOP_LEVEL_DECLARATIONS = listOf(
            "\nclass ", "\ninternal class ", "\ndata class ", "\nsealed class ",
            "\nobject ", "\ninternal object ",
            "\nfun ", "\ninternal fun ", "\nprivate fun ", "\nsuspend fun ",
            "\nprivate suspend fun ", "\ninternal suspend fun ",
        )
    }
}
