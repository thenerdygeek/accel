package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.ai.dto.ChatCompletionResponse
import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.StreamChunk
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertIs

/**
 * Brain-level tests for [OpenAiDirectBrain] over a fake [OpenAiHttpTransport] that replays hand-built
 * SSE lines (via [OpenAiFrames]) — exercising the full mapper → transport → parser round-trip: tool
 * assembly, finish-reason mapping, usage, progressive `onChunk`, and error classification (transport +
 * in-band stream frames).
 */
class OpenAiDirectBrainTest {

    /** Fake transport: captures the request, replays [lines] to onLine, returns [result]. */
    private class FakeTransport(
        private val lines: List<String>,
        private val result: ApiResult<Unit> = ApiResult.Success(Unit),
    ) : OpenAiHttpTransport {
        var capturedRequest: OpenAiChatRequest? = null

        override suspend fun postStream(
            request: OpenAiChatRequest,
            onLine: (String) -> Unit,
        ): ApiResult<Unit> {
            capturedRequest = request
            lines.forEach(onLine)
            return result
        }
    }

    private fun brain(transport: OpenAiHttpTransport) =
        OpenAiDirectBrain(modelId = "gpt-4o", http = transport)

    private val userTurn = listOf(ChatMessage(role = "user", content = "hi"))

    private suspend fun run(brain: OpenAiDirectBrain): ChatCompletionResponse {
        val result = brain.chat(userTurn, tools = null, maxTokens = null, toolChoice = null)
        assertIs<ApiResult.Success<ChatCompletionResponse>>(result)
        return result.data
    }

    // ── tool round-trip + finish mapping ─────────────────────────────────────────

    @Test
    fun `a tool-call stream surfaces on the response message with finish_reason tool_calls`() = runTest {
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.toolStart(index = 0, id = "call_0", name = "read_file", args = """{"path":"a.kt"}"""),
                OpenAiFrames.finish("tool_calls"),
                OpenAiFrames.usage(prompt = 8, completion = 3),
            ),
        )
        val response = run(brain(transport))
        val choice = response.choices.single()
        assertEquals("tool_calls", choice.finishReason)
        val calls = choice.message.toolCalls
        assertNotNull(calls)
        assertEquals("read_file", calls!!.single().function.name)
        assertEquals("""{"path":"a.kt"}""", calls.single().function.arguments)
        assertEquals(11, response.usage!!.totalTokens)
    }

    @Test
    fun `finish_reason stop is promoted to tool_calls when the turn carried tool calls`() = runTest {
        // Ollama/vLLM sometimes report "stop" even on a tool-calling turn.
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.toolStart(index = 0, id = "c0", name = "grep", args = "{}"),
                OpenAiFrames.finish("stop"),
            ),
        )
        assertEquals("tool_calls", run(brain(transport)).choices.single().finishReason)
    }

    @Test
    fun `a plain text turn keeps finish_reason stop and null tool calls`() = runTest {
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.content("all done"),
                OpenAiFrames.finish("stop"),
            ),
        )
        val response = run(brain(transport))
        assertEquals("stop", response.choices.single().finishReason)
        assertEquals("all done", response.choices.single().message.content)
        assertNull(response.choices.single().message.toolCalls)
    }

    // ── progressive streaming ────────────────────────────────────────────────────

    @Test
    fun `content fragments reach onChunk progressively`() = runTest {
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.content("Hel"),
                OpenAiFrames.content("lo"),
                OpenAiFrames.finish("stop"),
            ),
        )
        val streamed = mutableListOf<String>()
        val result = brain(transport).chatStream(userTurn, tools = null, maxTokens = null) { chunk: StreamChunk ->
            chunk.choices.firstOrNull()?.delta?.content?.let { streamed += it }
        }
        assertIs<ApiResult.Success<ChatCompletionResponse>>(result)
        assertEquals(listOf("Hel", "lo"), streamed)
    }

    // ── request construction ─────────────────────────────────────────────────────

    @Test
    fun `the request carries the model, forwarded temperature, and usage opt-in`() = runTest {
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.content("x"),
                OpenAiFrames.finish("stop"),
            ),
        )
        val b = brain(transport)
        b.temperature = 0.7
        run(b)

        val req = transport.capturedRequest
        assertNotNull(req)
        assertEquals("gpt-4o", req!!.model)
        assertEquals(0.7, req.temperature)
        assertTrue(req.stream)
        assertEquals(true, req.streamOptions?.includeUsage)
    }

    // ── error classification ─────────────────────────────────────────────────────

    @Test
    fun `a transport error is returned unchanged`() = runTest {
        val transport = FakeTransport(
            lines = emptyList(),
            result = ApiResult.Error(ErrorType.RATE_LIMITED, "429", retryAfterMs = 5_000),
        )
        val result = brain(transport).chat(userTurn, tools = null, maxTokens = null, toolChoice = null)
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.RATE_LIMITED, (result as ApiResult.Error).type)
        assertEquals(5_000, result.retryAfterMs)
    }

    @Test
    fun `an in-band error frame fails the call as SERVER_ERROR`() = runTest {
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.content("partial"),
                OpenAiFrames.error(message = "boom", type = "server_error"),
            ),
        )
        val result = brain(transport).chat(userTurn, tools = null, maxTokens = null, toolChoice = null)
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.SERVER_ERROR, (result as ApiResult.Error).type)
        assertTrue(result.message.contains("boom"))
    }

    @Test
    fun `a context-length stream error maps to CONTEXT_LENGTH_EXCEEDED`() = runTest {
        val transport = FakeTransport(
            OpenAiFrames.lines(
                OpenAiFrames.error(
                    message = "maximum context length is 8192",
                    type = "invalid_request_error",
                    code = "context_length_exceeded",
                ),
            ),
        )
        val result = brain(transport).chat(userTurn, tools = null, maxTokens = null, toolChoice = null)
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.CONTEXT_LENGTH_EXCEEDED, (result as ApiResult.Error).type)
    }
}
