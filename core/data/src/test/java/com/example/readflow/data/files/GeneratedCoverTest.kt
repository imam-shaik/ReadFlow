package com.example.readflow.data.files

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/**
 * RP-162: palette selection indexed the array with
 * `title.hashCode().absoluteValue % PALETTES.size` — but
 * `Int.MIN_VALUE.absoluteValue` is still `Int.MIN_VALUE`, so a title hashing
 * to it produced a negative index and the cover render crashed. Selection is
 * `floorMod` now, and the pairs themselves must keep §7.5's ≥ 4.5:1 contrast.
 */
class GeneratedCoverTest {

    @Test
    fun paletteIndexStaysInsideThePalette_forIntMinValueAndNeighbours() {
        val hashes = listOf(
            Int.MIN_VALUE,
            Int.MIN_VALUE + 1,
            -1,
            0,
            1,
            Int.MAX_VALUE,
        )
        hashes.forEach { hash ->
            val index = GeneratedCover.paletteIndex(hash)
            assertTrue(
                "index for hash $hash was $index, outside 0 until ${GeneratedCover.palettes().size}",
                index in 0 until GeneratedCover.palettes().size,
            )
        }
    }

    @Test
    fun everyPalettePairMeetsTheFourPointFiveToOneBodyTextRule() {
        GeneratedCover.palettes().forEachIndexed { index, (background, text) ->
            val ratio = contrastRatio(background, text)
            assertTrue(
                "palette $index contrast is $ratio, below the 4.5:1 rule (§7.5)",
                ratio >= MIN_CONTRAST,
            )
        }
    }

    // ---- WCAG 2.1 relative luminance / contrast ratio -----------------------

    private fun contrastRatio(first: Int, second: Int): Float {
        val a = relativeLuminance(first)
        val b = relativeLuminance(second)
        val lighter = maxOf(a, b)
        val darker = minOf(a, b)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    private fun relativeLuminance(color: Int): Float {
        val red = channel(color shr 16 and 0xFF)
        val green = channel(color shr 8 and 0xFF)
        val blue = channel(color and 0xFF)
        return 0.2126f * red + 0.7152f * green + 0.0722f * blue
    }

    private fun channel(value: Int): Float {
        val c = value / 255f
        return if (c <= 0.03928f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }

    private companion object {
        const val MIN_CONTRAST = 4.5f
    }
}
