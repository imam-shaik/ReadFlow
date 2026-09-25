package com.example.readflow.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
) : ViewModel() {

    val settings: StateFlow<SettingsRepository.AppSettings> =
        repository.settings.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            SettingsRepository.AppSettings(),
        )

    fun setTheme(mode: String) = launch { repository.setTheme(mode) }
    fun setReaderTheme(theme: String) = launch { repository.setReaderTheme(theme) }
    fun setFontScale(percent: Int) = launch { repository.setFontScale(percent) }
    fun setReduceMotion(reduce: Boolean) = launch { repository.setReduceMotion(reduce) }
    fun setHapticsEnabled(on: Boolean) = launch { repository.setHapticsEnabled(on) }
    fun setHighContrast(on: Boolean) = launch { repository.setHighContrast(on) }
    fun setTapZones(left: Int, right: Int) = launch { repository.setTapZones(left, right) }
    fun setLeftHanded(on: Boolean) = launch { repository.setLeftHanded(on) }
    fun setDefaultWpm(wpm: Int) = launch { repository.setDefaultWpm(wpm) }

    fun setFlag(flag: String, on: Boolean) = launch {
        when (flag) {
            "pdf" -> repository.setFlagPdfNewEngine(on)
            "epub" -> repository.setFlagEpubNewLayout(on)
            "ocr" -> repository.setFlagOcr(on)
            "speed" -> repository.setFlagSpeedAdaptive(on)
            "two_page" -> repository.setFlagTwoPageMode(on)
        }
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }
}
