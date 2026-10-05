package com.example.readflow.feature.annotations

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import com.example.readflow.ui.theme.Motion
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-147: the delete-undo snackbar must hold the spec's 10-second undo window
 * (F9.6 / §7.1 UndoSnackbar = `Motion.UNDO_SNACKBAR_MS`), not whatever
 * Material 3's default duration gives — the screen previously requested no
 * duration at all.
 */
class AnnotationsUndoSnackbarTest {

    @Test
    fun theUndoSnackbarRequestsTheTenSecondLongDuration() = runTest {
        val host = SnackbarHostState()
        var undone = false
        var expired = false
        val job = launch {
            runUndoSnackbar(
                host = host,
                message = "Annotation deleted",
                actionLabel = "Undo",
                onUndo = { undone = true },
                onExpire = { expired = true },
            )
        }
        runCurrent()

        val data = host.currentSnackbarData
        assertNotNull("the undo snackbar must be showing", data)
        assertEquals(
            "Long is the 10 s window (Motion.UNDO_SNACKBAR_MS = " +
                "${Motion.UNDO_SNACKBAR_MS} ms)",
            SnackbarDuration.Long,
            data!!.visuals.duration,
        )
        assertFalse(expired)

        // Tapping Undo runs the undo path, not the expiry path.
        data.performAction()
        runCurrent()
        assertTrue(undone)
        assertFalse(expired)
        job.join()
    }

    @Test
    fun dismissingWithoutTappingUndoExpiresThePendingUndo() = runTest {
        val host = SnackbarHostState()
        var undone = false
        var expired = false
        val job = launch {
            runUndoSnackbar(
                host = host,
                message = "Annotation deleted",
                actionLabel = "Undo",
                onUndo = { undone = true },
                onExpire = { expired = true },
            )
        }
        runCurrent()

        requireNotNull(host.currentSnackbarData).dismiss()
        runCurrent()
        assertTrue(expired)
        assertFalse(undone)
        job.join()
    }

    /**
     * Documents the bug being fixed: `showSnackbar` without a duration takes
     * Material 3's `Indefinite`, which never expires on its own — so the undo
     * affordance had no spec window at all (the plan row measured it as 4 s;
     * this BOM's default is Indefinite). Either way it is not the 10 s
     * `Long` the spec asks for, and only `Long` self-dismisses at that window.
     */
    @Test
    fun theUntunedMaterialDefaultIsNotTheSpecWindow() = runTest {
        val host = SnackbarHostState()
        val job = launch { host.showSnackbar(message = "x", actionLabel = "y") }
        runCurrent()
        assertEquals(
            SnackbarDuration.Indefinite,
            host.currentSnackbarData?.visuals?.duration,
        )
        host.currentSnackbarData?.dismiss()
        job.join()
    }
}
