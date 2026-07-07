package com.workflow.orchestrator.agent.loop

import com.workflow.orchestrator.agent.tools.builtin.BackgroundProcessTool
import com.workflow.orchestrator.agent.tools.builtin.RunCommandTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Behavioural pin for [AgentToolCallScope] (agent:F-28). The regression this replaces:
 * the session/tool-call ids were set on the loop thread with a bare `ThreadLocal.set()`,
 * so a `suspend` tool that hopped dispatchers (`withContext(Dispatchers.IO)`, etc.) read
 * them back as null on the worker thread — silently breaking process registration and
 * output streaming. `asContextElement` makes the ids ride the coroutine context, so they
 * are visible after a hop and cleaned up on scope exit.
 */
class AgentToolCallScopeTest {

    @Test
    fun `streaming ids survive a dispatcher hop`() = runTest {
        AgentToolCallScope.runWith(sessionId = "sess-1", toolCallId = "tc-9", streaming = true) {
            // The bug: a bare ThreadLocal.set on the caller thread would be invisible here.
            withContext(Dispatchers.IO) {
                assertEquals("tc-9", RunCommandTool.currentToolCallId.get())
                assertEquals("sess-1", RunCommandTool.currentSessionId.get())
                assertEquals("sess-1", BackgroundProcessTool.currentSessionId.get())
            }
        }
        // Restored after the scope — no leak into the next tool call on this thread.
        assertNull(RunCommandTool.currentToolCallId.get())
        assertNull(RunCommandTool.currentSessionId.get())
        assertNull(BackgroundProcessTool.currentSessionId.get())
    }

    @Test
    fun `non-streaming tools carry only the background session id`() = runTest {
        AgentToolCallScope.runWith(sessionId = "sess-2", toolCallId = "tc-x", streaming = false) {
            assertEquals("sess-2", BackgroundProcessTool.currentSessionId.get())
            assertNull(RunCommandTool.currentToolCallId.get())
            assertNull(RunCommandTool.currentSessionId.get())
        }
        assertNull(BackgroundProcessTool.currentSessionId.get())
    }

    @Test
    fun `null session id is carried without error`() = runTest {
        AgentToolCallScope.runWith(sessionId = null, toolCallId = "tc-1", streaming = true) {
            assertNull(RunCommandTool.currentSessionId.get())
            assertEquals("tc-1", RunCommandTool.currentToolCallId.get())
        }
    }
}
