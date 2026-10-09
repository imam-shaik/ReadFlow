package com.example.readflow.feature.goals

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.example.readflow.model.GoalEngine
import com.example.readflow.ui.theme.ReadFlowTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-203: the weekday chips used to say "M T W T F S S" — TalkBack read out a
 * stream of indistinguishable letters. They now carry full names, and the
 * wrapping row (rather than one wide line) keeps them on a phone-sized screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReadingDaysPickerTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dayChips_announceFullWeekdayNames_notLetters() {
        compose.setContent {
            ReadFlowTheme { ReadingDaysPicker(mask = 0, onChange = {}) }
        }

        listOf(
            "Monday", "Tuesday", "Wednesday", "Thursday",
            "Friday", "Saturday", "Sunday",
        ).forEach { compose.onNodeWithText(it).assertExists() }

        // The single-letter labels are gone — nothing in the picker reads as a
        // bare "M" (or any other letter the reader cannot tell apart).
        assertTrue(
            compose.onAllNodesWithText("M").fetchSemanticsNodes().isEmpty(),
        )
    }

    @Test
    fun dayChip_clickTogglesItsBit() {
        var mask = GoalEngine.MASK_EVERY_DAY
        compose.setContent {
            ReadFlowTheme {
                ReadingDaysPicker(mask = mask, onChange = { mask = it })
            }
        }

        compose.onNodeWithText("Monday").performClick()

        assertEquals(GoalEngine.MASK_EVERY_DAY and (1 shl 0).inv(), mask)
    }
}
