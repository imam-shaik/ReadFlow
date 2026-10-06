package com.example.readflow.feature.reader

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-135 (F7): the reader hides the system bars while the chrome overlay is
 * away (immersive reading, transient on swipe - asserted here as the controller
 * seam), brings them back when the overlay returns, and always restores them
 * when the reader is left, so a hidden-bar window never leaks into the app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderSystemBarsTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** Records the calls in order - the whole point of the seam. */
    private class RecordingController : SystemBarsController {
        val events = mutableListOf<String>()
        override fun hideForReading() { events += "hide" }
        override fun show() { events += "show" }
    }

    @Test
    fun chromeAway_hidesTheSystemBars_chromeBackShowsThem() {
        val controller = RecordingController()
        val chromeVisible = mutableStateOf(true)
        composeRule.setContent {
            ReaderSystemBars(chromeVisible = chromeVisible.value, controller = controller)
        }

        // Entry state: chrome open, bars visible.
        composeRule.waitForIdle()
        assertEquals(listOf("show"), controller.events)

        // The user taps the centre: chrome away -> immersive reading.
        chromeVisible.value = false
        composeRule.waitForIdle()
        assertEquals(listOf("show", "hide"), controller.events)

        // Taps again: chrome back -> bars interactive again.
        chromeVisible.value = true
        composeRule.waitForIdle()
        assertEquals(listOf("show", "hide", "show"), controller.events)
    }

    @Test
    fun leavingTheReader_restoresTheSystemBars() {
        val controller = RecordingController()
        val chromeVisible = mutableStateOf(false)
        val inReader = mutableStateOf(true)
        composeRule.setContent {
            if (inReader.value) {
                ReaderSystemBars(chromeVisible = chromeVisible.value, controller = controller)
            }
        }

        composeRule.waitForIdle()
        assertEquals(listOf("hide"), controller.events)

        // Navigate away from the reader: the effect disposes and must show.
        inReader.value = false
        composeRule.waitForIdle()
        assertEquals(listOf("hide", "show"), controller.events)
    }
}
