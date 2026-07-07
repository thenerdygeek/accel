package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * L9 wiring pin: after compaction (`onCompactionState(active=false)`) BOTH session entry points
 * (executeTask + resumeSession) must refresh BOTH usage indicators, not just the bottom one — the
 * TopBar reads `chatStore.tokenBudget`, which only advances on an API-response token update, so it
 * kept showing pre-compaction numbers until the next turn. The shared `refreshContextUsageBars`
 * helper pushes the fresh `ContextManager` number to the top bar (via `updateProgress`) alongside
 * the bottom bar's `refreshContextUsage`.
 */
class AgentControllerCompactionTopBarWiringTest {
    private val src = java.io.File(
        "src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt"
    ).readText()

    @Test
    fun `both compaction-end callbacks route through refreshContextUsageBars`() {
        assertEquals(
            2,
            Regex("if \\(!active\\) refreshContextUsageBars\\(\\)").findAll(src).count(),
            "both onCompactionState(active=false) sites must call refreshContextUsageBars()"
        )
    }

    @Test
    fun `the compaction-end callbacks no longer refresh only the bottom bar`() {
        assertFalse(
            src.contains("if (!active) dashboard.refreshContextUsage()"),
            "the bottom-bar-only refresh at the compaction sites must be replaced by refreshContextUsageBars()"
        )
    }

    @Test
    fun `refreshContextUsageBars pushes the top bar from the fresh ContextManager source`() {
        val helper = src.substringAfter("private fun refreshContextUsageBars()")
            .substringBefore("\n    private fun ")
        // Bottom bar (DOM refresh event) + top bar (tokenBudget via updateProgress) from one source.
        assertTrue(helper.contains("dashboard.refreshContextUsage()"), "bottom-bar refresh missing")
        assertTrue(
            helper.contains("dashboard.updateProgress(\"\", cm.currentInputTokens(), displayMaxInputTokens())"),
            "top bar must be pushed the fresh currentInputTokens + selected-model display window"
        )
    }
}
