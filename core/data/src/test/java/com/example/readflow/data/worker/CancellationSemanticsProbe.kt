package com.example.readflow.data.worker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertNull
import org.junit.Test

/** RP-019 probe: does runCatching inside withContext ever leak a failure(CE)? */
class CancellationSemanticsProbe {

    @Test
    fun cancellationInsideRunCatching_neverReturnsAResult() = runBlocking {
        var captured: Result<Int>? = null
        val job = launch(Dispatchers.Default) {
            val r = withContext(Dispatchers.IO) {
                runCatching {
                    delay(Long.MAX_VALUE) // cancel lands here: CE thrown, runCatching catches it
                    1
                }
            }
            captured = r // only reachable if withContext returned normally despite cancellation
        }
        delay(200)
        job.cancel()
        job.join()
        if (captured != null && captured!!.exceptionOrNull() is CancellationException) {
            // Defect reproduced: the CE escaped as data instead of control flow.
            assertNull("CE must not be returned as Result.failure", captured)
        }
        // Normal path: captured stays null (withContext rethrew) — nothing to assert.
    }
}
