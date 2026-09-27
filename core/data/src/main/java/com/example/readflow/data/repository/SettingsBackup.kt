package com.example.readflow.data.repository

import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable

/**
 * F13: type-safe settings backup. SettingsRepository owns the DataStore keys and
 * their types, so export/import go through this typed snapshot instead of raw
 * preference surgery — restoring a boolean under a string key would corrupt the
 * store (ClassCastException on read). New settings must be added here too.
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
    val speedDefaultWpm: Int,
    val speedPunctuationPauses: String,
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
            speedDefaultWpm = s.speedDefaultWpm,
            speedPunctuationPauses = s.speedPunctuationPauses,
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
    setDefaultWpm(backup.speedDefaultWpm)
    setSpeedPunctuationPauses(backup.speedPunctuationPauses)
}
