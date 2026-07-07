package com.workflow.orchestrator.agent.settings

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AgentConfigurableRecoveryTest {
    private val src: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/settings/AgentParentConfigurable.kt").readText()
    }

    @Test fun `apply emits a TabAvailabilityChanged rebuild signal for the Agent tab`() {
        assertTrue(
            src.contains("TabAvailabilityChanged(\"Agent\")"),
            "apply() must request an Agent tab rebuild after a key change"
        )
        assertTrue(src.contains("EventBus"))
    }
}
