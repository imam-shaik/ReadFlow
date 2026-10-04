package com.example.readflow.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * F13: type-safe settings backup. SettingsRepository owns the DataStore keys and
 * their types, so export/import go through this typed snapshot instead of raw
 * preference surgery — restoring a boolean under a string key would corrupt the
 * store (ClassCastException on read). Carries EVERY [SettingsRepository.AppSettings]
 * field (RP-013 — drift test fails when one is missing); new fields default to
 * the AppSettings default so archives from older app versions still decode.
 */
@Serializable
data class SettingsBackup(
    val themeMode: String,
    val readerTheme: String,
    val fontScalePercent: Int,
    val reduceMotion: Boolean,
    val hapticsEnabled: Boolean,
    val highContrast: Boolean,
    val tapZoneLeftPercent: Int,
    val tapZoneRightPercent: Int,
    val leftHanded: Boolean,
    // RP-125 (WS-14.3): volume-key page turning, defaulted from AppSettings so
    // archives written before it still decode.
    val volumeKeyTurn: Boolean = SettingsRepository.AppSettings().volumeKeyTurn,
    val speedDefaultWpm: Int,
    val speedPunctuationPauses: String,
    // RP-122 (F11 appearance): the speed display's options, defaulted from
    // AppSettings so archives written before them still decode.
    val speedOrpColor: Int = SettingsRepository.AppSettings().speedOrpColor,
    val speedGuideLines: Boolean = SettingsRepository.AppSettings().speedGuideLines,
    val speedChunkWidthPercent: Int = SettingsRepository.AppSettings().speedChunkWidthPercent,
    val speedFontWeight: String = SettingsRepository.AppSettings().speedFontWeight,
    val speedDyslexiaFont: Boolean = SettingsRepository.AppSettings().speedDyslexiaFont,
    val flagPdfNewEngine: Boolean = SettingsRepository.AppSettings().flagPdfNewEngine,
    val flagEpubNewLayout: Boolean = SettingsRepository.AppSettings().flagEpubNewLayout,
    val flagOcr: Boolean = SettingsRepository.AppSettings().flagOcr,
    val flagSpeedAdaptive: Boolean = SettingsRepository.AppSettings().flagSpeedAdaptive,
    val flagTwoPageMode: Boolean = SettingsRepository.AppSettings().flagTwoPageMode,
    val lastHighlightColor: Int = SettingsRepository.AppSettings().lastHighlightColor,
    val onboardingDone: Boolean = SettingsRepository.AppSettings().onboardingDone,
    val importMaxBytes: Long = SettingsRepository.AppSettings().importMaxBytes,
    val gridView: Boolean = SettingsRepository.AppSettings().gridView,
    val typeFontFamily: String? = SettingsRepository.AppSettings().typeFontFamily,
    val typeFontSizePercent: Int? = SettingsRepository.AppSettings().typeFontSizePercent,
    val typeLineHeight: Double? = SettingsRepository.AppSettings().typeLineHeight,
    val typeParagraphSpacing: Double? = SettingsRepository.AppSettings().typeParagraphSpacing,
    val typePageMargins: Double? = SettingsRepository.AppSettings().typePageMargins,
    val typeJustify: Boolean? = SettingsRepository.AppSettings().typeJustify,
    val typeHyphenation: Boolean? = SettingsRepository.AppSettings().typeHyphenation,
) {
    companion object {
        fun of(s: SettingsRepository.AppSettings) = SettingsBackup(
            themeMode = s.themeMode,
            readerTheme = s.readerTheme,
            fontScalePercent = s.fontScalePercent,
            reduceMotion = s.reduceMotion,
            hapticsEnabled = s.hapticsEnabled,
            highContrast = s.highContrast,
            tapZoneLeftPercent = s.tapZoneLeftPercent,
            tapZoneRightPercent = s.tapZoneRightPercent,
            leftHanded = s.leftHanded,
            volumeKeyTurn = s.volumeKeyTurn,
            speedDefaultWpm = s.speedDefaultWpm,
            speedPunctuationPauses = s.speedPunctuationPauses,
            speedOrpColor = s.speedOrpColor,
            speedGuideLines = s.speedGuideLines,
            speedChunkWidthPercent = s.speedChunkWidthPercent,
            speedFontWeight = s.speedFontWeight,
            speedDyslexiaFont = s.speedDyslexiaFont,
            flagPdfNewEngine = s.flagPdfNewEngine,
            flagEpubNewLayout = s.flagEpubNewLayout,
            flagOcr = s.flagOcr,
            flagSpeedAdaptive = s.flagSpeedAdaptive,
            flagTwoPageMode = s.flagTwoPageMode,
            lastHighlightColor = s.lastHighlightColor,
            onboardingDone = s.onboardingDone,
            importMaxBytes = s.importMaxBytes,
            gridView = s.gridView,
            typeFontFamily = s.typeFontFamily,
            typeFontSizePercent = s.typeFontSizePercent,
            typeLineHeight = s.typeLineHeight,
            typeParagraphSpacing = s.typeParagraphSpacing,
            typePageMargins = s.typePageMargins,
            typeJustify = s.typeJustify,
            typeHyphenation = s.typeHyphenation,
        )
    }
}

suspend fun SettingsRepository.backupSettings(): SettingsBackup =
    SettingsBackup.of(settings.first())

/** Writes the snapshot back; each key is written with its own correct type. */
suspend fun SettingsRepository.restoreSettings(backup: SettingsBackup) {
    setTheme(backup.themeMode)
    setReaderTheme(backup.readerTheme)
    setFontScale(backup.fontScalePercent)
    setReduceMotion(backup.reduceMotion)
    setHapticsEnabled(backup.hapticsEnabled)
    setHighContrast(backup.highContrast)
    setTapZones(backup.tapZoneLeftPercent, backup.tapZoneRightPercent)
    setLeftHanded(backup.leftHanded)
    setVolumeKeyTurn(backup.volumeKeyTurn)
    setDefaultWpm(backup.speedDefaultWpm)
    setSpeedPunctuationPauses(backup.speedPunctuationPauses)
    setSpeedOrpColor(backup.speedOrpColor)
    setSpeedGuideLines(backup.speedGuideLines)
    setSpeedChunkWidthPercent(backup.speedChunkWidthPercent)
    setSpeedFontWeight(backup.speedFontWeight)
    setSpeedDyslexiaFont(backup.speedDyslexiaFont)
    setFlagPdfNewEngine(backup.flagPdfNewEngine)
    setFlagEpubNewLayout(backup.flagEpubNewLayout)
    setFlagOcr(backup.flagOcr)
    setFlagSpeedAdaptive(backup.flagSpeedAdaptive)
    setFlagTwoPageMode(backup.flagTwoPageMode)
    setLastHighlightColor(backup.lastHighlightColor)
    setOnboardingDone(backup.onboardingDone)
    setImportMaxBytes(backup.importMaxBytes)
    setGridView(backup.gridView)
    setTypeFontFamily(backup.typeFontFamily)
    setTypeFontSizePercent(backup.typeFontSizePercent)
    setTypeLineHeight(backup.typeLineHeight)
    setTypeParagraphSpacing(backup.typeParagraphSpacing)
    setTypePageMargins(backup.typePageMargins)
    setTypeJustify(backup.typeJustify)
    setTypeHyphenation(backup.typeHyphenation)
}
