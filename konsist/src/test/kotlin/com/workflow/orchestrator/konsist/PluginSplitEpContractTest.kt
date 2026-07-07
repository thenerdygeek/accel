package com.workflow.orchestrator.konsist

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Pins Plugin A's half of the plugin-split extension-point wiring by inspecting the actual
 * plugin.xml registrations (with XML comments stripped first, mirroring
 * [SettingsAnchorContractTest]): A declares the split EPs (`workflowConfig`,
 * `agentToolContributor`, `configPreset`, `llmProviderAvailability`) and registers its own
 * no-op fallback implementations ([DefaultWorkflowConfig], `DefaultConfigPreset`), but registers
 * NO `llmProviderAvailability` grantor (A-alone must resolve to unavailable). The matching
 * B-side half (B's overrides + grantor + hard-depends-on-A check, formerly read from
 * `:plugin-b`'s plugin.xml) now lives in repo B's own guard suite — its module moved there
 * (public-clean-A plan Task 2). These are the relationships the runIde smoke verified manually —
 * turning a runtime-only break (A's EP removed) into a failing test. NOTE: reads plugin.xml as
 * TEXT (not Konsist.scopeFromProject, which scopes Kotlin sources only) — appropriate for
 * resource XML.
 */
class PluginSplitEpContractTest {

    private fun repoRoot(): File {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile
        }
        error("repo root (settings.gradle.kts) not found from ${File("").absolutePath}")
    }

    /** Reads a repo-relative file with XML comments stripped (mirrors SettingsAnchorContractTest). */
    private fun xmlText(relPath: String): String =
        File(repoRoot(), relPath).readText()
            .replace(Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL), "")

    private val aXml by lazy { xmlText("src/main/resources/META-INF/plugin.xml") }

    @Test
    fun `A declares the workflowConfig EP`() {
        assertTrue(
            aXml.contains("qualifiedName=\"com.workflow.orchestrator.workflowConfig\""),
            "Root plugin.xml must declare the workflowConfig extension point — it is the fork-facing " +
                "seam DefaultWorkflowConfig and a depending plugin's override register against.",
        )
    }

    @Test
    fun `A declares the agentToolContributor EP`() {
        assertTrue(
            aXml.contains("qualifiedName=\"com.workflow.orchestrator.agentToolContributor\""),
            "Root plugin.xml must declare the agentToolContributor extension point — it is the seam " +
                "a depending plugin contributes agent tools through.",
        )
    }

    @Test
    fun `A registers DefaultWorkflowConfig as the fallback impl`() {
        assertTrue(
            aXml.contains("com.workflow.orchestrator.core.config.DefaultWorkflowConfig"),
            "Root plugin.xml must register DefaultWorkflowConfig (the lowest-priority fallback so any " +
                "fork-registered WorkflowConfig wins).",
        )
    }

    @Test
    fun `A declares the configPreset EP`() {
        assertTrue(
            aXml.contains("qualifiedName=\"com.workflow.orchestrator.configPreset\""),
            "Root plugin.xml must declare the configPreset extension point — it is the application-level " +
                "seam for Plugin B to supply company default VALUES into A's neutral settings.",
        )
    }

    @Test
    fun `A registers DefaultConfigPreset as the no-op fallback impl`() {
        assertTrue(
            aXml.contains("com.workflow.orchestrator.core.config.DefaultConfigPreset"),
            "Root plugin.xml must register DefaultConfigPreset (A's no-op fallback so B's order=0 " +
                "implementation wins when registered).",
        )
    }

    @Test
    fun `A declares the llmProviderAvailability EP`() {
        assertTrue(
            aXml.contains("qualifiedName=\"com.workflow.orchestrator.llmProviderAvailability\""),
            "Plugin A must declare the llmProviderAvailability extension point — " +
                "without it B cannot grant Sourcegraph and every SG surface stays dark.",
        )
    }

    @Test
    fun `A registers NO llmProviderAvailability implementation`() {
        assertFalse(
            aXml.contains("<llmProviderAvailability"),
            "Plugin A must not register a grantor — A-alone must resolve to unavailable.",
        )
    }

    @Test
    fun `A registers the agent-side provider seed startup activity`() {
        assertTrue(
            aXml.contains("com.workflow.orchestrator.agent.settings.LlmProviderSeedStartupActivity"),
            "The provider seed activity must be registered or upgraders silently flip to anthropic.",
        )
    }
}
