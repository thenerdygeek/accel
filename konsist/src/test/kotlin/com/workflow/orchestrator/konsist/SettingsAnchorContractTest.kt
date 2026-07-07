package com.workflow.orchestrator.konsist

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Pins the settings-section contribution anchor by inspecting the actual <projectConfigurable>
 * ELEMENT (not a loose substring) in Plugin A's plugin.xml: A's root plugin.xml MUST register
 * WorkflowSettingsConfigurable with the stable settings group id `workflow.orchestrator` (the
 * plugin.xml `id` attribute — that, NOT `getId()`, is what a depending plugin's `parentId`
 * resolves against). The matching B-side half (B nests its own settings page under this exact id
 * via `parentId`, plus the instance-FQN-existence check — formerly read from `:plugin-b`'s
 * plugin.xml) now lives in repo B's own guard suite; its module moved there (public-clean-A plan
 * Task 2). NOTE: reads plugin.xml as TEXT (not Konsist.scopeFromProject, which scopes Kotlin
 * sources only) — appropriate for asserting on resource XML; comments are stripped first.
 */
class SettingsAnchorContractTest {

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile
        }
        error("repo root (settings.gradle.kts) not found from ${File("").absolutePath}")
    }

    /** All <projectConfigurable …> opening-tag texts, with XML comments stripped first. */
    private fun projectConfigurables(relPath: String): List<String> {
        val xml = File(repoRoot(), relPath).readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")
        return Regex("<projectConfigurable\\b[^>]*?>", RegexOption.DOT_MATCHES_ALL)
            .findAll(xml).map { it.value }.toList()
    }

    @Test
    fun `A registers the anchor id on WorkflowSettingsConfigurable`() {
        val anchor = projectConfigurables("src/main/resources/META-INF/plugin.xml").firstOrNull {
            it.contains("id=\"workflow.orchestrator\"") && it.contains("WorkflowSettingsConfigurable")
        }
        assertTrue(
            anchor != null,
            "Root plugin.xml must register WorkflowSettingsConfigurable with id=\"workflow.orchestrator\" " +
                "(the stable anchor depending plugins nest under).",
        )
    }
}
