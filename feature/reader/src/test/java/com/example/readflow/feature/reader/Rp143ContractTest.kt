package com.example.readflow.feature.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-143 (gesture constants/polish): source-level proof for the fixes that
 * live inline in the big screen file - the behaviour tests around them are
 * `ReaderSettingsLiveTest.volumeKeyAutoRepeat_isIgnored` (volume debounce),
 * `SearchSheetUiTest.openingSearch_focusesTheQueryField` (focus order), and
 * `PdfZoomMathTest` (the zone-span constant this batch now shares).
 */
class Rp143ContractTest {

    private val screen: String =
        File("src/main/java/com/example/readflow/feature/reader/ReaderScreen.kt").readText()
    private val viewModel: String =
        File("src/main/java/com/example/readflow/feature/reader/ReaderViewModel.kt").readText()

    @Test
    fun zoneMath_sharesTheNamedConstants() {
        assertTrue(screen.contains("ZONE_PERCENT_BASE - leftPercent - rightPercent"))
        assertEquals(
            "both zone weights floor on the shared MIN_ZONE_SPAN",
            2,
            screen.split("coerceAtLeast(MIN_ZONE_SPAN)").size - 1,
        )
        assertFalse("no raw 0.01f floor left", screen.contains("coerceAtLeast(0.01f)"))
    }

    @Test
    fun strokeWidths_convertDpAtDrawTime() {
        assertTrue(screen.contains("MARK_RULE_WIDTH_DP.dp.toPx()"))
        assertFalse(screen.contains("MARK_RULE_WIDTH_PX"))
        assertTrue(screen.contains("Stroke(AREA_BORDER_WIDTH_DP.dp.toPx())"))
        assertFalse(screen.contains("AREA_BORDER_WIDTH ="))
    }

    @Test
    fun captureModeWhens_areExhaustiveWithoutElse() {
        assertEquals(
            "mode + icon both list NONE/TEXT/AREA explicitly",
            2,
            screen.split("CaptureMode.NONE, CaptureMode.TEXT, CaptureMode.AREA").size - 1,
        )
        assertFalse(screen.contains("else -> CaptureMode"))
        assertFalse(screen.contains("else -> Icons.Default.Draw"))
    }

    @Test
    fun statusLabel_isHeightCappedAndNeverGrowsTheBar() {
        assertTrue(screen.contains("heightIn(max = SCRUB_LABEL_MIN_HEIGHT.dp)"))
        assertTrue(screen.contains("searchFocus.requestFocus()"))
    }

    @Test
    fun readiumHost_unwrapsContextsWithoutABlindCast() {
        assertTrue(screen.contains("fun android.content.Context.findFragmentActivity()"))
        assertFalse(screen.contains(" as androidx.fragment.app.FragmentActivity,"))
        assertTrue(viewModel.contains("if (event.repeatCount > 0) return false"))
    }
}
