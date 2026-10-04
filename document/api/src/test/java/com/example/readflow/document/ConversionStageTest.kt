package com.example.readflow.document

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-086: the conversion progress contract the DOCX engine emits against.
 *
 * These are the invariants a progress bar relies on; if any of them break the
 * bar visibly jumps backwards or renders out of range.
 */
class ConversionStageTest {

    @Test
    fun `every stage reports an overall fraction inside the bar range`() {
        ConversionStage.entries.forEach { stage ->
            assertTrue(
                "${stage.name} fraction ${stage.fraction} is outside 0f..1f",
                stage.fraction in 0f..1f,
            )
        }
    }

    @Test
    fun `stages never move the bar backwards`() {
        ConversionStage.entries.zipWithNext().forEach { (earlier, later) ->
            assertTrue(
                "${later.name} (${later.fraction}) regresses from ${earlier.name} (${earlier.fraction})",
                later.fraction > earlier.fraction,
            )
        }
    }

    @Test
    fun `the pass starts at zero and finishes at one`() {
        assertEquals(0f, ConversionStage.OPENING.fraction, 0f)
        assertEquals(1f, ConversionStage.DONE.fraction, 0f)
    }

    @Test
    fun `the enum declares the five stages a conversion actually passes through`() {
        assertEquals(
            listOf(
                ConversionStage.OPENING,
                ConversionStage.READING,
                ConversionStage.CONVERTING,
                ConversionStage.WRITING,
                ConversionStage.DONE,
            ),
            ConversionStage.entries.toList(),
        )
    }
}
