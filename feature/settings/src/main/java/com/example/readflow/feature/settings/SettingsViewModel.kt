package com.example.readflow.feature.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.backup.BackupManager
import com.example.readflow.data.backup.BackupPreview
import com.example.readflow.data.backup.RestoreMode
import com.example.readflow.data.backup.RestoreResult
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.TypographyValues
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The only BackupManager surface the settings UI can reach (N6 — the screen and
 * its tests bind a fake; production binds [BackupManager] in [SettingsBindings]).
 * Every method runs its work off the main thread (D.3 archive I/O, rule 15).
 */
interface BackupGateway {
    /** Proposed file name for a new export (read on the caller's thread — pure). */
    fun suggestedFileName(): String
    suspend fun exportTo(uri: Uri)
    suspend fun inspect(uri: Uri): BackupPreview
    suspend fun restore(preview: BackupPreview, mode: RestoreMode): RestoreResult
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    private val backup: BackupGateway,
) : ViewModel() {

    val settings: StateFlow<SettingsRepository.AppSettings> =
        repository.settings.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(SETTINGS_HOLD_MILLIS),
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

    /** D.4: onboarding is one-way (shown once, skippable); the gate reads this key. */
    fun setOnboardingDone(done: Boolean) = launch { repository.setOnboardingDone(done) }

    // -- D.2 typography (F4.5/F13): one payload, seven persisted keys ----------

    /** Writes the whole typography payload; the reader picks it up live or on open. */
    fun setTypography(values: TypographyValues) = launch {
        repository.setTypeFontFamily(values.fontFamily)
        repository.setTypeFontSizePercent(values.fontSizePercent)
        repository.setTypeLineHeight(values.lineHeight)
        repository.setTypeParagraphSpacing(values.paragraphSpacing)
        repository.setTypePageMargins(values.pageMargins)
        repository.setTypeJustify(values.justify)
        repository.setTypeHyphenation(values.hyphenation)
    }

    fun setFlag(flag: String, on: Boolean) = launch {
        when (flag) {
            "pdf" -> repository.setFlagPdfNewEngine(on)
            "epub" -> repository.setFlagEpubNewLayout(on)
            "ocr" -> repository.setFlagOcr(on)
            "speed" -> repository.setFlagSpeedAdaptive(on)
            "two_page" -> repository.setFlagTwoPageMode(on)
        }
    }

    // -- D.3 backup / restore (F13) -------------------------------------------

    private val _backupState = MutableStateFlow<BackupUiState>(BackupUiState.Idle)
    val backupState: StateFlow<BackupUiState> = _backupState.asStateFlow()

    /** File name offered by the SAF create dialog (pure; safe pre-L on any thread). */
    fun suggestedBackupFileName(): String = backup.suggestedFileName()

    /** Streams the full snapshot (database + settings + annotation media) into [uri]. */
    fun exportBackup(uri: Uri) {
        if (!_backupState.compareAndSet(BackupUiState.Idle, BackupUiState.Exporting)) return
        viewModelScope.launch {
            _backupState.value = try {
                backup.exportTo(uri)
                BackupUiState.Done(BackupOutcome.Exported)
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                BackupUiState.Error(error.userMessage())
            }
        }
    }

    /** Verifies the picked archive and stages it; the UI then shows the preview dialog. */
    fun inspectBackup(uri: Uri) {
        if (!_backupState.compareAndSet(BackupUiState.Idle, BackupUiState.Inspecting)) return
        viewModelScope.launch {
            _backupState.value = try {
                BackupUiState.ReadyToRestore(backup.inspect(uri))
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                BackupUiState.Error(error.userMessage())
            }
        }
    }

    /** Applies the inspected archive with the user's chosen [mode]. */
    fun restoreBackup(preview: BackupPreview, mode: RestoreMode) {
        val current = _backupState.value
        if (current !is BackupUiState.ReadyToRestore) return
        _backupState.value = BackupUiState.Restoring
        viewModelScope.launch {
            _backupState.value = try {
                val result = backup.restore(preview, mode)
                BackupUiState.Done(BackupOutcome.Restored(result.booksRestored))
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                BackupUiState.Error(error.userMessage())
            }
        }
    }

    /** Dismisses the preview dialog (staged data stays until the next inspect clears it). */
    fun dismissPreview() {
        _backupState.value = BackupUiState.Idle
    }

    /** Acknowledges a finished/failed backup, returning the UI to idle. */
    fun consumeBackupOutcome() {
        _backupState.value = BackupUiState.Idle
    }

    /**
     * Maps every typed failure the backup path can produce to an existing
     * human string resource (rule 8: strings in resources) — no raw exceptions.
     */
    private fun Throwable.userMessage(): Int = when (this) {
        is com.example.readflow.model.AppError.Corrupt -> BackupMessages.CORRUPT
        is com.example.readflow.model.AppError.Unsupported -> BackupMessages.UNSUPPORTED
        is com.example.readflow.model.AppError.SaveFailed -> BackupMessages.SAVE_FAILED
        is com.example.readflow.model.AppError.Io -> BackupMessages.IO
        else -> BackupMessages.IO
    }

    /** String resource ids for the failure paths above (resolved in the screen). */
    private object BackupMessages {
        val CORRUPT: Int = R.string.backup_error_corrupt
        val UNSUPPORTED: Int = R.string.backup_error_unsupported
        val SAVE_FAILED: Int = R.string.backup_error_export_failed
        val IO: Int = R.string.backup_error_io
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private companion object {
        /** WhileSubscribed hold: outlives rotation, releases on back-out. */
        const val SETTINGS_HOLD_MILLIS = 5_000L
    }
}

/** Backup flow state machine — every user-visible phase and failure is a type. */
sealed interface BackupUiState {
    data object Idle : BackupUiState
    data object Exporting : BackupUiState
    data object Inspecting : BackupUiState

    /** Archive verified — show the merge/replace preview dialog. */
    data class ReadyToRestore(val preview: BackupPreview) : BackupUiState
    data object Restoring : BackupUiState
    data class Done(val outcome: BackupOutcome) : BackupUiState
    data class Error(val messageRes: Int) : BackupUiState
}

sealed interface BackupOutcome {
    data object Exported : BackupOutcome
    data class Restored(val booksRestored: Int) : BackupOutcome
}

/**
 * Production adapter: delegates to the real manager (it dispatches its I/O
 * internally), keeping BackupManager's own API untouched (N6).
 */
@Singleton
class BackupManagerGateway @Inject constructor(
    private val manager: BackupManager,
) : BackupGateway {
    override fun suggestedFileName(): String = BackupManager.suggestedFileName()
    override suspend fun exportTo(uri: Uri) {
        manager.exportTo(uri)
    }
    override suspend fun inspect(uri: Uri): BackupPreview = manager.inspect(uri)
    override suspend fun restore(preview: BackupPreview, mode: RestoreMode): RestoreResult =
        manager.restore(preview, mode)
}

/** Production binding: the real manager behind the gateway seam. */
@Module
@InstallIn(ViewModelComponent::class)
interface SettingsBindings {
    @Binds
    fun backupGateway(impl: BackupManagerGateway): BackupGateway
}
