package com.example.readflow.document.pdf

import java.io.File

/**
 * RP-094/RP-100: read `PdfEngine.kt` from the test JVM's working directory
 * (Gradle sets it to the module directory) or from a repository root above it.
 *
 * Two contracts in this module have no observable behaviour on the JVM test
 * host — Android framework handles cannot be inspected, and the difference
 * between canonical and trimmed page text only shows up once a real text layer
 * indexes a page — so those contracts are asserted against the source instead,
 * the same way ArchUnit/Konsist assert resource-ownership rules. Everything
 * that *can* be asserted behaviourally still is, in the sibling test classes.
 */
internal object EngineSource {

    private const val MODULE_RELATIVE = "src/main/java/com/example/readflow/document/pdf/PdfEngine.kt"
    private const val REPO_RELATIVE = "document/pdf/$MODULE_RELATIVE"

    fun text(): String {
        val userDir = System.getProperty("user.dir") ?: "."
        var dir: File? = File(userDir).canonicalFile
        while (dir != null) {
            for (relative in listOf(MODULE_RELATIVE, REPO_RELATIVE)) {
                val candidate = File(dir, relative)
                if (candidate.isFile) return candidate.readText()
            }
            dir = dir.parentFile
        }
        throw AssertionError(
            "PdfEngine.kt not found above $userDir — the source-contract tests " +
                "need the module sources on disk",
        )
    }
}
