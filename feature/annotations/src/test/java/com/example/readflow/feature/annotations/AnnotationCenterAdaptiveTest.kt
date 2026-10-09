package com.example.readflow.feature.annotations

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 399 dp: a typical compact phone window (below the 600 dp breakpoint). */
private const val COMPACT_WIDTH_DP = 399

/** The spec's compact/expanded breakpoint — pane at or above this. */
private const val WIDE_WIDTH_DP = 600

/** Tall enough that neither presentation is clipped for the assertion. */
private const val PHONE_HEIGHT_DP = 844

/** The emulated tablet window height the wide tests run in. */
private const val TABLET_HEIGHT_DP = 768

private const val READER_TAG = "reader_slot"
private const val CENTER_TEXT = "Annotations"
private const val JUMP_TAG = "jump_to_annotation"

/**
 * RP-152 (F9.1): the Annotation Center adapts to the window instead of
 * living behind its own navigation route — a modal bottom sheet while the
 * window is compact, a docked side pane once it reaches the spec's 600 dp
 * breakpoint (BUILD_PLAN 310/420).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AnnotationCenterAdaptiveTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun compactWindow_presentsTheCenterAsAModalBottomSheet() {
        setHost(widthDp = COMPACT_WIDTH_DP)

        compose.onNodeWithTag(ANNOTATION_SHEET_TAG).assertIsDisplayed()
        compose.onNodeWithTag(ANNOTATION_PANE_TAG).assertDoesNotExist()
        // Both halves of the contract: the center's content and the reader it
        // sits on top of are still composed.
        compose.onNodeWithText(CENTER_TEXT).assertExists()
        compose.onNodeWithTag(READER_TAG).assertExists()
    }

    /**
     * Robolectric's default window is a 320 dp phone, so the wide tests run
     * against an emulated tablet window — the pane has to be laid out *and*
     * shown beside the reader for the jump to be clickable, which is exactly
     * what the breakpoint is for.
     */
    @Test
    @Config(sdk = [34], qualifiers = "w1024dp-h768dp")
    fun wideWindow_docksTheCenterAsASidePaneBesideTheReader() {
        setHost(widthDp = WIDE_WIDTH_DP, heightDp = TABLET_HEIGHT_DP)

        compose.onNodeWithTag(ANNOTATION_PANE_TAG)
            .assertIsDisplayed()
            .assertWidthIsEqualTo(PANE_WIDTH_DP.dp)
        compose.onNodeWithTag(ANNOTATION_SHEET_TAG).assertDoesNotExist()
        compose.onNodeWithText(CENTER_TEXT).assertExists()
        compose.onNodeWithTag(READER_TAG).assertExists()
    }

    @Test
    fun closedCenter_compactWindowShowsTheReaderAlone() {
        setHost(widthDp = COMPACT_WIDTH_DP, visible = false)

        compose.onNodeWithTag(ANNOTATION_SHEET_TAG).assertDoesNotExist()
        compose.onNodeWithTag(ANNOTATION_PANE_TAG).assertDoesNotExist()
        compose.onNodeWithTag(READER_TAG).assertExists()
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1024dp-h768dp")
    fun closedCenter_wideWindowShowsTheReaderAlone() {
        setHost(widthDp = WIDE_WIDTH_DP, heightDp = TABLET_HEIGHT_DP, visible = false)

        compose.onNodeWithTag(ANNOTATION_PANE_TAG).assertDoesNotExist()
        compose.onNodeWithTag(ANNOTATION_SHEET_TAG).assertDoesNotExist()
        compose.onNodeWithTag(READER_TAG).assertExists()
    }

    @Test
    fun compactJump_reportsTheAnchorAndClosesTheSheet() {
        val jumps = mutableListOf<String>()
        var closes = 0
        setHost(
            widthDp = COMPACT_WIDTH_DP,
            onClose = { closes++ },
            onJumpToAnnotation = { jumps += it },
            center = { _, jump ->
                Button(onClick = { jump("a1") }, modifier = Modifier.testTag(JUMP_TAG)) {
                    Text("Jump")
                }
            },
        )

        compose.onNodeWithTag(JUMP_TAG).performClick()

        assertEquals("the row's tap must report the anchor", listOf("a1"), jumps)
        assertEquals(
            "the sheet covers the anchor it jumps to, so it must dismiss",
            1,
            closes,
        )
    }

    @Test
    @Config(sdk = [34], qualifiers = "w1024dp-h768dp")
    fun wideJump_reportsTheAnchorAndKeepsThePaneOpen() {
        val jumps = mutableListOf<String>()
        var closes = 0
        setHost(
            widthDp = WIDE_WIDTH_DP,
            heightDp = TABLET_HEIGHT_DP,
            onClose = { closes++ },
            onJumpToAnnotation = { jumps += it },
            center = { _, jump ->
                Button(onClick = { jump("a1") }, modifier = Modifier.testTag(JUMP_TAG)) {
                    Text("Jump")
                }
            },
        )

        compose.onNodeWithTag(JUMP_TAG).performClick()

        assertEquals("the row's tap must report the anchor", listOf("a1"), jumps)
        assertEquals(
            "the reader sits beside the pane, so the pane stays open",
            0,
            closes,
        )
    }

    /**
     * Renders the host inside a fixed-size window: [widthDp] is exactly the
     * width [AnnotationCenterHost] measures, which is how the compact/pane
     * branch is chosen under test. One call per test — the rule accepts a
     * single content.
     */
    private fun setHost(
        widthDp: Int,
        heightDp: Int = PHONE_HEIGHT_DP,
        visible: Boolean = true,
        onClose: () -> Unit = {},
        onJumpToAnnotation: (String) -> Unit = {},
        center: @Composable (onClose: () -> Unit, onJumpToAnnotation: (String) -> Unit) -> Unit =
            { _, _ -> Text(CENTER_TEXT) },
        content: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize().testTag(READER_TAG))
        },
    ) {
        compose.setContent {
            Box(Modifier.size(width = widthDp.dp, height = heightDp.dp)) {
                AnnotationCenterHost(
                    visible = visible,
                    onClose = onClose,
                    onJumpToAnnotation = onJumpToAnnotation,
                    center = center,
                    content = content,
                )
            }
        }
        compose.waitForIdle()
    }
}
