package com.example.readflow.document.reflow

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.example.readflow.document.ReaderFragmentHost
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import org.readium.r2.shared.publication.Locator

/**
 * Compose-facing host for the engine-owned reader fragment (spec F4, N6).
 *
 * `feature/reader` renders a plain Compose container and delegates everything
 * toolkit-specific (Readium navigator fragment, fragment factory, process-death
 * restoration) to the engine through this host. No Readium type crosses the
 * module boundary.
 *
 * Bound to a live [EpubSession] (one host per open session) rather than
 * Hilt-injected — the engine cannot be a singleton while books open and close.
 */
internal class ReflowReaderFragmentHost(
    private val context: Context,
    private val session: EpubSession,
) : ReaderFragmentHost {

    private var installed = false

    override val isInstalled: Boolean get() = installed

    private val _externalLinkRequests = MutableSharedFlow<String>(extraBufferCapacity = EXTERNAL_LINK_BUFFER_SIZE)
    override val externalLinkRequests: Flow<String> = _externalLinkRequests

    private val _centreTapRequests = MutableSharedFlow<Unit>(extraBufferCapacity = CENTRE_TAP_BUFFER_SIZE)
    override val centreTapRequests: Flow<Unit> = _centreTapRequests

    /** Called by the navigator listener when the user activates an external link (N1). */
    fun emitExternalLink(url: String) {
        _externalLinkRequests.tryEmit(url)
    }

    companion object {
        /** Small buffer: links arrive one at a time; drops only on pathological spam. */
        const val EXTERNAL_LINK_BUFFER_SIZE = 4

        /** Centre taps arrive at most a few per second; drops are harmless. */
        const val CENTRE_TAP_BUFFER_SIZE = 4
    }

    /**
     * Install the engine's reader fragment under [containerId]. [animatedPageTurns]
     * carries the reduced-motion decision (F8) without the engine reading settings.
     * After process death no live session exists — the caller closes the screen
     * gracefully instead of binding a dead session (documented dummy-factory path).
     */
    override fun install(
        activity: FragmentActivity,
        containerId: Int,
        savedInstanceState: Bundle?,
        animatedPageTurns: Boolean,
    ) {
        val wrapper = ReflowReaderFragment().apply {
            arguments = Bundle().apply {
                putInt(ReflowReaderFragment.ARG_CONTAINER_ID, containerId)
            }
        }
        activity.supportFragmentManager.beginTransaction()
            .add(containerId, wrapper, ReflowReaderFragment.TAG)
            .commitNowAllowingStateLoss()
        installed = true
    }

    /** Hand the live session + initial locator to the fragment (engine-internal). */
    fun attach(initialLocator: Locator?, animatedPageTurns: Boolean) {
        ReflowReaderFragment.pendingSession = ReflowReaderFragment.PendingSession(
            session = session,
            initialLocator = initialLocator,
            animatedPageTurns = animatedPageTurns,
        )
    }

    /** Called by the fragment's input listener on centre-zone taps (spec F7). */
    fun emitCentreTap() {
        _centreTapRequests.tryEmit(Unit)
    }
}
