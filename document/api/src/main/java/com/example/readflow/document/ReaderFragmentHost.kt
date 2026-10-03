package com.example.readflow.document

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * Engine-owned reader fragment host (spec F4, N6).
 *
 * Reflowable content is rendered by a toolkit fragment (Readium) that belongs to
 * the engine, never to the UI. The engine exposes this minimal host surface on its
 * [DocumentSession]; `feature/reader` obtains it from the session and embeds it in
 * a plain container. This keeps `feature:*` free of any engine dependency while
 * still showing real content.
 */
interface ReaderFragmentHost {
    /**
     * Create the engine's reader view inside [activity] under [containerId].
     * [animatedPageTurns] (F8) lets the UI apply the reduced-motion setting
     * without the engine needing to know about app settings.
     */
    fun install(
        activity: FragmentActivity,
        containerId: Int,
        savedInstanceState: Bundle? = null,
        animatedPageTurns: Boolean = true,
    )

    /** True once [install] succeeded and the content view is live. */
    val isInstalled: Boolean

    /**
     * Remove the reader view created by [install] and release everything it owns
     * — the fragment, its `WebView`, and the engine-side handoff to it (RP-080).
     *
     * Without this the wrapper fragment stays in the activity's
     * [androidx.fragment.app.FragmentManager] for the life of the process:
     * leaving the reader closes the session but not the view, so the last book's
     * navigator — and its `WebView` — stay attached, bound to an already closed
     * publication, and are restored again on configuration change (RP-080).
     *
     * Must be called from the main thread; the commit is state-loss safe so it
     * also runs after `onSaveInstanceState`. Idempotent — calling it twice, or
     * before the first [install], is a no-op. Engines that draw their own surface
     * have nothing to remove and inherit the default.
     */
    fun uninstall() {}

    /**
     * Container the reader fragment is currently installed in, or null before the
     * first [install]. A configuration change rebuilds the host's container view
     * with a fresh generated id, so the UI compares it against this value and
     * calls [install] again — otherwise the fragment stays bound to a container
     * that no longer exists and renders nothing (blank screen on rotation).
     */
    val installedContainerId: Int? get() = null

    /**
     * External links the engine intercepted (N1 — ReadFlow never loads the network,
     * the toolkit WebView blocks non-local loads). The UI confirms with the user,
     * then opens the link in the system browser (spec F4).
     */
    val externalLinkRequests: Flow<String> get() = emptyFlow()

    /**
     * Taps in the central zone — the toolkit owns edge-tap page turns; the UI
     * toggles its chrome overlay on centre taps (spec F7).
     */
    val centreTapRequests: Flow<Unit> get() = emptyFlow()

    /**
     * RP-109 (F9.2): ids of text marks the user tapped in engine-rendered
     * content — the entry point for the highlight mini-menu (change colour,
     * edit note, delete). Empty for engines that render through their own
     * surface (PDF draws its marks in Compose and hits them itself).
     */
    val decorationTapRequests: Flow<String> get() = emptyFlow()

    companion object {
        /** Required Bundle/args key for [androidx.fragment.app.FragmentFactory] restoration. */
        const val ARG_BOOK_ID = "bookId"
    }
}
