package com.example.readflow.ui.theme

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import com.example.readflow.ui.R

/**
 * Bundled font families (spec D16, §7.1). All fonts are OFL-licensed and shipped
 * offline in `core/ui/src/main/res/font/`; licences recorded in `docs/licenses/`.
 *
 * Variable fonts are declared per weight via [FontVariation.Settings] so each style
 * renders its true weight axis instead of the default instance. Resource names are
 * snake_case (Android resource rule); weights are the named constants of the type
 * scale below (AGENTS rule 13 — no bare numbers outside these declarations).
 */
object ReadFlowFonts {

    /** UI face (spec §7.1): Inter variable — 400/500/600/700. */
    val ui: FontFamily = FontFamily(
        Font(R.font.inter_variable, FontWeight.Normal, variationSettings = wght(W_400)),
        Font(R.font.inter_variable, FontWeight.Medium, variationSettings = wght(W_500)),
        Font(R.font.inter_variable, FontWeight.SemiBold, variationSettings = wght(W_600)),
        Font(R.font.inter_variable, FontWeight.Bold, variationSettings = wght(W_700)),
    )

    /** Reading face (spec D16): Literata variable — 400/500/600/700 + true italics. */
    val reading: FontFamily = FontFamily(
        Font(R.font.literata_variable, FontWeight.Normal, variationSettings = wght(W_400)),
        Font(R.font.literata_variable, FontWeight.Medium, variationSettings = wght(W_500)),
        Font(R.font.literata_variable, FontWeight.SemiBold, variationSettings = wght(W_600)),
        Font(R.font.literata_variable, FontWeight.Bold, variationSettings = wght(W_700)),
        Font(
            R.font.literata_variable_italic,
            FontWeight.Normal,
            style = FontStyle.Italic,
            variationSettings = wght(W_400),
        ),
        Font(
            R.font.literata_variable_italic,
            FontWeight.Bold,
            style = FontStyle.Italic,
            variationSettings = wght(W_700),
        ),
    )

    /** Accessibility option (spec F13, §7.5): Atkinson Hyperlegible static family. */
    val dyslexiaFriendly: FontFamily = FontFamily(
        Font(R.font.atkinson_hyperlegible_regular, FontWeight.Normal),
        Font(R.font.atkinson_hyperlegible_bold, FontWeight.Bold),
        Font(R.font.atkinson_hyperlegible_italic, FontWeight.Normal, style = FontStyle.Italic),
        Font(R.font.atkinson_hyperlegible_bold_italic, FontWeight.Bold, style = FontStyle.Italic),
    )

    /** Variable-font weight-axis helper (composes the per-weight instance). */
    private fun wght(weight: Int) = FontVariation.Settings(FontVariation.weight(weight))

    // Named weight-axis values for the variable fonts (rule 13: documented constants).
    private const val W_400 = 400
    private const val W_500 = 500
    private const val W_600 = 600
    private const val W_700 = 700
}
