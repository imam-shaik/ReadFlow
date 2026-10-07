package com.example.readflow.feature.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-138 (F3): the fit-mode overflow items - all three modes are offered,
 * picking one reports it back, and the active mode carries the selected
 * state that TalkBack announces.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfFitModeItemsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun items_offerAllThreeModes() {
        composeRule.setContent {
            // The menu lays the items out in a column; mirror that host so
            // the nodes do not stack on the same origin.
            Column {
                PdfFitModeItems(fitMode = PdfFitMode.WIDTH, onSelect = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Fit width").assertExists()
        composeRule.onNodeWithText("Fit height").assertExists()
        composeRule.onNodeWithText("Actual size").assertExists()
    }

    @Test
    fun pickingHeight_reportsThatMode() {
        var picked: PdfFitMode? = null
        composeRule.setContent {
            Column {
                PdfFitModeItems(fitMode = PdfFitMode.WIDTH, onSelect = { picked = it })
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Fit height").performClick()
        composeRule.waitForIdle()

        assertEquals(PdfFitMode.HEIGHT, picked)
    }

    @Test
    fun activeMode_isSelected_theOthersAreNot() {
        composeRule.setContent {
            Column {
                PdfFitModeItems(fitMode = PdfFitMode.ACTUAL, onSelect = {})
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Actual size").assertIsSelected()
        composeRule.onNodeWithText("Fit width").assertIsNotSelected()
        composeRule.onNodeWithText("Fit height").assertIsNotSelected()
    }
}
