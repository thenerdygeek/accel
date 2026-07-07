package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.NativeThinkingBlock
import com.workflow.orchestrator.core.ai.dto.NativeToolResultBlock
import com.workflow.orchestrator.core.ai.dto.NativeToolUseBlock
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnthropicRequestMapperNativeTest {

    /** Mirrors AnthropicHttpClient's outbound serializer verbatim (explicitNulls = false). */
    private val wireJson = Json { explicitNulls = false }

    private fun build(messages: List<ChatMessage>) = AnthropicRequestMapper.build(
        messages = messages,
        tools = null,
        model = "claude-opus-4-8",
        maxTokens = 1000,
        thinkingEnabled = false,
        effort = "high",
        imageBytes = { null },
    )

    @Test
    fun `native assistant turn emits thinking + text + tool_use blocks (no XML text)`() {
        val req = build(
            listOf(
                ChatMessage(
                    role = "assistant",
                    content = "I'll read it.",
                    protocol = "native",
                    thinkingBlocks = listOf(NativeThinkingBlock("reason", "sig-1")),
                    toolUseBlocks = listOf(NativeToolUseBlock("toolu_1", "read_file", """{"path":"F.kt"}""")),
                ),
            ),
        )
        val blocks = req.messages.single().content
        assertEquals("thinking", blocks[0].type)
        assertEquals("text", blocks[1].type)
        assertEquals("tool_use", blocks[2].type)
        assertEquals("read_file", blocks[2].name)
        assertTrue(
            blocks.none { it.type == "text" && it.text!!.contains("<read_file>") },
            "must NOT emit XML text",
        )
    }

    @Test
    fun `parallel tool results coalesce into ONE user message with N tool_result blocks`() {
        val req = build(
            listOf(
                ChatMessage(
                    role = "assistant",
                    content = "reading both",
                    protocol = "native",
                    toolUseBlocks = listOf(
                        NativeToolUseBlock("toolu_1", "read_file", """{"path":"A.kt"}"""),
                        NativeToolUseBlock("toolu_2", "read_file", """{"path":"B.kt"}"""),
                    ),
                ),
                ChatMessage(
                    role = "tool",
                    content = "A bytes",
                    toolCallId = "toolu_1",
                    protocol = "native",
                    toolResultBlocks = listOf(NativeToolResultBlock("toolu_1", "A bytes", false)),
                ),
                ChatMessage(
                    role = "tool",
                    content = "B bytes",
                    toolCallId = "toolu_2",
                    protocol = "native",
                    toolResultBlocks = listOf(NativeToolResultBlock("toolu_2", "B bytes", true)),
                ),
            ),
        )
        // assistant + ONE coalesced user message (not two)
        assertEquals(2, req.messages.size)
        val user = req.messages[1]
        assertEquals("user", user.role)
        assertEquals(2, user.content.size)
        assertEquals("tool_result", user.content[0].type)
        assertEquals("toolu_1", user.content[0].toolUseId)
        assertEquals(true, user.content[1].isError, "second tool result was an error")
    }

    @Test
    fun `tool run followed by a resume-preamble user message merges into ONE user message`() {
        // Reproduces the resume 400: a native history ending in a tool result, then the
        // AgentService:3376 preamble ChatMessage(role="user") appended after it. Two user
        // AnthropicMessages would be adjacent → Anthropic 400. The same-role guard merges them.
        val req = build(
            listOf(
                ChatMessage(
                    role = "assistant",
                    content = "reading",
                    protocol = "native",
                    toolUseBlocks = listOf(NativeToolUseBlock("toolu_1", "read_file", """{"path":"F.kt"}""")),
                ),
                ChatMessage(
                    role = "tool",
                    content = "F bytes",
                    toolCallId = "toolu_1",
                    protocol = "native",
                    toolResultBlocks = listOf(NativeToolResultBlock("toolu_1", "F bytes", false)),
                ),
                ChatMessage(role = "user", content = "[TASK RESUMPTION] continue"),
            ),
        )
        // assistant + ONE merged user message (tool_result block + preamble text block), not two users.
        assertEquals(2, req.messages.size)
        assertEquals("assistant", req.messages[0].role)
        val user = req.messages[1]
        assertEquals("user", user.role)
        assertEquals("tool_result", user.content[0].type)
        assertTrue(user.content.any { it.type == "text" && it.text == "[TASK RESUMPTION] continue" })
        // No two adjacent same-role messages anywhere.
        assertTrue(req.messages.zipWithNext().none { (a, b) -> a.role == b.role })
    }

    @Test
    fun `serialized wire JSON pins the @SerialName field names for native content blocks`() {
        // Object-field assertions above can't catch a wrong/renamed @SerialName on the wire
        // ContentBlock — that would still 400 the real Anthropic API. Pin the SERIALIZED string.
        val req = build(
            listOf(
                ChatMessage(
                    role = "assistant",
                    content = "Let me open the file.",
                    protocol = "native",
                    thinkingBlocks = listOf(
                        NativeThinkingBlock("deep reasoning", "sig-xyz"),
                        NativeThinkingBlock(thinking = "redacted-thinking-blob", redacted = true),
                    ),
                    toolUseBlocks = listOf(NativeToolUseBlock("toolu_1", "read_file", """{"path":"F.kt"}""")),
                ),
                ChatMessage(
                    role = "tool",
                    content = "boom",
                    toolCallId = "toolu_1",
                    protocol = "native",
                    toolResultBlocks = listOf(NativeToolResultBlock("toolu_1", "boom", true)),
                ),
            ),
        )

        // Serialize exactly like AnthropicHttpClient's outbound wireJson (explicitNulls = false).
        val json = wireJson.encodeToString(AnthropicRequest.serializer(), req)

        // Wire field names must match the @SerialName contract the Anthropic API expects.
        assertTrue(json.contains("\"thinking\":\"deep reasoning\""), "thinking payload under `thinking`")
        assertTrue(json.contains("\"signature\":\"sig-xyz\""), "signature under `signature`")
        assertTrue(json.contains("\"data\":\"redacted-thinking-blob\""), "redacted payload under `data`")
        assertTrue(json.contains("\"is_error\":true"), "tool_result failure flag under `is_error`")

        // Thinking payload must NOT leak into a `text` block; unused/null fields must be dropped.
        assertFalse(json.contains("\"text\":\"deep reasoning\""), "thinking must not ride the `text` field")
        assertFalse(json.contains("\"is_error\":false"), "false is_error is dropped, not emitted")

        // Breakpoint #2 (T10) now rides the LAST content block of the last message — here the
        // tool_result. It is the ONLY cache_control on this small native request: no #3 (the churn
        // guard needs a ≥15-block latest turn AND >20 total blocks) and no system block in this
        // fixture. Non-tail blocks (thinking/text/tool_use) still drop their null cache_control, so
        // the wire carries exactly one cache_control under its @SerialName.
        assertEquals(
            1, Regex("cache_control").findAll(json).count(),
            "exactly one cache_control on the wire — breakpoint #2 on the conversation tail",
        )
        assertTrue(
            json.contains("\"cache_control\":{\"type\":\"ephemeral\"}"),
            "the tail breakpoint serializes under the cache_control @SerialName as ephemeral",
        )
    }
}
