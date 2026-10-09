package com.example.readflow.feature.goals

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.example.readflow.model.Book
import com.example.readflow.model.BookFormat
import com.example.readflow.model.BookStatus
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.IndexState
import com.example.readflow.model.ProgressSnapshot
import com.example.readflow.ui.theme.ReadFlowTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-196 / RP-207 / RP-203: the wizard itself — an editable start date that
 * reaches onCreate, a Create button that is disabled (with a reason line)
 * while the draft is illegal, and weekday chips that a screen reader can
 * pronounce.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NewGoalDialogTest {

    @get:Rule
    val compose = createComposeRule()

    private var createdDays: Int? = null
    private var createdStart: String? = null
    private var createdDate: String? = null
    private var createCalls = 0

    private fun book(id: String, title: String) = Book(
        id = id,
        title = title,
        author = null,
        format = BookFormat.PDF,
        sha256 = id,
        sizeBytes = 1L,
        storedPath = "/$id",
        readablePath = null,
        coverPath = null,
        totalPages = 352,
        totalWords = null,
        status = BookStatus.READING,
        favorite = false,
        importedAt = 1L,
        lastOpenedAt = null,
        languageTag = null,
        indexState = IndexState.READY,
        progress = ProgressSnapshot(currentPage = 0, totalPages = 352, fraction = 0f),
    )

    private fun setContent() {
        compose.setContent {
            ReadFlowTheme {
                NewGoalDialog(
                    books = listOf(book("b1", "Wizard Book")),
                    onCreate = { _, days, _, _, _, dateIso, startDateIso ->
                        createCalls += 1
                        createdDays = days
                        createdDate = dateIso
                        createdStart = startDateIso
                    },
                    onRequestNotificationPermission = {},
                    onDismiss = {},
                )
            }
        }
    }

    /** RP-196: the field is there, defaults to today and opens a picker. */
    @Test
    fun startDate_defaultsToToday_andIsEditable() {
        setContent()

        compose.onNodeWithText(GoalEngine.dayKey(GoalEngine.today()))
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithContentDescription("Pick start date")
            .performScrollTo()
            .performClick()
        // The picker's own confirm button proves the calendar opened.
        compose.onNodeWithText("Select").assertIsDisplayed()
    }

    /** RP-196: what the dialog calls "today" is the start it hands to the VM. */
    @Test
    fun create_passesTheStartAndTheTypedDays() {
        setContent()
        pickBookAndTypeDays()

        compose.onNodeWithText("Create").performClick()

        assertEquals(1, createCalls)
        assertEquals(GoalEngine.dayKey(GoalEngine.today()), createdStart)
        assertEquals(10, createdDays)
        assertEquals(null, createdDate)
    }

    /** RP-207: no reading days means no goal — and the dialog says which. */
    @Test
    fun create_isDisabledWithoutReadingDays_andSaysWhy() {
        setContent()
        // The book is chosen — the draft verdict alone must hold the button.
        pickBook()
        listOf(
            "Monday", "Tuesday", "Wednesday", "Thursday",
            "Friday", "Saturday", "Sunday",
        ).forEach { compose.onNodeWithText(it).performScrollTo().performClick() }

        compose.onNodeWithText("Choose at least one reading day")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Create").assertIsNotEnabled()
    }

    /** RP-207: a reminder with no readable time is an invalid draft. */
    @Test
    fun create_isDisabledWithAReminderAndNoTime_andSaysWhy() {
        setContent()
        pickBook()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()
        compose.onNodeWithText("20").performScrollTo().performClick().performTextClearance()

        compose.onNodeWithText("Enter a valid reminder time")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Create").assertIsNotEnabled()
    }

    private fun pickBook() {
        compose.onNodeWithText("Book").performScrollTo().performClick()
        compose.onNodeWithText("Book").performTextInput("Wiz")
        compose.onNodeWithText("Wizard Book").performClick()
    }

    private fun pickBookAndTypeDays() {
        pickBook()
        compose.onNodeWithText("Finish within (days)").performScrollTo().performClick()
        compose.onNodeWithText("Finish within (days)").performTextInput("10")
    }
}
