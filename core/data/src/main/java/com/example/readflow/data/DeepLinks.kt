package com.example.readflow.data

import androidx.core.net.toUri

/**
 * Deep-link surface (E.1, F12.4): notification taps land on the book the
 * reminder is about. Single source for the worker's content intent, the
 * nav-graph `navDeepLink` pattern, and the intent-bus routing in MainActivity.
 *
 * NOTE: the manifest intent-filter cannot reference these constants — keep
 * `android:scheme`/`android:host` in sync with [SCHEME]/[BOOK_HOST] (a mismatch
 * is caught by the Robolectric manifest test in :app).
 */
object DeepLinks {
    const val SCHEME = "readflow"
    const val BOOK_HOST = "book"

    /** Navigation pattern for `navDeepLink` (NavArgument `bookId`). */
    const val BOOK_PATTERN = "$SCHEME://$BOOK_HOST/{bookId}"

    fun bookUri(bookId: String) = "$SCHEME://$BOOK_HOST/$bookId".toUri()
}
