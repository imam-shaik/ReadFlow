package com.example.readflow.feature.settings.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.repository.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.launch

/**
 * D.4: finishing OR skipping onboarding writes the same one-way flag; the nav
 * gate never shows the flow again (F13).
 */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val repository: SettingsRepository,
) : ViewModel() {

    fun complete() {
        viewModelScope.launch { repository.setOnboardingDone(true) }
    }
}
