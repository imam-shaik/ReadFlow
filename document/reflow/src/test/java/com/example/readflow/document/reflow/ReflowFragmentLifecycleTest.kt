package com.example.readflow.document.reflow

import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.readflow.document.ReaderFragmentHost
import com.example.readflow.document.reflow.docx.EpubPackager
import java.io.ByteArrayInputStream
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config

/**
 * RP-080 (MED): nothing ever removed the wrapper fragment.
 *
 * The reader screen installs it through [ReaderFragmentHost.install] and the
 * ViewModel only closes the session, so leaving the reader left a stale
 * `ReflowReaderFragment` — with its `EpubNavigatorFragment` and `WebView`, and a
 * navigator still bound to the closed `Publication` — in `MainActivity`'s
 * [androidx.fragment.app.FragmentManager] for the rest of the process. The next
 * `install()` removes it on the way in, which is why the staleness only ever
 * shows up as the wrapper that outlives the reader.
 *
 * Contract under test: `uninstall()` removes the wrapper from the manager it
 * was added to and resets the host, it is idempotent, and `close()` performs
 * that uninstall so the leak cannot reappear on the path the UI actually takes.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class ReflowFragmentLifecycleTest {

    private lateinit var file: File
    private lateinit var session: EpubSession
    private lateinit var activity: FragmentActivity
    private lateinit var host: ReaderFragmentHost

    @Before
    fun setUp() {
        file = File.createTempFile("reflow-fragment-lifecycle", ".epub")
        EpubPackager.convertTo(
            file,
            "Fragment lifecycle",
            ByteArrayInputStream(documentXml.toByteArray()),
            null,
        )
        session = runBlocking {
            EpubSession(ApplicationProvider.getApplicationContext(), "book-lifecycle", file, null)
                .apply { prepare() }
        }
        val controller = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        activity = controller.get()
        activity.setContentView(FrameLayout(activity).apply { id = CONTAINER_ID })
        host = session.readerFragmentHost!!
    }

    @After
    fun tearDown() {
        runCatching { session.close() }
        ReflowReaderFragment.pendingSession = null
        file.delete()
    }

    @Test
    fun `uninstall removes the wrapper and resets the host for a reinstall`() {
        host.install(activity, CONTAINER_ID)
        assertTrue(host.isInstalled)
        assertEquals(CONTAINER_ID, host.installedContainerId)
        assertEquals(1, wrappers())

        host.uninstall()
        assertFalse(host.isInstalled)
        assertNull(host.installedContainerId)
        assertEquals(0, wrappers())

        host.install(activity, CONTAINER_ID)
        assertTrue(host.isInstalled)
        assertEquals(1, wrappers())
    }

    @Test
    fun `uninstall is a no-op when nothing was installed`() {
        host.uninstall()
        host.uninstall()
        assertFalse(host.isInstalled)
        assertEquals(0, wrappers())
    }

    @Test
    fun `one hundred open and close cycles leave no wrapper behind`() {
        repeat(CYCLE_COUNT) { cycle ->
            host.install(activity, CONTAINER_ID)
            assertEquals("cycle $cycle must own exactly one wrapper", 1, wrappers())
            host.uninstall()
            assertEquals("cycle $cycle leaked its wrapper", 0, wrappers())
        }
        assertEquals(
            "the manager must hold no fragments at all after $CYCLE_COUNT cycles",
            0,
            activity.supportFragmentManager.fragments.size,
        )
        assertFalse(host.isInstalled)
        assertNull(host.installedContainerId)
    }

    @Test
    fun `closing the session uninstalls the fragment`() {
        host.install(activity, CONTAINER_ID)
        assertEquals(1, wrappers())

        session.close()

        assertEquals("close() must release the wrapper", 0, wrappers())
        assertFalse(host.isInstalled)
        assertNull(host.installedContainerId)

        // Second close (teardown, superseding open) stays harmless.
        session.close()
        assertEquals(0, wrappers())
    }

    private fun wrappers() = activity.supportFragmentManager.fragments
        .count { it.tag == ReflowReaderFragment.TAG }

    private companion object {
        /** One container id shared by every cycle — the manager sees it either way. */
        const val CONTAINER_ID = 0x0F00_1234

        /** The plan's leak scenario: a hundred books opened and closed. */
        const val CYCLE_COUNT = 100

        private val documentXml =
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            |<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
            |<w:body>
            |<w:p><w:r><w:t>A single paragraph is enough for the navigator to bind.</w:t></w:r></w:p>
            |</w:body>
            |</w:document>
        """.trimMargin()
    }
}
