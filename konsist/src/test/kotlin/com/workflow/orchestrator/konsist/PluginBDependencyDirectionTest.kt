package com.workflow.orchestrator.konsist

import com.lemonappdev.konsist.api.Konsist
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Re-introduction guard (public-clean-A plan Task 2): the `:plugin-b` overlay module is gone
 * from A entirely (moved to repo B), so this is now trivially green — it stays as a cheap check
 * that A never imports the overlay package back in. The `filterNot` clause is defensive (there is
 * no `/plugin-b/` path left to filter), kept so the test doesn't need re-touching if a module of
 * that name is ever reintroduced.
 */
class PluginBDependencyDirectionTest {
    @Test fun `A never imports the overlay package`() {
        val violations = Konsist.scopeFromProject().files
            .filterNot { it.path.contains("/plugin-b/") }
            .filter { it.path.contains("/src/main/") }
            .flatMap { f ->
                f.imports.filter { it.name.startsWith("com.workflow.orchestrator.companyb.") }
                    .map { "${f.path}: imports ${it.name}" }
            }
        assertTrue(violations.isEmpty(), "A must not depend on the overlay package:\n" + violations.joinToString("\n"))
    }
}
