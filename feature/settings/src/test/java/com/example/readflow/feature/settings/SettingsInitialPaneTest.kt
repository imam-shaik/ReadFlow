package com.example.readflow.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-140 (F7): the reader's Appearance menu item deep-links the settings
 * screen onto the appearance pane - the nav arg resolves to that pane, and
 * anything unknown or absent opens the hub instead of stranding the user.
 */
class SettingsInitialPaneTest {

    @Test
    fun appearanceName_opensTheAppearancePane() {
        assertEquals(SettingsPane.APPEARANCE, settingsPaneNamed("appearance"))
    }

    @Test
    fun theNameMatchesCaseInsensitively() {
        assertEquals(SettingsPane.APPEARANCE, settingsPaneNamed("APPEARANCE"))
        assertEquals(SettingsPane.APPEARANCE, settingsPaneNamed("Appearance"))
    }

    @Test
    fun unknownOrMissingNames_openTheHub() {
        assertEquals(SettingsPane.ROOT, settingsPaneNamed(null))
        assertEquals(SettingsPane.ROOT, settingsPaneNamed(""))
        assertEquals(SettingsPane.ROOT, settingsPaneNamed("typography-ish"))
    }
}
