package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File

class SessionStatsPayloadContractTest {

    private fun read(rel: String): String {
        val roots = listOf("agent/src/main/kotlin/", "src/main/kotlin/")
        return roots.map { File(it + rel) }.first { it.exists() }.readText()
    }

    @Test
    fun `updateSessionStats emits iterations and durationMs JSON keys`() {
        val src = read("com/workflow/orchestrator/agent/ui/AgentCefPanel.kt")
        assertTrue(src.contains("put(\"iterations\""), "AgentCefPanel must put(\"iterations\", ...) into the stats JSON")
        assertTrue(src.contains("put(\"durationMs\""), "AgentCefPanel must put(\"durationMs\", ...) into the stats JSON")
    }

    @Test
    fun `AgentController computes durationMs from taskStartTime in onSessionStats`() {
        val src = read("com/workflow/orchestrator/agent/ui/AgentController.kt")
        val fn = src.substringAfter("private fun onSessionStats(").substringBefore("\n    }")
        assertTrue(fn.contains("taskStartTime"), "onSessionStats must derive duration from taskStartTime")
    }
}
