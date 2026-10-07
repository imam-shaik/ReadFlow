package com.example.readflow.feature.reader

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import android.content.Context
import com.example.readflow.document.TocItem
import com.example.readflow.model.ReadingLocation
import com.example.readflow.feature.reader.R as ReaderR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-140 (F7): the TOC sheet - nested entries render indented by depth, the
 * engine's chapter index marks exactly one row as selected (TalkBack hears
 * it; the label also goes bold + primary, never colour alone), a tap jumps
 * to that entry's location, and an empty TOC keeps its message.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TocSheetUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private val partOne = TocItem("Part One", ReadingLocation.Pdf(page = 0))
    private val chapterOneA = TocItem("Chapter 1.1", ReadingLocation.Pdf(page = 3))
    private val sectionA = TocItem("Section 1.1.1", ReadingLocation.Pdf(page = 5))
    private val chapterOneB = TocItem("Chapter 1.2", ReadingLocation.Pdf(page = 9))
    private val partTwo = TocItem("Part Two", ReadingLocation.Pdf(page = 20))
    private val nested = listOf(
        partOne.copy(
            children = listOf(
                chapterOneA.copy(children = listOf(sectionA)),
                chapterOneB,
            ),
        ),
        partTwo,
    )

    @Test
    fun nestedEntries_allRender_andEachLevelIsIndented() {
        composeRule.setContent {
            TocSheetContent(toc = nested, chapterIndex = null, content = Color.Black, onJump = {})
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Part One").assertExists()
        composeRule.onNodeWithText("Chapter 1.1").assertExists()
        composeRule.onNodeWithText("Section 1.1.1").assertExists()
        composeRule.onNodeWithText("Chapter 1.2").assertExists()
        composeRule.onNodeWithText("Part Two").assertExists()

        val partLeft = composeRule.onNodeWithText("Part One")
            .getUnclippedBoundsInRoot().left
        val chapterLeft = composeRule.onNodeWithText("Chapter 1.1")
            .getUnclippedBoundsInRoot().left
        val sectionLeft = composeRule.onNodeWithText("Section 1.1.1")
            .getUnclippedBoundsInRoot().left
        val partTwoLeft = composeRule.onNodeWithText("Part Two")
            .getUnclippedBoundsInRoot().left

        assertTrue("children indent past their parent", chapterLeft > partLeft)
        assertTrue("grandchildren indent past their parent", sectionLeft > chapterLeft)
        assertEquals("top-level entries align", partLeft, partTwoLeft)
    }

    @Test
    fun activeChapter_isSelected_theOthersAreNot() {
        // Titled order: 0=Part One, 1=Chapter 1.1, 2=Section 1.1.1,
        // 3=Chapter 1.2, 4=Part Two - index 1 is Chapter 1.1.
        composeRule.setContent {
            TocSheetContent(toc = nested, chapterIndex = 1, content = Color.Black, onJump = {})
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Chapter 1.1").assertIsSelected()
        composeRule.onNodeWithText("Part One").assertIsNotSelected()
        composeRule.onNodeWithText("Section 1.1.1").assertIsNotSelected()
        composeRule.onNodeWithText("Chapter 1.2").assertIsNotSelected()
        composeRule.onNodeWithText("Part Two").assertIsNotSelected()
    }

    @Test
    fun unknownChapter_marksNothingSelected() {
        composeRule.setContent {
            TocSheetContent(toc = nested, chapterIndex = null, content = Color.Black, onJump = {})
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Part One").assertIsNotSelected()
        composeRule.onNodeWithText("Chapter 1.1").assertIsNotSelected()
        composeRule.onNodeWithText("Part Two").assertIsNotSelected()
    }

    @Test
    fun tappingANestedEntry_jumpsToItsLocation() {
        var jumpedTo: ReadingLocation? = null
        composeRule.setContent {
            TocSheetContent(
                toc = nested,
                chapterIndex = null,
                content = Color.Black,
                onJump = { jumpedTo = it },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Section 1.1.1").performClick()
        composeRule.waitForIdle()

        assertEquals(ReadingLocation.Pdf(page = 5), jumpedTo)
    }

    @Test
    fun emptyToc_keepsItsMessage() {
        composeRule.setContent {
            TocSheetContent(toc = emptyList(), chapterIndex = null, content = Color.Black, onJump = {})
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(context.getString(ReaderR.string.reader_toc_empty))
            .assertExists()
    }
}
