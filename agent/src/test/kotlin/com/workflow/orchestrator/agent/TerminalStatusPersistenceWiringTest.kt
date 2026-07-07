// Copyright 2025-2026 Workflow Orchestrator Contributors
// SPDX-License-Identifier: Apache-2.0
package com.workflow.orchestrator.agent

import org.junit.jupiter.api.Test

/**
 * Source-text pins for the S7 run-status persistence fix (History card badges).
 *
 * The bug (smoke-caught): `sessions.json` carried `status == null` on every
 * completed session, so the History card never showed a done/cancelled/error
 * badge. Root cause: `AgentController.onComplete` recorded the terminal status via
 * `service.setSessionStatus(...)` from inside an `invokeLater { }` block (EDT).
 * By the time that deferred runnable executed, `AgentService.executeTask`'s
 * `finally` had already cleared `activeMessageStateHandler = null`, so
 * `setSessionStatus` snapshotted a null handler and silently no-oped.
 *
 * The fix moves the write into `executeTask`'s own `finally`, on the still-live
 * handler, BEFORE it is cleared — deterministic ordering, part of the terminal
 * flush. `resumeSession` and the delegated wrappers all funnel through the same
 * `executeTask` finally, so this single site covers every real run.
 *
 * `executeTask` is a ~1200-line orchestrator that needs a live Project + AgentLoop
 * + LLM to drive, so the completion-path wiring is pinned here as source-text
 * (same established pattern as [com.workflow.orchestrator.agent.loop.AgentLoopStreamingEditTest]).
 * The behavioural half — that the recorded status actually reaches sessions.json —
 * is pinned by [com.workflow.orchestrator.agent.session.HistoryItemStatusTest].
 */
class TerminalStatusPersistenceWiringTest {

    private val serviceSrc: String by lazy {
        java.io.File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()
    }

    private val controllerSrc: String by lazy {
        java.io.File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt").readText()
    }

    @Test
    fun `executeTask records the terminal run-status on the live handler before clearing it`() {
        // The terminal status MUST be written while activeMessageStateHandler is
        // still the live session handler — i.e. earlier in the finally than the
        // `activeMessageStateHandler = null` clear. If the record moved after the
        // clear (or into a deferred EDT runnable), the snapshot is null and the
        // S7 badge is lost on every completed session (the original bug).
        val idxRecord = serviceSrc.indexOf("recordTerminalStatus(activeMessageStateHandler")
        val idxClear = serviceSrc.indexOf("activeMessageStateHandler = null")
        assert(idxClear > 0) { "expected the executeTask finally to still clear activeMessageStateHandler" }
        assert(idxRecord in 1 until idxClear) {
            "AgentService.executeTask's finally must call " +
                "recordTerminalStatus(activeMessageStateHandler, loopResult) BEFORE it clears " +
                "activeMessageStateHandler = null (found record@$idxRecord, clear@$idxClear). " +
                "Recording after the clear — or deferring it onto the EDT — snapshots a null " +
                "handler and drops the S7 History run-status badge."
        }
    }

    @Test
    fun `terminal status record is shielded from task cancellation`() {
        // On a cancelled run the coroutine is already cancelled when the finally
        // runs, so the suspend write must execute under NonCancellable or it throws
        // before persisting the CANCELLED badge.
        val idxNonCancellable = serviceSrc.indexOf("NonCancellable")
        val idxRecord = serviceSrc.indexOf("recordTerminalStatus(activeMessageStateHandler")
        assert(idxNonCancellable in 1 until idxRecord && idxRecord - idxNonCancellable < 200) {
            "The recordTerminalStatus call in executeTask's finally must run inside " +
                "withContext(NonCancellable) { … } so a cancelled task still persists its " +
                "terminal status (found NonCancellable@$idxNonCancellable, record@$idxRecord)."
        }
    }

    @Test
    fun `AgentController no longer issues the racing deferred setSessionStatus write`() {
        // The status write used to live in AgentController.onComplete's invokeLater{}
        // block, which raced the executeTask finally-clear. It now lives entirely in
        // AgentService, so the controller must not call setSessionStatus at all.
        assert("setSessionStatus" !in controllerSrc) {
            "AgentController must NOT call setSessionStatus — the terminal status is now " +
                "recorded deterministically in AgentService.executeTask's finally. A controller-side " +
                "call re-introduces the EDT-deferred race that left the S7 badge null."
        }
    }
}
