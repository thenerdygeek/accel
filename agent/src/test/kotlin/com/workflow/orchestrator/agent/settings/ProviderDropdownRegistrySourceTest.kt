package com.workflow.orchestrator.agent.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text contract for WS-1 T8 (spec R2): the "LLM provider" settings dropdown must enumerate
 * [com.workflow.orchestrator.core.ai.providers.ProviderRegistry.all] rather than a hardcoded
 * `anthropic`/`sourcegraph` id list, so a fork that registers a new `LlmProviderFactory` appears
 * in the dropdown automatically.
 *
 * **Why source-text, not a behavioral test.** [AgentParentConfigurable.createComponent] builds a
 * real Kotlin UI DSL `panel { ... }` / Swing `JComboBox` — full JCEF/Swing render is not
 * unit-testable headlessly (same reason [AnthropicConfigurableApplyTest] uses source-text
 * contracts for the picker-branching assertions). The full render is a PENDING-USER runIde
 * settings-render smoke (standing `jcef_focus_live_verify_only` posture) — this pin only locks
 * the *source* of the option list.
 */
class ProviderDropdownRegistrySourceTest {

    private val src: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/settings/AgentParentConfigurable.kt").readText()
    }

    @Test
    fun `provider dropdown options are sourced from ProviderRegistry`() {
        assertTrue(
            src.contains("ProviderRegistry.all"),
            "the LLM provider dropdown must enumerate ProviderRegistry.all, not a hardcoded id list"
        )
    }

    @Test
    fun `the old hardcoded two-entry provider list is gone`() {
        assertFalse(
            src.contains("""listOf("Sourcegraph", "Anthropic")"""),
            "the pre-T8 hardcoded provider display-name list must be removed"
        )
    }

    @Test
    fun `dropdown iteration order follows LlmProviderFactory order`() {
        assertTrue(
            Regex("""ProviderRegistry\.all\s*\.sortedBy\s*\{\s*it\.order\s*}""").containsMatchIn(src),
            "the provider list must be sorted by LlmProviderFactory.order (registry/UI iteration order)"
        )
    }
}
