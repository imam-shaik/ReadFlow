package com.example.readflow.feature.reader

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-139 (F8): the paged-mode swipe - swiping left/right turns the page, a
 * vertical swipe still scrolls the page (the two gestures arbitrate through
 * event consumption exactly as the zone row needs), and a swipe is never
 * also a tap on the zones below.
 *
 * The harness mirrors the production geometry: a scrollable content box
 * (the page's `verticalScroll`) holding a page box whose zone row carries
 * the detector, with a filler below to give the vertical scroll a range.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfSwipeTurnTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val turns = mutableListOf<SwipeTurn>()
    private var taps = 0
    private var scrollState: ScrollState? = null

    @Test
    fun swipeLeft_turnsThePageNext_andDoesNotScroll() {
        swipeHost()

        composeRule.onNodeWithTag(SWIPE_LAYER_TAG).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        assertEquals(listOf(SwipeTurn.NEXT), turns)
        assertEquals("a horizontal swipe must not scroll the page", 0, scrollState!!.value)
    }

    @Test
    fun swipeRight_turnsThePagePrevious() {
        swipeHost()

        composeRule.onNodeWithTag(SWIPE_LAYER_TAG).performTouchInput { swipeRight() }
        composeRule.waitForIdle()

        assertEquals(listOf(SwipeTurn.PREVIOUS), turns)
    }

    @Test
    fun tap_stillFires_andASwipeIsNeverAlsoATap() {
        swipeHost()

        composeRule.onNodeWithTag(ZONE_TAG).performClick()
        composeRule.waitForIdle()
        assertEquals("a tap turns via the zone", 1, taps)
        assertEquals("a tap is not a swipe", 0, turns.size)

        composeRule.onNodeWithTag(SWIPE_LAYER_TAG).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()
        assertEquals("a swipe must not also fire the zone tap", 1, taps)
        assertEquals(listOf(SwipeTurn.NEXT), turns)
    }

    @Test
    fun verticalSwipe_scrollsThePage_andNeverTurns() {
        swipeHost()

        composeRule.onNodeWithTag(SWIPE_LAYER_TAG).performTouchInput { swipeUp() }
        composeRule.waitForIdle()

        assertTrue("a vertical swipe scrolls the page", scrollState!!.value > 0)
        assertEquals("a vertical swipe never turns the page", 0, turns.size)
    }

    @Test
    fun disabled_theSwipeDoesNothing() {
        swipeHost(enabled = false)

        composeRule.onNodeWithTag(SWIPE_LAYER_TAG).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        assertEquals(0, turns.size)
    }

    // ---- helpers ------------------------------------------------------------

    /**
     * Production geometry, scaled down: viewport 300 x 400 dp, the page box
     * fills it (short page), the zone row layer spans the page box and
     * carries the swipe detector, the zone child carries the tap detector,
     * and a tall filler below gives the vertical scroll a range.
     */
    private fun swipeHost(enabled: Boolean = true) {
        turns.clear()
        taps = 0
        scrollState = null
        composeRule.setContent {
            val state = rememberScrollState()
            scrollState = state
            val minDistancePx = with(LocalDensity.current) {
                SWIPE_TURN_MIN_DISTANCE_DP.dp.toPx()
            }
            Box(Modifier.size(VIEWPORT_WIDTH_DP.dp, VIEWPORT_HEIGHT_DP.dp)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(state),
                ) {
                    Box(Modifier.fillMaxWidth().height(PAGE_HEIGHT_DP.dp)) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .testTag(SWIPE_LAYER_TAG)
                                .pdfSwipeTurn(
                                    enabled = enabled,
                                    minDistancePx = minDistancePx,
                                    onTurn = { turns += it },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .testTag(ZONE_TAG)
                                    .pointerInput(Unit) {
                                        detectTapGestures { taps++ }
                                    },
                            )
                        }
                    }
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(SCROLL_FILLER_HEIGHT_DP.dp),
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }

    private companion object {
        const val SWIPE_LAYER_TAG = "pdf-swipe-layer"
        const val ZONE_TAG = "pdf-zone"
        const val VIEWPORT_WIDTH_DP = 300
        const val VIEWPORT_HEIGHT_DP = 400
        const val PAGE_HEIGHT_DP = 400
        const val SCROLL_FILLER_HEIGHT_DP = 800
    }
}
