package com.workflow.orchestrator.agent.checkpoint

import org.junit.jupiter.api.Test

/**
 * Source-text pins for BACKLOG §15 bug 2 — the checkpoint revert paths must refresh the VFS after
 * their raw java.io mutations, or the IDE project tree shows deleted files until a manual reload.
 *
 * The behavioural surface (a real IntelliJ VFS reacting to `markDirtyAndRefresh`) needs a live
 * platform, which the store's `@TempDir` unit tests deliberately avoid. These pins lock the wiring:
 * both `AgentService` revert entry points must route their affected paths through the shared
 * `PostMutationRefresh` helper. Same pattern as [AgentLoopStreamingEditTest].
 */
class CheckpointRevertVfsRefreshContractTest {

    private val src: String by lazy {
        java.io.File(
            "src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt"
        ).readText()
    }

    @Test
    fun `revert paths refresh the VFS via PostMutationRefresh`() {
        assert("PostMutationRefresh.refresh" in src) {
            "AgentService must call PostMutationRefresh.refresh(...) after a checkpoint revert so the " +
                "IDE tree reflects the on-disk deletes/restores. Without it the user believes revert failed."
        }
        // The shared helper both revert entry points delegate to.
        assert("private fun refreshRevertedPaths" in src) {
            "Expected a single refreshRevertedPaths(...) helper wrapping the PostMutationRefresh call."
        }
    }

    @Test
    fun `both revert entry points wire the refresh helper (deletes AND restores)`() {
        // Matches the `private fun refreshRevertedPaths(` definition PLUS every call site, so the
        // definition (1) + both invocations (revertToUserMessage bulk + revertFileToBaseline per-file)
        // give 3. Dropping either call site regresses the count below 3.
        val occurrences = Regex("refreshRevertedPaths\\(").findAll(src).count()
        assert(occurrences >= 3) {
            "Expected refreshRevertedPaths(...) invoked from BOTH revertToUserMessage and " +
                "revertFileToBaseline (definition + 2 calls = 3; found $occurrences). " +
                "Deletes AND restores must refresh."
        }
        assert("result.restoredFiles + result.deletedFiles + result.removedDirs" in src) {
            "revertToUserMessage must refresh restored + deleted + removed-dir paths."
        }
    }
}
