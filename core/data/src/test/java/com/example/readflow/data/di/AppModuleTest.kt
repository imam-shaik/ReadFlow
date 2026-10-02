package com.example.readflow.data.di

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog

/**
 * RP-026: the application-wide scope must be supervised AND catch failures —
 * a throw inside `appScope.launch { … }` (session flush, sweeper) must be
 * logged, never propagated to the default uncaught handler (process crash),
 * and must not cancel sibling background work.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppModuleTest {

    @Test
    fun applicationScope_isSupervised_andCatchesBackgroundFailures() {
        val scope = AppModule.provideApplicationScope()

        assertNotNull("scope must exist", scope.coroutineContext[Job])
        assertNotNull(
            "catch handler required — background failure must not kill the process (RP-026)",
            scope.coroutineContext[CoroutineExceptionHandler],
        )

        var survivorRan = false
        scope.launch { throw IllegalStateException(BOOM) }
        scope.launch { survivorRan = true }

        val logged = pollUntil(timeoutMs = 5_000) {
            ShadowLog.getLogs().any { it.throwable?.message == BOOM }
        }
        assertTrue(
            "the failure must be absorbed by the handler and logged, not thrown",
            logged,
        )
        val survivorDone = pollUntil(timeoutMs = 5_000) { survivorRan }
        assertTrue(
            "a failing child must not cancel siblings (supervisor semantics)",
            survivorDone,
        )
        assertTrue("scope must survive a failing child", scope.isActive)
    }

    private fun pollUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }

    private companion object {
        const val BOOM = "rp-026-boom"
    }
}
