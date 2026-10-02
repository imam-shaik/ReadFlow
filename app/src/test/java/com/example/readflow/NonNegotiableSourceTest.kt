package com.example.readflow

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * N2 code search (BUILD_PLAN §2): books enter only through the system picker
 * (SAF), "Open with", or "Share to" — the app never scans device storage.
 *
 * The manifest guard (`scripts/check-manifest.sh`) proves no storage
 * *permission* ships; this test proves no storage *scan* API exists in main
 * sources, so a permissionless scan (MediaStore catalogue, shared-storage
 * walk) cannot regress either. Runs on every `testDebugUnitTest` in CI.
 */
class NonNegotiableSourceTest {

    /** API literals that only exist to reach into shared storage. */
    private val forbidden = listOf(
        "Environment.getExternalStorageDirectory" to "shared-storage root walk",
        "Environment.getExternalStoragePublicDirectory" to "shared-storage public dirs",
        "MediaStore." to "device media catalogue query",
        "listRoots()" to "filesystem root enumeration",
        "READ_EXTERNAL_STORAGE" to "runtime storage permission",
        "WRITE_EXTERNAL_STORAGE" to "runtime storage permission",
        "MANAGE_EXTERNAL_STORAGE" to "all-files access permission",
        "READ_MEDIA_IMAGES" to "runtime media permission",
        "READ_MEDIA_VIDEO" to "runtime media permission",
        "READ_MEDIA_AUDIO" to "runtime media permission",
    )

    private fun repoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir ?: error("repo root not found above ${System.getProperty("user.dir")}")
    }

    private fun mainSources(root: File): List<File> =
        root.walkTopDown()
            .onEnter { it.name !in IGNORED_DIRS }
            .filter { it.isDirectory && it.name == "main" && it.parentFile?.name == "src" }
            .flatMap { src -> src.walkTopDown().filter { f -> f.isFile && f.extension == "kt" } }
            .toList()

    @Test
    fun scan_coversTheWholeTree() {
        // Guards the walk itself: a silent no-op would make the N2 test vacuous.
        val sources = mainSources(repoRoot())
        assertTrue("expected to scan the app's main sources, found ${sources.size}", sources.size > 40)
    }

    @Test
    fun n2_mainSourcesContainNoStorageScanningApis() {
        val root = repoRoot()
        val offenders = mutableListOf<String>()
        mainSources(root).forEach { file ->
            val text = file.readText()
            forbidden.forEach { (pattern, why) ->
                if (text.contains(pattern)) {
                    offenders += "${file.relativeTo(root).invariantSeparatorsPath}: \"$pattern\" ($why)"
                }
            }
        }
        assertTrue(
            "N2 violation — storage-scan API in main sources:\n${offenders.joinToString("\n")}",
            offenders.isEmpty(),
        )
    }

    private companion object {
        val IGNORED_DIRS = setOf(".git", "build", ".gradle", ".kotlin", "node_modules", "captures")
    }
}
