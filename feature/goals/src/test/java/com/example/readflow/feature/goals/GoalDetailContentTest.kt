package com.example.readflow.feature.goals

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import com.example.readflow.model.GoalProgress
import com.example.readflow.model.GoalStatus
import com.example.readflow.ui.theme.ReadFlowTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-195 (F12.2): the calculation card has to show what the spec lists —
 * *start date, target date, days since start, pages read since start, days
 * left (calendar + reading days), pages/day today, ahead/behind* — and, when
 * the reader is behind, the new daily target **in neutral language**.
 *
 * Also the regression it replaces: the old card mapped an enum name through an
 * `else` branch, so a state with no verdict at all rendered as "On track".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalDetailContentTest {

    @get:Rule
    val compose = createComposeRule()

    private fun setContent(
        calendarDaysLeft: Int = 12,
        readingDaysLeft: Int = 8,
        dailyTargetPages: Int = 13,
        progressState: GoalProgress? = GoalProgress.ON_TRACK,
        status: GoalStatus = GoalStatus.ACTIVE,
        paused: Boolean = false,
    ) {
        compose.setContent {
            ReadFlowTheme {
                GoalDetailContent(
                    bookTitle = "Atomic Habits",
                    paused = paused,
                    status = status,
                    startDate = "2026-09-01",
                    targetDate = "2026-11-30",
                    daysSince = 30,
                    pagesSince = 120,
                    calendarDaysLeft = calendarDaysLeft,
                    readingDaysLeft = readingDaysLeft,
                    dailyTargetPages = dailyTargetPages,
                    dailyMinutes = 26,
                    progressState = progressState,
                    totalPages = 352,
                    currentPage = 120,
                    onEdit = {},
                    onPause = {},
                    onResume = {},
                    onExtend = {},
                    onMarkDone = {},
                )
            }
        }
    }

    /**
     * The card lives in a LazyColumn: reach the row first, so an item that is
     * still outside the composition is scrolled into it before asserting.
     */
    private fun assertShown(text: String) {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(text))
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    private fun assertAbsent(text: String) {
        assertTrue(compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isEmpty())
    }

    /**
     * The action buttons (pause/extend/edit/mark done) live in the list's last
     * item — compose it before asserting about its contents either way.
     */
    private fun scrollToActions() {
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Edit goal"))
    }

    @Test
    fun calcCard_showsBothDatesAndBothDayBudgets() {
        setContent()

        assertShown("Start date")
        assertShown("Target date")
        assertShown("Days since start")
        assertShown("30")
        assertShown("Pages read since start")
        assertShown("Calendar days left")
        assertShown("12")
        assertShown("Reading days left")
        assertShown("8")

        // D17: the stored yyyy-MM-dd key never reaches the screen — it is
        // rendered through the module's locale-aware formatter.
        assertAbsent("2026-11-30")
        assertAbsent("2026-09-01")
    }

    @Test
    fun behindPace_statesThePaceThenTheNeutralDailyTarget() {
        setContent(progressState = GoalProgress.BEHIND, dailyTargetPages = 13)

        assertShown("Behind pace")
        assertShown("13 pages/day keeps you on track")
    }

    @Test
    fun behindPace_atOnePageASaysPageNotPages() {
        setContent(progressState = GoalProgress.BEHIND, dailyTargetPages = 1)

        assertShown("1 page/day keeps you on track")
    }

    @Test
    fun onTrack_showsNoBehindReframe() {
        setContent(progressState = GoalProgress.ON_TRACK)

        assertShown("On track")
        assertAbsent("keeps you on track")
    }

    /** RP-195: a missing verdict is not a verdict of "On track". */
    @Test
    fun noCalculation_claimsWithoutAPace() {
        setContent(progressState = null)

        assertShown("Pages per day")
        assertAbsent("On track")
        assertAbsent("Behind pace")
        assertAbsent("keeps you on track")
    }

    /** D17: goal dates are formatted for the locale, never shown as a key. */
    @Test
    fun formatGoalDay_isLocaleFormatted_andPassesBadKeysThrough() {
        assertNotEquals("2026-09-27", formatGoalDay("2026-09-27"))
        assertNotEquals("", formatGoalDay("2026-09-27"))
        assertNotEquals("", formatGoalDay("2026-11-30"))
        // An empty target (no calculation yet) stays empty rather than
        // throwing in the middle of layout.
        assertEquals("", formatGoalDay(""))
    }

    /**
     * RP-208: the status label and the mark-done control are branches on a
     * typed [GoalStatus] — they used to be string literals compared against
     * a `status: String` fed by `goal.status.name`.
     */
    @Test
    fun activeGoal_saysActive_andOffersMarkDone() {
        setContent(status = GoalStatus.ACTIVE)

        assertShown("Active")
        assertShown("Mark as done")
    }

    /** RP-208: a finished goal reads "Goal met" and cannot be marked done twice. */
    @Test
    fun doneGoal_saysGoalMet_andWithdrawsMarkDone() {
        setContent(status = GoalStatus.DONE)

        assertShown("Goal met")
        scrollToActions()
        assertAbsent("Mark as done")
    }

    /** RP-208: a paused goal keeps its own label and still offers completion. */
    @Test
    fun pausedGoal_saysPaused_andKeepsMarkDone() {
        setContent(paused = true, status = GoalStatus.PAUSED)

        assertShown("Paused")
        assertShown("Mark as done")
    }

    /**
     * RP-203 (D17): the progress bar's announced text comes from resources —
     * it used to be a hardcoded English literal TalkBack could never translate.
     */
    @Test
    fun progressContentDescription_comesFromResources() {
        setContent()

        // 120 of 352 pages → 34%.
        compose.onNodeWithContentDescription("Book progress: 34%").assertExists()
    }
}
