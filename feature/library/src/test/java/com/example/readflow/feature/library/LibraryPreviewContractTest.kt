package com.example.readflow.feature.library

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-177 (Rule 8): every Wave E screen component ships a preview and the
 * module declares the tooling dependencies that make `@Preview` compile.
 * Asserted against the source on disk the same way `document/pdf`'s
 * `EngineSource` asserts source contracts — JVM tests cannot execute
 * `@Preview` functions, so the contract is "the previews exist and the
 * module compiles them".
 */
class LibraryPreviewContractTest {

    @Test
    fun moduleDeclaresThePreviewToolingDependencies() {
        val gradle = source("build.gradle.kts")
        assertTrue(
            "library/build.gradle.kts must declare the preview tooling deps " +
                "(libs.compose.ui.tooling.preview — Rule 8 / RP-177)",
            gradle.contains("libs.compose.ui.tooling.preview"),
        )
        assertTrue(
            "library/build.gradle.kts must declare ui-tooling for preview rendering " +
                "(debugImplementation — Rule 8 / RP-177)",
            gradle.contains("libs.compose.ui.tooling"),
        )
    }

    @Test
    fun libraryScreen_shipsPreviewsForItsComponents() {
        val text = source("src/main/java/com/example/readflow/feature/library/LibraryScreen.kt")
        assertTrue("LibraryScreen.kt must use @Preview", text.contains("@Preview"))
        listOf(
            "FilterRowPreview",
            "BookRowPreview",
            "GridBookCardPreview",
            "ContinueBookCardPreview",
            "CollectionNameDialogPreview",
            "RemoveBookDialogPreview",
            "ImportSummaryContentPreview",
        ).forEach { name ->
            assertTrue("LibraryScreen.kt must declare $name", text.contains(name))
        }
    }

    @Test
    fun bookDetailScreen_shipsPreviewsForItsComponents() {
        val text = source("src/main/java/com/example/readflow/feature/library/BookDetailScreen.kt")
        assertTrue("BookDetailScreen.kt must use @Preview", text.contains("@Preview"))
        listOf(
            "MetadataRowPreview",
            "CoverImagePreview",
            "NewCollectionDialogPreview",
        ).forEach { name ->
            assertTrue("BookDetailScreen.kt must declare $name", text.contains(name))
        }
    }

    /**
     * [modulePath] is relative to the module root (e.g. `build.gradle.kts`).
     * The repo-anchored copy (`feature/library/...`) is preferred so a bare
     * `build.gradle.kts` at the repo root can never be mistaken for the
     * module's; the module-local path is accepted only when the walk is
     * sitting inside the module directory.
     */
    private fun source(modulePath: String): String {
        val userDir = System.getProperty("user.dir") ?: "."
        val repoAnchored = "feature/library/$modulePath"
        var dir: File? = File(userDir).canonicalFile
        while (dir != null) {
            val repo = File(dir, repoAnchored)
            if (repo.isFile) return repo.readText()
            if (dir.name == "library") {
                val local = File(dir, modulePath)
                if (local.isFile) return local.readText()
            }
            dir = dir.parentFile
        }
        throw AssertionError(
            "$modulePath not found above $userDir — the RP-177 preview contract " +
                "needs the module sources on disk",
        )
    }
}
