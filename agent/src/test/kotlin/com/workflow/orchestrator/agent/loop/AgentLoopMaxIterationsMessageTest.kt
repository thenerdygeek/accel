package com.workflow.orchestrator.agent.loop

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the max-iterations best-effort state dump (loop-exit item 2, BACKLOG §7).
 * The exit message must preserve work context (files touched + line deltas) so the
 * user can continue or revert, instead of a bare "exceeded maximum iterations".
 */
class AgentLoopMaxIterationsMessageTest {

    @Test
    fun `includes the iteration cap`() {
        val msg = AgentLoop.buildMaxIterationsFailureMessage(200, emptyList(), 0, 0)
        assertTrue(msg.contains("200"), "Expected the cap number in: $msg")
    }

    @Test
    fun `with no file changes points at narrowing the task and renders no file list`() {
        val msg = AgentLoop.buildMaxIterationsFailureMessage(200, emptyList(), 0, 0)
        assertTrue(msg.contains("No file changes"), "Expected no-change branch in: $msg")
        assertFalse(msg.contains("•"), "Should not render a bullet file list when none changed: $msg")
    }

    @Test
    fun `with file changes lists files, line deltas, and offers revert`() {
        val msg = AgentLoop.buildMaxIterationsFailureMessage(
            maxIterations = 200,
            modifiedFiles = listOf("src/Foo.kt", "src/Bar.kt"),
            linesAdded = 42,
            linesRemoved = 7,
        )
        assertTrue(msg.contains("2 file(s)"), "Expected file count in: $msg")
        assertTrue(msg.contains("+42"), "Expected added-lines in: $msg")
        assertTrue(msg.contains("-7"), "Expected removed-lines in: $msg")
        assertTrue(msg.contains("src/Foo.kt") && msg.contains("src/Bar.kt"), "Expected file list in: $msg")
        assertTrue(msg.contains("revert", ignoreCase = true), "Expected revert guidance in: $msg")
    }

    @Test
    fun `caps the file list at 20 and appends an and-N-more line`() {
        val files = (1..47).map { "src/File$it.kt" }
        val msg = AgentLoop.buildMaxIterationsFailureMessage(
            maxIterations = 200,
            modifiedFiles = files,
            linesAdded = 100,
            linesRemoved = 5,
        )
        // The full count still appears in the summary prose.
        assertTrue(msg.contains("47 file(s)"), "Expected the full file count in: $msg")
        // Exactly 20 rendered file bullets — the overflow marker line is not a file bullet.
        val fileBullets = msg.lines().count { it.trimStart().startsWith("• ") && !it.contains("…and") }
        assertEquals(20, fileBullets, "Expected exactly 20 file bullets in: $msg")
        // Overflow line names the remainder (47 - 20 = 27).
        assertTrue(msg.contains("…and 27 more"), "Expected the overflow line with N=27 in: $msg")
        // The 21st+ files are not individually rendered.
        assertFalse(msg.contains("src/File21.kt"), "Should not render the 21st file individually: $msg")
    }

    @Test
    fun `friendlyPath relativizes in-tree paths against basePath`() {
        assertEquals(
            "src/Foo.kt",
            AgentLoop.friendlyPath("/Users/me/proj/src/Foo.kt", "/Users/me/proj"),
        )
    }

    @Test
    fun `friendlyPath falls back to basename for out-of-tree paths`() {
        assertEquals(
            "note.md",
            AgentLoop.friendlyPath("/Users/me/.workflow-orchestrator/x/agent/memory/note.md", "/Users/me/proj"),
        )
    }

    @Test
    fun `friendlyPath falls back to basename when basePath is null`() {
        assertEquals(
            "Bar.kt",
            AgentLoop.friendlyPath("/some/absolute/path/Bar.kt", null),
        )
    }
}
