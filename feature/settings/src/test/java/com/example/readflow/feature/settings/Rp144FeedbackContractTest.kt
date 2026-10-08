package com.example.readflow.feature.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-144 (feedback polish): the gestures pane shows its tap-zone values
 * through one translatable format string (not a label + concatenation no
 * translation can reorder) and carries the hint that says what the zones do;
 * the typography steppers resolve their preview values through the named
 * defaults instead of raw literals.
 */
class Rp144FeedbackContractTest {

    private val screen: String =
        File("src/main/java/com/example/readflow/feature/settings/SettingsScreen.kt").readText()
    private val strings: String =
        File("src/main/res/values/strings.xml").readText()

    @Test
    fun tapZonesRow_isOneFormattedMessageWithAHint() {
        val tapZones = strings.lineSequence().first { it.contains("settings_tap_zones") }
        assertTrue(
            "the values must travel as format args: $tapZones",
            tapZones.contains("%1\$d") && tapZones.contains("%2\$d"),
        )
        assertTrue(
            "the hint explaining the zones must exist",
            strings.contains("name=\"settings_gestures_hint\""),
        )
        assertTrue(
            "the pane must show the hint",
            screen.contains("SettingsR.string.settings_gestures_hint"),
        )
        assertTrue(
            "the pane must format the values through the string",
            screen.contains("SettingsR.string.settings_tap_zones,"),
        )
        assertFalse(
            "no label + concatenation left",
            screen.contains("tapZoneLeftPercent}%"),
        )
    }

    @Test
    fun typographyPreview_resolvesTheNamedDefaults() {
        assertTrue(screen.contains("TypographyRanges.LINE_HEIGHT_DEFAULT"))
        assertTrue(screen.contains("TypographyRanges.PAGE_MARGINS_DEFAULT"))
    }
}
