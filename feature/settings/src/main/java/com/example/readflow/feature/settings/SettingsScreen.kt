package com.example.readflow.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Divider
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(SettingsR.string.settings_title)) }) },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            SectionTitle(stringResource(SettingsR.string.settings_section_appearance))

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

            SwitchRow(
                label = stringResource(SettingsR.string.settings_high_contrast),
                checked = settings.highContrast,
                onCheckedChange = viewModel::setHighContrast,
            )

            Divider(Modifier.padding(vertical = 8.dp))
            SectionTitle(stringResource(SettingsR.string.settings_section_reading))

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

            Divider(Modifier.padding(vertical = 8.dp))
            SectionTitle(stringResource(SettingsR.string.settings_section_features))

            SwitchRow(
                label = stringResource(SettingsR.string.settings_flag_pdf),
                checked = settings.flagPdfNewEngine,
                onCheckedChange = { viewModel.setFlag("pdf", it) },
            )
            SwitchRow(
                label = stringResource(SettingsR.string.settings_flag_epub),
                checked = settings.flagEpubNewLayout,
                onCheckedChange = { viewModel.setFlag("epub", it) },
            )
            SwitchRow(
                label = stringResource(SettingsR.string.settings_flag_ocr),
                checked = settings.flagOcr,
                onCheckedChange = { viewModel.setFlag("ocr", it) },
            )
            SwitchRow(
                label = stringResource(SettingsR.string.settings_flag_speed),
                checked = settings.flagSpeedAdaptive,
                onCheckedChange = { viewModel.setFlag("speed", it) },
            )
            SwitchRow(
                label = stringResource(SettingsR.string.settings_flag_two_page),
                checked = settings.flagTwoPageMode,
                onCheckedChange = { viewModel.setFlag("two_page", it) },
            )

            Divider(Modifier.padding(vertical = 8.dp))
            SectionTitle(stringResource(SettingsR.string.settings_section_about))
            Text(
                text = stringResource(SettingsR.string.settings_about_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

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
