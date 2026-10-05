package com.example.readflow.ui.components

import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-175: a fresh account (or a cleared history) has no reading days. The
 * heat-map used to `check(rows >= 1)` *inside* the DrawScope, so rendering
 * an empty range threw `IllegalStateException` mid-draw — the KDoc's
 * "empty days are drawn hollow" promise notwithstanding.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HeatMapEmptyTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun emptyDaysRenderWithoutThrowing() {
        compose.setContent {
            // The caller-given height matters: with no explicit size the empty
            // grid collapses to 0 px and never draws, so the old check could
            // not fire. A sized caller (panels that reserve the row) drew it.
            HeatMap(
                days = emptyList(),
                contentDescriptionText = "Reading days",
                modifier = Modifier.height(HEAT_ROW_HEIGHT),
            )
        }
        compose.onRoot().assertExists()
        compose.onNodeWithContentDescription("Reading days").assertExists()
        // Force the draw phase: the old check lived in the DrawScope and only
        // fired when the canvas was actually drawn.
        compose.onRoot().captureToImage()
        compose.waitForIdle()
    }

    private companion object {
        val HEAT_ROW_HEIGHT = 96.dp
    }
}
