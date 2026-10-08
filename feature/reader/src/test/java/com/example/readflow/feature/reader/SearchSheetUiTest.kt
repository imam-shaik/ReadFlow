package com.example.readflow.feature.reader

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.document.SearchHit
import com.example.readflow.model.ReadingLocation
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * RP-127 (F7): the search result rows key on [SearchHit.id], so two identical
 * excerpts at one location render as two rows instead of colliding as list
 * keys (a runtime crash), and the next/prev controls are labelled for
 * TalkBack (N7) and only step while there are results.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchSheetUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun label(res: Int): String = context.getString(res)

    @Test
    fun openingSearch_focusesTheQueryField() {
        composeRule.setContent {
            SearchSheetContent(
                onQuery = {},
                results = emptyList(),
                content = Color.Black,
                onJump = {},
                onPrevious = {},
                onNext = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(label(R.string.reader_search_hint))
            .assertIsFocused()
    }

    @Test
    fun duplicateExcerpts_renderBothRows_withoutACollision() {
        val hit = SearchHit(ReadingLocation.Pdf(page = 1), "the same tail", "2")
        composeRule.setContent {
            SearchSheetContent(
                onQuery = {},
                results = listOf(hit.copy(id = "0"), hit.copy(id = "1")),
                content = Color.Black,
                onJump = {},
                onPrevious = {},
                onNext = {},
            )
        }

        composeRule.onAllNodesWithText("the same tail").assertCountEquals(2)
    }

    @Test
    fun resultRow_tapJumpsToTheHit() {
        var jumpedTo: ReadingLocation? = null
        composeRule.setContent {
            SearchSheetContent(
                onQuery = {},
                results = listOf(SearchHit(ReadingLocation.Pdf(page = 1), "tail", "2", id = "0")),
                content = Color.Black,
                onJump = { jumpedTo = it },
                onPrevious = {},
                onNext = {},
            )
        }

        composeRule.onAllNodesWithText("tail").onFirst().performClick()
        assertEquals(ReadingLocation.Pdf(page = 1), jumpedTo)
    }

    @Test
    fun nextAndPrevious_areLabelledAndOnlyActiveWithResults() {
        var next = 0
        var previous = 0
        composeRule.setContent {
            SearchSheetContent(
                onQuery = {},
                results = emptyList(),
                content = Color.Black,
                onJump = {},
                onPrevious = { previous++ },
                onNext = { next++ },
            )
        }

        val prevNode = composeRule.onAllNodesWithContentDescription(label(R.string.reader_search_prev))
        val nextNode = composeRule.onAllNodesWithContentDescription(label(R.string.reader_search_next))
        prevNode.assertCountEquals(1)
        nextNode.assertCountEquals(1)
        composeRule.onNodeWithContentDescription(label(R.string.reader_search_prev)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(label(R.string.reader_search_next)).assertIsNotEnabled()
        composeRule.onNodeWithContentDescription(label(R.string.reader_search_next)).performClick()
        assertEquals("a disabled control must not step", 0, next)
    }

    @Test
    fun nextAndPrevious_reportAPressWithResults() {
        var next = 0
        var previous = 0
        composeRule.setContent {
            SearchSheetContent(
                onQuery = {},
                results = listOf(SearchHit(ReadingLocation.Pdf(page = 1), "tail", "2", id = "0")),
                content = Color.Black,
                onJump = {},
                onPrevious = { previous++ },
                onNext = { next++ },
            )
        }

        composeRule.onNodeWithContentDescription(label(R.string.reader_search_next))
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithContentDescription(label(R.string.reader_search_prev))
            .assertIsEnabled()
            .performClick()
        assertEquals(1, next)
        assertEquals(1, previous)
    }
}
