package com.workflow.orchestrator.agent.tools.subagent

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class SubagentNativePipelineContractTest {
    private val src = File("src/main/kotlin/com/workflow/orchestrator/agent/tools/subagent/SubagentRunner.kt").readText()

    @Test
    fun `sub-agent builds AgentLoop with the shared brain and injected toolProtocol`() {
        // Shared pipeline ⇒ B1/B2/B3 structured fields flow to sub-agents automatically (no separate
        // sub-agent persistence/mapping code). The item-2 brain E2E proves the structured-field flow.
        assertTrue(src.contains("brain = brain"), "sub-agent must reuse the same LlmBrain")
        assertTrue(src.contains("toolProtocol = toolProtocol"), "sub-agent must thread the provider-selected protocol")
    }
}
