package com.example.readflow.model.annotation

/**
 * Stylus/palm arbitration for pointer input.
 *
 * F14.2/F14.6: When a stylus is active in a gesture, additional large
 * touch pointers (palm) are ignored. The logic is pure and testable.
 *
 * Pure Kotlin — no Android deps; test-first.
 */
object StylusPalm {

    /**
     * Pointer types for pure model (mirrors Android's PointerType).
     */
    enum class PointerType {
        UNKNOWN,
        TOUCH,
        STYLUS,
        MOUSE,
        ERASER,
    }

    /**
     * Configuration for palm rejection heuristics.
     */
    data class Config(
        /** Minimum touch area (in device-independent pixels squared) to consider a touch as palm. */
        val palmTouchAreaThreshold: Float = DEFAULT_PALM_AREA_THRESHOLD,
        /** Maximum number of simultaneous stylus pointers expected (usually 1). */
        val maxStylusPointers: Int = 1,
        /** Whether palm rejection is enabled. */
        val enabled: Boolean = true,
    ) {
        companion object {
            /** Default threshold: ~15mm diameter circle ≈ 176 dp² on mdpi. */
            const val DEFAULT_PALM_AREA_THRESHOLD: Float = 176f
        }
    }

    /**
     * State maintained during a gesture for palm rejection.
     */
    data class GestureState(
        /** The pointer ID of the active stylus (if any). */
        val activeStylusId: Int? = null,
        /** IDs of pointers identified as palm in this gesture. */
        val palmIds: Set<Int> = emptySet(),
        /** Whether the gesture started with a stylus. */
        val startedWithStylus: Boolean = false,
    ) {
        /** True when this gesture has an active stylus. */
        val hasStylus: Boolean = activeStylusId != null

        /** Adds a new palm pointer ID. */
        fun withPalmId(id: Int): GestureState =
            copy(palmIds = palmIds + id)

        /** Removes a pointer ID (when pointer goes up). */
        fun withoutPointer(id: Int): GestureState =
            copy(
                activeStylusId = if (activeStylusId == id) null else activeStylusId,
                palmIds = palmIds - id,
            )

        /** Sets the active stylus ID (called on first stylus down). */
        fun withStylus(id: Int): GestureState =
            copy(activeStylusId = id, startedWithStylus = true)
    }

    /**
     * Processes a pointer down event for palm rejection.
     * Returns the updated gesture state and whether this pointer should be processed.
     */
    fun onPointerDown(
        state: GestureState,
        pointerId: Int,
        pointerType: PointerType,
        touchArea: Float = 0f,
        config: Config = Config(),
    ): Pair<GestureState, Boolean> {
        if (!config.enabled) return state to true

        return when (pointerType) {
            PointerType.STYLUS -> {
                // First stylus becomes the active one; additional styluses are processed
                // but only up to maxStylusPointers.
                val stylusCount = if (state.activeStylusId != null) 1 else 0
                if (state.activeStylusId == null) {
                    state.withStylus(pointerId) to true
                } else if (stylusCount < config.maxStylusPointers) {
                    state to true
                } else {
                    state to false // too many styluses
                }
            }
            PointerType.TOUCH -> {
                // Large touch area = likely palm; reject if we have an active stylus
                if (state.hasStylus && touchArea >= config.palmTouchAreaThreshold) {
                    state.withPalmId(pointerId) to false
                } else {
                    state to true
                }
            }
            PointerType.MOUSE,
            PointerType.ERASER,
            PointerType.UNKNOWN -> state to true
        }
    }

    /**
     * Processes a pointer move event.
     * Returns whether this pointer's movement should be processed.
     */
    fun onPointerMove(
        state: GestureState,
        pointerId: Int,
    ): Boolean {
        // Palm pointers never process movement
        return pointerId !in state.palmIds
    }

    /**
     * Processes a pointer up event.
     * Returns the updated gesture state.
     */
    fun onPointerUp(
        state: GestureState,
        pointerId: Int,
    ): GestureState {
        return state.withoutPointer(pointerId)
    }

    /**
     * Computes the touch area from a pointer's touch major/minor axes.
     * Area = π * (major/2) * (minor/2) ≈ 0.785 * major * minor.
     */
    fun touchArea(major: Float, minor: Float): Float =
        0.78539816339f * major * minor

    /**
     * Computes the touch area from a single "size" value (circular approximation).
     */
    fun touchArea(size: Float): Float =
        0.78539816339f * size * size
}