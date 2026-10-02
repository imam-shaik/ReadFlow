package com.example.readflow.feature.goals

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.example.readflow.model.DailyStat
import com.example.readflow.model.DashboardWindows
import com.example.readflow.model.HeatCell
import com.example.readflow.model.StatWindow
import com.example.readflow.ui.theme.ReadFlowTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-193 (F10): the dashboard panel renders every section the spec demands —
 * streak current/longest, the four windows with time/pages/words, the heat
 * map, per-book stats and the trailing-week bars — or the empty state when
 * there is no history at all.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StatsContentTest {

    @get:Rule
    val compose = createComposeRule()

    private val sample = StatsUiState(
        streakDays = 5,
        streakLongest = 12,
        windows = DashboardWindows(
            today = StatWindow(32, 4, 900),
            week = StatWindow(140, 22, 4100),
            month = StatWindow(480, 70, 14200),
            allTime = StatWindow(2400, 310, 72000),
        ),
        heatCells = List(10) { HeatCell(localDate = "2026-10-0$it", intensity = it / 9f) },
        recent = listOf(
            DailyStat("2026-10-05", 6 * 60_000L, 8, 1900, 2, true),
            DailyStat("2026-10-07", 32 * 60_000L, 4, 900, 1, true),
        ),
        perBook = listOf(
            BookStatsUi(
                bookId = "b1",
                title = "Atomic Habits",
                progressFraction = 0.42f,
                currentPage = 107,
                totalPages = 254,
                minutes = 45,
                pages = 22,
                words = 11000,
                avgWpm = 12,
                sessions = 3,
            ),
        ),
    )

    @Test
    fun rendersStreakWindowsHeatMapPerBookAndBars() {
        compose.setContent {
            ReadFlowTheme { StatsContent(sample) }
        }

        compose.onNodeWithText("Streak").assertExists()
        compose.onNodeWithText("5 days").assertExists()
        compose.onNodeWithText("Longest").assertExists()
        compose.onNodeWithText("12 days").assertExists()

        compose.onNodeWithText("Today").assertExists()
        compose.onNodeWithText("32 min · 4 pages · 900 words").assertExists()
        compose.onNodeWithText("This week").assertExists()
        compose.onNodeWithText("This month").assertExists()
        compose.onNodeWithText("All time").assertExists()
        compose.onNodeWithText("2400 min · 310 pages · 72000 words").assertExists()

        compose.onNodeWithContentDescription("12 weeks of reading activity").assertExists()

        compose.onNodeWithText("By book").assertExists()
        compose.onNodeWithText("Atomic Habits").assertExists()
        compose.onNodeWithText("Page 107 of 254").assertExists()
        compose.onNodeWithText("45 min · 22 pages · 11000 words").assertExists()
        compose.onNodeWithText("12 WPM avg").assertExists()
        compose.onNodeWithText("3 sessions").assertExists()

        compose.onNodeWithText("Last 7 days").assertExists()
        compose.onNodeWithText("32 min").assertExists()
    }

    @Test
    fun emptyHistory_showsEmptyState_notBlankDashboard() {
        compose.setContent {
            ReadFlowTheme { StatsContent(StatsUiState()) }
        }

        compose.onNodeWithText("No reading data yet").assertExists()
    }
}
