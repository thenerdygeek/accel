package com.workflow.orchestrator.agent.session

import com.workflow.orchestrator.agent.AgentService
import com.workflow.orchestrator.agent.loop.FailureReason
import com.workflow.orchestrator.agent.loop.LoopResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HistoryItemStatusTest {

    @Test
    fun `setSessionStatus persists status into sessions_json`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        val h = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        h.setSessionStatus("CANCELLED") // suspend; caches status + rewrites the global index
        val items = MessageStateHandler.loadGlobalIndex(baseDir)
        assertEquals("CANCELLED", items.first { it.id == "s1" }.status)
    }

    @Test
    fun `a later status-less index write preserves an existing status`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        val h1 = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "seed")
        h1.setSessionStatus("COMPLETED")
        // A fresh handler for the same session that never set a status must not erase it.
        // updateTitle(...) is a real public seam that calls updateGlobalIndex() with
        // sessionStatusCached == null → the preserve branch keeps the persisted status.
        val h2 = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "seed")
        h2.updateTitle("renamed")
        val items = MessageStateHandler.loadGlobalIndex(baseDir)
        assertEquals("COMPLETED", items.first { it.id == "s1" }.status)
    }

    // ── S7 completion-path regression ──────────────────────────
    // recordTerminalStatus is the exact seam AgentService.executeTask's finally calls
    // to persist the run-status badge onto the live handler before it is cleared. The
    // smoke test caught status==null on every completed session because the write was
    // deferred onto the EDT (AgentController.onComplete) and lost the handler-clear race.
    // These drive the finalize seam (not setSessionStatus in isolation) and assert
    // sessions.json ends with the terminal status.

    private fun statusOf(baseDir: java.io.File, id: String): String? =
        MessageStateHandler.loadGlobalIndex(baseDir).firstOrNull { it.id == id }?.status

    @Test
    fun `recordTerminalStatus persists COMPLETED for a completed run`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        val handler = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        AgentService.recordTerminalStatus(handler, LoopResult.Completed(summary = "done", iterations = 1))
        assertEquals("COMPLETED", statusOf(baseDir, "s1"))
    }

    @Test
    fun `recordTerminalStatus persists CANCELLED for a cancelled run`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        val handler = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        AgentService.recordTerminalStatus(handler, LoopResult.Cancelled(iterations = 1))
        assertEquals("CANCELLED", statusOf(baseDir, "s1"))
    }

    @Test
    fun `recordTerminalStatus persists ERROR for a failed run`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        val handler = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        AgentService.recordTerminalStatus(handler, LoopResult.Failed(error = "boom", reason = FailureReason.EXCEPTION))
        assertEquals("ERROR", statusOf(baseDir, "s1"))
    }

    @Test
    fun `recordTerminalStatus maps a session handoff to COMPLETED`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        val handler = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        AgentService.recordTerminalStatus(handler, LoopResult.SessionHandoff(context = "ctx", iterations = 1))
        assertEquals("COMPLETED", statusOf(baseDir, "s1"))
    }

    @Test
    fun `recordTerminalStatus is a no-op when the handler is null`(@TempDir tmp: java.nio.file.Path) = runTest {
        val baseDir = tmp.toFile()
        // Early-exit completions (loop never ran) have a null activeMessageStateHandler:
        // must not throw and must not write a phantom index entry.
        AgentService.recordTerminalStatus(null, LoopResult.Completed(summary = "done", iterations = 0))
        assertNull(statusOf(baseDir, "s1"))
    }

    @Test
    fun `recorded terminal status survives a status-less teardown flush`(@TempDir tmp: java.nio.file.Path) = runTest {
        // Reproduce executeTask's completion + teardown ordering: the live handler records the
        // terminal status (the fix), then evaluateTitleOnCompletion's status-less index flush runs
        // from a fresh handler. The preserve branch must keep the badge — it must NOT be clobbered
        // to null (the smoke-caught symptom on the full completion path).
        val baseDir = tmp.toFile()
        val live = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        AgentService.recordTerminalStatus(live, LoopResult.Completed(summary = "done", iterations = 2))
        val fresh = MessageStateHandler(baseDir = baseDir, sessionId = "s1", taskText = "do a thing")
        fresh.updateTitle("Refactor the parser")
        val item = MessageStateHandler.loadGlobalIndex(baseDir).first { it.id == "s1" }
        assertEquals("COMPLETED", item.status)
        assertEquals("Refactor the parser", item.task)
    }
}
