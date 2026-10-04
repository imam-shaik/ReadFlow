package com.example.readflow.document.reflow

import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * RP-093: `Bundle.getInt` returns **0** for a key that is not there, so the old
 * `arguments?.getInt(ARG_CONTAINER_ID) ?: View.generateViewId()` in
 * `onCreateView` never took its fallback. Any fragment installed without the
 * argument got container view id 0, and `onViewCreated` then committed the
 * navigator into `add(0, …)` — a container that does not exist — so the EPUB
 * never appeared on the screen while everything else looked healthy.
 *
 * Contract: an absent argument (or a null `Bundle`) generates a usable id; an
 * id the host supplied is used verbatim; 0 is never returned.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowContainerIdTest {

    @Test
    fun `a missing argument falls back to a generated id instead of zero`() {
        assertTrue(
            "an absent key must not resolve to view id 0",
            ReflowReaderFragment.containerIdFrom(Bundle()) != 0,
        )
        assertTrue(
            "a null Bundle must not resolve to view id 0",
            ReflowReaderFragment.containerIdFrom(null) != 0,
        )
    }

    @Test
    fun `the generated id is a usable view id`() {
        assertTrue("generated ids are positive", ReflowReaderFragment.containerIdFrom(null) > 0)
    }

    @Test
    fun `an id supplied by the host is used verbatim`() {
        val args = Bundle()
        args.putInt(ReflowReaderFragment.ARG_CONTAINER_ID, 42)
        assertEquals(42, ReflowReaderFragment.containerIdFrom(args))
    }

    @Test
    fun `two instantiations never share a generated id`() {
        val first = ReflowReaderFragment.containerIdFrom(null)
        val second = ReflowReaderFragment.containerIdFrom(Bundle())
        assertTrue("ids must differ across instantiations", first != second)
    }
}
