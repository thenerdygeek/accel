package com.workflow.orchestrator.mockserver.anthropic

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioToolCall
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.Turn
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.TurnUsage
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnthropicSseSerializerTest {

    @Test
    fun `text + tool_use turn emits Anthropic SSE the plugin parser consumes`() {
        val turn = Turn(
            thinking = "Let me read the file",
            textChunks = listOf("Reading the main file."),
            toolCalls = listOf(ScenarioToolCall("read_file", """{"path":"Main.kt"}""")),
            finishReason = Turn.FINISH_TOOL_CALLS,
            usage = TurnUsage(promptTokens = 100, completionTokens = 12),
        )
        val sse = AnthropicSseSerializer.serialize(turn, model = "claude-opus-4-8")

        assertTrue(sse.contains("event: message_start"))
        assertTrue(sse.contains("\"input_tokens\":100"))
        // thinking block with a signature
        assertTrue(sse.contains("\"type\":\"thinking\""))
        assertTrue(sse.contains("\"type\":\"signature_delta\""))
        // tool_use block carries an id + name + streamed input_json
        assertTrue(sse.contains("\"type\":\"tool_use\""))
        assertTrue(sse.contains("\"name\":\"read_file\""))
        assertTrue(sse.contains("\"type\":\"input_json_delta\""))
        // stop_reason mapped from tool_calls → tool_use
        assertTrue(sse.contains("\"stop_reason\":\"tool_use\""))
        assertTrue(sse.contains("\"output_tokens\":12"))
        assertTrue(sse.contains("event: message_stop"))
    }

    @Test
    fun `parallel tool_use turn emits two tool_use blocks at successive indices`() {
        val turn = Turn(
            textChunks = listOf("Reading both."),
            toolCalls = listOf(
                ScenarioToolCall("read_file", """{"path":"A.kt"}"""),
                ScenarioToolCall("read_file", """{"path":"B.kt"}"""),
            ),
            finishReason = Turn.FINISH_TOOL_CALLS,
            usage = TurnUsage(100, 20),
        )
        val sse = AnthropicSseSerializer.serialize(turn, model = "claude-opus-4-8")
        // Two tool_use content_block_start frames at distinct indices (text at 0, tools at 1 and 2)
        assertTrue(sse.contains("\"index\":1,\"content_block\":{\"type\":\"tool_use\""))
        assertTrue(sse.contains("\"index\":2,\"content_block\":{\"type\":\"tool_use\""))
    }

    @Test
    fun `refusal turn emits stop_reason refusal with stop_details`() {
        val turn = Turn(textChunks = listOf(""), finishReason = "refusal", usage = TurnUsage(50, 1))
        val sse = AnthropicSseSerializer.serialize(turn, model = "claude-opus-4-8")
        assertTrue(sse.contains("\"stop_reason\":\"refusal\""))
        assertTrue(sse.contains("\"stop_details\""))
    }

    @Test
    fun `REDACTED sentinel emits a redacted_thinking block with opaque data and no signature`() {
        val turn = Turn(
            thinking = "${AnthropicSseSerializer.REDACTED_PREFIX}blob-123",
            textChunks = listOf("ok"),
            finishReason = Turn.FINISH_STOP,
            usage = TurnUsage(10, 2),
        )
        val sse = AnthropicSseSerializer.serialize(turn, model = "claude-opus-4-8")
        assertTrue(sse.contains("\"type\":\"redacted_thinking\""))
        assertTrue(sse.contains("\"data\":\"blob-123\""))
        assertFalse(sse.contains("\"type\":\"signature_delta\""), "redacted thinking carries no signature")
    }

    @Test
    fun `cache token knobs surface in message_start usage`() {
        val turn = Turn(textChunks = listOf("hi"), finishReason = Turn.FINISH_STOP, usage = TurnUsage(200, 5))
        val sse = AnthropicSseSerializer.serialize(
            turn,
            model = "claude-opus-4-8",
            inputTokens = 200,
            cacheReadTokens = 40,
            cacheCreationTokens = 80,
        )
        assertTrue(sse.contains("\"cache_read_input_tokens\":40"))
        assertTrue(sse.contains("\"cache_creation_input_tokens\":80"))
        assertFalse(sse.contains("[DONE]"), "Anthropic uses message_stop, not the OpenAI DONE sentinel")
    }
}
