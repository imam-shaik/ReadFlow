package com.example.readflow.feature.goals

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.feature.goals.R as GoalsR
import com.example.readflow.model.Goal
import com.example.readflow.model.GoalEngine
import com.example.readflow.model.GoalStatus
import com.example.readflow.ui.theme.ReadFlowTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-208: the list card offers **Cancel goal** while — and only while — the
 * goal is [GoalStatus.ACTIVE]. The branch used to read
 * `status.name == "ACTIVE"`, so the behaviour existed but the comparison was
 * untyped; these tests are what the typed comparison has to keep.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoalCardTest {

    @get:Rule
    val compose = createComposeRule()

    private val cancelLabel: String
        get() = ApplicationProvider.getApplicationContext<Context>()
            .getString(GoalsR.string.goals_cancel)

    private fun item(status: GoalStatus) = GoalListItem(
        goal = Goal(
            id = "g1",
            bookId = "b1",
            startDate = "2026-10-01",
            targetDate = null,
            targetDays = 30,
            readingDaysMask = 127,
            startPage = 0,
            minutesPerDay = null,
            status = status,
            createdAt = 0L,
        ),
        bookTitle = "Atomic Habits",
        pace = GoalEngine.Pace(
            achievedDays = 3,
            expectedDays = 4,
            goalDays = 30,
            goalMet = false,
            onPace = true,
            finished = false,
        ),
    )

    @Test
    fun activeGoal_offersCancel_andCancelDoesNotAlsoOpenTheGoal() {
        var opens = 0
        var cancels = 0
        compose.setContent {
            ReadFlowTheme {
                GoalCard(
                    item = item(GoalStatus.ACTIVE),
                    onOpen = { opens++ },
                    onCancel = { cancels++ },
                )
            }
        }

        compose.onNodeWithText(cancelLabel).performClick()
        assertEquals(1, cancels)
        assertEquals(0, opens)

        compose.onNodeWithText("Atomic Habits").performClick()
        assertEquals(1, opens)
        assertEquals(1, cancels)
    }

    @Test
    fun nonActiveGoals_hideCancel() {
        compose.setContent {
            ReadFlowTheme {
                Column {
                    GoalCard(item(GoalStatus.PAUSED), onOpen = {}, onCancel = {})
                    GoalCard(item(GoalStatus.DONE), onOpen = {}, onCancel = {})
                    GoalCard(item(GoalStatus.CANCELLED), onOpen = {}, onCancel = {})
                }
            }
        }

        assertTrue(
            "only an ACTIVE goal may be cancelled",
            compose.onAllNodesWithText(cancelLabel).fetchSemanticsNodes().isEmpty(),
        )
    }
}
