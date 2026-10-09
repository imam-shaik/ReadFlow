package com.example.readflow

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RP-208 (spec hygiene): enums are compared as types, never through their
 * name string. `status.name == "ACTIVE"` — and its laundering form, a
 * `status: String` fed by `.name` and then compared to a literal — keeps
 * compiling when a constant is renamed or a literal mistyped, so the wrong
 * branch ships silently while the build stays green.
 *
 * Kotlin cannot express "no string may stand in for an enum" as a type, so
 * the sweep is a source contract that runs with every `testDebugUnitTest`,
 * next to [NonNegotiableSourceTest].
 */
class EnumNameComparisonContractTest {

    /** `x.name == "A"`, mirrored as `"A" == x.name`. */
    private val nameComparisons = listOf(
        Regex("""\.name\s*==\s*"[^"]*"""") to "enum name compared with a string literal",
        Regex(""""[^"]*"\s*==\s*[A-Za-z_][A-Za-z0-9_?.]*\.name\b""") to "string literal compared with an enum name",
    )

    /**
     * An ALL-CAPS literal compared with an identifier called `status`: the
     * shape [com.example.readflow.feature.goals.GoalDetailContent] used to
     * take (`status: String`, fed by `goal.status.name`). Real enum names are
     * upper snake case, so the pattern does not fire on prose or on lower-case
     * values; if a legitimate persisted-String comparison ever appears below
     * the mapping boundary, it belongs there — typed — instead.
     */
    private val statusComparisons = listOf(
        Regex("""\bstatus\s*==\s*"[A-Z][A-Z0-9_]*"""") to "status compared with an enum-name literal",
        Regex("""\bstatus\s*!=\s*"[A-Z][A-Z0-9_]*"""") to "status compared with an enum-name literal",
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

    private fun offenders(root: File, sources: List<File>, patterns: List<Pair<Regex, String>>): List<String> =
        sources.flatMap { file ->
            val text = file.readText()
            patterns.filter { (pattern, _) -> pattern.containsMatchIn(text) }
                .map { (pattern, why) ->
                    "${file.relativeTo(root).invariantSeparatorsPath}: /${pattern.pattern}/ ($why)"
                }
        }

    @Test
    fun scan_coversTheWholeTree() {
        // Guards the walk itself: a silent no-op would make the sweep vacuous.
        val sources = mainSources(repoRoot())
        assertTrue("expected to scan the main sources, found ${sources.size}", sources.size > 40)
    }

    @Test
    fun noStringStandsInForAnEnumNameInMainSources() {
        val root = repoRoot()
        val found = offenders(root, mainSources(root), nameComparisons)
        assertTrue(
            "RP-208 — compare enums by type, not through .name:\n${found.joinToString("\n")}",
            found.isEmpty(),
        )
    }

    @Test
    fun statusIsComparedWithType_notWithAnEnumNameLiteral() {
        val root = repoRoot()
        val found = offenders(root, mainSources(root), statusComparisons)
        assertTrue(
            "RP-208 — carry the enum, compare the enum:\n${found.joinToString("\n")}",
            found.isEmpty(),
        )
    }

    private companion object {
        val IGNORED_DIRS = setOf(".git", "build", ".gradle", ".kotlin", "node_modules", "captures")
    }
}
