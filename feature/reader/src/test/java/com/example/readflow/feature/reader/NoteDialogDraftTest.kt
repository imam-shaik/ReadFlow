package com.example.readflow.feature.reader

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.reader.R as ReaderR

/**
 * RP-157 (F9.3): the note draft survives a saved-instance-state restore —
 * rotation (and process death) must never silently discard user writing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteDialogDraftTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val hint: String
        get() = ApplicationProvider.getApplicationContext<Context>()
            .getString(ReaderR.string.reader_note_hint)

    @Test
    fun theDraftSurvivesASavedInstanceStateRestore() {
        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            NoteDialog(
                background = Color.Black,
                content = Color.White,
                onSave = { _ -> true },
                onSaved = {},
                onDismiss = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(hint).performTextInput("half a draft")
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("half a draft").assertExists()
    }
}
