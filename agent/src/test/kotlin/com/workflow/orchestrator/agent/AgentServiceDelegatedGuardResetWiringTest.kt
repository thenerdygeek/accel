package com.workflow.orchestrator.agent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * L6 review minor — the shared auto-wake guard (`autoWakeGuards`) is cleared only by
 * `resetAutoWakeGuard`, which the interactive path calls from
 * `AgentController.killBackgroundsOnTransition`. Delegated sessions never hit that seam, so their
 * per-session guard entry leaked for the IDE-window lifetime. Both delegated teardown seams
 * (`startDelegatedSession` / `resumeDelegatedSession`) must now clear it — and, crucially, the plug
 * must stay scoped to delegated teardown: `releaseSessionState` (the per-turn loop-exit seam shared
 * with NON-delegated sessions) must NOT reset the guard, or the L6 runaway breaker is wiped again.
 */
class AgentServiceDelegatedGuardResetWiringTest {
    private val src = java.io.File(
        "src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt"
    ).readText()

    @Test
    fun `startDelegatedSession teardown resets the auto-wake guard`() {
        val body = src.substringAfter("fun startDelegatedSession(")
            .substringBefore("fun resumeDelegatedSession(")
        assertTrue(
            body.contains("resetAutoWakeGuard(sid)"),
            "startDelegatedSession's terminal finally must call resetAutoWakeGuard(sid)"
        )
    }

    @Test
    fun `resumeDelegatedSession teardown resets the auto-wake guard`() {
        val body = src.substringAfter("fun resumeDelegatedSession(")
            .substringBefore("fun releaseSessionState(")
        assertTrue(
            body.contains("resetAutoWakeGuard(sessionId)"),
            "resumeDelegatedSession's terminal finally must call resetAutoWakeGuard(sessionId)"
        )
    }

    @Test
    fun `releaseSessionState does NOT reset the guard (L6 runaway invariant)`() {
        // Per-turn loop exit is shared with non-delegated sessions; resetting here re-licensed the
        // next wake and let a monitor auto-wake loop run away. The comment there references the
        // method name, so assert the absence of an actual call form, not the bare word.
        val body = src.substringAfter("fun releaseSessionState(sessionId: String) {")
            .substringBefore("fun resetAutoWakeGuard(")
        assertFalse(
            body.contains("resetAutoWakeGuard(sessionId)"),
            "releaseSessionState must not call resetAutoWakeGuard — that was the L6 runaway fix"
        )
    }
}
