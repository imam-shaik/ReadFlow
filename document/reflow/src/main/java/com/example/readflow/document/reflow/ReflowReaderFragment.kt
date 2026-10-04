package com.example.readflow.document.reflow

import android.graphics.PointF
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.commitNow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import org.readium.r2.navigator.OverflowableNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.navigator.util.DirectionalNavigationAdapter

/**
 * Engine-owned reader fragment (spec F4, N6): hosts the toolkit navigator fragment.
 *
 * The navigator fragment is created by the session's `FragmentFactory`
 * (`EpubNavigatorFactory.createFragmentFactory`), set on the child fragment manager
 * before `super.onCreate(...)`. The live session is handed over through
 * [pendingSession] just before installation because Android may recreate this
 * fragment after process death before any ViewModel exists — in that case Readium's
 * documented dummy factory restores the view and the host finishes the screen
 * gracefully (N4: the saved position was already persisted by the reader VM).
 */
internal class ReflowReaderFragment : Fragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        val pending = pendingSession
        childFragmentManager.fragmentFactory = when {
            pending != null -> pending.session.createFragmentFactory(
                pending.initialLocator,
                // D.2: user typography from the very first rendered page.
                pending.session.buildInitialPreferences(),
            )
            savedInstanceState != null ->
                // Process-death restore before the session exists: Readium's documented
                // dummy factory restores the view; the host then closes the screen.
                EpubNavigatorFragment.createDummyFactory()
            else -> androidx.fragment.app.FragmentFactory()
        }
        super.onCreate(savedInstanceState)
        // RP-082 (N1/§7.2): registered before the child fragment manager dispatches
        // its own create/restore, so every navigator and page fragment below it —
        // including ones restored after a configuration change — is seen the first
        // time its view appears.
        childFragmentManager.registerFragmentLifecycleCallbacks(webViewHardening, true)
    }

    /**
     * RP-082: harden every WebView as soon as its owning fragment's view exists.
     *
     * `onFragmentViewCreated` is the earliest public hook at which a WebView
     * exists — the toolkit builds it inside its own fragment's `onCreateView` —
     * and it fires after that fragment has already called `setWebViewClient`, so
     * the wrapper always lands on top of the toolkit's client instead of being
     * replaced by it. Recursive, so nested page fragments are covered too.
     */
    private val webViewHardening = object : FragmentManager.FragmentLifecycleCallbacks() {
        override fun onFragmentViewCreated(
            fm: FragmentManager,
            f: Fragment,
            view: View,
            savedInstanceState: Bundle?,
        ) {
            hardenWebViews(view)
        }
    }

    /** Depth-first walk over the new view tree; [ReflowWebViewHardening.harden] is idempotent. */
    private fun hardenWebViews(view: View) {
        if (view is WebView) ReflowWebViewHardening.harden(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) hardenWebViews(view.getChildAt(index))
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val id = containerIdFrom(arguments)
        return FrameLayout(requireContext()).apply { this.id = id }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (savedInstanceState == null) {
            childFragmentManager.commitNow {
                setReorderingAllowed(true)
                add(view.id, EpubNavigatorFragment::class.java, Bundle(), NAVIGATOR_TAG)
            }
        }
        val navigator = childFragmentManager.findFragmentByTag(NAVIGATOR_TAG) as? EpubNavigatorFragment
        val pending = pendingSession ?: return
        navigator?.let { nav ->
            // F6/N4: continuous locator stream → session state + progress persistence.
            viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    nav.currentLocator.collect { pending.session.onLocatorChanged(it) }
                }
            }
            // F8: edge-tap page turns; animated per Readium 3.2+ unless reduced motion.
            (nav as? OverflowableNavigator)?.addInputListener(
                DirectionalNavigationAdapter(
                    navigator = nav,
                    animatedTransition = pending.animatedPageTurns,
                ),
            )
            // F7: centre-zone taps toggle the reader's chrome overlay in the UI.
            nav.addInputListener(
                object : InputListener {
                    override fun onTap(event: TapEvent): Boolean {
                        val width = view.width.toFloat()
                        val x = event.point.x
                        val inCentre = x >= width * CENTRE_ZONE_START && x <= width * CENTRE_ZONE_END
                        if (inCentre) {
                            pending.session.host.emitCentreTap()
                            return true
                        }
                        return false
                    }
                },
            )
            // RP-071: attaching declares the buffered highlights and the Decorator
            // API is suspend, so it runs on the view's lifecycle scope — which is
            // Main.immediate, so preferences/listeners are still wired before
            // onViewCreated returns.
            viewLifecycleOwner.lifecycleScope.launch {
                pending.session.attachNavigator(nav)
            }
        }
        // Consumed: cleared so a recreated fragment falls back to the dummy-factory
        // path instead of binding a dead session (process death, N4).
        pendingSession = null
    }

    companion object {
        const val TAG = "ReflowReaderFragment"
        const val NAVIGATOR_TAG = "reflow_navigator"
        const val ARG_CONTAINER_ID = "containerId"

        /**
         * RP-093: the container view id for this instantiation.
         *
         * `Bundle.getInt` returns **0** when the key is absent, so the previous
         * `arguments?.getInt(ARG_CONTAINER_ID) ?: View.generateViewId()` never
         * reached its fallback: a fragment installed without the argument got
         * view id 0 and `onViewCreated` then committed the navigator into a
         * container that does not exist. `containsKey` is the only way to tell
         * "absent" from "present and zero"; `generateViewId` never returns 0.
         */
        internal fun containerIdFrom(args: Bundle?): Int =
            if (args != null && args.containsKey(ARG_CONTAINER_ID)) {
                args.getInt(ARG_CONTAINER_ID)
            } else {
                View.generateViewId()
            }

        /** Centre tap zone (F7): middle 50 % of the navigator view width. */
        const val CENTRE_ZONE_START = 0.25f
        const val CENTRE_ZONE_END = 0.75f

        /** Single-reader process-wide handoff from [ReflowReaderFragmentHost]. */
        @Volatile
        var pendingSession: PendingSession? = null
    }

    /** Engine-internal handoff payload (never crosses the module boundary). */
    internal class PendingSession(
        val session: EpubSession,
        val initialLocator: org.readium.r2.shared.publication.Locator?,
        val animatedPageTurns: Boolean,
    )
}
