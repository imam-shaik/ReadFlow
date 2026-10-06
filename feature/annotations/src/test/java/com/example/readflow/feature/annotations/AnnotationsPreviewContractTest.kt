package com.example.readflow.feature.annotations

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * RP-177 (Rule 8): the annotations screen ships previews for its components
 * and the module declares the tooling dependencies that make `@Preview`
 * compile. Source-contract style (see `document/pdf` EngineSource) because
 * JVM tests cannot execute preview functions.
 */
class AnnotationsPreviewContractTest {

    @Test
    fun moduleDeclaresThePreviewToolingDependencies() {
        val gradle = source("build.gradle.kts")
        assertTrue(
            "annotations/build.gradle.kts must declare the preview tooling deps " +
                "(libs.compose.ui.tooling.preview — Rule 8 / RP-177)",
            gradle.contains("libs.compose.ui.tooling.preview"),
        )
        assertTrue(
            "annotations/build.gradle.kts must declare ui-tooling for preview rendering " +
                "(debugImplementation — Rule 8 / RP-177)",
            gradle.contains("libs.compose.ui.tooling"),
        )
    }

    @Test
    fun annotationsScreen_shipsPreviewsForItsComponents() {
        val text = source("src/main/java/com/example/readflow/feature/annotations/AnnotationsScreen.kt")
        assertTrue("AnnotationsScreen.kt must use @Preview", text.contains("@Preview"))
        listOf(
            "FacetDropdownChipPreview",
            "ExportMenuPreview",
            "AnnotationRowPreview",
        ).forEach { name ->
            assertTrue("AnnotationsScreen.kt must declare $name", text.contains(name))
        }
    }

    /**
     * [modulePath] is relative to the module root. The repo-anchored copy
     * (`feature/annotations/...`) is preferred so a bare `build.gradle.kts`
     * at the repo root can never be mistaken for the module's; the
     * module-local path is accepted only inside the module directory.
     */
    private fun source(modulePath: String): String {
        val userDir = System.getProperty("user.dir") ?: "."
        val repoAnchored = "feature/annotations/$modulePath"
        var dir: File? = File(userDir).canonicalFile
        while (dir != null) {
            val repo = File(dir, repoAnchored)
            if (repo.isFile) return repo.readText()
            if (dir.name == "annotations") {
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
