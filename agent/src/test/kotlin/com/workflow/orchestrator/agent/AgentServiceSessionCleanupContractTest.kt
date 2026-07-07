package com.workflow.orchestrator.agent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AgentServiceSessionCleanupContractTest {

    private fun agentService(): String =
        File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()

    private fun agentController(): String =
        File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt").readText()

    @Test
    fun `releaseSessionState frees sessionQueues but does NOT reset autoWakeGuards`() {
        val body = agentService()
            .substringAfter("fun releaseSessionState(sessionId: String) {")
            .substringBefore("\n    }")
        assertTrue(
            body.contains("sessionQueues.remove(sessionId)"),
            "releaseSessionState must remove the per-session queue entry (B2 leak): $body",
        )
        // L6: releaseSessionState runs in the per-turn executeTask/resume finally, so it MUST NOT
        // reset the auto-wake guard — doing so wiped the cap/cooldown circuit breaker every loop
        // exit and let a monitor auto-wake loop run away.
        assertFalse(
            body.contains("autoWakeGuards.resetSession"),
            "releaseSessionState must NOT reset the auto-wake guard — the guard must survive loop " +
                "exits so the cap/cooldown circuit breaker holds (L6 runaway fix): $body",
        )
    }

    @Test
    fun `auto-wake guard reset lives in resetAutoWakeGuard and is called from killBackgroundsOnTransition`() {
        val service = agentService()
        // The guard reset is exposed as a dedicated method that genuine lifecycle-restart sites call.
        val resetBody = service
            .substringAfter("fun resetAutoWakeGuard(sessionId: String) {")
            .substringBefore("\n    }")
        assertTrue(
            resetBody.contains("autoWakeGuards.resetSession(sessionId)"),
            "resetAutoWakeGuard must reset the auto-wake guard for the session: $resetBody",
        )

        // killBackgroundsOnTransition is the single seam for new-chat / delete / switch — the only
        // genuine session-lifecycle restarts. It must clear the leaving session's guard.
        val controller = agentController()
        val killIdx = controller.indexOf("fun killBackgroundsOnTransition(")
        assertTrue(killIdx >= 0, "AgentController must contain killBackgroundsOnTransition(")
        val resetIdx = controller.indexOf("resetAutoWakeGuard(", killIdx)
        assertTrue(
            resetIdx > killIdx,
            "killBackgroundsOnTransition must call resetAutoWakeGuard( so a genuine session " +
                "transition clears the auto-wake guard (L6)",
        )
    }
}
