package com.example.readflow.data.backup

import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F14.1 / ADR-013: restored media is published atomically and can be rolled
 * back completely when a later step fails.
 */
class RestoreMediaPublisherTest {

    private val root: File = File(System.getProperty("java.io.tmpdir"), "restore-media-publisher-test")

    /** A clean staging tree; the live tree starts empty for every case. */
    private fun staged(vararg files: Pair<String, String>): File {
        root.deleteRecursively()
        val stagedRoot = File(root, "staged")
        stagedRoot.mkdirs()
        files.forEach { (name, content) ->
            val file = File(stagedRoot, name)
            file.parentFile?.mkdirs()
            file.writeText(content)
        }
        return stagedRoot
    }

    private fun liveRoot(): File = File(root, "live").also { it.mkdirs() }

    @Test
    fun `publication replaces an existing file and keeps the previous bytes until commit`() {
        val stagedRoot = staged("m.png" to "BACKUP")
        val live = liveRoot()
        val target = File(live, "m.png").apply { writeText("LIVE") }

        val publication = RestoreMediaPublisher(live).publish(stagedRoot, overwriteExisting = true)

        assertEquals("the new bytes are published", "BACKUP", target.readText())
        publication.rollback()
        assertEquals("rollback restores the previous bytes", "LIVE", target.readText())
    }

    @Test
    fun `commit keeps the published bytes and drops the rollback copy`() {
        val stagedRoot = staged("m.png" to "BACKUP")
        val live = liveRoot()
        val target = File(live, "m.png").apply { writeText("LIVE") }

        val publication = RestoreMediaPublisher(live).publish(stagedRoot, overwriteExisting = true)
        publication.commit()

        assertEquals("the published bytes stay", "BACKUP", target.readText())
        assertFalse(
            "the rollback copy is removed after the commit",
            live.listFiles()!!.any { it.name.contains(RestoreMediaPublisher.BACKUP_FILE_SUFFIX) },
        )
    }

    @Test
    fun `a failure while publishing later files restores every earlier file`() {
        val stagedRoot = staged("a.png" to "FIRST-BACKUP", "b.png" to "SECOND-BACKUP")
        val live = liveRoot()
        val first = File(live, "a.png").apply { writeText("FIRST-LIVE") }
        val second = File(live, "b.png").apply { writeText("SECOND-LIVE") }

        var copies = 0
        val publisher = RestoreMediaPublisher(live) { source, target ->
            copies += 1
            // 1: staged -> temp, 2: live -> backup, 3: staged -> temp,
            // 4: live -> backup. The fourth copy fails.
            if (copies == 4) throw IOException("simulated copy failure")
            source.copyTo(target, overwrite = true)
        }

        val failure = runCatching {
            publisher.publish(stagedRoot, overwriteExisting = true)
        }.exceptionOrNull()

        assertTrue("the publication must fail", failure is IOException)
        assertEquals("the first file keeps its previous bytes", "FIRST-LIVE", first.readText())
        assertEquals("the second file keeps its previous bytes", "SECOND-LIVE", second.readText())
    }

    @Test
    fun `an existing file is kept when overwriting is refused`() {
        val stagedRoot = staged("m.png" to "BACKUP")
        val live = liveRoot()
        val target = File(live, "m.png").apply { writeText("LIVE") }

        RestoreMediaPublisher(live).publish(stagedRoot, overwriteExisting = false)

        assertEquals("the local bytes survive", "LIVE", target.readText())
    }

    @Test
    fun `an unsafe staged reference is never published`() {
        val stagedRoot = staged(".hidden" to "SECRET")
        val live = liveRoot()

        RestoreMediaPublisher(live).publish(stagedRoot, overwriteExisting = true)

        assertFalse(
            "a dotfile reference is rejected before any write",
            File(live, ".hidden").exists(),
        )
    }
}
