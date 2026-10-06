package com.example.readflow.feature.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * RP-135 (F7): what the reader asks of the window's system bars.
 *
 * Seamed so the immersive lifecycle is unit-testable without a real window;
 * the production implementation below talks to [WindowInsetsControllerCompat].
 */
internal interface SystemBarsController {

    /**
     * Reading mode (chrome overlay away): hide the system bars with
     * [WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE], so
     * an edge swipe reveals them transiently over the page (F7 "system bars
     * hidden, transient on swipe") and they hide again on their own.
     */
    fun hideForReading()

    /** Chrome visible or leaving the reader: bars back, fully interactive. */
    fun show()
}

/**
 * RP-135 (F7): drives the system bars from the reader's chrome state.
 *
 * - chrome visible (also the entry state) -> bars shown normally;
 * - chrome away -> immersive: bars hidden, transient on edge swipe;
 * - leaving the reader (effect disposed) -> bars shown again, so the rest of
 *   the app never inherits a hidden-bar window.
 */
@Composable
internal fun ReaderSystemBars(
    chromeVisible: Boolean,
    controller: SystemBarsController = rememberWindowSystemBarsController(),
) {
    // Leaving the reader: restore the bars, keyed only on the controller so a
    // chrome toggle does not dispose/re-run this (that would flash show+hide).
    DisposableEffect(controller) {
        onDispose { controller.show() }
    }
    // Chrome toggles: exactly one apply per change, no restore in between.
    DisposableEffect(controller, chromeVisible) {
        if (chromeVisible) {
            controller.show()
        } else {
            controller.hideForReading()
        }
        // Unmount restore is owned by the controller-keyed effect above.
        onDispose { }
    }
}

/** Production [SystemBarsController] bound to the host activity's window. */
private class WindowSystemBarsController(view: View) : SystemBarsController {

    private val controller: WindowInsetsControllerCompat? =
        view.context.findActivity()?.let { WindowCompat.getInsetsController(it.window, view) }

    override fun hideForReading() {
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller?.hide(WindowInsetsCompat.Type.systemBars())
    }

    override fun show() {
        controller?.show(WindowInsetsCompat.Type.systemBars())
    }
}

@Composable
internal fun rememberWindowSystemBarsController(): SystemBarsController {
    val view = LocalView.current
    return remember(view) { WindowSystemBarsController(view) }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
