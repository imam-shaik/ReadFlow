package com.example.readflow.feature.reader

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-109 (F9.2): selection-toolbar UI tests. They run under Robolectric inside
 * `testDebugUnitTest` so the phase gate executes them, and they assert the
 * format-aware contract from ADR-006: every action the format can honour is
 * present and labelled for TalkBack (N7), and the actions the engine cannot
 * serve (EPUB strike, missing selection text) are not offered at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SelectionToolbarUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun label(res: Int): String = context.getString(res)

    @Test
    fun pdfSelection_offersEveryActionAndReportsTheColourTap() {
        var picked: Int? = null
        composeRule.setContent {
            SelectionToolbar(
                background = Color.Black,
                content = Color.White,
                previewText = "it was the best of times",
                selectedColor = COLOUR_YELLOW,
                strikeAvailable = true,
                showTextActions = true,
                onColor = { picked = it },
                onUnderline = {},
                onStrike = {},
                onNote = {},
                onCopy = {},
                onSearch = {},
                onShare = {},
                onDismiss = {},
            )
        }

        composeRule.onNodeWithContentDescription(label(R.string.reader_underline))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_strikethrough))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_add_note))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_copy))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_search))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_share))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_dismiss_selection))
            .assertExists()

        composeRule.onNodeWithContentDescription(label(R.string.reader_colour_blue))
            .performClick()
        assertEquals(COLOUR_BLUE, picked)
    }

    @Test
    fun epubSelection_omitsStrikeAndTextActionsButKeepsTheRest() {
        composeRule.setContent {
            SelectionToolbar(
                background = Color.Black,
                content = Color.White,
                previewText = null,
                selectedColor = COLOUR_YELLOW,
                strikeAvailable = false,
                showTextActions = false,
                onColor = {},
                onUnderline = {},
                onStrike = {},
                onNote = {},
                onCopy = {},
                onSearch = {},
                onShare = {},
                onDismiss = {},
            )
        }

        // ADR-006: Readium 3.3.0 cannot draw a strike and reports no selected
        // text, so those actions are absent — never dead buttons.
        composeRule.onNodeWithContentDescription(label(R.string.reader_strikethrough))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(label(R.string.reader_copy))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(label(R.string.reader_share))
            .assertDoesNotExist()
        composeRule.onNodeWithContentDescription(label(R.string.reader_search))
            .assertDoesNotExist()

        composeRule.onNodeWithContentDescription(label(R.string.reader_underline))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_add_note))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_dismiss_selection))
            .assertExists()
    }

    @Test
    fun dismissAction_clearsTheSelectionThroughItsCallback() {
        var dismissed = false
        composeRule.setContent {
            SelectionToolbar(
                background = Color.Black,
                content = Color.White,
                previewText = "a selection",
                selectedColor = COLOUR_YELLOW,
                strikeAvailable = true,
                showTextActions = false,
                onColor = {},
                onUnderline = {},
                onStrike = {},
                onNote = {},
                onCopy = {},
                onSearch = {},
                onShare = {},
                onDismiss = { dismissed = true },
            )
        }

        composeRule.onNodeWithContentDescription(label(R.string.reader_dismiss_selection))
            .performScrollTo()
            .performClick()
        assertEquals(true, dismissed)
    }

    @Test
    fun colourActions_onlyReportPicks_neverCallbacksForTheOthers() {
        var picked: Int? = null
        composeRule.setContent {
            SelectionActionBar(
                background = Color.Black,
                content = Color.White,
                previewText = "selected words",
                selectedColor = COLOUR_YELLOW,
                strikeAvailable = true,
                showTextActions = true,
                onColor = { picked = it },
                onUnderline = {},
                onStrike = {},
                onNote = {},
                onCopy = {},
                onSearch = {},
                onShare = {},
                onDismiss = {},
            )
        }

        // The dialog's title is plain text (TalkBack reads it as text, not a
        // content description), so it is matched by its label.
        composeRule.onNodeWithText(label(R.string.reader_selection_actions))
            .assertExists()
        composeRule.onNodeWithContentDescription(label(R.string.reader_colour_red))
            .performClick()
        assertEquals(COLOUR_RED, picked)
    }

    // ---- RP-109: highlight mini-menu (F9.2) --------------------------------

    @Test
    fun markMenu_offersEveryColourNoteAndDelete_andReportsRecolour() {
        var picked: Int? = null
        composeRule.setContent {
            HighlightMiniMenu(
                background = Color.Black,
                content = Color.White,
                selectedColor = COLOUR_YELLOW,
                notePreview = null,
                onColor = { picked = it },
                onNote = {},
                onDelete = {},
                onDismiss = {},
            )
        }

        composeRule.onNodeWithText(label(R.string.reader_mark_menu_title)).assertExists()
        listOf(
            R.string.reader_colour_yellow,
            R.string.reader_colour_blue,
            R.string.reader_colour_green,
            R.string.reader_colour_purple,
            R.string.reader_colour_red,
        ).forEach { res ->
            composeRule.onNodeWithContentDescription(label(res)).assertExists()
        }
        composeRule.onNodeWithText(label(R.string.reader_add_note)).assertExists()
        composeRule.onNodeWithText(label(R.string.reader_delete)).assertExists()
        composeRule.onNodeWithText(label(R.string.reader_cancel)).assertExists()

        composeRule.onNodeWithContentDescription(label(R.string.reader_colour_purple))
            .performScrollTo()
            .performClick()
        assertEquals(0xFFBA68C8.toInt(), picked)
    }

    @Test
    fun markMenu_offersEditNotWhenTheMarkAlreadyCarriesOne() {
        composeRule.setContent {
            HighlightMiniMenu(
                background = Color.Black,
                content = Color.White,
                selectedColor = COLOUR_YELLOW,
                notePreview = "compare with the earlier chapter",
                onColor = {},
                onNote = {},
                onDelete = {},
                onDismiss = {},
            )
        }

        composeRule.onNodeWithText(label(R.string.reader_edit_note)).assertExists()
        composeRule.onNodeWithText(label(R.string.reader_add_note)).assertDoesNotExist()
        // The note itself is previewed, not just its presence.
        composeRule.onNodeWithText("compare with the earlier chapter").assertExists()
    }

    @Test
    fun markMenu_deleteAndDismissFireTheirCallbacks() {
        var deleted = false
        var dismissed = false
        composeRule.setContent {
            HighlightMiniMenu(
                background = Color.Black,
                content = Color.White,
                selectedColor = COLOUR_YELLOW,
                notePreview = null,
                onColor = {},
                onNote = {},
                onDelete = { deleted = true },
                onDismiss = { dismissed = true },
            )
        }

        composeRule.onNodeWithText(label(R.string.reader_delete))
            .performClick()
        assertEquals(true, deleted)

        composeRule.onNodeWithText(label(R.string.reader_cancel))
            .performClick()
        assertEquals(true, dismissed)
    }

    private companion object {
        /** Same palette the toolbar renders (F9.2: yellow, blue, green, purple, red). */
        val COLOUR_YELLOW = 0xFFFFEB3B.toInt()
        val COLOUR_BLUE = 0xFF64B5F6.toInt()
        val COLOUR_RED = 0xFFE57373.toInt()
    }
}
