package com.example.readflow.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Inject
import javax.inject.Singleton

private val Context.settingsStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** Typed app settings (spec F13, §7.3 feature flags). All keys are named config values (rule 13). */
@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private object Keys {
        val THEME = stringPreferencesKey("theme_mode")
        val READER_THEME = stringPreferencesKey("reader_theme")
        val FONT_SCALE = intPreferencesKey("font_scale_percent")
        val REDUCE_MOTION = booleanPreferencesKey("reduce_motion")
        val HAPTICS_ENABLED = booleanPreferencesKey("haptics_enabled")
        val HIGH_CONTRAST = booleanPreferencesKey("high_contrast")
        val TAP_ZONE_LEFT = intPreferencesKey("tap_zone_left_percent")
        val TAP_ZONE_RIGHT = intPreferencesKey("tap_zone_right_percent")
        val LEFT_HANDED = booleanPreferencesKey("left_handed")
        val SPEED_DEFAULT_WPM = intPreferencesKey("speed_default_wpm")
        val SPEED_PUNCTUATION = stringPreferencesKey("speed_punctuation_pauses")
        val FLAG_PDF_NEW_ENGINE = booleanPreferencesKey("flag_pdf_new_engine")
        val FLAG_EPUB_NEW_LAYOUT = booleanPreferencesKey("flag_epub_new_layout")
        val FLAG_OCR = booleanPreferencesKey("flag_ocr")
        val FLAG_SPEED_ADAPTIVE = booleanPreferencesKey("flag_speed_adaptive")
        val FLAG_TWO_PAGE_MODE = booleanPreferencesKey("flag_two_page_mode")
        val LAST_HIGHLIGHT_COLOR = intPreferencesKey("last_highlight_color_argb")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_done")
        val IMPORT_MAX_BYTES = longPreferencesKey("import_max_bytes")
        val GRID_VIEW = booleanPreferencesKey("library_grid_view")

        // D.2 typography (F4.5/F13): reflow (EPUB/DOCX) presentation. Stored as
        // JSON strings so the BackupCodec settings payload stays schema-stable.
        val TYPE_FONT_FAMILY = stringPreferencesKey("type_font_family")
        val TYPE_FONT_SIZE = stringPreferencesKey("type_font_size_percent")
        val TYPE_LINE_HEIGHT = stringPreferencesKey("type_line_height")
        val TYPE_PARAGRAPH_SPACING = stringPreferencesKey("type_paragraph_spacing")
        val TYPE_PAGE_MARGINS = stringPreferencesKey("type_page_margins")
        val TYPE_JUSTIFY = stringPreferencesKey("type_justify")
        val TYPE_HYPHENATION = stringPreferencesKey("type_hyphenation")
    }

    data class AppSettings(
        val themeMode: String = "SYSTEM",
        val readerTheme: String = "LIGHT",
        val fontScalePercent: Int = 100,
        val reduceMotion: Boolean = false,
        val hapticsEnabled: Boolean = true,
        val highContrast: Boolean = false,
        val tapZoneLeftPercent: Int = 25,
        val tapZoneRightPercent: Int = 25,
        val leftHanded: Boolean = false,
        val speedDefaultWpm: Int = 250,
        val speedPunctuationPauses: String = "NORMAL",
        val flagPdfNewEngine: Boolean = false,
        val flagEpubNewLayout: Boolean = false,
        val flagOcr: Boolean = false,
        val flagSpeedAdaptive: Boolean = false,
        val flagTwoPageMode: Boolean = false,
        /** Issue #3: last-used highlight colour (ARGB) — new highlights reuse it. */
        val lastHighlightColor: Int = DEFAULT_HIGHLIGHT_COLOR,
        val onboardingDone: Boolean = false,
        val importMaxBytes: Long = DEFAULT_IMPORT_MAX_BYTES,
        val gridView: Boolean = false,
        // D.2 typography: null = follow the book's publisher styles (named via
        // TypographyKeys below; null means "unset" for every field).
        val typeFontFamily: String? = null,
        val typeFontSizePercent: Int? = null,
        val typeLineHeight: Double? = null,
        val typeParagraphSpacing: Double? = null,
        val typePageMargins: Double? = null,
        val typeJustify: Boolean? = null,
        val typeHyphenation: Boolean? = null,
    ) {
        companion object {
            const val DEFAULT_IMPORT_MAX_BYTES = 1024L * 1024 * 1024 // 1 GB (F1.3)

            /** Issue #3: default highlight colour — spec yellow (F9.2). */
            const val DEFAULT_HIGHLIGHT_COLOR = 0xFFFFEB3B.toInt()
        }
    }

    val settings: Flow<AppSettings> = context.settingsStore.data.map { p ->
        AppSettings(
            themeMode = p[Keys.THEME] ?: "SYSTEM",
            readerTheme = p[Keys.READER_THEME] ?: "LIGHT",
            fontScalePercent = p[Keys.FONT_SCALE] ?: 100,
            reduceMotion = p[Keys.REDUCE_MOTION] ?: false,
            hapticsEnabled = p[Keys.HAPTICS_ENABLED] ?: true,
            highContrast = p[Keys.HIGH_CONTRAST] ?: false,
            tapZoneLeftPercent = p[Keys.TAP_ZONE_LEFT] ?: 25,
            tapZoneRightPercent = p[Keys.TAP_ZONE_RIGHT] ?: 25,
            leftHanded = p[Keys.LEFT_HANDED] ?: false,
            speedDefaultWpm = p[Keys.SPEED_DEFAULT_WPM] ?: 250,
            speedPunctuationPauses = p[Keys.SPEED_PUNCTUATION] ?: "NORMAL",
            flagPdfNewEngine = p[Keys.FLAG_PDF_NEW_ENGINE] ?: false,
            flagEpubNewLayout = p[Keys.FLAG_EPUB_NEW_LAYOUT] ?: false,
            flagOcr = p[Keys.FLAG_OCR] ?: false,
            flagSpeedAdaptive = p[Keys.FLAG_SPEED_ADAPTIVE] ?: false,
            flagTwoPageMode = p[Keys.FLAG_TWO_PAGE_MODE] ?: false,
            lastHighlightColor = p[Keys.LAST_HIGHLIGHT_COLOR] ?: AppSettings.DEFAULT_HIGHLIGHT_COLOR,
            onboardingDone = p[Keys.ONBOARDING_DONE] ?: false,
            importMaxBytes = p[Keys.IMPORT_MAX_BYTES] ?: AppSettings.DEFAULT_IMPORT_MAX_BYTES,
            gridView = p[Keys.GRID_VIEW] ?: false,
            typeFontFamily = p[Keys.TYPE_FONT_FAMILY]?.let { runCatching { Json.decodeFromString<String?>(it) }.getOrNull() },
            typeFontSizePercent = p[Keys.TYPE_FONT_SIZE]?.let { runCatching { Json.decodeFromString<Int?>(it) }.getOrNull() },
            typeLineHeight = p[Keys.TYPE_LINE_HEIGHT]?.let { runCatching { Json.decodeFromString<Double?>(it) }.getOrNull() },
            typeParagraphSpacing = p[Keys.TYPE_PARAGRAPH_SPACING]?.let { runCatching { Json.decodeFromString<Double?>(it) }.getOrNull() },
            typePageMargins = p[Keys.TYPE_PAGE_MARGINS]?.let { runCatching { Json.decodeFromString<Double?>(it) }.getOrNull() },
            typeJustify = p[Keys.TYPE_JUSTIFY]?.let { runCatching { Json.decodeFromString<Boolean?>(it) }.getOrNull() },
            typeHyphenation = p[Keys.TYPE_HYPHENATION]?.let { runCatching { Json.decodeFromString<Boolean?>(it) }.getOrNull() },
        )
    }

    /**
     * Issue #15: application-scoped cached settings. MainActivity recreates on
     * rotation; a lifecycle-scoped `stateIn` restarts from the default
     * `initialValue` and the theme flips black/white until DataStore emits.
     * Keeping the StateFlow in this `@Singleton` means every recreation reads
     * the last value immediately — no flash, no per-activity collector.
     */
    val settingsState: StateFlow<AppSettings> = settings.stateIn(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
        started = SharingStarted.Eagerly,
        initialValue = AppSettings(),
    )

    suspend fun setTheme(mode: String) = context.settingsStore.edit { it[Keys.THEME] = mode }
    suspend fun setReaderTheme(theme: String) = context.settingsStore.edit { it[Keys.READER_THEME] = theme }
    suspend fun setFontScale(percent: Int) = context.settingsStore.edit { it[Keys.FONT_SCALE] = percent }
    suspend fun setReduceMotion(reduce: Boolean) = context.settingsStore.edit { it[Keys.REDUCE_MOTION] = reduce }
    suspend fun setHapticsEnabled(on: Boolean) = context.settingsStore.edit { it[Keys.HAPTICS_ENABLED] = on }
    suspend fun setHighContrast(on: Boolean) = context.settingsStore.edit { it[Keys.HIGH_CONTRAST] = on }
    suspend fun setTapZones(left: Int, right: Int) = context.settingsStore.edit {
        it[Keys.TAP_ZONE_LEFT] = left
        it[Keys.TAP_ZONE_RIGHT] = right
    }
    suspend fun setLeftHanded(on: Boolean) = context.settingsStore.edit { it[Keys.LEFT_HANDED] = on }
    suspend fun setDefaultWpm(wpm: Int) = context.settingsStore.edit { it[Keys.SPEED_DEFAULT_WPM] = wpm }
    suspend fun setSpeedPunctuationPauses(mode: String) = context.settingsStore.edit { it[Keys.SPEED_PUNCTUATION] = mode }
    suspend fun setOnboardingDone(done: Boolean) = context.settingsStore.edit { it[Keys.ONBOARDING_DONE] = done }

    /** Issue #2: library layout choice survives process death. */
    suspend fun setGridView(grid: Boolean) = context.settingsStore.edit { it[Keys.GRID_VIEW] = grid }

    suspend fun setImportMaxBytes(bytes: Long) = context.settingsStore.edit { it[Keys.IMPORT_MAX_BYTES] = bytes }

    /** Issue #3: remember the last-used highlight colour across sessions. */
    suspend fun setLastHighlightColor(color: Int) =
        context.settingsStore.edit { it[Keys.LAST_HIGHLIGHT_COLOR] = color }

    // -- D.2 typography setters (F4.5/F13) -----------------------------------

    suspend fun setTypeFontFamily(value: String?) = context.settingsStore.edit {
        it[Keys.TYPE_FONT_FAMILY] = Json.encodeToString<String?>(value)
    }

    suspend fun setTypeFontSizePercent(value: Int?) = context.settingsStore.edit {
        it[Keys.TYPE_FONT_SIZE] = Json.encodeToString<Int?>(value)
    }

    suspend fun setTypeLineHeight(value: Double?) = context.settingsStore.edit {
        it[Keys.TYPE_LINE_HEIGHT] = Json.encodeToString<Double?>(value)
    }

    suspend fun setTypeParagraphSpacing(value: Double?) = context.settingsStore.edit {
        it[Keys.TYPE_PARAGRAPH_SPACING] = Json.encodeToString<Double?>(value)
    }

    suspend fun setTypePageMargins(value: Double?) = context.settingsStore.edit {
        it[Keys.TYPE_PAGE_MARGINS] = Json.encodeToString<Double?>(value)
    }

    suspend fun setTypeJustify(value: Boolean?) = context.settingsStore.edit {
        it[Keys.TYPE_JUSTIFY] = Json.encodeToString<Boolean?>(value)
    }

    suspend fun setTypeHyphenation(value: Boolean?) = context.settingsStore.edit {
        it[Keys.TYPE_HYPHENATION] = Json.encodeToString<Boolean?>(value)
    }

    suspend fun setFlagPdfNewEngine(on: Boolean) = context.settingsStore.edit { it[Keys.FLAG_PDF_NEW_ENGINE] = on }
    suspend fun setFlagEpubNewLayout(on: Boolean) = context.settingsStore.edit { it[Keys.FLAG_EPUB_NEW_LAYOUT] = on }
    suspend fun setFlagOcr(on: Boolean) = context.settingsStore.edit { it[Keys.FLAG_OCR] = on }
    suspend fun setFlagSpeedAdaptive(on: Boolean) = context.settingsStore.edit { it[Keys.FLAG_SPEED_ADAPTIVE] = on }
    suspend fun setFlagTwoPageMode(on: Boolean) = context.settingsStore.edit { it[Keys.FLAG_TWO_PAGE_MODE] = on }
}
