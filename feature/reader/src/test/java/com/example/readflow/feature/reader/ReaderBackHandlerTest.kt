package com.example.readflow.feature.reader

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-136: back closes the reader's local overlay layers - top layer first -
 * and with no layer open it falls through to navigation (the handler is
 * disabled, so predictive back pops the reader instead of being swallowed).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReaderBackHandlerTest {

    @get:Rule
    val composeRule = createComposeRule()

    /** The host's dispatcher, captured from the composition under test. */
    private var dispatcher: OnBackPressedDispatcher? = null

    private fun back() {
        composeRule.runOnUiThread { dispatcher?.onBackPressed() }
        composeRule.waitForIdle()
    }

    @Test
    fun back_withoutLayers_isDisabled_soNothingIsSwallowed() {
        var markMenu by mutableStateOf(false)
        var wordSelection by mutableStateOf(false)
        var actionBar by mutableStateOf(false)
        var captureTool by mutableStateOf(false)
        val dismissed = mutableListOf<String>()
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            ReaderBackHandler(
                markMenuOpen = markMenu,
                wordSelectionOpen = wordSelection,
                actionBarOpen = actionBar,
                captureToolActive = captureTool,
                onDismissMarkMenu = { dismissed += "markMenu" },
                onDismissWordSelection = { dismissed += "wordSelection" },
                onDismissActionBar = { dismissed += "actionBar" },
                onDismissCaptureTool = { dismissed += "captureTool" },
            )
        }
        composeRule.waitForIdle()

        back()
        assertEquals("no layer, no reader-side dismissal", emptyList<String>(), dismissed)
    }

    @Test
    fun back_dismissesLayersInPriorityOrder() {
        var markMenu by mutableStateOf(true)
        var wordSelection by mutableStateOf(true)
        var actionBar by mutableStateOf(true)
        var captureTool by mutableStateOf(true)
        val dismissed = mutableListOf<String>()
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            ReaderBackHandler(
                markMenuOpen = markMenu,
                wordSelectionOpen = wordSelection,
                actionBarOpen = actionBar,
                captureToolActive = captureTool,
                onDismissMarkMenu = { dismissed += "markMenu"; markMenu = false },
                onDismissWordSelection = { dismissed += "wordSelection"; wordSelection = false },
                onDismissActionBar = { dismissed += "actionBar"; actionBar = false },
                onDismissCaptureTool = { dismissed += "captureTool"; captureTool = false },
            )
        }
        composeRule.waitForIdle()

        back()
        back()
        back()
        back()
        assertEquals(
            "mark menu, word toolbar, action bar, then the capture tool",
            listOf("markMenu", "wordSelection", "actionBar", "captureTool"),
            dismissed,
        )
    }

    @Test
    fun back_onlyTheActiveLayerIsTouched() {
        var markMenu by mutableStateOf(false)
        var captureTool by mutableStateOf(true)
        val dismissed = mutableListOf<String>()
        composeRule.setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            ReaderBackHandler(
                markMenuOpen = markMenu,
                wordSelectionOpen = false,
                actionBarOpen = false,
                captureToolActive = captureTool,
                onDismissMarkMenu = { dismissed += "markMenu"; markMenu = false },
                onDismissWordSelection = { dismissed += "wordSelection" },
                onDismissActionBar = { dismissed += "actionBar" },
                onDismissCaptureTool = { dismissed += "captureTool"; captureTool = false },
            )
        }
        composeRule.waitForIdle()

        back()
        assertEquals(listOf("captureTool"), dismissed)

        // Tool closed: the handler disables itself, next back is not ours.
        back()
        assertEquals("still only one dismissal", listOf("captureTool"), dismissed)
    }
}
