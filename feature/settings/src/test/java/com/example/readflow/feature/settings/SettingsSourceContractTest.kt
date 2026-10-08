package com.example.readflow.feature.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-143 (source contracts): the dropdown label `when`s list their options
 * explicitly - unknown keys present as TEXT / NORMAL, matching what the
 * repository itself falls back to.
 */
class SettingsSourceContractTest {

    private val source: String =
        File("src/main/java/com/example/readflow/feature/settings/SettingsScreen.kt").readText()

    @Test
    fun speedDropdowns_stateEveryOptionExplicitly() {
        assertTrue(source.contains("\"GREEN\" -> green"))
        assertFalse(source.contains("else -> green"))
        assertTrue(source.contains("SPEED_FONT_WEIGHT_NORMAL -> normal"))
        assertTrue(source.contains("else -> pageText"))
    }
}
