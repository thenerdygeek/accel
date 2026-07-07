package com.workflow.orchestrator.agent.loop

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.FunctionCall
import com.workflow.orchestrator.core.ai.dto.NativeToolUseBlock
import com.workflow.orchestrator.core.ai.dto.ToolCall
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ContextManagerNativeDedupTest {

    /** Read-result body carrying the TOOL_RESULT_HEADER for path F.kt + a distinguishing marker. */
    private fun readBody(marker: String) = "[read_file for 'F.kt'] Result:\n" + "$marker ".repeat(200)

    private fun assistantRead(id: String, native: Boolean): ChatMessage {
        return if (native) {
            ChatMessage(
                role = "assistant",
                content = "reading F.kt",
                protocol = "native",
                toolUseBlocks = listOf(NativeToolUseBlock(id, "read_file", """{"path":"F.kt"}""")),
            )
        } else {
            ChatMessage(
                role = "assistant",
                content = null,
                toolCalls = listOf(ToolCall(id = id, function = FunctionCall("read_file", """{"path":"F.kt"}"""))),
            )
        }
    }

    private fun seedTwoReads(native: Boolean): ContextManager {
        val cm = ContextManager(maxInputTokens = 100_000)
        cm.setSystemPrompt("sys")
        cm.addUserMessage("read F twice")
        cm.addAssistantMessage(assistantRead("toolu_1", native))
        // Native seeds carry protocol="native" so addToolResult (T7) populates toolResultBlocks —
        // the wire tool_result on the native path is built from those blocks, not from content.
        cm.addToolResult(
            toolCallId = "toolu_1",
            content = readBody("EARLIER"),
            isError = false,
            toolName = "read_file",
            protocol = if (native) "native" else null,
        )
        cm.addAssistantMessage(assistantRead("toolu_2", native))
        cm.addToolResult(
            toolCallId = "toolu_2",
            content = readBody("LATEST"),
            isError = false,
            toolName = "read_file",
            protocol = if (native) "native" else null,
        )
        return cm
    }

    @Test
    fun `dedup collapses repeated reads on a RESUMED NATIVE history (toolUseBlocks, toolCalls null)`() {
        val cm = seedTwoReads(native = true)
        cm.deduplicateFileReads()
        val toolResults = cm.getMessages().filter { it.role == "tool" }
        assertEquals(2, toolResults.size)
        // Without the T11 fix findToolNameForResult returns null on native → dedup no-ops → this fails.
        assertFalse(toolResults[0].content!!.contains("EARLIER"), "earlier native read must be collapsed")
        assertTrue(toolResults[0].content!!.length < 120, "collapsed to a short placeholder")
        assertTrue(toolResults[1].content!!.contains("LATEST"), "most-recent read is kept verbatim")

        // Step 5b: the native tool_result BLOCK content is rewritten too, so T7's coalescer ships
        // the placeholder on the wire — not the full original bytes (which content alone wouldn't fix).
        val collapsedBlock = toolResults[0].toolResultBlocks!!.first()
        assertFalse(collapsedBlock.content.contains("EARLIER"), "wire block must not still carry the full bytes")
        assertEquals(
            toolResults[0].content,
            collapsedBlock.content,
            "collapsed block content equals the dedup notice",
        )
        // The kept (most-recent) read's block stays verbatim.
        assertTrue(
            toolResults[1].toolResultBlocks!!.first().content.contains("LATEST"),
            "most-recent read's block is kept verbatim",
        )
    }

    @Test
    fun `dedup still collapses on an SG-style history (toolCalls populated) — regression`() {
        val cm = seedTwoReads(native = false)
        cm.deduplicateFileReads()
        val toolResults = cm.getMessages().filter { it.role == "tool" }
        assertEquals(2, toolResults.size)
        assertFalse(toolResults[0].content!!.contains("EARLIER"))
        assertTrue(toolResults[1].content!!.contains("LATEST"))
    }
}
