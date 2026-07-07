// Copyright 2025-2026 Workflow Orchestrator Contributors
// SPDX-License-Identifier: Apache-2.0
package com.workflow.orchestrator.agent.loop

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * L5 (user-reported, screenshot-verified): the display-only resume path of an
 * already-completed session fabricated a [LoopResult.Completed] purely so the
 * controller would settle transient UI state (busy=false, input unlocked,
 * steering off). But `AgentController.onComplete` ALSO renders a terminal
 * completion card for every [LoopResult.Completed], so each display-only resume
 * stacked a SECOND "TASK COMPLETED" card on top of the session's real one (which
 * is already part of the hydrated history).
 *
 * The typed contract: [LoopResult.Completed.synthetic] distinguishes a genuine
 * loop completion (renders a card) from a UI-settle-only signal (renders nothing;
 * the footer settle still runs). This is the anchor for the controller-side skip
 * pinned by [com.workflow.orchestrator.agent.ui.DisplayOnlyResumeSyntheticCompletionTest].
 */
class LoopResultSyntheticCompletionTest {

    @Test
    fun `a real completion is not synthetic by default`() {
        val real = LoopResult.Completed(summary = "Done.", iterations = 4)
        assertFalse(
            real.synthetic,
            "a genuine loop completion must default synthetic=false so it renders its completion card"
        )
    }

    @Test
    fun `a display-only settle completion can be marked synthetic`() {
        val settle = LoopResult.Completed(
            summary = "Task was previously completed.",
            iterations = 0,
            synthetic = true,
        )
        assertTrue(
            settle.synthetic,
            "the display-only resume must be able to mark its settle-only completion synthetic so the " +
                "controller skips the duplicate card render"
        )
    }
}
