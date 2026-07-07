package com.workflow.orchestrator.agent.loop

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the provider-aware text-only nudge (loop-exit item 5, BACKLOG §7):
 * a concrete XML tool-call example is appended on the XML/dialect-guard path and
 * omitted on the native path, plus the prune-consistency invariant (all three
 * loop nudge sites reference the instance `textOnlyNudge`, not the raw constant).
 */
class AgentLoopTextOnlyNudgeTest {

    @Test
    fun `xml path appends a concrete tool call example`() {
        val nudge = AgentLoop.buildTextOnlyNudge(includeXmlExample = true)
        assertTrue(nudge.contains("<read_file>"), "Expected an XML tool example in: $nudge")
        assertTrue(nudge.contains("<path>"), "Expected a nested-param example in: $nudge")
        assertTrue(nudge.contains("Tool call format"), "Expected the format header in: $nudge")
    }

    @Test
    fun `native path omits the xml example`() {
        val nudge = AgentLoop.buildTextOnlyNudge(includeXmlExample = false)
        assertFalse(nudge.contains("<read_file>"), "Native nudge must not teach XML: $nudge")
    }

    @Test
    fun `xml nudge extends, never replaces, the base nudge`() {
        // The base nudge is the exact-match key for prune; the XML branch must APPEND
        // to it so `native.startsWith`/prune-matching semantics stay coherent.
        val native = AgentLoop.buildTextOnlyNudge(includeXmlExample = false)
        val xml = AgentLoop.buildTextOnlyNudge(includeXmlExample = true)
        assertTrue(xml.startsWith(native), "XML nudge must extend the base: xml=$xml")
    }

    @Test
    fun `all three loop nudge sites use the dialect-aware val (prune stays exact-match)`() {
        val src = java.io.File(
            "src/main/kotlin/com/workflow/orchestrator/agent/loop/AgentLoop.kt"
        ).readText()
        // The raw constant may survive ONLY inside buildTextOnlyNudge; the three loop
        // sites must reference the instance `textOnlyNudge` so exact-equality prune
        // matching keeps working (a stray raw-constant site silently breaks pruning).
        assertFalse(
            src.contains("pruneTrailingNudgePairs(TEXT_ONLY_NUDGE)"),
            "pruneTrailingNudgePairs must use textOnlyNudge, not the raw constant",
        )
        assertFalse(
            src.contains("pruneAllNudgePairs(TEXT_ONLY_NUDGE)"),
            "pruneAllNudgePairs must use textOnlyNudge, not the raw constant",
        )
        assertFalse(
            src.contains("addNudgeMessage(TEXT_ONLY_NUDGE)"),
            "addNudgeMessage must use textOnlyNudge, not the raw constant",
        )
    }
}
