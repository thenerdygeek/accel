package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Grep-zero guard for the four dead callback pipes deleted in the lean-rewrite
 * cleanup (BACKLOG §10): onUndo/onViewTrace were never-wired stubs; the interactive-HTML
 * and diff-hunk message pipes had setters with zero callers. All were removed BOTH
 * ends (Kotlin field + query + JS-query registration + webview bridge). This test
 * fails if any of the names creep back, so the pipes can't be half-resurrected.
 */
class DeadCallbackPipesRemovedContractTest {
    private fun read(path: String) = File(path).readText()

    private val cef = read("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentCefPanel.kt")
    private val dash = read("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentDashboardPanel.kt")
    private val ctl = read("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt")
    private val bridge = read("webview/src/bridge/jcef-bridge.ts")
    private val globals = read("webview/src/bridge/globals.d.ts")

    // Kotlin callback/query names that must be gone from the panel + dashboard + controller.
    private val kotlinDead = listOf(
        "onUndoRequested",
        "onViewTraceRequested",
        "onInteractiveHtmlMessage",
        "onAcceptDiffHunk",
        "onRejectDiffHunk",
        "undoQuery",
        "traceQuery",
        "interactiveHtmlMessageQuery",
        "acceptDiffHunkQuery",
        "rejectDiffHunkQuery",
        "setCefInteractiveHtmlCallback",
        "setCefDiffHunkCallbacks",
    )

    // JS bridge names that must be gone from the webview bridge (both directions).
    private val jsDead = listOf(
        "_requestUndo",
        "_requestViewTrace",
        "_interactiveHtmlMessage",
        "_acceptDiffHunk",
        "_rejectDiffHunk",
        "requestUndo",
        "requestViewTrace",
    )

    @Test fun `dead Kotlin callback pipes are gone from AgentCefPanel`() {
        for (name in kotlinDead) assertFalse(cef.contains(name), "AgentCefPanel still references $name")
    }

    @Test fun `dead setters are gone from AgentDashboardPanel and no stub in AgentController`() {
        for (name in kotlinDead) assertFalse(dash.contains(name), "AgentDashboardPanel still references $name")
        assertFalse(ctl.contains("setCefInteractiveHtmlCallback"), "controller still calls dead setter")
        assertFalse(ctl.contains("setCefDiffHunkCallbacks"), "controller still calls dead setter")
        assertFalse(ctl.contains("not implemented in lean rewrite"), "controller still has the dead undo/trace stub")
    }

    @Test fun `dead JS bridge names are gone from the webview bridge`() {
        for (name in jsDead) {
            assertFalse(bridge.contains(name), "jcef-bridge.ts still references $name")
            assertFalse(globals.contains(name), "globals.d.ts still references $name")
        }
    }
}
