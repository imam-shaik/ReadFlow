package com.example.readflow.feature.goals

import android.Manifest
import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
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
import org.robolectric.Shadows.shadowOf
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
    private var createdReminderMinutes: Int? = null
    private var createCalls = 0
    private var permissionRequests = 0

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

    private fun setContent(remindersExist: Boolean = false) {
        compose.setContent {
            ReadFlowTheme {
                NewGoalDialog(
                    books = listOf(book("b1", "Wizard Book")),
                    remindersExist = remindersExist,
                    onCreate = { _, days, _, reminderMinutes, _, dateIso, startDateIso ->
                        createCalls += 1
                        createdDays = days
                        createdReminderMinutes = reminderMinutes
                        createdDate = dateIso
                        createdStart = startDateIso
                    },
                    onRequestNotificationPermission = { permissionRequests += 1 },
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

    /** RP-207: an invalid reminder time was the only draft error the wizard
     *  could reach by typing; the picker makes it unreachable (the verdict
     *  itself stays covered in core:model's GoalEngineTest). */
    @Test
    fun reminderOn_defaultTime_keepsCreateEnabled() {
        allowNotifications()
        setContent()
        pickBookAndTypeDays()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()

        compose.onNodeWithText("Enter a valid reminder time").assertDoesNotExist()
        compose.onNodeWithText("Create").assertIsEnabled()
    }

    /** RP-198: only the app's FIRST reminder ever opens the explain step —
     *  later reminders go straight to the honest banner. */
    @Test
    fun notFirstReminder_skipsExplain_goesStraightToBanner() {
        denyNotifications()
        setContent(remindersExist = true)

        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()

        assertEquals(0, permissionRequests)
        compose.onNodeWithText("ReadFlow asks for notification permission once, when you create your first reminder.")
            .assertDoesNotExist()
        compose.onNodeWithText("Notifications are off, so this reminder will be silently skipped.")
            .performScrollTo()
            .assertIsDisplayed()
    }

    /** RP-198: first opt-in explains itself — no silent system prompt. */
    @Test
    fun reminderToggle_firstEnable_showsExplainStepBeforeAnyRequest() {
        denyNotifications()
        setContent()

        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()

        assertEquals(0, permissionRequests)
        compose.onNodeWithText("ReadFlow asks for notification permission once, when you create your first reminder.")
            .performScrollTo()
            .assertIsDisplayed()
    }

    /** RP-198: the request happens on Continue, exactly once for the session. */
    @Test
    fun explainContinue_requestsOnce_andStopsAsking() {
        denyNotifications()
        setContent()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()

        compose.onNodeWithText("Continue").performScrollTo().performClick()
        assertEquals(1, permissionRequests)

        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performClick()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performClick()
        assertEquals(1, permissionRequests)
        compose.onNodeWithText("ReadFlow asks for notification permission once, when you create your first reminder.")
            .assertDoesNotExist()
    }

    /** RP-198: denied permission gets the wizard's honest, non-blocking banner. */
    @Test
    fun reminderOn_permissionDenied_showsBannerWithSystemSettingsAction() {
        denyNotifications()
        setContent()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()
        compose.onNodeWithText("Continue").performScrollTo().performClick()

        compose.onNodeWithText("Notifications are off, so this reminder will be silently skipped.")
            .performScrollTo()
            .assertIsDisplayed()
        compose.onNodeWithText("Open settings").performScrollTo().assertIsDisplayed()
    }

    /** RP-198: the time comes from the picker dialog, never from free text. */
    @Test
    fun reminderTime_isPickedFromDialog_notFreeTyped() {
        allowNotifications()
        setContent()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()

        compose.onNodeWithText("Hour (0–23)").assertDoesNotExist()
        compose.onNodeWithText("20:00").performScrollTo().assertIsDisplayed()
        compose.onNodeWithContentDescription("Pick reminder time").performScrollTo().performClick()
        compose.onNodeWithText("Select").assertIsDisplayed()
    }

    /** RP-198: what the picker confirms is what onCreate receives. */
    @Test
    fun create_passesThePickedReminderMinutes() {
        allowNotifications()
        setContent()
        pickBookAndTypeDays()
        compose.onNodeWithTag(REMINDER_SWITCH_TAG).performScrollTo().performClick()
        compose.onNodeWithContentDescription("Pick reminder time").performScrollTo().performClick()
        compose.onNodeWithText("Select").performClick()

        compose.onNodeWithText("Create").performClick()

        assertEquals(1, createCalls)
        assertEquals(20 * 60, createdReminderMinutes)
    }

    private fun denyNotifications() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun allowNotifications() {
        shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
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
