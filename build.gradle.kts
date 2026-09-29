import org.gradle.api.artifacts.ModuleDependency
import org.gradle.api.artifacts.ProjectDependency

// AGP 9 built-in Kotlin: do NOT apply org.jetbrains.kotlin.android anywhere.
// KGP default of AGP 9.4.1 is 2.2.10; compose/serialization plugins must match it.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.hilt) apply false
}

// ---------------------------------------------------------------------------
// Module dependency rules (spec §4.2, MP-1.3, N6).
// UI/feature modules must never touch a concrete document engine; engines are
// wired by Hilt in :app. core:ui consumes primitives/slots only — it must not
// depend on core:model (session evidence 2026-09-25: "core/ui may not
// reference it (module rule is feature→core only)").
// ---------------------------------------------------------------------------
tasks.register("checkModuleDependencies") {
    group = "verification"
    description = "Fails when feature/core modules depend on concrete engine modules (§4.2, N6)."
    doLast {
        data class Rule(val modulePrefix: String, val forbiddenModuleNames: Set<String>)

        // Names are Gradle project names (e.g. ":document:pdf" -> "pdf"); matching
        // on ModuleDependency.name avoids the deprecated ProjectDependency.path API.
        val rules = listOf(
            Rule(":feature:", setOf("pdf", "reflow")),
            Rule(":core:ui", setOf("model")),
        )
        val violations = mutableListOf<String>()
        for (subproject in rootProject.subprojects) {
            val rule = rules.firstOrNull { subproject.path.startsWith(it.modulePrefix) } ?: continue
            for (configuration in subproject.configurations) {
                configuration.dependencies
                    .withType(ProjectDependency::class.java)
                    .forEach { dep ->
                        if (dep.name in rule.forbiddenModuleNames) {
                            violations += "${subproject.path} (${configuration.name}) -> :${dep.name}"
                        }
                    }
                // Guard against engine leaks through non-project module coordinates too.
                configuration.dependencies
                    .withType(ModuleDependency::class.java)
                    .forEach { dep ->
                        if (dep !is ProjectDependency && dep.group == "org.readium.kotlin-toolkit" &&
                            subproject.path.startsWith(":feature:")
                        ) {
                            violations += "${subproject.path} (${configuration.name}) -> ${dep.group}:${dep.name} (Readium must stay behind :document:*)"
                        }
                    }
            }
        }
        if (violations.isNotEmpty()) {
            throw GradleException(
                "Module dependency rule violated (spec §4.2 / N6):\n" +
                    violations.sorted().joinToString("\n") { "  - $it" },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Test JVM budget (Phase 17): every Android unit-test task forks its own JVM;
// Roblectric + Room tests OOM the machine's default heap. A bounded 1 GB fork
// × workers.max=4 keeps parallel module tests inside the 2 GB Gradle budget.
// ---------------------------------------------------------------------------
subprojects {
    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        maxHeapSize = "1g"
    }
}
