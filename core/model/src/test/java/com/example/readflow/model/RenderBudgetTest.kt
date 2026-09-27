package com.example.readflow.model

import kotlin.math.sqrt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Render-budget acceptance: no page bitmap may escape the pixel ceiling. */
class RenderBudgetTest {

    @Test
    fun `small renders keep the requested scale`() {
        assertEquals(
            2f,
            RenderBudget.clampScale(sourceWidth = 100, sourceHeight = 100, requestedScale = 2f),
            EPSILON,
        )
    }

    @Test
    fun `density scaled letter page is clamped into the budget`() {
        // 612 × 792 pt at density ×2 ≈ 5.5 → 14.6 MP before the clamp (≈ 58 MB).
        val scale = RenderBudget.clampScale(
            sourceWidth = 612,
            sourceHeight = 792,
            requestedScale = 5.5f,
        )
        val pixels = (612 * scale * 792 * scale).toDouble()
        assertTrue(scale < 5.5f)
        assertTrue(pixels <= RenderBudget.MAX_PAGE_PIXELS * 1.001)
        // Still comfortably above screen density: text stays crisp.
        assertTrue(scale >= 2f)
    }

    @Test
    fun `the clamp never upscales beyond what was requested`() {
        val scale = RenderBudget.clampScale(
            sourceWidth = 4_000,
            sourceHeight = 4_000,
            requestedScale = 1f,
            maxPixels = 1_000_000,
        )
        assertTrue(scale <= 1f)
        assertTrue(4_000 * scale * 4_000 * scale <= 1_000_000f)
    }

    @Test
    fun `clamped result fits the ceiling exactly when the budget binds`() {
        val width = 500
        val height = 500
        val scale = RenderBudget.clampScale(width, height, requestedScale = 10f, maxPixels = 100_000)
        assertEquals(sqrt(100_000.0 / (500.0 * 500.0)).toFloat(), scale, EPSILON)
    }

    @Test
    fun `degenerate dimensions never divide by zero`() {
        val scale = RenderBudget.clampScale(sourceWidth = 0, sourceHeight = -5, requestedScale = 1f)
        assertTrue(scale > 0f)
        assertTrue(scale <= 1f)
    }

    @Test
    fun `absurdly small budgets stop at the scale floor`() {
        val scale = RenderBudget.clampScale(
            sourceWidth = 2_000,
            sourceHeight = 2_000,
            requestedScale = 4f,
            maxPixels = 1,
        )
        assertEquals(RenderBudget.MIN_SCALE, scale, EPSILON)
    }

    @Test
    fun `requested scale below the floor is lifted to it`() {
        val scale = RenderBudget.clampScale(
            sourceWidth = 100,
            sourceHeight = 100,
            requestedScale = 0f,
        )
        assertEquals(RenderBudget.MIN_SCALE, scale, EPSILON)
    }

    private companion object {
        const val EPSILON = 0.0001f
    }
}
