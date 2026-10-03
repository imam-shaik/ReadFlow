package com.example.readflow.data.worker

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import com.example.readflow.data.DeepLinks
import com.example.readflow.data.local.BookEntity
import com.example.readflow.data.local.GoalEntity
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReadingPositionEntity
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.data.repository.ReminderScheduler
import com.example.readflow.model.GoalEngine
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * RP-005 (F12.4): notification content contract — title "Reading time",
 * body `Book · pages A → B today (≈min)` from the goal's daily target,
 * private lock screen with a book-title-free public version, and the
 * Read now / Snooze 30 min / 1 h / Skip today action set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderWorkerTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setExecutor(SynchronousExecutor()).build(),
        )
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        shadowOf(notificationManager).setNotificationsEnabled(true)
    }

    @After
    fun tearDown() {
        // Cancel delayed unique work before the WM database closes — otherwise
        // WorkManager's scheduler may touch the closed DB on a background thread
        // and leak an UncaughtExceptionsBeforeTest into the next test.
        androidx.work.WorkManager.getInstance(context).cancelAllWork().result.get(5, java.util.concurrent.TimeUnit.SECONDS)
        db.close()
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private suspend fun seedBookGoalReminder(
        reminderId: String = "r1",
        skipDate: String? = null,
        daysMask: Int = GoalEngine.MASK_EVERY_DAY,
        everyNDays: Int? = null,
    ) {
        db.bookDao().insert(
            BookEntity(
                id = "b1",
                title = "Atomic Habits",
                author = null,
                format = "PDF",
                sha256 = "hash-b1",
                sizeBytes = 1L,
                storedPath = "/books/b1.pdf",
                readablePath = null,
                coverPath = null,
                totalPages = 254,
                totalWords = 63_500,
                status = "READING",
                favorite = false,
                importedAt = 1L,
                lastOpenedAt = null,
                languageTag = null,
                indexState = "READY",
                indexProgress = null,
                indexProgressTotal = null,
            ),
        )
        db.readingPositionDao().upsert(
            ReadingPositionEntity(
                bookId = "b1",
                locationJson = "{}",
                currentPage = 107,
                fraction = 0.42f,
                furthestPage = 107,
                updatedAt = 1L,
            ),
        )
        db.goalDao().upsert(
            GoalEntity(
                id = "g1",
                bookId = "b1",
                startDate = GoalEngine.today().minusDays(5).toString(),
                targetDate = null,
                targetDays = 10,
                readingDaysMask = GoalEngine.MASK_EVERY_DAY,
                startPage = 1,
                minutesPerDay = 30,
                status = "ACTIVE",
                createdAt = 1L,
            ),
        )
        db.reminderDao().upsert(
            ReminderEntity(
                id = reminderId,
                goalId = "g1",
                bookId = "b1",
                timeMinutesOfDay = 12 * 60,
                daysMask = daysMask,
                everyNDays = everyNDays,
                enabled = true,
                preciseTime = false,
                snoozedUntil = null,
                skipDate = skipDate,
                lastFiredAt = null,
            ),
        )
    }

    private fun buildWorker(reminderId: String, allowRefire: Boolean = false): ReminderWorker {
        val factory = object : WorkerFactory() {
            override fun createWorker(
                appContext: Context,
                workerClassName: String,
                params: WorkerParameters,
            ): ListenableWorker = ReminderWorker(
                appContext,
                params,
                db.reminderDao(),
                db.bookDao(),
                ReminderScheduler(appContext),
                db.readingPositionDao(),
                db.goalDao(),
                db.dailyStatDao(),
            )
        }
        return TestListenableWorkerBuilder.from(context, ReminderWorker::class.java)
            .setWorkerFactory(factory)
            .setInputData(
                workDataOf(
                    ReminderWorker.KEY_REMINDER_ID to reminderId,
                    ReminderWorker.KEY_ALLOW_REFIRE to allowRefire,
                ),
            )
            .build()
    }

    @Test
    fun fires_postsSpecNotification_andBooksNextOccurrence() = runTest {
        seedBookGoalReminder()

        val result = buildWorker("r1").doWork()

        assertTrue(result is ListenableWorker.Result.Success)

        val posted = shadowOf(notificationManager).allNotifications
        assertEquals(1, posted.size)
        val notification = posted[0]

        assertEquals("Reading time", notification.extras.getCharSequence(Notification.EXTRA_TITLE))
        // RP-055: minutes are CEIL — 30 pages × (63 500 words / 254 pages) ÷ 230
        // wpm = 32.61 min, so the body quotes 33. Truncation used to say 32.
        assertEquals(
            "Atomic Habits · pages 107 → 137 today (≈33 min)",
            notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        // F12.4: private lock screen — the public version carries no book title.
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val publicVersion = notification.publicVersion
        assertNotNull(publicVersion)
        assertEquals(
            "Time for today's reading.",
            publicVersion!!.extras.getCharSequence(Notification.EXTRA_TEXT).toString(),
        )

        assertEquals(
            listOf("Read now", "Snooze 30 min", "Snooze 1 h", "Skip today"),
            notification.actions.map { it.title.toString() },
        )

        // Read now / tap deep-links to the book at its saved location (F12.4).
        assertEquals(
            DeepLinks.bookUri("b1"),
            shadowOf(notification.contentIntent).savedIntent.data,
        )

        // Marked fired + next occurrence enqueued (chain keeps running).
        assertNotNull(db.reminderDao().getById("r1")!!.lastFiredAt)
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue(scheduled.isNotEmpty())
    }

    /** RP-006/F12.3: a met day stays quiet but the chain keeps running. */
    @Test
    fun skipsQuietly_whenGoalMetToday_stillMarksFiredAndReschedules() = runTest {
        seedBookGoalReminder()
        db.dailyStatDao().upsert(
            com.example.readflow.data.local.DailyStatEntity(
                localDate = GoalEngine.dayKey(GoalEngine.today()),
                activeMs = 11 * 60_000L,
                pages = 0,
                words = 0,
                sessions = 1,
                goalMet = true,
            ),
        )

        val result = buildWorker("r1").doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        assertNotNull(db.reminderDao().getById("r1")!!.lastFiredAt)
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue(scheduled.isNotEmpty())
    }

    /** RP-006/F12.3: skipDate == today stays quiet, chain still runs. */
    @Test
    fun skipsQuietly_whenSkipDateIsToday_stillMarksFiredAndReschedules() = runTest {
        seedBookGoalReminder(skipDate = GoalEngine.today().toString())

        val result = buildWorker("r1").doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        assertNotNull(db.reminderDao().getById("r1")!!.lastFiredAt)
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue(scheduled.isNotEmpty())
    }

    /** RP-021: everyNDays=1 (always aligned) must fire even with an empty mask. */
    @Test
    fun everyNDays_firesOnAlignedDay_evenWhenMaskExcludesIt() = runTest {
        seedBookGoalReminder(daysMask = 0, everyNDays = 1)

        val result = buildWorker("r1").doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertEquals(
            "an every-N-days row must notify regardless of the weekday mask",
            1,
            shadowOf(notificationManager).allNotifications.size,
        )
        assertNotNull(db.reminderDao().getById("r1")!!.lastFiredAt)
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue("the aligned chain must keep running", scheduled.isNotEmpty())
    }

    /** RP-021: an unaligned everyNDays must stay quiet even when the mask allows it. */
    @Test
    fun everyNDaysUnaligned_staysQuiet_evenWhenMaskAllowsIt() = runTest {
        // A prime far above any realistic epoch-day: today is never aligned for it.
        val everyHugePrime = 10_000_019
        seedBookGoalReminder(daysMask = GoalEngine.MASK_EVERY_DAY, everyNDays = everyHugePrime)

        val result = buildWorker("r1").doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(
            "an unaligned everyNDays day must not notify",
            shadowOf(notificationManager).allNotifications.isEmpty(),
        )
        // Quiet but alive: the slot is consumed and the chain rebooked.
        assertNotNull(db.reminderDao().getById("r1")!!.lastFiredAt)
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue(scheduled.isNotEmpty())
    }

    /**
     * RP-027: when posting is blocked (POST_NOTIFICATIONS denied), the slot
     * must NOT be marked fired — `lastFiredAt` may only claim a real post or
     * a deliberately quiet day. The chain still rebooks so granting the
     * permission later keeps reminders alive.
     */
    @Test
    fun permissionDenied_blockedPost_isNotMarkedFired_butChainRebooks() = runTest {
        shadowOf(context as Application).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        seedBookGoalReminder()

        val result = buildWorker("r1").doWork()

        assertTrue(result is ListenableWorker.Result.Success)
        assertTrue(shadowOf(notificationManager).allNotifications.isEmpty())
        assertNull(
            "a blocked post must not claim the slot fired (RP-027)",
            db.reminderDao().getById("r1")!!.lastFiredAt,
        )
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue("the chain must survive a blocked post", scheduled.isNotEmpty())
    }

    /**
     * RP-049: a redelivered or rescheduled worker run for a slot that already
     * posted must stay silent — max one notification per day — while the
     * chain still rebooks.
     */
    @Test
    fun secondRunToday_afterARealPost_staysSilent_andStillRebooks() = runTest {
        seedBookGoalReminder()

        assertTrue(buildWorker("r1").doWork() is ListenableWorker.Result.Success)
        assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        notificationManager.cancelAll()

        assertTrue(buildWorker("r1").doWork() is ListenableWorker.Result.Success)
        assertEquals(
            "max one notification per day",
            0,
            shadowOf(notificationManager).allNotifications.size,
        )
        assertNotNull(db.reminderDao().getById("r1")!!.lastFiredAt)
        val scheduled = androidx.work.WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName("r1"))
            .get()
        assertTrue("a suppressed duplicate must not kill the chain", scheduled.isNotEmpty())
    }

    /**
     * RP-049/F12.4: the user's Snooze is an explicit second notice of the
     * *same* slot, so it alone lifts the once-per-day guard.
     */
    @Test
    fun snoozedRunToday_postsTheSecondNotice_forTheSameSlot() = runTest {
        seedBookGoalReminder()

        assertTrue(buildWorker("r1").doWork() is ListenableWorker.Result.Success)
        assertEquals(1, shadowOf(notificationManager).allNotifications.size)
        notificationManager.cancelAll()

        assertTrue(buildWorker("r1", allowRefire = true).doWork() is ListenableWorker.Result.Success)
        assertEquals(
            "a snooze must reach the user",
            1,
            shadowOf(notificationManager).allNotifications.size,
        )
    }
}
