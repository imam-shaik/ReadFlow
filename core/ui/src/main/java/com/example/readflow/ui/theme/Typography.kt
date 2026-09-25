package com.example.readflow.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Type tokens (spec §7.1): UI face Inter, reading face Literata — both bundled
 * offline (D16). Sizes follow the 4-dp grid; line heights keep ≥ 1.25 ratio for
 * comfortable UI reading. Every Material 3 role is defined so no style silently
 * falls back to the framework default (Design §105 typographic hierarchy).
 */
object ReadFlowTypography {

    /** UI face for app chrome. */
    val ui: FontFamily = ReadFlowFonts.ui

    /** Reading face for book content (reader text, RSVP, note bodies). */
    val reading: FontFamily = ReadFlowFonts.reading

    /** Accessibility option wired via settings (F13). */
    val dyslexiaFriendly: FontFamily = ReadFlowFonts.dyslexiaFriendly

    private val displayLarge = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 57.sp, lineHeight = 64.sp,
    )
    private val displayMedium = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 45.sp, lineHeight = 52.sp,
    )
    private val displaySmall = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 36.sp, lineHeight = 44.sp,
    )
    private val headlineLarge = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 40.sp,
    )
    private val headlineMedium = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 28.sp, lineHeight = 36.sp,
    )
    private val headlineSmall = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp,
    )
    private val titleLarge = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.SemiBold, fontSize = 22.sp, lineHeight = 28.sp,
    )
    private val titleMedium = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 16.sp, lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    )
    private val titleSmall = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    )
    private val bodyLarge = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 24.sp,
        letterSpacing = 0.5.sp,
    )
    private val bodyMedium = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp,
        letterSpacing = 0.25.sp,
    )
    private val bodySmall = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Normal, fontSize = 12.sp, lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    )
    private val labelLarge = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    )
    private val labelMedium = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    )
    private val labelSmall = TextStyle(
        fontFamily = ui, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    )

    /** Complete M3 scale — the single Typography instance for the app theme. */
    val material: Typography = Typography(
        displayLarge = displayLarge,
        displayMedium = displayMedium,
        displaySmall = displaySmall,
        headlineLarge = headlineLarge,
        headlineMedium = headlineMedium,
        headlineSmall = headlineSmall,
        titleLarge = titleLarge,
        titleMedium = titleMedium,
        titleSmall = titleSmall,
        bodyLarge = bodyLarge,
        bodyMedium = bodyMedium,
        bodySmall = bodySmall,
        labelLarge = labelLarge,
        labelMedium = labelMedium,
        labelSmall = labelSmall,
    )
}
