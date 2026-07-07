// Copyright 2025-2026 Workflow Orchestrator Contributors
// SPDX-License-Identifier: Apache-2.0
package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * L5 (user-reported, screenshot-verified): a completed session resumed display-only
 * showed TWO stacked "TASK COMPLETED" cards — the session's REAL card (part of the
 * hydrated history) plus a second one. The second came from `AgentService.resumeSession`'s
 * display-only branch, which fabricated `onComplete(LoopResult.Completed(...))` purely to
 * settle transient UI state (busy/input/steering) — but `AgentController.onComplete` renders
 * a terminal completion card for EVERY `LoopResult.Completed`, so every display-only resume
 * appended another duplicate.
 *
 * Fix (typed contract, no sentinel-string matching): the display-only branch marks its
 * settle-only completion `synthetic = true` (see [com.workflow.orchestrator.agent.loop.LoopResultSyntheticCompletionTest]),
 * and `onComplete`'s `is LoopResult.Completed` branch skips ALL completion-UI emission
 * (the duplicate card, token/edit summaries, the `completeSession` session-summary stomp,
 * and the wasteful title re-eval API call) when `result.synthetic` is true. The footer
 * state-settle (setBusy/setInputLocked/setSteeringMode) after the `when` runs unconditionally,
 * so the display-only resume still settles.
 *
 * Neither `AgentService.resumeSession` nor `AgentController.onComplete` is unit-instantiable
 * (both need a live Project + JCEF dashboard), so — per the established precedent
 * ([AgentControllerAutoWakeResumeReassertTest], [com.workflow.orchestrator.agent.TerminalStatusPersistenceWiringTest])
 * — this pins the source text of the two affected sites.
 */
class DisplayOnlyResumeSyntheticCompletionTest {

    private val serviceSrc: String by lazy {
        java.io.File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()
    }

    private val controllerSrc: String by lazy {
        java.io.File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt").readText()
    }

    /** Body of `AgentController.onComplete` — `cancelTask` is the next declaration. */
    private val onCompleteFn: String by lazy {
        controllerSrc
            .substringAfter("private fun onComplete(result: LoopResult) {")
            .substringBefore("fun cancelTask()")
    }

    /** The `is LoopResult.Completed ->` branch of `onComplete`'s `when(result)`. */
    private val completedBranch: String by lazy {
        onCompleteFn
            .substringAfter("is LoopResult.Completed -> {")
            .substringBefore("is LoopResult.Failed ->")
    }

    @Test
    fun `display-only resume branch marks its settle-only completion synthetic`() {
        // The display-only guard block is the ONLY producer of a synthetic completion.
        val guardBlock = serviceSrc
            .substringAfter("ResumeHelper.shouldDisplayOnly(resumeAskType, userText, pendingDurableCount)")
            .substringBefore("return cs.launch")
        assertTrue(
            guardBlock.contains("onComplete(LoopResult.Completed("),
            "the display-only branch must still settle UI by invoking onComplete with a Completed result"
        )
        assertTrue(
            guardBlock.contains("synthetic = true"),
            "the display-only branch must mark its settle-only completion synthetic = true so the " +
                "controller skips the duplicate 'TASK COMPLETED' card (L5)"
        )
    }

    @Test
    fun `onComplete guards the completion card render behind a non-synthetic check`() {
        val cardIdx = completedBranch.indexOf("appendCompletionCard")
        val guardIdx = completedBranch.indexOf("!result.synthetic")
        assertTrue(cardIdx >= 0, "the Completed branch must still contain the appendCompletionCard render")
        assertTrue(
            guardIdx in 0 until cardIdx,
            "the appendCompletionCard render must be gated by a result.synthetic check that precedes it — " +
                "a synthetic (display-only settle) completion must NOT render a second card (found " +
                "synthetic-check@$guardIdx, card@$cardIdx)"
        )
    }

    @Test
    fun `the synthetic skip also suppresses the title re-eval so no API call fires on a fake summary`() {
        // evaluateTitleOnCompletion(result.summary) fires a Haiku title-regeneration; on the synthetic
        // "Task was previously completed." summary that is a wasteful API call on a bogus completion.
        // It must sit under the same non-synthetic guard as the card.
        val guardIdx = completedBranch.indexOf("!result.synthetic")
        val titleIdx = completedBranch.indexOf("evaluateTitleOnCompletion")
        assertTrue(titleIdx >= 0, "the Completed branch must still re-evaluate the title on real completions")
        assertTrue(
            guardIdx in 0 until titleIdx,
            "evaluateTitleOnCompletion must be gated by the same result.synthetic check — a display-only " +
                "resume must not spend a Haiku call re-titling on the fake settle summary (found " +
                "synthetic-check@$guardIdx, title-eval@$titleIdx)"
        )
    }

    @Test
    fun `the footer state-settle runs OUTSIDE the synthetic guard so a display-only resume still settles`() {
        // setBusy(false) et al. live AFTER the when(result) block (past the Failed branch), so they
        // are never gated by the Completed-branch synthetic guard — the display-only resume must always
        // clear busy / unlock input / disable steering even though it renders no card.
        val failedIdx = onCompleteFn.indexOf("is LoopResult.Failed ->")
        val settleIdx = onCompleteFn.indexOf("dashboard.setBusy(false)")
        assertTrue(
            failedIdx >= 0 && settleIdx >= 0,
            "onComplete must contain both the when branches and the footer settle"
        )
        assertTrue(
            settleIdx > failedIdx,
            "dashboard.setBusy(false) must live in the footer AFTER the when(result) block — not inside the " +
                "synthetic-guarded Completed branch — so a synthetic completion still settles transient UI " +
                "(found Failed-branch@$failedIdx, settle@$settleIdx)"
        )
    }
}
