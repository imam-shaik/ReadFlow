package com.example.readflow

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.ui.theme.ReadFlowTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    @Inject lateinit var settingsRepository: SettingsRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settingsFlow: StateFlow<SettingsRepository.AppSettings> =
            settingsRepository.settings.stateIn(
                scope = lifecycleScope,
                started = SharingStarted.Eagerly,
                initialValue = SettingsRepository.AppSettings(),
            )
        setContent {
            val settings by settingsFlow.collectAsStateWithLifecycle()
            ReadFlowTheme(
                darkTheme = when (settings.themeMode) {
                    ThemeModes.LIGHT -> false
                    ThemeModes.DARK -> true
                    else -> isSystemInDarkTheme()
                },
                userReducedMotion = settings.reduceMotion,
                hapticsEnabled = settings.hapticsEnabled,
            ) {
                // Font scale (F13): scales Compose density so all sp type scales with the
                // user preference (75–200 %), on top of the system font scale.
                val density = LocalDensity.current
                val scaledDensity = Density(
                    density = density.density *
                        (settings.fontScalePercent / FONT_SCALE_BASE_PERCENT.toFloat()),
                    fontScale = density.fontScale,
                )
                CompositionLocalProvider(LocalDensity provides scaledDensity) {
                    AppNavHost()
                }
            }
        }
    }

    /** Named theme-mode constants (rule 13) — values match SettingsRepository keys. */
    private object ThemeModes {
        const val LIGHT = "LIGHT"
        const val DARK = "DARK"
        const val SYSTEM = "SYSTEM"
    }

    private companion object {
        /** Font-scale 100 % = system density (no additional scaling). */
        const val FONT_SCALE_BASE_PERCENT = 100
    }
}
