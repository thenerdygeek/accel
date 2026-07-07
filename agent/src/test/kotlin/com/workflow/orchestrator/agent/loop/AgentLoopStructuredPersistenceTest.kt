package com.workflow.orchestrator.agent.loop

import com.workflow.orchestrator.agent.session.ContentBlock
import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.NativeThinkingBlock
import com.workflow.orchestrator.core.ai.dto.NativeToolUseBlock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AgentLoopStructuredPersistenceTest {

    @Test
    fun `native assistant turn persists thinking + text + tool_use blocks`() {
        val msg = ChatMessage(
            role = "assistant",
            content = "I'll read the file.",
            protocol = "native",
            thinkingBlocks = listOf(NativeThinkingBlock(thinking = "reasoning", signature = "sig-1")),
            toolUseBlocks = listOf(NativeToolUseBlock(id = "toolu_1", name = "read_file", inputJson = """{"path":"F.kt"}""")),
        )
        val blocks = AgentLoopTestSupport.buildApiContentBlocks(msg)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is ContentBlock.Thinking)
        assertEquals("sig-1", (blocks[0] as ContentBlock.Thinking).signature)
        assertTrue(blocks[1] is ContentBlock.Text)
        assertEquals("I'll read the file.", (blocks[1] as ContentBlock.Text).text)
        assertTrue(blocks[2] is ContentBlock.ToolUse)
        assertEquals("read_file", (blocks[2] as ContentBlock.ToolUse).name)
    }

    @Test
    fun `native redacted thinking block persists as RedactedThinking, not Thinking`() {
        val msg = ChatMessage(
            role = "assistant",
            content = "",
            protocol = "native",
            thinkingBlocks = listOf(NativeThinkingBlock(thinking = "opaque-blob", signature = null, redacted = true)),
        )
        val blocks = AgentLoopTestSupport.buildApiContentBlocks(msg)
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is ContentBlock.RedactedThinking)
        assertEquals("opaque-blob", (blocks[0] as ContentBlock.RedactedThinking).data)
    }

    @Test
    fun `legacy (protocol null) assistant turn persists a single Text block`() {
        val msg = ChatMessage(role = "assistant", content = "<read_file><path>F.kt</path></read_file>")
        val blocks = AgentLoopTestSupport.buildApiContentBlocks(msg)
        assertEquals(1, blocks.size)
        assertTrue(blocks[0] is ContentBlock.Text)
    }
}
