package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.NativeToolUseBlock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnthropicCacheBreakpointTest {

    private fun build(messages: List<ChatMessage>) = AnthropicRequestMapper.build(
        messages = messages, tools = null, model = "claude-opus-4-8",
        maxTokens = 1000, thinkingEnabled = false, effort = "high", imageBytes = { null },
    )

    private fun markedCount(req: com.workflow.orchestrator.core.ai.anthropic.AnthropicRequest) =
        req.messages.flatMap { it.content }.count { it.cacheControl != null }

    @Test
    fun `breakpoint 2 sits on the last content block of the last message`() {
        val req = build(listOf(
            ChatMessage(role = "user", content = "one"),
            ChatMessage(role = "assistant", content = "two"),
            ChatMessage(role = "user", content = "three"),
        ))
        val lastMsg = req.messages.last()
        assertEquals("ephemeral", lastMsg.content.last().cacheControl?.type)
        // Earlier messages do NOT carry a conversation cache_control (only #2/#3).
        assertTrue(req.messages.dropLast(1).all { m -> m.content.all { it.cacheControl == null } })
        assertTrue(markedCount(req) <= 4, "Anthropic allows at most 4 cache breakpoints total")
    }

    @Test
    fun `churn guard — no intermediate breakpoint on a small conversation`() {
        val req = build(listOf(ChatMessage(role = "user", content = "hi")))
        assertEquals(1, markedCount(req), "only breakpoint #2 on a tiny conversation, no #3")
        assertTrue(markedCount(req) <= 4, "Anthropic allows at most 4 cache breakpoints total")
    }

    @Test
    fun `breakpoint 3 IS placed on the penultimate message when the latest turn is large`() {
        // Latest turn = 21 blocks (1 text + 20 tool_use) ≥ CACHE_LOOKBACK_BLOCK_THRESHOLD (15),
        // total = 22 > CACHE_LOOKBACK_GUARD (20), lastIdx ≥ 1 → #3 lands on the penultimate message.
        val bigNativeTurn = ChatMessage(
            role = "assistant", content = "reading many", protocol = "native",
            toolUseBlocks = (0 until 20).map { NativeToolUseBlock("toolu_$it", "read_file", """{"path":"F$it.kt"}""") },
        )
        val req = build(listOf(
            ChatMessage(role = "user", content = "prev turn"),
            bigNativeTurn,
        ))
        val penultimate = req.messages[req.messages.lastIndex - 1]
        assertEquals("ephemeral", penultimate.content.last().cacheControl?.type, "breakpoint #3 on the penultimate message")
        assertEquals("ephemeral", req.messages.last().content.last().cacheControl?.type, "breakpoint #2 still on the last message")
        assertEquals(2, markedCount(req), "exactly #2 + #3 on conversation content (#1 lives on the system block)")
        assertTrue(markedCount(req) <= 4, "Anthropic allows at most 4 cache breakpoints total")
    }
}
