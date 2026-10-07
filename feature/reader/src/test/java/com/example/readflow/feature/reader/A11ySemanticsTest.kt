package com.example.readflow.feature.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-141 (N7): the PDF tap zones and the ink chips announce as buttons and
 * activate through the semantics tree (TalkBack's double-tap dispatches the
 * click action, not the raw pointer gesture), and every interactive reader
 * target reaches the 48 dp minimum while the visible ink circle stays small.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class A11ySemanticsTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun pageTurnZone_announcesLabelAndButton() {
        composeRule.setContent {
            Box(
                Modifier
                    .size(120.dp)
                    .pageTurnZoneSemantics("Previous page") {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Previous page")
            .assertHasClickAction()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button),
            )
    }

    @Test
    fun pageTurnZone_activationFiresTheTurn() {
        var turns = 0
        composeRule.setContent {
            Box(
                Modifier
                    .size(120.dp)
                    .pageTurnZoneSemantics("Next page") { turns++ },
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("Next page")
            .assertHasClickAction()
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, turns)
    }

    @Test
    fun inkChip_announcesLabelAndButton() {
        composeRule.setContent {
            Box(
                Modifier
                    .size(48.dp)
                    .clickable {}
                    .inkChipSemantics("green"),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithContentDescription("green")
            .assertHasClickAction()
            .assert(
                SemanticsMatcher.expectValue(SemanticsProperties.Role, androidx.compose.ui.semantics.Role.Button),
            )
    }

    @Test
    fun touchTargets_meetTheFortyEightDpMinimum() {
        assertTrue("ink chip target", INK_CHIP_TARGET_DP >= 48)
        assertTrue("scrub dismiss target", SCRUB_CHIP_TARGET >= 48)
        assertTrue("visible ink circle stays under the target", INK_CHIP_TARGET_DP > INK_CHIP_SIZE_DP.dp.value.toInt())
    }

    @Test
    fun readerScreen_wiresTheProductionZonesAndChips() {
        val source = java.io.File(
            "src/main/java/com/example/readflow/feature/reader/ReaderScreen.kt",
        ).readText()
        assertTrue(source.contains("pageTurnZoneSemantics(previousZoneLabel)"))
        assertTrue(source.contains("pageTurnZoneSemantics(nextZoneLabel)"))
        assertEquals(2, source.split("inkChipSemantics(").size - 1)
        assertTrue(source.contains(".size(INK_CHIP_TARGET_DP.dp)"))
        assertTrue(source.contains(".size(INK_CHIP_SIZE_DP.dp)"))
    }
}
