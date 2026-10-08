package com.example.readflow.feature.reader

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.example.readflow.feature.reader.R as ReaderR

/**
 * RP-157 (F9.3 / Design §114): persistence failure shows "Couldn't save this
 * note. Your draft is preserved." with Retry — never silently discarding the
 * writing, and never closing the dialog before the save has landed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NoteDialogSaveFailureTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun aFailedSave_keepsTheDraftOpenAndOffersRetry() {
        composeRule.setContent {
            NoteDialog(
                background = Color.Black,
                content = Color.White,
                onSave = { false },
                onSaved = {},
                onDismiss = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(ReaderR.string.reader_note_hint))
            .performTextInput("precious words")
        composeRule.onNodeWithText(context.getString(ReaderR.string.reader_save))
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(ReaderR.string.reader_note_save_failed))
            .assertExists()
        composeRule.onNodeWithText("precious words").assertExists()
        composeRule.onNodeWithText(context.getString(ReaderR.string.reader_retry))
            .assertExists()
    }
}
