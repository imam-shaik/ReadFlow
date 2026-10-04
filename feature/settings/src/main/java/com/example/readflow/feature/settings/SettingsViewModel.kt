package com.example.readflow.feature.settings

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.readflow.data.backup.BackupManager
import com.example.readflow.data.backup.BackupPreview
import com.example.readflow.data.backup.RestoreMode
import com.example.readflow.data.backup.RestoreResult
import com.example.readflow.data.notifications.TestReminderSender
import com.example.readflow.data.repository.ReminderChainRepairer
import com.example.readflow.data.repository.ReminderHealth
import com.example.readflow.data.repository.ReminderHealthProvider
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.TypographyValues
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.components.ViewModelComponent
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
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

    /** RP-010: drops staged preview data when the user dismisses the dialog. */
    suspend fun discardStaging()
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val repository: SettingsRepository,
    private val backup: BackupGateway,
    private val notifier: TestReminderSender,
    private val repairer: ReminderChainRepairer,
    healthProvider: ReminderHealthProvider,
    private val clock: Clock,
    @com.example.readflow.data.di.ApplicationId private val appPackage: String,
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
    fun setVolumeKeyTurn(on: Boolean) = launch { repository.setVolumeKeyTurn(on) }
    fun setDefaultWpm(wpm: Int) = launch { repository.setDefaultWpm(wpm) }

    // -- RP-122 (F11 appearance): the speed display's own options --------------

    fun setSpeedOrpColor(color: Int) = launch { repository.setSpeedOrpColor(color) }
    fun setSpeedGuideLines(on: Boolean) = launch { repository.setSpeedGuideLines(on) }
    fun setSpeedChunkWidthPercent(percent: Int) = launch { repository.setSpeedChunkWidthPercent(percent) }
    fun setSpeedFontWeight(weight: String) = launch { repository.setSpeedFontWeight(weight) }
    fun setSpeedDyslexiaFont(on: Boolean) = launch { repository.setSpeedDyslexiaFont(on) }

    /** D.4: onboarding is one-way (shown once, skippable); the gate reads this key. */
    fun setOnboardingDone(done: Boolean) = launch { repository.setOnboardingDone(done) }

    // -- D.2 typography (F4 / F13): one payload, seven persisted keys ----------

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

    /** Dismisses the preview dialog and discards the staged archive (RP-010). */
    fun dismissPreview() {
        _backupState.value = BackupUiState.Idle
        viewModelScope.launch { backup.discardStaging() }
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

    // -- E.2/E.3 reminder health (F12.3/F12.5) ---------------------------------

    /** Live reminder health; null until the first emission (pane shows a dash). */
    val reminderHealth: StateFlow<ReminderHealth?> = healthProvider.observe()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(HEALTH_HOLD_MILLIS), null)

    /**
     * OS settings deep link (`ACTION_SETTINGS`) — the denied banner routes the
     * user to the exact app notification settings screen on API 26+.
     */
    val notificationSettingsIntent = android.content.Intent(
        android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
    ).putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, appPackage)

    /**
     * E.2: fires one plainly-labelled test notification on the reminders
     * channel. Returns what the UI should report — posted, or suppressed by
     * the OS (permission denied / notifications off).
     */
    fun sendTestReminder(): TestReminderResult =
        if (notifier.sendTestReminder()) {
            TestReminderResult.POSTED
        } else {
            TestReminderResult.SUPPRESSED
        }

    /** E.3: re-books the worker chain for every enabled reminder. */
    fun repairReminderChains(onRepaired: (Int) -> Unit) {
        viewModelScope.launch { onRepaired(repairer.rescheduleAll()) }
    }

    /** Human date/time for the next occurrence (pane row; dash when null). */
    fun formatNextOccurrence(occurrence: java.time.Instant?): String? {
        occurrence ?: return null
        return ZonedDateTime.ofInstant(occurrence, clock.zone)
            .format(DateTimeFormatter.ofPattern(NEXT_OCCURRENCE_PATTERN))
    }

    private fun launch(block: suspend () -> Unit) {
        viewModelScope.launch { block() }
    }

    private companion object {
        /** WhileSubscribed hold: outlives rotation, releases on back-out. */
        const val SETTINGS_HOLD_MILLIS = 5_000L

        /** Reminder-health hold (pane is usually the only collector). */
        const val HEALTH_HOLD_MILLIS = 5_000L

        /** "Sat 03.10. 20:00" — compact next-occurrence format for the pane row. */
        const val NEXT_OCCURRENCE_PATTERN = "EEE dd.MM. HH:mm"
    }
}

/** Outcome of the E.2 test-reminder button. */
enum class TestReminderResult { POSTED, SUPPRESSED }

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
    override suspend fun discardStaging() {
        manager.discardStaging()
    }
}

/** Production binding: the real manager behind the gateway seam. */
@Module
@InstallIn(ViewModelComponent::class)
interface SettingsBindings {
    @Binds
    fun backupGateway(impl: BackupManagerGateway): BackupGateway
}
