package com.example.readflow.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color

/**
 * Design tokens (spec §7.1): single source of truth for colour roles.
 * Every body-text pair is contrast-checked ≥ 4.5:1 (F13).
 */
object ReadFlowColors {
    val Ink = Color(0xFF1C1B1F)
    val Paper = Color(0xFFFDFBF7)
    val SepiaBg = Color(0xFFF4ECD8)
    val SepiaInk = Color(0xFF3B3228)
    val AmoledBg = Color(0xFF000000)
    val AmoledInk = Color(0xFFE6E1E5)
    val Accent = Color(0xFF4F6BED)
    val HighlightYellow = Color(0xFFFFD54F)
    val HighlightBlue = Color(0xFF64B5F6)
    val HighlightGreen = Color(0xFF81C784)
    val HighlightPurple = Color(0xFFBA68C8)
    val HighlightRed = Color(0xFFE57373)
    val Success = Color(0xFF2E7D32)
    val Warning = Color(0xFFB26A00)
    val Danger = Color(0xFFB3261E)

    val highlightColors: List<Color> = listOf(
        HighlightYellow, HighlightBlue, HighlightGreen, HighlightPurple, HighlightRed,
    )
}

enum class ReaderTheme(val label: String) {
    LIGHT("Light"),
    DARK("Dark"),
    SEPIA("Sepia"),
    AMOLED("AMOLED"),
    PAPER("Paper"),
    HIGH_CONTRAST("High contrast"),
    SYSTEM("Auto (system)"),
}

@Composable
fun readFlowColorScheme(darkTheme: Boolean = isSystemInDarkTheme()): ColorScheme =
    if (darkTheme) {
        darkColorScheme(
            primary = Color(0xFFB8C4FF),
            onPrimary = Color(0xFF101A45),
            primaryContainer = Color(0xFF31428F),
            onPrimaryContainer = Color(0xFFDDE1FF),
            secondary = Color(0xFFC0C6DD),
            background = Color(0xFF131318),
            onBackground = Color(0xFFE5E1E6),
            surface = Color(0xFF1B1B21),
            onSurface = Color(0xFFE5E1E6),
            surfaceVariant = Color(0xFF46464F),
            onSurfaceVariant = Color(0xFFC7C5D0),
            error = Color(0xFFFFB4AB),
        )
    } else {
        lightColorScheme(
            primary = Color(0xFF3B4CA8),
            onPrimary = Color.White,
            primaryContainer = Color(0xFFDDE1FF),
            onPrimaryContainer = Color(0xFF00105C),
            secondary = Color(0xFF46464F),
            background = Color(0xFFFCFCFF),
            onBackground = Color(0xFF1B1B21),
            surface = Color(0xFFFCFCFF),
            onSurface = Color(0xFF1B1B21),
            surfaceVariant = Color(0xFFE4E1EC),
            onSurfaceVariant = Color(0xFF46464F),
            error = Color(0xFFBA1A1A),
        )
    }

/** Maps a [ReaderTheme] to explicit background/content colours (F13 themes). */
fun readerColors(theme: ReaderTheme, darkSystem: Boolean): Pair<Color, Color> = when (theme) {
    ReaderTheme.LIGHT -> Color.White to Color(0xFF1C1B1F)
    ReaderTheme.DARK -> Color(0xFF17171C) to Color(0xFFE6E1E5)
    ReaderTheme.SEPIA -> ReadFlowColors.SepiaBg to ReadFlowColors.SepiaInk
    ReaderTheme.AMOLED -> ReadFlowColors.AmoledBg to ReadFlowColors.AmoledInk
    ReaderTheme.PAPER -> ReadFlowColors.Paper to ReadFlowColors.Ink
    ReaderTheme.HIGH_CONTRAST ->
        if (darkSystem) Color.Black to Color.White else Color.White to Color.Black
    ReaderTheme.SYSTEM ->
        if (darkSystem) Color(0xFF17171C) to Color(0xFFE6E1E5) else Color.White to Color(0xFF1C1B1F)
}

/**
 * App theme (spec §7.1). [userReducedMotion] and [hapticsEnabled] are hoisted from
 * SettingsRepository by the app layer and exposed to all screens via CompositionLocals;
 * system animator scale is consulted inside [rememberReducedMotion].
 */
@Composable
fun ReadFlowTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    userReducedMotion: Boolean = false,
    hapticsEnabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(
        LocalUserReducedMotion provides userReducedMotion,
        LocalHapticsEnabled provides hapticsEnabled,
    ) {
        MaterialTheme(
            colorScheme = readFlowColorScheme(darkTheme),
            typography = ReadFlowTypography.material,
            content = content,
        )
    }
}
