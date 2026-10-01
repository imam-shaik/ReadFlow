package com.example.readflow.data.files

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** RP-003: the byte cap and free-space guard are enforced *during* the copy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileStoreTest {

    private lateinit var fileStore: FileStore

    @Before
    fun setUp() {
        fileStore = FileStore(ApplicationProvider.getApplicationContext<Context>())
    }

    @After
    fun tearDown() {
        fileStore.booksDir.deleteRecursively()
    }

    @Test
    fun copyWithHash_abortsMidStream_whenLimitExceeded() {
        val target = fileStore.bookFile("big", "pdf")

        try {
            fileStore.copyWithHash(ByteArrayInputStream(ByteArray(1024)), target, maxBytes = 16L)
            fail("expected SizeLimitExceededException")
        } catch (expected: FileStore.SizeLimitExceededException) {
            // the stream must stop at the cap, not stream and delete afterwards
        }

        assertFalse("no stored copy", target.exists())
        assertFalse("no temp left behind", File(target.parentFile, target.name + ".tmp").exists())
    }

    @Test
    fun copyWithHash_withinLimit_returnsHashAndLength() {
        val bytes = "%PDF-1.7 content".toByteArray()
        val target = fileStore.bookFile("ok", "pdf")

        val (hash, total) = fileStore.copyWithHash(
            ByteArrayInputStream(bytes),
            target,
            maxBytes = 1024L,
            minFreeBytes = 1L,
        )

        val expected = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, hash)
        assertEquals(bytes.size.toLong(), total)
        assertEquals(true, target.exists())
    }
}
