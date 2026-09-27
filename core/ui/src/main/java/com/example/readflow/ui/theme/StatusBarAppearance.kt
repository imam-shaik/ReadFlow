package com.example.readflow.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

/**
 * Edge-to-edge chrome: the screen's top bar paints behind the status bar, so the
 * system icons must contrast with *that* colour rather than with the system UI
 * mode picked by `enableEdgeToEdge` at startup — a light reading theme on a dark
 * system would otherwise put white icons on a white bar. Leaving the screen
 * restores the previous appearance, so one screen's theme never leaks into the
 * next.
 */
@Composable
fun StatusBarAppearance(containerColor: Color) {
    val view = LocalView.current
    DisposableEffect(containerColor) {
        val controller = view.context.findActivity()
            ?.window
            ?.let { WindowCompat.getInsetsController(it, view) }
        val wasStatusLight = controller?.isAppearanceLightStatusBars
        val wasNavLight = controller?.isAppearanceLightNavigationBars
        if (controller != null) {
            val darkIcons = containerColor.luminance() >= LIGHT_CONTAINER_LUMINANCE
            controller.isAppearanceLightStatusBars = darkIcons
            controller.isAppearanceLightNavigationBars = darkIcons
        }
        onDispose {
            if (controller != null && wasStatusLight != null && wasNavLight != null) {
                controller.isAppearanceLightStatusBars = wasStatusLight
                controller.isAppearanceLightNavigationBars = wasNavLight
            }
        }
    }
}

/** Luminance at/above which a container counts as light (system icons go dark). */
private const val LIGHT_CONTAINER_LUMINANCE = 0.5f

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
