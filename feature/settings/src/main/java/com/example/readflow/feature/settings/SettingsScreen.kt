package com.example.readflow.feature.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.model.SpeedTiming
import com.example.readflow.ui.theme.ReaderTheme
import com.example.readflow.feature.settings.R as SettingsR

/** Settings IA (F13 / detail §64): hub + named panes instead of one long list. */
private enum class SettingsPane {
    ROOT, APPEARANCE, READING, GESTURES, SPEED, PRIVACY, ACCESSIBILITY, ABOUT,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    var pane by remember { mutableStateOf(SettingsPane.ROOT) }

    val paneTitle = when (pane) {
        SettingsPane.ROOT -> stringResource(SettingsR.string.settings_title)
        SettingsPane.APPEARANCE -> stringResource(SettingsR.string.settings_pane_appearance)
        SettingsPane.READING -> stringResource(SettingsR.string.settings_pane_reading)
        SettingsPane.GESTURES -> stringResource(SettingsR.string.settings_pane_gestures)
        SettingsPane.SPEED -> stringResource(SettingsR.string.settings_pane_speed)
        SettingsPane.PRIVACY -> stringResource(SettingsR.string.settings_pane_privacy)
        SettingsPane.ACCESSIBILITY -> stringResource(SettingsR.string.settings_pane_accessibility)
        SettingsPane.ABOUT -> stringResource(SettingsR.string.settings_pane_about)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(paneTitle) },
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (pane) {
                SettingsPane.ROOT -> SettingsHub(
                    onOpen = { pane = it },
                )
                SettingsPane.APPEARANCE -> AppearancePane(settings, viewModel)
                SettingsPane.READING -> ReadingPane(settings, viewModel)
                SettingsPane.GESTURES -> GesturesPane(settings, viewModel)
                SettingsPane.SPEED -> SpeedPane(settings, viewModel)
                SettingsPane.PRIVACY -> PrivacyPane()
                SettingsPane.ACCESSIBILITY -> AccessibilityPane(settings, viewModel)
                SettingsPane.ABOUT -> AboutPane()
            }
        }
    }
}

@Composable
private fun SettingsHub(onOpen: (SettingsPane) -> Unit) {
    val entries = listOf(
        SettingsPane.APPEARANCE to stringResource(SettingsR.string.settings_pane_appearance),
        SettingsPane.READING to stringResource(SettingsR.string.settings_pane_reading),
        SettingsPane.GESTURES to stringResource(SettingsR.string.settings_pane_gestures),
        SettingsPane.SPEED to stringResource(SettingsR.string.settings_pane_speed),
        SettingsPane.PRIVACY to stringResource(SettingsR.string.settings_pane_privacy),
        SettingsPane.ACCESSIBILITY to stringResource(SettingsR.string.settings_pane_accessibility),
        SettingsPane.ABOUT to stringResource(SettingsR.string.settings_pane_about),
    )
    entries.forEach { (target, label) ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = { onOpen(target) })
                .padding(vertical = 14.dp, horizontal = 4.dp),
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
    Text(
        text = stringResource(SettingsR.string.settings_font_scale) + ": ${settings.fontScalePercent}%",
        style = MaterialTheme.typography.bodyMedium,
    )
    Slider(
        value = settings.fontScalePercent.toFloat(),
        onValueChange = { viewModel.setFontScale(it.toInt()) },
        valueRange = 75f..200f,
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
    Text(
        text = stringResource(SettingsR.string.settings_tap_zones) +
            ": ${settings.tapZoneLeftPercent}% / ${settings.tapZoneRightPercent}%",
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun SpeedPane(
    settings: SettingsRepository.AppSettings,
    viewModel: SettingsViewModel,
) {
    Text(
        text = stringResource(SettingsR.string.settings_default_wpm) +
            ": ${SpeedTiming.clampWpm(settings.speedDefaultWpm)}",
        style = MaterialTheme.typography.bodyMedium,
    )
    Slider(
        value = settings.speedDefaultWpm.toFloat(),
        onValueChange = { viewModel.setDefaultWpm(it.toInt()) },
        valueRange = SpeedTiming.MIN_WPM.toFloat()..SpeedTiming.MAX_WPM.toFloat(),
    )
}

/** Privacy screen (F13/§7.2): honest, static statements — nothing leaves the device. */
@Composable
private fun PrivacyPane() {
    Text(
        text = stringResource(SettingsR.string.settings_privacy_body),
        style = MaterialTheme.typography.bodyMedium,
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_privacy_analytics),
        checked = false,
        onCheckedChange = { /* always off (N1): no network exists to send anything */ },
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_privacy_crash),
        checked = false,
        onCheckedChange = { /* always off (N1) */ },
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
    Text(
        text = stringResource(SettingsR.string.settings_font_scale) + ": ${settings.fontScalePercent}%",
        style = MaterialTheme.typography.bodyMedium,
    )
    Slider(
        value = settings.fontScalePercent.toFloat(),
        onValueChange = { viewModel.setFontScale(it.toInt()) },
        valueRange = 75f..200f,
    )
    SwitchRow(
        label = stringResource(SettingsR.string.settings_reduce_motion),
        checked = settings.reduceMotion,
        onCheckedChange = viewModel::setReduceMotion,
    )
}

/** About: privacy statement + feature-flag notes moved out of user-facing polish. */
@Composable
private fun AboutPane() {
    Text(
        text = stringResource(SettingsR.string.settings_about_body),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = stringResource(SettingsR.string.settings_licences_body),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// ---- reusable rows -----------------------------------------------------------

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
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
                .menuAnchor(MenuAnchorType.PrimaryNotEditable),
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
