package com.example.readflow.feature.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-144 (feedback polish): source-level proof for the reader-side pieces -
 * the time-left string carries the spec's "estimate" label (F6), and the
 * resume pill rides the status-bar/cutout insets and politely announces
 * itself instead of a hardcoded offset and silence.
 */
class Rp144FeedbackContractTest {

    private val screen: String =
        File("src/main/java/com/example/readflow/feature/reader/ReaderScreen.kt").readText()
    private val strings: String =
        File("src/main/res/values/strings.xml").readText()

    @Test
    fun timeLeftLabel_saysItIsAnEstimate() {
        val line = strings.lineSequence().first { it.contains("reader_time_left") }
        assertTrue(
            "F6 labels the time-left figure an estimate: $line",
            line.contains("(estimate)"),
        )
    }

    @Test
    fun resumePill_usesInsetsAndAnnouncesItself() {
        val pill = screen.substringAfter("resumedPage?.let").substringBefore("private fun ErrorState")
        assertTrue(
            "the pill must ride the status bar/cutout, not a fixed offset",
            pill.contains("WindowInsets.statusBars.union(WindowInsets.displayCutout)"),
        )
        assertTrue(
            "TalkBack must learn where the reader landed",
            pill.contains("liveRegion = LiveRegionMode.Polite"),
        )
        assertFalse(
            "no hardcoded top offset left behind",
            pill.contains("padding(top = 48.dp)"),
        )
    }
}
