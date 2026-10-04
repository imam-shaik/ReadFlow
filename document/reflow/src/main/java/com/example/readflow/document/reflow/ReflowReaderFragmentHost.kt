package com.example.readflow.document.reflow

import android.content.Context
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentManager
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
    private var container: Int? = null

    /**
     * Manager the wrapper was added to — [uninstall] must remove it from the same
     * one, which is not the one a later [install] would receive after a rebuild.
     */
    private var installedIn: FragmentManager? = null

    override val isInstalled: Boolean get() = installed

    override val installedContainerId: Int? get() = container

    private val _externalLinkRequests = MutableSharedFlow<String>(extraBufferCapacity = EXTERNAL_LINK_BUFFER_SIZE)
    override val externalLinkRequests: Flow<String> = _externalLinkRequests

    private val _centreTapRequests = MutableSharedFlow<Unit>(extraBufferCapacity = CENTRE_TAP_BUFFER_SIZE)
    override val centreTapRequests: Flow<Unit> = _centreTapRequests

    private val _decorationTapRequests = MutableSharedFlow<String>(extraBufferCapacity = DECORATION_TAP_BUFFER_SIZE)
    override val decorationTapRequests: Flow<String> = _decorationTapRequests

    init {
        // RP-109 (F9.2): the engine stores this listener as soon as the host is
        // built (it may precede the navigator) and forwards every activation in
        // the `annotations` group — that id is what the mini-menu opens on.
        session.addDecorationActivatedListener { id -> _decorationTapRequests.tryEmit(id) }
    }

    /** Called by the navigator listener when the user activates an external link (N1). */
    fun emitExternalLink(url: String) {
        _externalLinkRequests.tryEmit(url)
    }

    companion object {
        /** Small buffer: links arrive one at a time; drops only on pathological spam. */
        const val EXTERNAL_LINK_BUFFER_SIZE = 4

        /** Centre taps arrive at most a few per second; drops are harmless. */
        const val CENTRE_TAP_BUFFER_SIZE = 4

        /** Mark taps are rare (one per mini-menu); a tiny buffer is plenty. */
        const val DECORATION_TAP_BUFFER_SIZE = 4
    }

    /**
     * Install the engine's reader fragment under [containerId]. [animatedPageTurns]
     * carries the reduced-motion decision (F8) without the engine reading settings.
     * After process death no live session exists — the caller closes the screen
     * gracefully instead of binding a dead session (documented dummy-factory path).
     *
     * The live session + saved locator are handed to the fragment **before** it is
     * created ([attach]): the fragment picks its child [androidx.fragment.app.FragmentFactory]
     * from that handoff in `onCreate`, so installing without it would build the
     * navigator with a plain factory and nothing would ever bind (blank reader).
     *
     * Any wrapper left over from a previous container (rotation, engine rebuild) is
     * removed first: it is either restored into a container id that no longer exists
     * or belongs to a closed session.
     */
    override fun install(
        activity: FragmentActivity,
        containerId: Int,
        savedInstanceState: Bundle?,
        animatedPageTurns: Boolean,
    ) {
        attach(session.currentLocatorOrNull(), animatedPageTurns)
        val fragmentManager = activity.supportFragmentManager
        try {
            fragmentManager.findFragmentByTag(ReflowReaderFragment.TAG)?.let { stale ->
                fragmentManager.beginTransaction()
                    .remove(stale)
                    .commitNowAllowingStateLoss()
            }
            val wrapper = ReflowReaderFragment().apply {
                arguments = Bundle().apply {
                    putInt(ReflowReaderFragment.ARG_CONTAINER_ID, containerId)
                }
            }
            fragmentManager.beginTransaction()
                .add(containerId, wrapper, ReflowReaderFragment.TAG)
                .commitNowAllowingStateLoss()
        } catch (failure: RuntimeException) {
            discardInstall()
            throw failure
        }
        // RP-081: "committed" is not "landed" — a destroyed manager drops the
        // transaction without throwing. Reporting an install the wrapper does not
        // back would leave the UI believing it is installed and the handoff
        // waiting for an `onViewCreated` that will never run.
        if (fragmentManager.findFragmentByTag(ReflowReaderFragment.TAG) == null) {
            discardInstall()
            return
        }
        installed = true
        container = containerId
        installedIn = fragmentManager
    }

    /**
     * RP-081: [ReflowReaderFragment.pendingSession] is a process-wide static and
     * `onViewCreated` is its only consumer. If the install that published it does
     * not reach that point, nothing ever clears it, so the static pins the session
     * — and its `Publication` — for the life of the process and a later
     * configuration-change restore reads it as a live session. Only ours is
     * dropped: a handoff belonging to another session is none of this one's
     * business.
     */
    private fun clearHandoff() {
        if (ReflowReaderFragment.pendingSession?.session === session) {
            ReflowReaderFragment.pendingSession = null
        }
    }

    /** An install that did not land must not report itself as installed. */
    private fun discardInstall() {
        clearHandoff()
        installed = false
        container = null
        installedIn = null
    }

    /**
     * RP-080: drop the wrapper from the manager it was added to.
     *
     * Nothing removed it when the reader closed, so `MainActivity`'s
     * `FragmentManager` kept one stale wrapper for the life of the process —
     * a `WebView`, a `EpubNavigatorFragment` and a navigator bound to a
     * **closed** `Publication`. Because it is added to the activity rather than
     * to the screen, `MainActivity` also restores it after a configuration
     * change — sessionless until the next `install()` replaces it. The next
     * `install()` masks the staleness while the reader is in use, but no path
     * ever ran when the user simply left.
     *
     * **Safe commit:** `commitNowAllowingStateLoss` is the variant that skips
     * `FragmentManager.checkStateLoss()`, so it does not throw once the host has
     * run `onSaveInstanceState` — the exact window a back press races in. The
     * plain `commitNow()` calls that check and would crash the teardown path.
     * It is also synchronous, so the `WebView` is destroyed before this returns,
     * and a destroyed manager short-circuits instead of throwing.
     *
     * Runs on the main thread: every `close()` entry point is
     * `viewModelScope`/`onCleared()`, which the fragment host also requires.
     */
    override fun uninstall() {
        // RP-081: the close path is the only reliable consumer of a handoff that
        // was published but never consumed.
        clearHandoff()
        val manager = installedIn
        installedIn = null
        installed = false
        container = null
        if (manager == null || manager.isDestroyed) return
        val stale = manager.findFragmentByTag(ReflowReaderFragment.TAG) ?: return
        manager.beginTransaction()
            .remove(stale)
            .commitNowAllowingStateLoss()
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
