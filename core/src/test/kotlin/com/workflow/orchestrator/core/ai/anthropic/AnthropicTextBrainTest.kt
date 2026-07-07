package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnthropicTextBrainTest {

    private class FakeTransport(private val lines: List<String>) : AnthropicHttpTransport {
        var lastRequest: AnthropicRequest? = null
        override suspend fun postStream(
            request: AnthropicRequest,
            onLine: (String) -> Unit,
        ): ApiResult<Unit> {
            lastRequest = request
            lines.forEach(onLine)
            return ApiResult.Success(Unit)
        }
    }

    // AnthropicSseParser dispatches on the `event:` line (it stashes the last `event:`
    // and routes each `data:` line by it), so a well-formed session interleaves the two —
    // matching AnthropicSseParserTest's own fixtures.
    private val happyLines = listOf(
        "event: message_start",
        """data: {"type":"message_start","message":{"id":"msg_1","usage":{"input_tokens":10}}}""",
        "event: content_block_start",
        """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
        "event: content_block_delta",
        """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello "}}""",
        "event: content_block_delta",
        """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"world"}}""",
        "event: content_block_stop",
        """data: {"type":"content_block_stop","index":0}""",
        "event: message_delta",
        """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":5}}""",
        "event: message_stop",
        """data: {"type":"message_stop"}""",
    )

    @Test
    fun `collects streamed text into a single response`() = runBlocking {
        val brain = AnthropicTextBrain("claude-sonnet-4-6", FakeTransport(happyLines))
        val chunks = mutableListOf<String>()
        val result = brain.chatStream(
            messages = listOf(ChatMessage(role = "user", content = "hi")),
        ) { chunk -> chunk.choices.firstOrNull()?.delta?.content?.let { chunks.add(it) } }
        assertTrue(result is ApiResult.Success)
        assertEquals(listOf("Hello world"), chunks)
    }

    @Test
    fun `chat delegates to chatStream and the response message carries the accumulated text`() = runBlocking {
        // Every chat() consumer reads result.data.choices.firstOrNull()?.message?.content
        // (SubagentSpawnerAdapter:78, InsightsNarrativeService:140,
        // SourcegraphTextGenerationService:43, SourcegraphBranchNameGenerator:39) —
        // an empty message.content would pass a bare Success check yet break all four.
        val brain = AnthropicTextBrain("claude-sonnet-4-6", FakeTransport(happyLines))
        val result = brain.chat(messages = listOf(ChatMessage(role = "user", content = "hi")))
        assertTrue(result is ApiResult.Success)
        assertEquals(
            "Hello world",
            (result as ApiResult.Success).data.choices.firstOrNull()?.message?.content,
        )
    }

    @Test
    fun `request carries model, maxTokens default, and no tools or thinking`() = runBlocking {
        val transport = FakeTransport(happyLines)
        AnthropicTextBrain("claude-sonnet-4-6", transport)
            .chat(messages = listOf(ChatMessage(role = "user", content = "hi")))
        val req = transport.lastRequest!!
        assertEquals("claude-sonnet-4-6", req.model)
        assertEquals(8_000, req.maxTokens)
        assertEquals(null, req.tools)
        assertEquals(null, req.thinking)
    }

    @Test
    fun `transport error propagates as error result`() = runBlocking {
        val failing = object : AnthropicHttpTransport {
            override suspend fun postStream(
                request: AnthropicRequest,
                onLine: (String) -> Unit,
            ): ApiResult<Unit> = ApiResult.Error(type = ErrorType.SERVER_ERROR, message = "boom")
        }
        val result = AnthropicTextBrain("claude-sonnet-4-6", failing)
            .chat(messages = listOf(ChatMessage(role = "user", content = "hi")))
        assertTrue(result is ApiResult.Error)
    }
}
