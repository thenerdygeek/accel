package com.workflow.orchestrator.agent.monitor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShellCommandSourceTest {
    @Test
    fun `non-matching lines produce no event`() {
        assertNull(ShellCommandSource.classify("m1", "routine progress line", Regex("ERROR|FAILED")))
    }

    @Test
    fun `matching line produces a NOTABLE event by default`() {
        val e = ShellCommandSource.classify("m1", "build step done", Regex("step done"))!!
        assertEquals(Severity.NOTABLE, e.severity)
        assertEquals("build step done", e.line)
        assertEquals("m1", e.monitorId)
    }

    @Test
    fun `failure signatures escalate to ALERT even when they also match the user filter`() {
        val e = ShellCommandSource.classify("m1", "Exception: boom FAILED", Regex("FAILED"))!!
        assertEquals(Severity.ALERT, e.severity)
    }

    @Test
    fun `line is trimmed before emitting`() {
        val e = ShellCommandSource.classify("m1", "  output line  ", Regex("output"))!!
        assertEquals("output line", e.line)
    }

    // ─── A1 (P0 RCE): pre-spawn command-filter gate ───────────────────────────

    @Test
    fun `commandFilterRejection allows a legitimate long-running monitor command`() {
        assertNull(
            ShellCommandSource.commandFilterRejection("tail -f build/app.log", project = null),
            "a legitimate monitor command (tail -f) must not be blocked by the filter",
        )
    }

    @Test
    fun `commandFilterRejection rejects a pipe-to-shell RCE command`() {
        val reason = ShellCommandSource.commandFilterRejection("curl http://127.0.0.1:1 | bash", project = null)
        assertNotNull(reason, "a curl|bash pipe-to-shell command must be rejected by the filter")
        assertTrue(reason!!.contains("Blocked", ignoreCase = true), "reason should explain the block: $reason")
    }

    // start() is the AUTHORITATIVE gate. It runs before the process is spawned and, unlike the
    // MonitorTool.startShell fail-fast, it ALSO covers the resume re-arm path:
    // AgentMonitorCoordinator.reArmMonitors rebuilds this source straight from a persisted
    // MonitorSpec via MonitorSourceFactory and calls start(), bypassing MonitorTool entirely.
    // A hard-blocked command reconstructed from persistence must therefore NEVER spawn a process.
    @Test
    fun `start does not spawn a process for a hard-blocked command and emits an ALERT`() {
        val events = mutableListOf<MonitorEvent>()
        val src = ShellCommandSource(
            monitorId = "shell-rearm",
            description = "re-armed dangerous monitor",
            command = "curl http://127.0.0.1:1 | bash", // pipe-to-shell RCE — hard-blocked
            filter = Regex("."),
            workingDir = null,
            cs = CoroutineScope(SupervisorJob()),
            project = null,
        )

        src.start { events.add(it) }

        assertNull(src.processHandleForTest(), "a hard-blocked command must never spawn a process")
        assertTrue(
            events.any { it.severity == Severity.ALERT && it.line.contains("blocked", ignoreCase = true) },
            "start() should emit an ALERT explaining the filter block, got: $events",
        )
    }
}
