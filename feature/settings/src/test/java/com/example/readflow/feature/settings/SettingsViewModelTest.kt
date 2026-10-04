package com.example.readflow.feature.settings

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.backup.BackupPreview
import com.example.readflow.data.backup.RestoreMode
import com.example.readflow.data.backup.RestoreResult
import com.example.readflow.data.notifications.TestReminderSender
import com.example.readflow.data.repository.GoalReminderScheduler
import com.example.readflow.data.repository.ReminderChainRepairer
import com.example.readflow.data.repository.ReminderHealthProvider
import com.example.readflow.data.repository.ReminderHealthSource
import com.example.readflow.data.repository.SettingsRepository
import com.example.readflow.document.TypographyValues
import com.example.readflow.model.AppError
import com.example.readflow.ui.theme.ReaderTheme
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * D.2/D.3 (F13): the typography persistence round-trip against the real
 * DataStore repository (the seven keys + JSON encoding are the risky part),
 * and the SettingsViewModel backup export/inspect/restore state machine
 * against a recording gateway fake (N6 — the screen never sees BackupManager).
 *
 * Persistence is verified through the repository's suspend setters directly:
 * DataStore's file I/O does not interleave deterministically with the VM's
 * background launches under a virtual-time scheduler (the goals suites use
 * observable Room state for the same reason; DataStore has no such handle).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private class RecordingGateway : BackupGateway {
        var suggestedName = "readflow-backup-test.readflowbackup"
        var exportedTo: Uri? = null
        var inspectedUri: Uri? = null
        var restoredMode: RestoreMode? = null
        var preview = BackupPreview(
            createdAt = 1_700_000_000_000L,
            appVersion = "0.1.0",
            books = 3,
            annotations = 9,
            mediaFiles = 1,
            stagedDatabasePath = "",
            settings = null,
        )
        var restoreResult = RestoreResult(booksRestored = 3)
        var error: AppError? = null
        var discardedStaging = 0

        override fun suggestedFileName(): String = suggestedName

        override suspend fun exportTo(uri: Uri) {
            exportedTo = uri
            error?.let { throw it }
        }

        override suspend fun inspect(uri: Uri): BackupPreview {
            inspectedUri = uri
            error?.let { throw it }
            return preview
        }

        override suspend fun restore(preview: BackupPreview, mode: RestoreMode): RestoreResult {
            restoredMode = mode
            error?.let { throw it }
            return restoreResult
        }

        override suspend fun discardStaging() {
            discardedStaging++
        }
    }

    /** Records test-reminder sends; controllable OS-gating outcome. */
    private class FakeNotifier : com.example.readflow.data.notifications.TestReminderSender {
        var granted = true
        var sends = 0

        override fun sendTestReminder(): Boolean {
            sends++
            return granted
        }
    }

    /** Controllable health source (same fake shape as the core/data suite). */
    private class FakeHealthSource : ReminderHealthSource {
        val schedules = mutableMapOf<String, MutableStateFlow<Long?>>()

        override fun observeNextScheduledMillis(reminderId: String): Flow<Long?> =
            schedules.getOrPut(reminderId) { MutableStateFlow(null) }
    }

    /** Recording scheduler for the repair path. */
    private class RecordingScheduler : GoalReminderScheduler {
        var scheduledCount = 0

        override fun schedule(timeMinutesOfDay: Int, daysMask: Int, reminderId: String, everyNDays: Int?) {
            scheduledCount++
        }

        override fun cancel(reminderId: String) = Unit
    }

    private lateinit var repository: SettingsRepository
    private lateinit var viewModel: SettingsViewModel
    private val gateway = RecordingGateway()
    private val notifier = FakeNotifier()
    private val scheduler = RecordingScheduler()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        repository = SettingsRepository(context)
        val healthProvider = ReminderHealthProvider(
            com.example.readflow.data.repository.ReminderRepository(
                androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.readflow.data.local.ReadFlowDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
                    .reminderDao(),
            ),
            FakeHealthSource(),
            context,
        )
        viewModel = SettingsViewModel(
            repository = repository,
            backup = gateway,
            notifier = notifier,
            repairer = ReminderChainRepairer(
                com.example.readflow.data.repository.ReminderRepository(
                    androidx.room.Room.inMemoryDatabaseBuilder(context, com.example.readflow.data.local.ReadFlowDatabase::class.java)
                        .allowMainThreadQueries()
                        .build()
                        .reminderDao(),
                ),
                scheduler,
            ),
            healthProvider = healthProvider,
            clock = Clock.fixed(Instant.ofEpochMilli(1_790_000_000_000L), ZoneId.of("UTC")),
            appPackage = context.packageName,
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // -- D.2 typography persistence (real DataStore round-trip) -----------------

    @Test
    fun typographyRoundTrip_allSevenFieldsSurviveStorage() = runTest {
        repository.setTypeFontFamily("OpenDyslexic")
        repository.setTypeFontSizePercent(180)
        repository.setTypeLineHeight(1.6)
        repository.setTypeParagraphSpacing(0.8)
        repository.setTypePageMargins(1.25)
        repository.setTypeJustify(true)
        repository.setTypeHyphenation(true)

        val stored = repository.settings.first()

        assertEquals("OpenDyslexic", stored.typeFontFamily)
        assertEquals(180, stored.typeFontSizePercent)
        assertEquals(1.6, stored.typeLineHeight!!, 1e-9)
        assertEquals(0.8, stored.typeParagraphSpacing!!, 1e-9)
        assertEquals(1.25, stored.typePageMargins!!, 1e-9)
        assertTrue(stored.typeJustify!!)
        assertTrue(stored.typeHyphenation!!)
    }

    @Test
    fun typographyRoundTrip_nullsMeanFollowTheBook() = runTest {
        repository.setTypeFontFamily("serif")
        repository.setTypeFontSizePercent(150)
        // Everything else stays at its default: null = publisher styles.
        repository.setTypeFontFamily(null)

        val stored = repository.settings.first()

        assertNull(stored.typeFontFamily)
        assertNull(stored.typeLineHeight)
        assertNull(stored.typeParagraphSpacing)
        assertNull(stored.typePageMargins)
        assertNull(stored.typeJustify)
        assertNull(stored.typeHyphenation)
    }

    @Test
    fun typographyRoundTrip_fractionalMultipliersKeepPrecision() = runTest {
        repository.setTypeLineHeight(1.15)
        repository.setTypeParagraphSpacing(0.05)
        repository.setTypePageMargins(0.25)

        val stored = repository.settings.first()

        assertEquals(1.15, stored.typeLineHeight!!, 1e-9)
        assertEquals(0.05, stored.typeParagraphSpacing!!, 1e-9)
        assertEquals(0.25, stored.typePageMargins!!, 1e-9)
    }

    @Test
    fun supportedFontFamilies_areTheEngineSet() {
        // The UI dropdown must offer exactly the families the engine accepts.
        assertEquals(
            setOf(
                "sans-serif", "serif", "monospace",
                "OpenDyslexic", "AccessibleDfA", "iA Writer Duospace",
            ),
            TypographyValues.SUPPORTED_FONT_FAMILIES,
        )
    }

    // -- D.3 backup / restore state machine -------------------------------------

    @Test
    fun suggestedFileName_comesFromGateway() {
        gateway.suggestedName = "named-by-manager.readflowbackup"

        assertEquals("named-by-manager.readflowbackup", viewModel.suggestedBackupFileName())
    }

    @Test
    fun exportBackup_success_reachesDoneExported() = runTest {
        val uri = fakeUri("content://backup/out")

        viewModel.exportBackup(uri)
        val state = viewModel.backupState.first { it is BackupUiState.Done }
            as BackupUiState.Done

        assertEquals(uri, gateway.exportedTo)
        assertEquals(BackupOutcome.Exported, state.outcome)
    }

    @Test
    fun exportBackup_failure_surfacesTypedError() = runTest {
        gateway.error = AppError.SaveFailed()

        viewModel.exportBackup(fakeUri("content://backup/out"))
        val state = viewModel.backupState.first { it is BackupUiState.Error }
            as BackupUiState.Error

        assertEquals(R.string.backup_error_export_failed, state.messageRes)
    }

    @Test
    fun exportBackup_whileBusy_isIgnored() = runTest {
        gateway.error = AppError.SaveFailed()
        viewModel.exportBackup(fakeUri("content://backup/one"))
        viewModel.backupState.first { it is BackupUiState.Error }

        // A second call while non-idle is a no-op (no new gateway invocation).
        gateway.error = null
        viewModel.exportBackup(fakeUri("content://backup/two"))

        assertEquals("content://backup/one", gateway.exportedTo.toString())
    }

    @Test
    fun inspectBackup_success_entersReadyToRestoreWithPreview() = runTest {
        val uri = fakeUri("content://backup/in")

        viewModel.inspectBackup(uri)
        val state = viewModel.backupState.first { it is BackupUiState.ReadyToRestore }
            as BackupUiState.ReadyToRestore

        assertEquals(uri, gateway.inspectedUri)
        assertEquals(3, state.preview.books)
    }

    @Test
    fun inspectBackup_corruptArchive_mapsToCorruptMessage() = runTest {
        gateway.error = AppError.Corrupt()

        viewModel.inspectBackup(fakeUri("content://backup/in"))
        val state = viewModel.backupState.first { it is BackupUiState.Error }
            as BackupUiState.Error

        assertEquals(R.string.backup_error_corrupt, state.messageRes)
    }

    @Test
    fun dismissPreview_returnsToIdle_discardsStaging_withoutRestoring() = runTest {
        viewModel.inspectBackup(fakeUri("content://backup/in"))
        viewModel.backupState.first { it is BackupUiState.ReadyToRestore }

        viewModel.dismissPreview()

        assertEquals(BackupUiState.Idle, viewModel.backupState.value)
        assertNull(gateway.restoredMode)
        assertEquals("staged preview discarded", 1, gateway.discardedStaging)
    }

    @Test
    fun restoreBackup_merge_appliesChosenMode_andReportsBooks() = runTest {
        viewModel.inspectBackup(fakeUri("content://backup/in"))
        val ready = viewModel.backupState.first { it is BackupUiState.ReadyToRestore }
            as BackupUiState.ReadyToRestore

        viewModel.restoreBackup(ready.preview, RestoreMode.MERGE)
        val state = viewModel.backupState.first { it is BackupUiState.Done }
            as BackupUiState.Done

        assertEquals(RestoreMode.MERGE, gateway.restoredMode)
        assertEquals(BackupOutcome.Restored(3), state.outcome)
    }

    @Test
    fun restoreBackup_failure_surfacesIoError() = runTest {
        // Inspect succeeds; the failure happens at apply time.
        viewModel.inspectBackup(fakeUri("content://backup/in"))
        val ready = viewModel.backupState.first { it is BackupUiState.ReadyToRestore }
            as BackupUiState.ReadyToRestore

        gateway.error = AppError.Io()
        viewModel.restoreBackup(ready.preview, RestoreMode.REPLACE)
        val state = viewModel.backupState.first { it is BackupUiState.Error }
            as BackupUiState.Error

        assertEquals(RestoreMode.REPLACE, gateway.restoredMode)
        assertEquals(R.string.backup_error_io, state.messageRes)
    }

    @Test
    fun restoreBackup_withoutReadyPreview_isIgnored() = runTest {
        // No inspect ran: state is Idle, so a restore call must be a no-op.
        viewModel.restoreBackup(gateway.preview, RestoreMode.MERGE)

        assertEquals(BackupUiState.Idle, viewModel.backupState.value)
        assertNull(gateway.restoredMode)
    }

    @Test
    fun consumeBackupOutcome_returnsToIdle() = runTest {
        viewModel.exportBackup(fakeUri("content://backup/out"))
        viewModel.backupState.first { it is BackupUiState.Done }

        viewModel.consumeBackupOutcome()

        assertEquals(BackupUiState.Idle, viewModel.backupState.value)
    }

    // -- misc persisted settings ------------------------------------------------

    @Test
    fun onboardingFlag_roundTripsThroughRepository() = runTest {
        assertFalse(repository.settings.first().onboardingDone)

        repository.setOnboardingDone(true)

        assertTrue(repository.settings.first().onboardingDone)
    }

    @Test
    fun readerTheme_roundTrips() = runTest {
        repository.setReaderTheme(ReaderTheme.SEPIA.name)

        assertEquals(ReaderTheme.SEPIA.name, repository.settings.first().readerTheme)
    }

    @Test
    fun volumeKeyTurn_roundTripsThroughTheViewModelSetter() = runTest {
        assertTrue(viewModel.settings.first().volumeKeyTurn)

        viewModel.setVolumeKeyTurn(false)

        // Suspending until the store emits makes the fire-and-forget setter
        // deterministic; the value itself must be the stored false.
        assertFalse(viewModel.settings.first { !it.volumeKeyTurn }.volumeKeyTurn)
    }

    // -- E.2/E.3 reminder health & test-fire -------------------------------------

    @Test
    fun sendTestReminder_posted_whenSenderConfirms() = runTest {
        notifier.granted = true

        assertEquals(TestReminderResult.POSTED, viewModel.sendTestReminder())
        assertEquals(1, notifier.sends)
    }

    @Test
    fun sendTestReminder_suppressed_whenOsWouldBlock() = runTest {
        notifier.granted = false

        assertEquals(TestReminderResult.SUPPRESSED, viewModel.sendTestReminder())
    }

    @Test
    fun repairReminderChains_reportsRepairedCount() = runTest {
        var reported = -1

        viewModel.repairReminderChains { reported = it }

        // The repair launch finishes on Room's executors (real time); the VM's
        // Main dispatcher is virtual here, so wait on a real dispatcher.
        // 30s, not 5s: under the full gate's parallel workers on this
        // memory-capped host, first-use Room work can exceed 5s (observed
        // expected:<0> but was:<-1>). A genuinely broken chain still fails —
        // just after the deadline.
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            val deadline = System.currentTimeMillis() + 30_000L
            while (reported == -1 && System.currentTimeMillis() < deadline) {
                kotlinx.coroutines.delay(25)
            }
        }

        org.junit.Assert.assertEquals(0, reported)
        org.junit.Assert.assertEquals(0, scheduler.scheduledCount)
    }

    @Test
    fun formatNextOccurrence_matchesFormatterInClockZone() {
        val instant = Instant.ofEpochMilli(1_790_000_000_000L)

        val formatted = viewModel.formatNextOccurrence(instant)

        val expected = java.time.ZonedDateTime.ofInstant(instant, ZoneId.of("UTC"))
            .format(java.time.format.DateTimeFormatter.ofPattern("EEE dd.MM. HH:mm"))
        assertEquals(expected, formatted)
    }

    @Test
    fun formatNextOccurrence_nullStaysNull() {
        assertNull(viewModel.formatNextOccurrence(null))
    }

    @Test
    fun notificationSettingsIntent_targetsAppNotificationSettings() {
        assertEquals(
            android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            viewModel.notificationSettingsIntent.action,
        )
    }

    private fun fakeUri(spec: String): Uri = Uri.parse(spec)
}
