package com.workflow.orchestrator.agent.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class AgentSettingsProviderDefaultTest {
    @Test
    fun `fresh state defaults to the native anthropic provider`() {
        assertEquals("anthropic", AgentSettings.State().llmProvider)
    }
}
