package com.example.readflow.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Type tokens (spec §7.1): UI face Inter (system fallback until bundled in Phase 12),
 * reading face Literata (bundled later per D16). 4-dp-grid-aligned sizes.
 */
object ReadFlowTypography {
    val ui: FontFamily = FontFamily.SansSerif
    val reading: FontFamily = FontFamily.Serif

    val displayLarge = TextStyle(fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 40.sp, lineHeight = 48.sp)
    val titleLarge = TextStyle(fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp)
    val titleMedium = TextStyle(fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 17.sp, lineHeight = 24.sp)
    val bodyLarge = TextStyle(fontFamily = ui, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp)
    val bodyMedium = TextStyle(fontFamily = ui, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp)
    val labelLarge = TextStyle(fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp)
    val labelSmall = TextStyle(fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp)

    val material = Typography(
        displayLarge = displayLarge,
        titleLarge = titleLarge,
        titleMedium = titleMedium,
        bodyLarge = bodyLarge,
        bodyMedium = bodyMedium,
        labelLarge = labelLarge,
        labelSmall = labelSmall,
    )
}

/** Motion tokens (spec F8): durations read by every animation; reduced-motion degrades to fades. */
object Motion {
    const val FAST_MS = 120
    const val STANDARD_MS = 250
    const val EMPHASIZED_MS = 400
    const val SHEET_SPRING_DAMPING = 0.8f
    const val FEEDBACK_SPRING_DAMPING = 0.6f
    const val UNDO_SNACKBAR_MS = 10_000L
    const val POSITION_DEBOUNCE_MS = 1_000L
    const val IDLE_PAUSE_MS = 90_000L
    const val ANNOTATION_READ_MIN_MS = 3_000L
}
