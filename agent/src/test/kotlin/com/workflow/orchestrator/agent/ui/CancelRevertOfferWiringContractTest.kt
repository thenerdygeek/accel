package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

/**
 * Pins the Kotlin wiring behind the post-cancel "Revert changes?" offer
 * (webview `CancelRevertOffer`, §7 loop-exit item 4).
 *
 * The offer is a webview component that renders only when
 * `session.status === 'CANCELLED'` AND the checkpoint aggregate-diff has
 * changes; both signals are produced by the onComplete `LoopResult.Cancelled`
 * branch. This source-text contract locks those two invariants so a refactor
 * can't silently make the offer un-reachable or stale.
 *
 * Why the offer keys on the aggregate diff (checkpoint-derived) rather than
 * `LoopResult.Cancelled.filesModified`: a user stop cancels the loop's
 * coroutine job (`AgentService.cancelCurrentTask` → `job.cancel()`), so the
 * cancel usually surfaces as a `CancellationException` whose synthetic
 * `LoopResult.Cancelled(iterations = 0)` carries an EMPTY `filesModified`
 * list — gating on it would hide the offer exactly when files WERE changed.
 * The aggregate diff is pushed per write-tool during the run and refreshed
 * here on cancel, so it is the reliable signal.
 *
 * Mirrors the source-text pattern of `WalkthroughControllerWiringContractTest`
 * (the onComplete branches are `invokeLater` + dashboard glue, not unit-
 * instantiable — a source-text pin is the established shape for them).
 */
class CancelRevertOfferWiringContractTest {

    private val controller: String =
        Files.readString(Path.of("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt"))

    /**
     * Body of the `is LoopResult.Cancelled -> { … }` branch inside onComplete.
     * Anchored after `private fun onComplete` so the earlier run-status `when`
     * mappings (`is LoopResult.Cancelled -> "cancelled"`) can't be matched, and
     * bounded by the following `is LoopResult.SessionHandoff ->` branch.
     */
    private val cancelledBranch: String =
        controller.substringAfter("private fun onComplete(result: LoopResult)")
            .substringAfter("is LoopResult.Cancelled -> {")
            .substringBefore("is LoopResult.SessionHandoff ->")

    @Test
    fun `cancelled branch completes the session with SessionStatus CANCELLED`() {
        assertTrue(
            cancelledBranch.contains("SessionStatus.CANCELLED"),
            "onComplete's Cancelled branch must complete the session with SessionStatus.CANCELLED — " +
                "the webview CancelRevertOffer keys on session.status === 'CANCELLED'",
        )
    }

    @Test
    fun `cancelled branch refreshes the aggregate diff so the revert offer is accurate`() {
        assertTrue(
            cancelledBranch.contains("pushAggregateDiff"),
            "onComplete's Cancelled branch must refresh the checkpoint aggregate diff " +
                "(pushAggregateDiff) so the post-cancel Revert-changes offer reflects the on-disk " +
                "change set — a write interrupted by the cancel may not have fired its per-tool push",
        )
    }
}
