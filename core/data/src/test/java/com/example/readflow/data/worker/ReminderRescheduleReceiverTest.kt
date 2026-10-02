package com.example.readflow.data.worker

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.WorkManagerTestInitHelper
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.data.repository.ReminderScheduler
import com.example.readflow.model.GoalEngine
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RP-007 (F12.5): the reschedule receiver must re-arm every *enabled* reminder
 * on BOOT_COMPLETED (and the other clock actions) and ignore everything else —
 * the chain that keeps reminders alive across reboots.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderRescheduleReceiverTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private val receiver = ReminderRescheduleReceiver()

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
        // The receiver's @Inject fields are assigned directly (same package);
        // Hilt is not the subject under test here. Hilt's generated onReceive
        // injects first and requires an @HiltAndroidApp application, so the
        // generated flag is pre-set to "already injected" — inject() then no-ops
        // and the real rearm logic runs against the fields assigned above.
        val injectedFlag = Class.forName(
            "com.example.readflow.data.worker.Hilt_ReminderRescheduleReceiver",
        ).getDeclaredField("injected")
        injectedFlag.isAccessible = true
        injectedFlag.setBoolean(receiver, true)
        receiver.reminderDao = db.reminderDao()
        receiver.scheduler = ReminderScheduler(context)
        // RP-026: exercise the real application scope (supervised + catch).
        receiver.appScope = com.example.readflow.data.di.AppModule.provideApplicationScope()
    }

    @After
    fun tearDown() {
        // Cancel delayed unique work before the WM database closes — otherwise
        // WorkManager's scheduler may touch the closed DB on a background thread
        // and leak an UncaughtExceptionsBeforeTest into the next test.
        WorkManager.getInstance(context).cancelAllWork().result.get(5, TimeUnit.SECONDS)
        db.close()
        WorkManagerTestInitHelper.closeWorkDatabase()
    }

    private suspend fun seedReminder(id: String, enabled: Boolean) {
        db.reminderDao().upsert(
            ReminderEntity(
                id = id,
                goalId = null,
                bookId = null,
                timeMinutesOfDay = 20 * 60,
                daysMask = GoalEngine.MASK_EVERY_DAY,
                everyNDays = null,
                enabled = enabled,
                preciseTime = false,
                snoozedUntil = null,
                skipDate = null,
                lastFiredAt = null,
            ),
        )
    }

    /** Polls the test WorkManager until [reminderId]'s unique work exists (or times out). */
    private fun awaitScheduled(reminderId: String, timeoutMs: Long = 5_000L): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val infos = WorkManager.getInstance(context)
                .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName(reminderId))
                .get(5, TimeUnit.SECONDS)
            if (infos.isNotEmpty()) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun scheduledIds(reminderId: String): Int =
        WorkManager.getInstance(context)
            .getWorkInfosForUniqueWork(ReminderScheduler.uniqueName(reminderId))
            .get(5, TimeUnit.SECONDS)
            .size

    /**
     * The receiver finishes its `goAsync()` coroutine on a real IO thread after
     * the last assertion — teardown closes DB/WorkManager underneath it, which
     * can leak an uncaught exception into the next test. Settle: let the IO
     * coroutine drain, then idle the main looper so no queued runnables outlive
     * the test (Robolectric raises UnExecutedRunnablesException otherwise).
     */
    private fun settleReceiverCoroutine() {
        Thread.sleep(300)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
    }

    @Test
    fun bootCompleted_rearmsEnabledReminder_andSkipsDisabled() = kotlinx.coroutines.runBlocking {
        seedReminder("r1", enabled = true)
        seedReminder("r2", enabled = false)

        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        assertTrue("enabled reminder must be re-enqueued", awaitScheduled("r1"))
        Thread.sleep(300)
        assertTrue("disabled reminder must stay unenqueued", scheduledIds("r2") == 0)
        settleReceiverCoroutine()
    }

    @Test
    fun unrelatedAction_doesNotRearmAnything() = kotlinx.coroutines.runBlocking {
        seedReminder("r1", enabled = true)

        receiver.onReceive(context, Intent("com.example.readflow.UNRELATED"))

        Thread.sleep(300)
        assertTrue("no work may be enqueued for foreign actions", scheduledIds("r1") == 0)
        settleReceiverCoroutine()
    }

    @Test
    fun timezoneChange_rearmsEnabledReminder() = kotlinx.coroutines.runBlocking {
        seedReminder("r1", enabled = true)

        receiver.onReceive(context, Intent(Intent.ACTION_TIMEZONE_CHANGED))

        assertTrue("timezone change must recompute the next slot", awaitScheduled("r1"))
        settleReceiverCoroutine()
    }

    /**
     * RP-026: a DAO failure inside the goAsync coroutine must reach the
     * injected scope's catch handler — it must never escape to the default
     * uncaught handler (process crash during a broadcast).
     */
    @Test
    fun throwingDao_isCaughtByInjectedScope_notEscaping() {
        val caught = mutableListOf<Throwable>()
        receiver.appScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
                kotlinx.coroutines.CoroutineExceptionHandler { _, t -> caught += t },
        )
        receiver.reminderDao = object : ReminderDao by db.reminderDao() {
            override suspend fun enabledOnce(): List<ReminderEntity> =
                throw IllegalStateException("dao down")
        }

        receiver.onReceive(context, Intent(Intent.ACTION_BOOT_COMPLETED))

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && caught.isEmpty()) Thread.sleep(50)
        assertTrue(
            "the DAO failure must reach the injected scope's catch handler",
            caught.isNotEmpty(),
        )
        settleReceiverCoroutine()
    }
}
