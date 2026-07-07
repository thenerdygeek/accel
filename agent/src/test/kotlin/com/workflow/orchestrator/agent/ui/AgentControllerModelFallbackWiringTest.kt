package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * L8 wiring pin: BOTH `onModelSwitch` callback sites in `AgentController` (the executeTask path in
 * buildSessionUiCallbacks + the resumeSession inline set) must route the fallback-indicator decision
 * through the pure [ModelFallbackIndication] via `applyModelFallbackIndication`, and the old dead
 * `reason.startsWith("Escalating back")` branch (nothing emitted it) must be gone.
 */
class AgentControllerModelFallbackWiringTest {
    private val src = java.io.File(
        "src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt"
    ).readText()

    @Test
    fun `both onModelSwitch sites route through applyModelFallbackIndication`() {
        val callSites = Regex("applyModelFallbackIndication\\(from, to, reason").findAll(src).count()
        assertEquals(
            2,
            callSites,
            "expected both onModelSwitch handlers (executeTask + resumeSession) to route through the helper"
        )
    }

    @Test
    fun `both onModelSwitch lambdas capture from (not discarded as underscore)`() {
        assertEquals(
            2,
            Regex("onModelSwitch = \\{ from, to, reason ->").findAll(src).count(),
            "both onModelSwitch lambdas must bind `from` so the decision can compare from==to"
        )
        assertFalse(
            src.contains("onModelSwitch = { _, to, reason ->"),
            "no onModelSwitch site may discard `from` — the recycle (from==to) NOOP depends on it"
        )
    }

    @Test
    fun `the dead escalating-back branch is deleted in favour of the decision`() {
        assertFalse(
            src.contains("startsWith(\"Escalating back\""),
            "the dead startsWith(\"Escalating back\") clear branch must be replaced by ModelFallbackIndication.decide"
        )
    }

    @Test
    fun `applyModelFallbackIndication delegates to the pure decision`() {
        val helper = src.substringAfter("private fun applyModelFallbackIndication(")
            .substringBefore("\n    private fun changeModel(")
        assertTrue(
            helper.contains("ModelFallbackIndication.decide(from, to, reason)"),
            "the helper must delegate to the pure decision"
        )
        assertTrue(helper.contains("Decision.SET"), "SET arm missing")
        assertTrue(helper.contains("Decision.NOOP"), "NOOP arm missing")
    }

    @Test
    fun `AgentLoop's user-change emitter uses the shared constant, not a literal`() {
        // finding 2 (source-text pin): the onModelSwitch user-change site must emit the shared
        // constant so the decision's NOOP can never desync from the emitted reason.
        val loop = java.io.File(
            "src/main/kotlin/com/workflow/orchestrator/agent/loop/AgentLoop.kt"
        ).readText()
        assertTrue(
            loop.contains("onModelSwitch?.invoke(oldModel, newModel, USER_REQUESTED_MODEL_CHANGE_REASON)"),
            "AgentLoop's user-change onModelSwitch must emit USER_REQUESTED_MODEL_CHANGE_REASON"
        )
        assertFalse(
            loop.contains("onModelSwitch?.invoke(oldModel, newModel, \"User-requested model change\")"),
            "the user-change emit must not re-inline the literal reason"
        )
    }
}
