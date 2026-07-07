package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.NativeThinkingBlock
import com.workflow.orchestrator.core.ai.dto.NativeToolUseBlock
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pins the native thinking replay round-trip: a persisted [NativeThinkingBlock.signature] (T4) →
 * resumed onto [ChatMessage.thinkingBlocks] (T5) → serialized back to the wire (T7) must arrive at
 * the Anthropic API byte-identical (thinking payload under `thinking`, signature under `signature`),
 * never mutated. Also pins the compaction shape: a summary text turn (protocol=null) sitting in front
 * of an uncompacted native structured tail must map cleanly — both survive together.
 */
class AnthropicThinkingReplayTest {

    /** Mirrors AnthropicHttpClient's outbound serializer verbatim (explicitNulls = false). */
    private val wireJson = Json { explicitNulls = false }

    private fun build(messages: List<ChatMessage>) = AnthropicRequestMapper.build(
        messages = messages,
        tools = null,
        model = "claude-opus-4-8",
        maxTokens = MAX_TOKENS,
        thinkingEnabled = true,
        effort = "high",
        imageBytes = { null },
    )

    @Test
    fun `thinking block replays with its signature byte-identical`() {
        val messages = listOf(
            ChatMessage(
                role = "assistant",
                content = "text",
                protocol = "native",
                thinkingBlocks = listOf(NativeThinkingBlock("deep reasoning", "sig-xyz")),
                toolUseBlocks = listOf(NativeToolUseBlock("toolu_1", "read_file", """{"path":"F.kt"}""")),
            ),
        )
        val req = build(messages)
        val thinking = req.messages.single().content.first { it.type == "thinking" }
        // Payload rides the `thinking` field, not `text`.
        assertEquals("deep reasoning", thinking.thinking)
        assertEquals("sig-xyz", thinking.signature)
    }

    @Test
    fun `signature survives serialization to the wire unmodified`() {
        // Object-field equality can't catch a transform applied only during serialization; pin the
        // SERIALIZED string so the persisted → resumed → wire signature is provably untouched.
        val messages = listOf(
            ChatMessage(
                role = "assistant",
                content = "text",
                protocol = "native",
                thinkingBlocks = listOf(NativeThinkingBlock("deep reasoning", "sig-xyz")),
            ),
        )
        val json = wireJson.encodeToString(AnthropicRequest.serializer(), build(messages))
        assertTrue(json.contains("\"thinking\":\"deep reasoning\""), "thinking payload under `thinking`")
        assertTrue(json.contains("\"signature\":\"sig-xyz\""), "signature under `signature`, unmodified")
    }

    @Test
    fun `compacted-text prefix + structured native tail both map cleanly`() {
        // Compaction replaces older turns with a summary user/assistant text turn (no protocol);
        // the uncompacted tail is a native structured turn. The mapper must tolerate both.
        val messages = listOf(
            ChatMessage(role = "assistant", content = "[SUMMARY of earlier turns]"), // protocol null
            ChatMessage(role = "user", content = "continue"),
            ChatMessage(
                role = "assistant",
                content = "ok",
                protocol = "native",
                thinkingBlocks = listOf(NativeThinkingBlock("t", "sig-1")),
            ),
        )
        val req = build(messages)
        assertEquals(3, req.messages.size)
        // Summary turn is plain text, no thinking.
        assertNull(req.messages[0].content.firstOrNull { it.type == "thinking" })
        // Tail turn carries the signed thinking block.
        assertEquals("sig-1", req.messages[2].content.first { it.type == "thinking" }.signature)
    }

    private companion object {
        const val MAX_TOKENS = 1000
    }
}
