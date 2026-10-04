package com.example.readflow.document.pdf

import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-074: `pageTextCache` used to be a bare `LinkedHashMap` that `pageText`
 * mutated from IO coroutines while `searchPage` mutated it under the session's
 * renderer mutex. An access-ordered map rewrites its linked list on *every*
 * `get`, so racing readers/writers could corrupt it (hangs and wrong page
 * text). These tests pin the dedicated-lock cache: single-flight computation,
 * no cross-page values, and a hard entry bound.
 */
class PdfPageTextCacheTest {

    @Test
    fun `a page is computed exactly once under contention`() {
        val cache = PageTextCache()
        val computes = AtomicInteger()
        val barrier = CyclicBarrier(THREADS)
        val threads = (0 until THREADS).map {
            Thread {
                barrier.await()
                repeat(ITERATIONS) { iteration ->
                    val page = iteration % PAGES
                    cache.getOrPut(page) {
                        computes.incrementAndGet()
                        "page-$page"
                    }
                    cache.get(page)
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        // Every page was already computed by the time another thread asked for
        // it, so the lock serialises the whole get-or-compute-or-put sequence.
        assertEquals(PAGES, computes.get())
        assertEquals(PAGES, cache.size())
        for (page in 0 until PAGES) {
            val text = cache.get(page)
            assertTrue("page $page missing", text != null)
            assertTrue("page $page leaked foreign text: $text", text!!.startsWith("page-$page"))
        }
    }

    @Test
    fun `put and get round-trip`() {
        val cache = PageTextCache()
        cache.put(3, "three")
        cache.put(9, "nine")
        assertEquals("three", cache.get(3))
        assertEquals("nine", cache.get(9))
        assertEquals("three", cache.getOrPut(3) { "computed" })
        assertEquals("computed", cache.getOrPut(11) { "computed" })
        assertEquals(3, cache.size())
        assertNull(cache.get(4))
    }

    @Test
    fun `the cache stores page text byte-exactly, whitespace included`() {
        // RP-094: search indices are counted over the *untrimmed* page text, so
        // anything that trims, collapses or re-joins the value on its way into
        // (or out of) the cache moves every later excerpt. The reader trims on
        // the way out — the cache itself must be inert.
        val canonical = "  Lead line\nSecond line   "
        val cache = PageTextCache()
        cache.put(0, canonical)
        assertEquals(canonical, cache.get(0))
        assertEquals(canonical, cache.getOrPut(0) { "recomputed" })
        assertEquals("  padded  ", cache.getOrPut(5) { "  padded  " })
        assertEquals("  padded  ", cache.get(5))
        assertEquals(2, cache.size())
    }

    @Test
    fun `the cache evicts past its bound instead of growing`() {
        val cache = PageTextCache()
        val inserted = PageTextCache.TEXT_CACHE_MAX_ENTRIES * 2
        repeat(inserted) { page -> cache.put(page, "page-$page") }

        assertEquals(PageTextCache.TEXT_CACHE_MAX_ENTRIES, cache.size())
        assertNull("oldest entry should have been evicted", cache.get(0))
        assertEquals("page-${inserted - 1}", cache.get(inserted - 1))
    }

    private companion object {
        const val THREADS = 8
        const val ITERATIONS = 500
        const val PAGES = 32
    }
}
