package com.example.readflow.feature.speedread

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * RP-131 — the speed screen rendered itself from five booleans plus a nullable
 * message, and its top-level `when` guessed their precedence by ordering. The
 * combinations that ordering silently discarded (`loading` together with a
 * `message`, a `message` once words are on screen) are exactly the ones a
 * failing open produces, so they are pinned here as behaviour rather than left
 * to whoever writes the next branch.
 *
 * Precedence, in the order the screen used: `loading` first, then
 * `message != null && words.isEmpty()`, otherwise ready. [SpeedUiState.phase]
 * is the single place that order now lives.
 */
class SpeedPhaseTest {

    @Test
    fun aFreshWindow_isLoading() {
        assertEquals(SpeedPhase.Loading, SpeedUiState().phase)
    }

    @Test
    fun loadingWinsOverAConcurrentMessage() {
        // loadText() sets both edges before it clears loading: a message that
        // arrived while the spinner is still up must not replace the spinner
        // with an error the reader cannot act on.
        val state = SpeedUiState(loading = true, message = "could not open", words = emptyList())
        assertEquals(SpeedPhase.Loading, state.phase)
    }

    @Test
    fun aMessageWithNothingToPlay_isUnavailableAndCarriesTheText() {
        val state = SpeedUiState(loading = false, message = "no text to read", words = emptyList())
        val phase = state.phase
        assertEquals(SpeedPhase.Unavailable("no text to read"), phase)
        assertEquals("no text to read", (phase as SpeedPhase.Unavailable).message)
    }

    @Test
    fun aMessageOnceWordsAreOnScreen_isReady() {
        // The window loaded, so a stale message must not hide the text.
        val state = SpeedUiState(
            loading = false,
            message = "stale failure",
            words = listOf("One", "two"),
        )
        assertEquals(SpeedPhase.Ready, state.phase)
    }

    @Test
    fun wordsWithoutAMessage_areReady() {
        val state = SpeedUiState(loading = false, words = listOf("One", "two"))
        assertEquals(SpeedPhase.Ready, state.phase)
    }

    @Test
    fun playbackChrome_neverChangesThePhase() {
        // done / warmup / countdown / playing decorate the ready screen; they
        // are overlays on it, not alternative screens.
        val words = listOf("One", "two")
        val ready = listOf(
            SpeedUiState(loading = false, words = words),
            SpeedUiState(loading = false, words = words, playing = true, warmup = true),
            SpeedUiState(loading = false, words = words, countdown = 3),
            SpeedUiState(loading = false, words = words, done = true, index = 1),
            SpeedUiState(loading = false, words = words, playing = true, revealedContext = "ctx"),
        )
        ready.forEach { state -> assertEquals(SpeedPhase.Ready, state.phase) }
    }

    @Test
    fun anEmptyWindowWithNoMessage_isReadyNotAnError() {
        // Loading has finished and the engine returned nothing yet: the screen
        // keeps its chrome instead of collapsing into an empty-state card.
        val state = SpeedUiState(loading = false, words = emptyList(), message = null)
        assertEquals(SpeedPhase.Ready, state.phase)
    }
}
