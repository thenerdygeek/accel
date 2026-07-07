package com.workflow.orchestrator.agent.ui

import com.workflow.orchestrator.agent.loop.AgentLoop
import com.workflow.orchestrator.agent.ui.ModelFallbackIndication.Decision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * L8 — the yellow fallback border must NOT light on transient brain recycles (which fire on ANY
 * timeout, ungated by `networkErrorStrategy`, so they surface even with the fallback setting OFF)
 * nor on user-requested model changes (which `changeModel` already cleared authoritatively). It
 * lights only on a genuine automatic tier downgrade. There is no mid-session CLEAR — L2 is one-way,
 * so the border is cleared instead at the webview session boundaries + the manual changeModel path.
 *
 * These reason strings are the exact ones emitted by the three `onModelSwitch` invokers in
 * `AgentLoop` (recycle, user change, L2 escalation).
 */
class ModelFallbackIndicationTest {

    @Test
    fun `recycle (same model) is a NOOP — never lights the border`() {
        // from == to: fresh OkHttp pool on the SAME model. Transient socket recovery, not a
        // downgrade. This is the "fires with the setting off" path.
        assertEquals(
            Decision.NOOP,
            ModelFallbackIndication.decide(
                from = "anthropic::2024-10-22::claude-opus-4-8",
                to = "anthropic::2024-10-22::claude-opus-4-8",
                reason = "Brain recycled #1 — fresh OkHttp pool (TIMEOUT)",
            ),
        )
    }

    @Test
    fun `user-requested model change is a NOOP — changeModel already cleared the border`() {
        assertEquals(
            Decision.NOOP,
            ModelFallbackIndication.decide(
                from = "anthropic::2024-10-22::claude-opus-4-8",
                to = "anthropic::2024-10-22::claude-sonnet-4-5",
                reason = AgentLoop.USER_REQUESTED_MODEL_CHANGE_REASON,
            ),
        )
    }

    @Test
    fun `the user-change NOOP keys on AgentLoop's shared constant, not a private literal`() {
        // Reference-based pin (finding 2): the decision matches the SAME constant the emitter uses,
        // so a rename on one side can't silently desync the other into lighting the border.
        assertEquals("User-requested model change", AgentLoop.USER_REQUESTED_MODEL_CHANGE_REASON)
    }

    @Test
    fun `genuine tier escalation (different model) SETs the border`() {
        assertEquals(
            Decision.SET,
            ModelFallbackIndication.decide(
                from = "anthropic::2024-10-22::claude-opus-4-8",
                to = "anthropic::2024-10-22::claude-sonnet-4-5",
                reason = "Same-tier recovery exhausted — escalating tier",
            ),
        )
    }

    @Test
    fun `recycle NOOP takes precedence over a downgrade-shaped reason`() {
        // A same-model swap must stay a NOOP even with an escalation-shaped reason — the model did
        // not change, so the border state must not move.
        assertEquals(
            Decision.NOOP,
            ModelFallbackIndication.decide(
                from = "m",
                to = "m",
                reason = "Same-tier recovery exhausted — escalating tier",
            ),
        )
    }

    @Test
    fun `user-requested matching is case-insensitive`() {
        assertEquals(
            Decision.NOOP,
            ModelFallbackIndication.decide("a", "b", "user-requested model change"),
        )
    }
}
