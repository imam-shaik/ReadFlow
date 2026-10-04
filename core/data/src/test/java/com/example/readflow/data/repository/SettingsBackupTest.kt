package com.example.readflow.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.lang.reflect.Modifier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-013 (F13): the settings backup must carry EVERY app setting, not a
 * hand-picked subset — otherwise a restore silently reverts preferences the
 * user set (flags, typography, import cap…). The drift test fails the moment
 * `AppSettings` grows a field `SettingsBackup` doesn't mirror, and the
 * round-trip proves each field survives encode → decode → DataStore → read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsBackupTest {

    private lateinit var repository: SettingsRepository

    /** Same codec shape as BackupManager's (unknown keys ignored). */
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        repository = SettingsRepository(ApplicationProvider.getApplicationContext<Context>())
    }

    private fun instancePropertyNames(type: Class<*>): Set<String> =
        type.declaredFields
            .filterNot { Modifier.isStatic(it.modifiers) || it.isSynthetic }
            .map { it.name }
            .toSet()

    @Test
    fun settingsBackup_mirrorsEveryAppSettingsField_noDrift() {
        assertEquals(
            "SettingsBackup must carry every AppSettings field (RP-013)",
            instancePropertyNames(SettingsRepository.AppSettings::class.java),
            instancePropertyNames(SettingsBackup::class.java),
        )
    }

    @Test
    fun roundTrip_everyNonDefaultField_survivesEncodeDecodeAndDataStore() = runTest {
        val original = everyFieldNonDefault()

        val encoded = json.encodeToString(SettingsBackup.of(original))
        val decoded = json.decodeFromString<SettingsBackup>(encoded)
        repository.restoreSettings(decoded)

        assertEquals(original, repository.settings.first())
    }

    @Test
    fun legacyArchiveJson_missingNewFields_decodesToAppDefaults() {
        // A v1 archive carries exactly the original 11 fields; newer fields
        // must fall back to defaults (without this, decode fails outright and
        // the whole settings restore is dropped by inspect()'s runCatching).
        val legacy = """
            {"themeMode":"DARK","readerTheme":"SEPIA","fontScalePercent":110,
            "reduceMotion":true,"hapticsEnabled":false,"highContrast":true,
            "tapZoneLeftPercent":20,"tapZoneRightPercent":30,"leftHanded":true,
            "speedDefaultWpm":240,"speedPunctuationPauses":"LONG"}
        """.trimIndent()

        val decoded = json.decodeFromString<SettingsBackup>(legacy)

        assertEquals("DARK", decoded.themeMode)
        assertEquals(240, decoded.speedDefaultWpm)
        val defaults = SettingsRepository.AppSettings()
        assertEquals(defaults.flagPdfNewEngine, decoded.flagPdfNewEngine)
        assertEquals(defaults.gridView, decoded.gridView)
        assertEquals(defaults.importMaxBytes, decoded.importMaxBytes)
        assertEquals(defaults.lastHighlightColor, decoded.lastHighlightColor)
        assertEquals(defaults.onboardingDone, decoded.onboardingDone)
        assertEquals(defaults.typeFontFamily, decoded.typeFontFamily)
        assertEquals(defaults.typeHyphenation, decoded.typeHyphenation)
        // RP-122: an archive from before the speed appearance options decodes
        // to the defaults, instead of failing the whole settings restore.
        assertEquals(defaults.speedOrpColor, decoded.speedOrpColor)
        assertEquals(defaults.speedGuideLines, decoded.speedGuideLines)
        assertEquals(defaults.speedChunkWidthPercent, decoded.speedChunkWidthPercent)
        assertEquals(defaults.speedFontWeight, decoded.speedFontWeight)
        assertEquals(defaults.speedDyslexiaFont, decoded.speedDyslexiaFont)
        // RP-125: an archive written before the volume-key field decodes to
        // the WS-9.5 default (on) instead of failing the whole restore.
        assertEquals(defaults.volumeKeyTurn, decoded.volumeKeyTurn)
    }

    /** Every property set to a value different from its AppSettings default. */
    private fun everyFieldNonDefault() = SettingsRepository.AppSettings(
        themeMode = "DARK",
        readerTheme = "SEPIA",
        fontScalePercent = 130,
        reduceMotion = true,
        hapticsEnabled = false,
        highContrast = true,
        tapZoneLeftPercent = 40,
        tapZoneRightPercent = 35,
        leftHanded = true,
        speedDefaultWpm = 300,
        speedPunctuationPauses = "LONG",
        flagPdfNewEngine = true,
        flagEpubNewLayout = true,
        flagOcr = true,
        flagSpeedAdaptive = true,
        flagTwoPageMode = true,
        lastHighlightColor = 0xFF00FF00.toInt(),
        onboardingDone = true,
        importMaxBytes = 987_654_321L,
        gridView = true,
        typeFontFamily = "serif_monospace",
        typeFontSizePercent = 115,
        typeLineHeight = 1.5,
        typeParagraphSpacing = 2.5,
        typePageMargins = null, // default null — prove null survives too
        typeJustify = true,
        typeHyphenation = false,
        // RP-122 (F11 appearance): every speed display option, non-default.
        speedOrpColor = 0xFFFF5252.toInt(),
        speedGuideLines = false,
        speedChunkWidthPercent = 50,
        speedFontWeight = SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_BOLD,
        speedDyslexiaFont = true,
        // RP-125 (WS-14.3): volume-key page turning, stored like every other
        // reader preference (default true, so false is the non-default here).
        volumeKeyTurn = false,
    )
}
