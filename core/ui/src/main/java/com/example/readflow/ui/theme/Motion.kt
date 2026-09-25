package com.example.readflow.ui.theme

import android.provider.Settings as SystemSettings
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback

/**
 * Motion tokens (spec F8, §7.1). Central [Motion] object; every animation reads
 * durations/easings/springs from here — never inline magic durations (rule 13).
 * The constant block previously in Typography.kt is preserved verbatim (rule 12).
 */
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

    /** Page-turn frame-budget threshold (spec F8 / §7.4 benchmark gate). */
    const val PAGE_TURN_BUDGET_MS = 32L

    /** Streak "reading day" minimum pages (spec F10) — consumed by StatsEngine. */
    const val READING_DAY_MIN_PAGES = 5
}

/** M3 easing curves (spec F8). */
object MotionEasing {
    val standard: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val emphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val linear: Easing = LinearEasing
}

/** Spring presets (spec F8: 0.8/Medium for sheets, 0.6/MediumLow for feedback). */
object MotionSprings {
    val sheet = spring<Float>(
        dampingRatio = Motion.SHEET_SPRING_DAMPING,
        stiffness = Spring.StiffnessMedium,
    )

    val feedback = spring<Float>(
        dampingRatio = Motion.FEEDBACK_SPRING_DAMPING,
        stiffness = Spring.StiffnessMediumLow,
    )
}

/**
 * User's reduced-motion setting, hoisted by the app layer (SettingsRepository →
 * CompositionLocal in ReadFlowTheme). System animator scale is read separately.
 */
val LocalUserReducedMotion = compositionLocalOf { false }

/**
 * True when non-essential motion must be suppressed (spec F8): user setting OR
 * system `ANIMATOR_DURATION_SCALE == 0`. Animations degrade to fades/none.
 */
@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    val userSetting = LocalUserReducedMotion.current
    val systemScale = runCatching {
        SystemSettings.Global.getFloat(
            context.contentResolver,
            SystemSettings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        )
    }.getOrDefault(1f)
    return userSetting || systemScale == 0f
}

/**
 * Haptic patterns (spec §7.1, Design §87): CONFIRM / REJECT / TICK, only where
 * useful; the user can disable them via settings (LocalHapticsEnabled).
 */
object HapticStyle {
    val CONFIRM: HapticFeedbackType = HapticFeedbackType.LongPress
    val REJECT: HapticFeedbackType = HapticFeedbackType.LongPress
    val TICK: HapticFeedbackType = HapticFeedbackType.TextHandleMove
}

/** Hoisted haptics preference; provided by the app layer from SettingsRepository. */
val LocalHapticsEnabled = compositionLocalOf { true }

/** Returns a fire-function that respects the user's haptics setting. */
@Composable
fun rememberHaptics(): (HapticFeedbackType) -> Unit {
    val enabled = LocalHapticsEnabled.current
    val feedback = LocalHapticFeedback.current
    return { type -> if (enabled) feedback.performHapticFeedback(type) }
}
