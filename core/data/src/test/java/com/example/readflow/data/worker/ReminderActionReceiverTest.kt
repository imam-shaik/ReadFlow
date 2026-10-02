package com.example.readflow.data.worker

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.readflow.data.local.ReadFlowDatabase
import com.example.readflow.data.local.ReminderDao
import com.example.readflow.data.local.ReminderEntity
import com.example.readflow.data.repository.ReminderScheduler
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * RP-026: notification-action failures (snooze/skip) inside the goAsync
 * coroutine must be caught by the injected scope's handler, not crash the
 * process while handling a user tap.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderActionReceiverTest {

    private lateinit var context: Context
    private lateinit var db: ReadFlowDatabase
    private val receiver = ReminderActionReceiver()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, ReadFlowDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        // Same direct-field injection pattern as ReminderRescheduleReceiverTest:
        // Hilt's generated onReceive injects first, so pre-set "already injected".
        val injectedFlag = Class.forName(
            "com.example.readflow.data.worker.Hilt_ReminderActionReceiver",
        ).getDeclaredField("injected")
        injectedFlag.isAccessible = true
        injectedFlag.setBoolean(receiver, true)
        receiver.reminderDao = db.reminderDao()
        receiver.scheduler = ReminderScheduler(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    /** RP-026: DAO failure on the Skip-today path is caught, not escaped. */
    @Test
    fun skipAction_throwingDao_isCaughtByInjectedScope_notEscaping() {
        val caught = mutableListOf<Throwable>()
        receiver.appScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO +
                kotlinx.coroutines.CoroutineExceptionHandler { _, t -> caught += t },
        )
        receiver.reminderDao = object : ReminderDao by db.reminderDao() {
            override suspend fun getById(id: String): ReminderEntity? =
                throw IllegalStateException("dao down")
        }

        val intent = Intent(ReminderActionReceiver.ACTION_SKIP)
            .putExtra(ReminderActionReceiver.EXTRA_REMINDER_ID, "r1")
        receiver.onReceive(context, intent)

        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline && caught.isEmpty()) Thread.sleep(50)
        assertTrue(
            "the DAO failure must reach the injected scope's catch handler",
            caught.isNotEmpty(),
        )
        // Let the goAsync coroutine drain so it cannot outlive the test.
        Thread.sleep(300)
        shadowOf(android.os.Looper.getMainLooper()).idle()
    }
}
