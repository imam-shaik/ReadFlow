package com.example.readflow.feature.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.data.backup.BackupPreview
import com.example.readflow.data.backup.RestoreMode
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.TypographyValues
import com.example.readflow.model.SpeedTiming
import com.example.readflow.ui.theme.ReadFlowColors
import com.example.readflow.ui.theme.ReaderTheme
import com.example.readflow.feature.settings.R as SettingsR
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings IA (F13 / detail §64): hub + named panes instead of one long list. */
internal enum class SettingsPane {
    ROOT, APPEARANCE, TYPOGRAPHY, READING, GESTURES, SPEED, ANNOTATIONS,
    NOTIFICATIONS, PRIVACY, STORAGE, ACCESSIBILITY, LICENCES, ABOUT,
}

/**
 * RP-140 (F7): the pane a deep link asks for - the reader's Appearance menu
 * passes "appearance" (matched case-insensitively); anything unknown or
 * absent opens the hub, so a stale link can never strand the user.
 */
internal fun settingsPaneNamed(name: String?): SettingsPane =
    SettingsPane.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
        ?: SettingsPane.ROOT

/** Named layout constants (rule 13) — no magic numbers in the composables. */
private object SettingsLayout {
    /** Row vertical padding in the hub list. */
    val HUB_ROW_VERTICAL = 14.dp

    /** Horizontal padding around every pane's content. */
    val PANE_HORIZONTAL = 16.dp

    /** Vertical rhythm between pane rows. */
    val PANE_SPACING = 8.dp

    /** Spacing inside stepper/progress rows. */
    val ROW_SPACING = 8.dp
}

/** Named value ranges/steps for the typography controls (rule 13). */
private object TypographyRanges {
    /** Font size: 50 %–300 % of the book default, in 5 % steps. */
    const val FONT_SIZE_MIN_PERCENT = 50
    const val FONT_SIZE_MAX_PERCENT = 300
    const val FONT_SIZE_STEP_PERCENT = 5

    /** “Follow the book” font size (percent) — mirrors the engine base. */
    const val FONT_SIZE_BASE_PERCENT = 100

    /** Line spacing multiplier: 0.8–2.0 in 0.05 steps. */
    const val LINE_HEIGHT_MIN = 0.8
    const val LINE_HEIGHT_MAX = 2.0
    const val LINE_HEIGHT_STEP = 0.05

    /** Line spacing shown in the preview when unset (a typical book default). */
    const val LINE_HEIGHT_DEFAULT = 1.2

    /** Paragraph spacing multiplier: 0.0–2.0 in 0.1 steps. */
    const val PARAGRAPH_SPACING_MIN = 0.0
    const val PARAGRAPH_SPACING_MAX = 2.0
    const val PARAGRAPH_SPACING_STEP = 0.1

    /** Page margins multiplier: 0.25–2.0, continuous (−/+ nudges by NUDGE). */
    const val PAGE_MARGINS_MIN = 0.25
    const val PAGE_MARGINS_MAX = 2.0
    const val PAGE_MARGINS_NUDGE = 0.05

    /** Page margins multiplier shown in the preview when unset. */
    const val PAGE_MARGINS_DEFAULT = 1.0

    /** Preview paragraph base horizontal padding before the margins multiplier. */
    val PREVIEW_BASE_HORIZONTAL = 8.dp
}

/** App-wide font-scale bounds (F13): 75 %–200 %. */
private object FontScaleRange {
    const val MIN = 75
    const val MAX = 200
}

/** SAF contract constants (rule 13): any MIME — extension is proposed in the name. */
private object BackupFileContract {
    const val MIME_ANY = "*/*"
}

/** Asset paths of the bundled OFL licence texts (D.4). */
private object LicenceAssets {
    const val ATKINSON = "licenses/atkinsonhyperlegible-OFL.txt"
    const val INTER = "licenses/inter-OFL.txt"
    const val LITERATA = "licenses/literata-OFL.txt"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    // RP-140 (F7): optional deep-link pane (nav arg), e.g. the reader's
    // Appearance menu item opens this screen straight on APPEARANCE.
    initialPane: String? = null,
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val backupState by viewModel.backupState.collectAsStateWithLifecycle()
    var pane by remember { mutableStateOf(settingsPaneNamed(initialPane)) }
    val snackbarHostState = remember { SnackbarHostState() }

    val paneTitle = when (pane) {
        SettingsPane.ROOT -> stringResource(SettingsR.string.settings_title)
        SettingsPane.APPEARANCE -> stringResource(SettingsR.string.settings_pane_appearance)
        SettingsPane.TYPOGRAPHY -> stringResource(SettingsR.string.settings_pane_typography)
        SettingsPane.READING -> stringResource(SettingsR.string.settings_pane_reading)
        SettingsPane.GESTURES -> stringResource(SettingsR.string.settings_pane_gestures)
        SettingsPane.SPEED -> stringResource(SettingsR.string.settings_pane_speed)
        SettingsPane.ANNOTATIONS -> stringResource(SettingsR.string.settings_pane_annotations)
        SettingsPane.NOTIFICATIONS -> stringResource(SettingsR.string.settings_pane_notifications)
        SettingsPane.PRIVACY -> stringResource(SettingsR.string.settings_pane_privacy)
        SettingsPane.STORAGE -> stringResource(SettingsR.string.settings_pane_storage)
        SettingsPane.ACCESSIBILITY -> stringResource(SettingsR.string.settings_pane_accessibility)
        SettingsPane.LICENCES -> stringResource(SettingsR.string.settings_pane_licences)
        SettingsPane.ABOUT -> stringResource(SettingsR.string.settings_pane_about)
    }

    BackupFeedback(
        state = backupState,
        snackbarHostState = snackbarHostState,
        onConsumed = viewModel::consumeBackupOutcome,
    )

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = { Text(paneTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    if (pane != SettingsPane.ROOT) {
                        IconButton(onClick = { pane = SettingsPane.ROOT }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(SettingsR.string.settings_back),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = SettingsLayout.PANE_HORIZONTAL),
            verticalArrangement = Arrangement.spacedBy(SettingsLayout.PANE_SPACING),
        ) {
            when (pane) {
                SettingsPane.ROOT -> SettingsHub(onOpen = { pane = it })
                SettingsPane.APPEARANCE -> AppearancePane(settings, viewModel)
                SettingsPane.TYPOGRAPHY -> TypographyPane(settings, viewModel)
                SettingsPane.READING -> ReadingPane(settings, viewModel)
                SettingsPane.GESTURES -> GesturesPane(settings, viewModel)
                SettingsPane.SPEED -> SpeedPane(settings, viewModel)
                SettingsPane.ANNOTATIONS -> AnnotationsPane()
                SettingsPane.NOTIFICATIONS -> NotificationsPane(viewModel)
                SettingsPane.PRIVACY -> PrivacyPane()
                SettingsPane.STORAGE -> StoragePane(viewModel)
                SettingsPane.ACCESSIBILITY -> AccessibilityPane(settings, viewModel)
                SettingsPane.LICENCES -> LicencesPane()
                SettingsPane.ABOUT -> AboutPane(onOpenLicences = { pane = SettingsPane.LICENCES })
            }
        }
    }
}

/** Surfaces finished/failed backup work as a snackbar, then returns the VM to idle. */
@Composable
private fun BackupFeedback(
    state: BackupUiState,
    snackbarHostState: SnackbarHostState,
    onConsumed: () -> Unit,
) {
    val message = when (state) {
        is BackupUiState.Done -> when (state.outcome) {
            BackupOutcome.Exported -> stringResource(SettingsR.string.backup_done_exported)
            is BackupOutcome.Restored -> stringResource(
                SettingsR.string.backup_done_restored_format,
                state.outcome.booksRestored,
            )
        }
        is BackupUiState.Error -> stringResource(state.messageRes)
        else -> return
    }
    LaunchedEffect(message) {
        snackbarHostState.showSnackbar(message)
        onConsumed()
    }
}

@Composable
private fun SettingsHub(onOpen: (SettingsPane) -> Unit) {
    val entries = listOf(
        SettingsPane.APPEARANCE to stringResource(SettingsR.string.settings_pane_appearance),
        SettingsPane.TYPOGRAPHY to stringResource(SettingsR.string.settings_pane_typography),
        SettingsPane.READING to stringResource(SettingsR.string.settings_pane_reading),
        SettingsPane.GESTURES to stringResource(SettingsR.string.settings_pane_gestures),
        SettingsPane.SPEED to stringResource(SettingsR.string.settings_pane_speed),
        SettingsPane.ANNOTATIONS to stringResource(SettingsR.string.settings_pane_annotations),
        SettingsPane.NOTIFICATIONS to stringResource(SettingsR.string.settings_pane_notifications),
        SettingsPane.PRIVACY to stringResource(SettingsR.string.settings_pane_privacy),
        SettingsPane.STORAGE to stringResource(SettingsR.string.settings_pane_storage),
        SettingsPane.ACCESSIBILITY to stringResource(SettingsR.string.settings_pane_accessibility),
        SettingsPane.ABOUT to stringResource(SettingsR.string.settings_pane_about),
    )
    entries.forEach { (target, label) ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = { onOpen(target) })
                .padding(
                    vertical = SettingsLayout.HUB_ROW_VERTICAL,
                    horizontal = SettingsLayout.PANE_SPACING,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Icon(
                Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---- panes -------------------------------------------------------------------

@Composable
private fun AppearancePane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    DropdownSetting(
        label = stringResource(SettingsR.string.settings_theme),
        value = settings.themeMode,
        options = listOf("SYSTEM", "LIGHT", "DARK"),
        labelFor = { it.replace("_", " ").lowercase().replaceFirstChar(Char::uppercase) },
        onSelect = viewModel::setTheme,
    )
    DropdownSetting(
        label = stringResource(SettingsR.string.settings_reader_theme),
        value = settings.readerTheme,
        options = ReaderTheme.entries.map { it.name },
        labelFor = { ReaderTheme.valueOf(it).label },
        onSelect = viewModel::setReaderTheme,
    )
    FontScaleSetting(settings, viewModel)
}

/** D.2 typography pane — font family/size/spacing/alignment with a live preview. */
@Composable
private fun TypographyPane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    val current = TypographyValues(
        fontFamily = settings.typeFontFamily,
        fontSizePercent = settings.typeFontSizePercent,
        lineHeight = settings.typeLineHeight,
        paragraphSpacing = settings.typeParagraphSpacing,
        pageMargins = settings.typePageMargins,
        justify = settings.typeJustify,
        hyphenation = settings.typeHyphenation,
    )
    val followBook = stringResource(SettingsR.string.settings_type_font_follow_book)

    // Font family: "" (follow the book) + the engine's supported set.
    DropdownSetting(
        label = stringResource(SettingsR.string.settings_type_font_family),
        value = settings.typeFontFamily.orEmpty(),
        options = listOf("") + TypographyValues.SUPPORTED_FONT_FAMILIES.sorted(),
        labelFor = { family -> family.ifEmpty { followBook } },
        onSelect = { family ->
            viewModel.setTypeTypography(current, fontFamily = family.takeIf { it.isNotEmpty() })
        },
    )

    // Font size: percent of the book default; 100 % stores as unset (publisher value).
    LabeledSlider(
        label = settings.typeFontSizePercent
            ?.let { stringResource(SettingsR.string.settings_type_font_size_format, it) }
            ?: stringResource(SettingsR.string.settings_type_font_size),
        value = (settings.typeFontSizePercent ?: TypographyRanges.FONT_SIZE_BASE_PERCENT).toFloat(),
        valueRange = TypographyRanges.FONT_SIZE_MIN_PERCENT.toFloat()..
            TypographyRanges.FONT_SIZE_MAX_PERCENT.toFloat(),
        stepDelta = TypographyRanges.FONT_SIZE_STEP_PERCENT.toFloat(),
        onCommit = { percent ->
            viewModel.setTypeTypography(
                current,
                fontSizePercent = percent.takeIf { it != TypographyRanges.FONT_SIZE_BASE_PERCENT },
            )
        },
        onClear = { viewModel.setTypeTypography(current, fontSizePercent = null) },
        clearLabel = followBook,
    )

    DoubleStepper(
        labelFormat = stringResource(SettingsR.string.settings_type_line_height_format),
        value = settings.typeLineHeight,
        min = TypographyRanges.LINE_HEIGHT_MIN,
        max = TypographyRanges.LINE_HEIGHT_MAX,
        step = TypographyRanges.LINE_HEIGHT_STEP,
        nudge = TypographyRanges.LINE_HEIGHT_STEP,
        onChange = { viewModel.setTypeTypography(current, lineHeight = it) },
        onClear = { viewModel.setTypeTypography(current, lineHeight = null) },
        clearLabel = followBook,
    )
    DoubleStepper(
        labelFormat = stringResource(SettingsR.string.settings_type_paragraph_spacing_format),
        value = settings.typeParagraphSpacing,
        min = TypographyRanges.PARAGRAPH_SPACING_MIN,
        max = TypographyRanges.PARAGRAPH_SPACING_MAX,
        step = TypographyRanges.PARAGRAPH_SPACING_STEP,
        nudge = TypographyRanges.PARAGRAPH_SPACING_STEP,
        onChange = { viewModel.setTypeTypography(current, paragraphSpacing = it) },
        onClear = { viewModel.setTypeTypography(current, paragraphSpacing = null) },
        clearLabel = followBook,
    )
    DoubleStepper(
        labelFormat = stringResource(SettingsR.string.settings_type_page_margins_format),
        value = settings.typePageMargins,
        min = TypographyRanges.PAGE_MARGINS_MIN,
        max = TypographyRanges.PAGE_MARGINS_MAX,
        step = null,
        nudge = TypographyRanges.PAGE_MARGINS_NUDGE,
        onChange = { viewModel.setTypeTypography(current, pageMargins = it) },
        onClear = { viewModel.setTypeTypography(current, pageMargins = null) },
        clearLabel = followBook,
    )

    SwitchRow(
        label = stringResource(SettingsR.string.settings_type_justify),
        checked = settings.typeJustify == true,
        onCheckedChange = { viewModel.setTypeTypography(current, justify = it) },
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_type_hyphenation),
        checked = settings.typeHyphenation == true,
        onCheckedChange = { viewModel.setTypeTypography(current, hyphenation = it) },
    )

    TextButton(onClick = { viewModel.setTypeTypography(TypographyValues()) }) {
        Text(stringResource(SettingsR.string.settings_type_reset))
    }
    Text(
        text = stringResource(SettingsR.string.settings_type_applies_note),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TypographyPreview(current)
}

/** Convenience: applies one field change onto the current payload (shared with VM tests). */
internal fun SettingsViewModel.setTypeTypography(
    current: TypographyValues,
    fontFamily: String? = current.fontFamily,
    fontSizePercent: Int? = current.fontSizePercent,
    lineHeight: Double? = current.lineHeight,
    paragraphSpacing: Double? = current.paragraphSpacing,
    pageMargins: Double? = current.pageMargins,
    justify: Boolean? = current.justify,
    hyphenation: Boolean? = current.hyphenation,
) = setTypography(
    current.copy(
        fontFamily = fontFamily,
        fontSizePercent = fontSizePercent,
        lineHeight = lineHeight,
        paragraphSpacing = paragraphSpacing,
        pageMargins = pageMargins,
        justify = justify,
        hyphenation = hyphenation,
    ),
)

/** Live sample paragraph rendered with the current typography choices. */
@Composable
private fun TypographyPreview(values: TypographyValues) {
    Text(
        text = stringResource(SettingsR.string.settings_type_preview_title),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = SettingsLayout.PANE_SPACING),
    )
    val base = MaterialTheme.typography.bodyLarge
    Text(
        text = stringResource(SettingsR.string.settings_type_preview_body),
        style = base.copy(
            fontSize = base.fontSize *
                ((values.fontSizePercent ?: TypographyRanges.FONT_SIZE_BASE_PERCENT) /
                    TypographyRanges.FONT_SIZE_BASE_PERCENT.toFloat()),
            lineHeight = base.lineHeight *
                (values.lineHeight?.toFloat() ?: TypographyRanges.LINE_HEIGHT_DEFAULT.toFloat()),
            textAlign = if (values.justify == true) TextAlign.Justify else TextAlign.Start,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = TypographyRanges.PREVIEW_BASE_HORIZONTAL *
                    (values.pageMargins ?: TypographyRanges.PAGE_MARGINS_DEFAULT).toFloat(),
            ),
    )
}

@Composable
private fun ReadingPane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    SwitchRow(
        label = stringResource(SettingsR.string.settings_reduce_motion),
        checked = settings.reduceMotion,
        onCheckedChange = viewModel::setReduceMotion,
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_haptics),
        checked = settings.hapticsEnabled,
        onCheckedChange = viewModel::setHapticsEnabled,
    )
}

@Composable
private fun GesturesPane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    SwitchRow(
        label = stringResource(SettingsR.string.settings_left_handed),
        checked = settings.leftHanded,
        onCheckedChange = viewModel::setLeftHanded,
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_volume_key_turn),
        checked = settings.volumeKeyTurn,
        onCheckedChange = viewModel::setVolumeKeyTurn,
    )
    // RP-144: one formatted string (not a label + concatenation, which no
    // translation can reorder), with the hint that says what the zones do.
    Text(
        text = stringResource(
            SettingsR.string.settings_tap_zones,
            settings.tapZoneLeftPercent,
            settings.tapZoneRightPercent,
        ),
        style = MaterialTheme.typography.bodyMedium,
    )
    Text(
        text = stringResource(SettingsR.string.settings_gestures_hint),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * RP-122 (F11 ORP colour): dropdown key -> stored ARGB. The four accents are
 * design tokens and each stays ≥3:1 against both ends of the reader-theme
 * range (white and black pages) at ORP display size, per F13 contrast; the
 * `TEXT` choice keeps the page's own text colour — emphasis by weight alone,
 * which is what the screen did before this option existed.
 */
private val ORP_COLOR_OPTIONS = linkedMapOf(
    "TEXT" to SettingsRepository.AppSettings.ORP_COLOR_FOLLOW_TEXT,
    "RED" to ReadFlowColors.Danger.toArgb(),
    "ORANGE" to ReadFlowColors.Warning.toArgb(),
    "BLUE" to ReadFlowColors.Accent.toArgb(),
    "GREEN" to ReadFlowColors.Success.toArgb(),
)

/** The stored colour as its dropdown key; an unknown value presents as the default. */
private fun orpColorKey(color: Int): String =
    ORP_COLOR_OPTIONS.entries.firstOrNull { it.value == color }?.key ?: "TEXT"

/** RP-122 (F11 weight): the word-weight options, in the order they are offered. */
private val FONT_WEIGHT_OPTIONS = listOf(
    SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_NORMAL,
    SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_MEDIUM,
    SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_BOLD,
)

@Composable
private fun SpeedPane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    SettingsSlider(
        label = stringResource(SettingsR.string.settings_default_wpm) +
            ": ${SpeedTiming.clampWpm(settings.speedDefaultWpm)}",
        value = settings.speedDefaultWpm.toFloat(),
        valueRange = SpeedTiming.MIN_WPM.toFloat()..SpeedTiming.MAX_WPM.toFloat(),
        onValueChange = { viewModel.setDefaultWpm(it.toInt()) },
    )

    // RP-122 (F11 appearance): how the speed display looks. Every label is
    // resolved here, outside the pure labelFor lambdas below.
    HorizontalDivider()
    Text(
        text = stringResource(SettingsR.string.settings_section_appearance),
        style = MaterialTheme.typography.titleSmall,
    )
    val pageText = stringResource(SettingsR.string.settings_speed_orp_color_text)
    val red = stringResource(SettingsR.string.settings_speed_orp_color_red)
    val orange = stringResource(SettingsR.string.settings_speed_orp_color_orange)
    val blue = stringResource(SettingsR.string.settings_speed_orp_color_blue)
    val green = stringResource(SettingsR.string.settings_speed_orp_color_green)
    DropdownSetting(
        label = stringResource(SettingsR.string.settings_speed_orp_color),
        value = orpColorKey(settings.speedOrpColor),
        options = ORP_COLOR_OPTIONS.keys.toList(),
        labelFor = { key ->
            // RP-143: every colour option is explicit; an unknown key shows the
            // TEXT label, matching what orpColorKey() normalises it to.
            when (key) {
                "RED" -> red
                "ORANGE" -> orange
                "BLUE" -> blue
                "GREEN" -> green
                else -> pageText
            }
        },
        onSelect = { key -> viewModel.setSpeedOrpColor(ORP_COLOR_OPTIONS.getValue(key)) },
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_speed_guide_lines),
        checked = settings.speedGuideLines,
        onCheckedChange = viewModel::setSpeedGuideLines,
    )
    SettingsSlider(
        label = stringResource(
            SettingsR.string.settings_speed_chunk_width_format,
            settings.speedChunkWidthPercent,
        ),
        value = settings.speedChunkWidthPercent.toFloat(),
        valueRange = SettingsRepository.AppSettings.MIN_SPEED_CHUNK_WIDTH_PERCENT.toFloat()..
            SettingsRepository.AppSettings.MAX_SPEED_CHUNK_WIDTH_PERCENT.toFloat(),
        onValueChange = { viewModel.setSpeedChunkWidthPercent(it.toInt()) },
    )
    val normal = stringResource(SettingsR.string.settings_speed_weight_normal)
    val medium = stringResource(SettingsR.string.settings_speed_weight_medium)
    val bold = stringResource(SettingsR.string.settings_speed_weight_bold)
    DropdownSetting(
        label = stringResource(SettingsR.string.settings_speed_font_weight),
        value = settings.speedFontWeight,
        options = FONT_WEIGHT_OPTIONS,
        labelFor = { weight ->
            // RP-143: the three options are explicit (the normal option used to
            // ride the else); drift from the stored set stays on normal, which
            // is what the repository itself falls back to.
            when (weight) {
                SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_NORMAL -> normal
                SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_MEDIUM -> medium
                SettingsRepository.AppSettings.SPEED_FONT_WEIGHT_BOLD -> bold
                else -> normal
            }
        },
        onSelect = viewModel::setSpeedFontWeight,
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_speed_dyslexia_font),
        checked = settings.speedDyslexiaFont,
        onCheckedChange = viewModel::setSpeedDyslexiaFont,
    )
}

/** Annotations pane (D.1): how numbering and backups treat notes. */
@Composable
private fun AnnotationsPane() {
    Text(
        text = stringResource(SettingsR.string.settings_annotations_body),
        style = MaterialTheme.typography.bodyMedium,
    )
}

/**
 * Notifications pane (D.1 + E.2/E.3): permission state with system-settings
 * routing, next-occurrence row, missed-schedule repair, and a test reminder.
 */
@Composable
private fun NotificationsPane(viewModel: SettingsViewModel) {
    val health by viewModel.reminderHealth.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    // Callbacks record WHICH message; the string resolves in composition via
    // stringResource (lint LocalContextGetResourceValueCall: context.getString
    // is not configuration-aware).
    var pendingMessage by remember { mutableStateOf<PaneMessage?>(null) }
    val messageText = when (val pending = pendingMessage) {
        PaneMessage.PERMISSION_GRANTED -> stringResource(SettingsR.string.settings_notifications_permission_granted)
        PaneMessage.PERMISSION_DENIED -> stringResource(SettingsR.string.settings_notifications_permission_denied)
        PaneMessage.TEST_POSTED -> stringResource(SettingsR.string.settings_reminder_test_posted)
        PaneMessage.TEST_DENIED -> stringResource(SettingsR.string.settings_reminder_test_denied)
        is PaneMessage.REPAIRED -> stringResource(SettingsR.string.settings_reminder_repaired_format, pending.count)
        null -> null
    }
    messageText?.let { text ->
        LaunchedEffect(text) {
            snackbarHostState.showSnackbar(text)
            pendingMessage = null
        }
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        pendingMessage = if (granted) {
            PaneMessage.PERMISSION_GRANTED
        } else {
            PaneMessage.PERMISSION_DENIED
        }
    }

    Column {
        Text(
            text = stringResource(SettingsR.string.settings_notifications_body),
            style = MaterialTheme.typography.bodyMedium,
        )
        val current = health
        when {
            // E.2: denied — honest banner straight to the OS notification settings.
            current != null && !current.notificationsGranted -> {
                Text(
                    text = stringResource(SettingsR.string.settings_notifications_denied_banner),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                TextButton(onClick = {
                    runCatching {
                        context.startActivity(viewModel.notificationSettingsIntent)
                    }.onFailure {
                        // Some OEM builds lack the exact screen — fall back to app details.
                        context.startActivity(
                            android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.fromParts("package", context.packageName, null),
                            ),
                        )
                    }
                }) {
                    Text(stringResource(SettingsR.string.settings_notifications_open_system_settings))
                }
            }
            current != null -> {
                Text(
                    text = stringResource(SettingsR.string.settings_notifications_permission_granted),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            else -> Unit // health not loaded yet — rows render below on first emission
        }

        // E.3: next-occurrence row (honest copy when nothing is scheduled).
        val noneLabel = stringResource(SettingsR.string.settings_reminder_none)
        val nextLabel = current?.let { state ->
            viewModel.formatNextOccurrence(state.nextOccurrence) ?: noneLabel
        }
        if (nextLabel != null) {
            Text(
                text = stringResource(SettingsR.string.settings_reminder_next) + ": " + nextLabel,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        current?.let { state ->
            if (state.enabledCount > 0) {
                Text(
                    text = stringResource(
                        SettingsR.string.settings_reminder_active_count_format,
                        state.enabledCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (state.missedLastFire) {
                Text(
                    text = stringResource(SettingsR.string.settings_reminder_missed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }

        // E.2: contextual request (denied users get the banner above instead).
        if (current == null || current.notificationsGranted) {
            TextButton(onClick = {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    permissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    pendingMessage = PaneMessage.PERMISSION_GRANTED
                }
            }) {
                Text(stringResource(SettingsR.string.settings_notifications_allow))
            }
        }

        // E.2: test-fire — posts through the same OS gating as real reminders.
        TextButton(onClick = {
            pendingMessage = if (viewModel.sendTestReminder() == TestReminderResult.POSTED) {
                PaneMessage.TEST_POSTED
            } else {
                PaneMessage.TEST_DENIED
            }
        }) {
            Text(stringResource(SettingsR.string.settings_reminder_test))
        }

        // E.3: repair a broken worker chain (self-healing path).
        if (current?.missedLastFire == true) {
            TextButton(onClick = {
                viewModel.repairReminderChains { repaired ->
                    pendingMessage = PaneMessage.REPAIRED(repaired)
                }
            }) {
                Text(stringResource(SettingsR.string.settings_reminder_repair))
            }
        }
        current?.let { state ->
            if (state.enabledCount == 0 && !state.missedLastFire) {
                Text(
                    text = stringResource(SettingsR.string.settings_reminder_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    // Local host for the pane's own snackbars (nested Scaffold would double-pad).
    SnackbarHost(hostState = snackbarHostState)
}

/** Which snackbar the pane should show; resolved to text in composition. */
private sealed interface PaneMessage {
    data object PERMISSION_GRANTED : PaneMessage
    data object PERMISSION_DENIED : PaneMessage
    data object TEST_POSTED : PaneMessage
    data object TEST_DENIED : PaneMessage
    data class REPAIRED(val count: Int) : PaneMessage
}

/**
 * Privacy screen (F13/7.2): honest, static statements - nothing leaves the
 * device.
 *
 * RP-201 (N5): the two switches are permanently off AND disabled - a control
 * that looks togglable but does nothing is a fake feature. The rationale
 * under each label says why it can never turn on.
 */
@Composable
internal fun PrivacyPane() {
    Text(
        text = stringResource(SettingsR.string.settings_privacy_body),
        style = MaterialTheme.typography.bodyMedium,
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_privacy_analytics),
        checked = false,
        onCheckedChange = {},
        enabled = false,
        supportingText = stringResource(SettingsR.string.settings_privacy_analytics_rationale),
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_privacy_crash),
        checked = false,
        onCheckedChange = {},
        enabled = false,
        supportingText = stringResource(SettingsR.string.settings_privacy_crash_rationale),
    )
}

/** Storage & backup pane (D.3, F13): export to / restore from a SAF-picked file. */
@Composable
private fun StoragePane(viewModel: SettingsViewModel) {
    val backupState by viewModel.backupState.collectAsStateWithLifecycle()

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(BackupFileContract.MIME_ANY),
    ) { uri ->
        if (uri != null) viewModel.exportBackup(uri)
    }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) viewModel.inspectBackup(uri)
    }

    Text(
        text = stringResource(SettingsR.string.backup_export_description),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TextButton(
        onClick = { exportLauncher.launch(viewModel.suggestedBackupFileName()) },
        enabled = backupState.isIdleLike,
    ) {
        Text(stringResource(SettingsR.string.backup_export))
    }

    Text(
        text = stringResource(SettingsR.string.backup_import_description),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TextButton(
        onClick = { importLauncher.launch(arrayOf(BackupFileContract.MIME_ANY)) },
        enabled = backupState.isIdleLike,
    ) {
        Text(stringResource(SettingsR.string.backup_import))
    }

    when (backupState) {
        BackupUiState.Exporting -> ProgressRow(stringResource(SettingsR.string.backup_exporting))
        BackupUiState.Inspecting -> ProgressRow(stringResource(SettingsR.string.backup_inspecting))
        BackupUiState.Restoring -> ProgressRow(stringResource(SettingsR.string.backup_restoring))
        else -> Unit
    }

    val ready = backupState as? BackupUiState.ReadyToRestore
    if (ready != null) {
        RestorePreviewDialog(
            preview = ready.preview,
            onRestore = { mode -> viewModel.restoreBackup(ready.preview, mode) },
            onDismiss = viewModel::dismissPreview,
        )
    }
}

/** True when a new export/import may start (no work in flight or dialog pending). */
private val BackupUiState.isIdleLike: Boolean
    get() = this is BackupUiState.Idle || this is BackupUiState.Done || this is BackupUiState.Error

@Composable
private fun ProgressRow(label: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SettingsLayout.ROW_SPACING),
    ) {
        CircularProgressIndicator(modifier = Modifier.semantics(mergeDescendants = true) {})
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

/** Merge/replace preview dialog — replace's destructiveness is stated in full. */
@Composable
private fun RestorePreviewDialog(
    preview: BackupPreview,
    onRestore: (RestoreMode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(SettingsR.string.backup_preview_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(
                        SettingsR.string.backup_preview_created,
                        java.text.DateFormat.getDateTimeInstance().format(java.util.Date(preview.createdAt)),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                preview.appVersion?.let {
                    Text(
                        stringResource(SettingsR.string.backup_preview_app_version, it),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Text(
                    stringResource(SettingsR.string.backup_preview_books, preview.books),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(SettingsR.string.backup_preview_annotations, preview.annotations),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    stringResource(SettingsR.string.backup_preview_media, preview.mediaFiles),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = {
            Column {
                TextButton(onClick = { onRestore(RestoreMode.MERGE) }) {
                    Text(stringResource(SettingsR.string.backup_mode_merge))
                }
                Text(
                    stringResource(SettingsR.string.backup_mode_merge_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { onRestore(RestoreMode.REPLACE) }) {
                    Text(
                        stringResource(SettingsR.string.backup_mode_replace),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    stringResource(SettingsR.string.backup_mode_replace_description),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(SettingsR.string.backup_cancel))
            }
        },
    )
}

/** Accessibility screen (F13/§7.5): user-facing toggles that exist and work. */
@Composable
private fun AccessibilityPane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    SwitchRow(
        label = stringResource(SettingsR.string.settings_high_contrast),
        checked = settings.highContrast,
        onCheckedChange = viewModel::setHighContrast,
    )
    FontScaleSetting(settings, viewModel)
    SwitchRow(
        label = stringResource(SettingsR.string.settings_reduce_motion),
        checked = settings.reduceMotion,
        onCheckedChange = viewModel::setReduceMotion,
    )
}

@Composable
private fun FontScaleSetting(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    SettingsSlider(
        label = stringResource(SettingsR.string.settings_font_scale) +
            ": ${settings.fontScalePercent}%",
        value = settings.fontScalePercent.toFloat(),
        valueRange = FontScaleRange.MIN.toFloat()..FontScaleRange.MAX.toFloat(),
        onValueChange = { viewModel.setFontScale(it.toInt()) },
    )
}

/** About: privacy statement + entry to the full licence texts (D.4). */
@Composable
private fun AboutPane(onOpenLicences: () -> Unit) {
    Text(
        text = stringResource(SettingsR.string.settings_about_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenLicences)
            .padding(
                vertical = SettingsLayout.HUB_ROW_VERTICAL,
                horizontal = SettingsLayout.PANE_SPACING,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(SettingsR.string.settings_pane_licences),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Licences pane (D.4): the bundled OFL texts for every embedded font, plus the
 * summary of the software licences (BSD-3 / Apache-2.0) kept in the repository.
 */
@Composable
private fun LicencesPane() {
    val context = LocalContext.current
    Text(
        text = stringResource(SettingsR.string.settings_licences_intro),
        style = MaterialTheme.typography.bodyMedium,
    )
    HorizontalDivider()
    listOf(
        SettingsR.string.settings_licences_font_atkinsonhyperlegible to LicenceAssets.ATKINSON,
        SettingsR.string.settings_licences_font_inter to LicenceAssets.INTER,
        SettingsR.string.settings_licences_font_literata to LicenceAssets.LITERATA,
    ).forEach { (titleRes, assetPath) ->
        Text(
            text = stringResource(titleRes),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = SettingsLayout.PANE_SPACING),
        )
        val text = produceState(initialValue = "", key1 = assetPath, key2 = context) {
            value = withContext(Dispatchers.IO) {
                runCatching {
                    context.assets.open(assetPath).bufferedReader().use { it.readText() }
                }.getOrDefault("")
            }
        }
        Text(
            text = text.value,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    HorizontalDivider()
    Text(
        text = stringResource(SettingsR.string.settings_licences_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ---- reusable rows -----------------------------------------------------------

/**
 * RP-202 (N7): the ROW is the switch - `toggleable(role = Role.Switch)` merges
 * the label (and rationale) into one announced control ("Analytics (always
 * off), switch, off"). The visual `Switch` inside is presentation only: its
 * own semantics are cleared so TalkBack never focuses a second, nameless
 * switch next to the labelled one.
 */
@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    supportingText: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                onValueChange = onCheckedChange,
                enabled = enabled,
                role = Role.Switch,
            ),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            supportingText?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DropdownSetting(
    label: String,
    value: String,
    options: List<String>,
    labelFor: (String) -> String,
    onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = labelFor(value),
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .fillMaxWidth()
                .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(labelFor(option)) },
                    onClick = {
                        onSelect(option)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
internal fun SettingsSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
) {
    Text(text = label, style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        // RP-202 (N7): the visible label rides the control, so TalkBack names
        // the slider instead of announcing a bare "slider".
        modifier = Modifier.semantics { contentDescription = label },
    )
}

/**
 * A slider that commits on release on a discrete step grid ([stepDelta]) with an
 * optional "unset" affordance ([onClear]) - used for the font-size percent.
 */
@Composable
internal fun LabeledSlider(
    label: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    stepDelta: Float,
    onCommit: (Int) -> Unit,
    onClear: () -> Unit,
    clearLabel: String,
) {
    var pending by remember(value) { mutableFloatStateOf(value) }
    Text(text = label, style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = pending,
        onValueChange = { pending = snap(it, valueRange.start, stepDelta) },
        onValueChangeFinished = { onCommit(snap(pending, valueRange.start, stepDelta).toInt()) },
        valueRange = valueRange,
        steps = stepsFor(valueRange, stepDelta),
        // RP-202 (N7): label rides the control for TalkBack.
        modifier = Modifier.semantics { contentDescription = label },
    )
    TextButton(onClick = onClear) { Text(clearLabel) }
}

/** Slider with −/+ buttons; discrete when [step] non-null, nudged when null. */
@Composable
internal fun DoubleStepper(
    labelFormat: String,
    value: Double?,
    min: Double,
    max: Double,
    step: Double?,
    nudge: Double,
    onChange: (Double) -> Unit,
    onClear: () -> Unit,
    clearLabel: String,
) {
    // While unset, the controls act on the book default (100 %-equivalent) and
    // the “follow the book” button restores null.
    val effective = (value ?: defaultFor(min, max)).coerceIn(min, max)
    val snapped = step?.let { snap(effective, it) } ?: effective
    // RP-202 (N7): hoisted once - the semantics lambda is not composable, so
    // the label must exist before the Slider's modifier runs (speedread 205).
    val labelText = labelFormat.format(snapped)
    Text(
        text = labelText,
        style = MaterialTheme.typography.bodyMedium,
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SettingsLayout.ROW_SPACING),
    ) {
        TextButton(onClick = { onChange((snapped - (step ?: nudge)).coerceAtLeast(min)) }) {
            Text(DECREMENT_SYMBOL)
        }
        Slider(
            value = snapped.toFloat(),
            onValueChange = { raw ->
                val asDouble = raw.toDouble()
                onChange((step?.let { snap(asDouble, it) } ?: asDouble).coerceIn(min, max))
            },
            valueRange = min.toFloat()..max.toFloat(),
            modifier = Modifier.semantics { contentDescription = labelText },
        )
        TextButton(onClick = { onChange((snapped + (step ?: nudge)).coerceAtMost(max)) }) {
            Text(INCREMENT_SYMBOL)
        }
    }
    TextButton(onClick = onClear) { Text(clearLabel) }
}

/** “Follow the book” default for an unset multiplier: the middle of the range. */
private fun defaultFor(min: Double, max: Double): Double = (min + max) / DEFAULT_MIDPOINT_DIVISOR

/** Rounds [value] onto the nearest multiple of [step]. */
private fun snap(value: Double, step: Double): Double = kotlin.math.round(value / step) * step

/** Snaps [value] onto the step grid starting at [start]. */
private fun snap(value: Float, start: Float, stepDelta: Float): Float =
    start + kotlin.math.round((value - start) / stepDelta) * stepDelta

/** Compose `steps` count for a range + step delta. */
private fun stepsFor(range: ClosedFloatingPointRange<Float>, stepDelta: Float): Int =
    (((range.endInclusive - range.start) / stepDelta).toInt() - 1).coerceAtLeast(0)

private const val DECREMENT_SYMBOL = "−"
private const val INCREMENT_SYMBOL = "+"
private const val DEFAULT_MIDPOINT_DIVISOR = 2.0

// ---- previews (rule 8) ---------------------------------------------------------

@Preview(name = "Settings hub")
@Composable
private fun SettingsHubPreview() {
    MaterialTheme { SettingsHub(onOpen = {}) }
}

@Preview(name = "Typography preview paragraph")
@Composable
private fun TypographyPreviewPreview() {
    MaterialTheme {
        Column {
            TypographyPreview(TypographyValues(fontSizePercent = 120, justify = true))
            TypographyPreview(TypographyValues())
        }
    }
}

@Preview(name = "Restore preview dialog")
@Composable
private fun RestorePreviewDialogPreview() {
    MaterialTheme {
        RestorePreviewDialog(
            preview = BackupPreview(
                createdAt = 0L,
                appVersion = "0.1.0",
                books = 12,
                annotations = 40,
                mediaFiles = 3,
                stagedDatabasePath = "",
                settings = null,
            ),
            onRestore = {},
            onDismiss = {},
        )
    }
}

@Preview(name = "Storage pane rows")
@Composable
private fun ProgressRowPreview() {
    MaterialTheme { ProgressRow("Writing backup…") }
}
