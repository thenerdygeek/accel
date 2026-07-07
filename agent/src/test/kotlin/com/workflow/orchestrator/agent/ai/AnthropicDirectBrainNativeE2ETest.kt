package com.workflow.orchestrator.agent.ai

import com.workflow.orchestrator.core.ai.anthropic.AnthropicHttpTransport
import com.workflow.orchestrator.core.ai.anthropic.AnthropicRequest
import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.providers.anthropic.AnthropicDirectBrain
import com.workflow.orchestrator.core.model.ApiResult
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A test transport that replays the exact Anthropic native SSE the mock's AnthropicSseSerializer
 * emits for a "native-read-and-finish" first turn (text + tool_use read_file). Feeding it through
 * the REAL brain exercises the REAL AnthropicSseParser → structured accumulators → toolCalls.
 */
private class ReplayTransport(private val sse: String) : AnthropicHttpTransport {
    override suspend fun postStream(request: AnthropicRequest, onLine: (String) -> Unit): ApiResult<Unit> {
        // The parser consumes raw SSE lines (event:/data:/blank), exactly as the HTTP client feeds them.
        sse.trimIndent().lineSequence().forEach(onLine)
        return ApiResult.Success(Unit)
    }
}

class AnthropicDirectBrainNativeE2ETest {

    private val nativeReadSse = """
        event: message_start
        data: {"type":"message_start","message":{"id":"msg_mock_1","model":"claude-opus-4-8","usage":{"input_tokens":100,"cache_read_input_tokens":0,"cache_creation_input_tokens":0}}}
        event: content_block_start
        data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}
        event: content_block_delta
        data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Reading the main file."}}
        event: content_block_stop
        data: {"type":"content_block_stop","index":0}
        event: content_block_start
        data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_mock_0","name":"read_file"}}
        event: content_block_delta
        data: {"type":"content_block_delta","index":1,"delta":{"type":"input_json_delta","partial_json":"{\"path\":\"src/main/kotlin/Main.kt\"}"}}
        event: content_block_stop
        data: {"type":"content_block_stop","index":1}
        event: message_delta
        data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":80}}
        event: message_stop
        data: {"type":"message_stop"}
    """

    @Test
    fun `native turn drives real brain to dispatch-ready toolCalls (prose-only content, id round-trips)`() = runTest {
        val brain = AnthropicDirectBrain(
            modelId = "claude-opus-4-8",
            http = ReplayTransport(nativeReadSse),
            attachmentReader = mockk(relaxed = true),
            thinkingEnabled = { false },
            effort = { "high" },
        )

        val result = brain.chatStream(
            messages = listOf(ChatMessage(role = "user", content = "read main")),
            tools = null,
            maxTokens = 1024,
        ) { /* drain live chunks */ }

        assertTrue(result is ApiResult.Success)
        val msg = (result as ApiResult.Success).data.choices.single().message
        // Dispatch-ready: the loop's Case A reads assistantMessage.toolCalls.
        assertEquals(1, msg.toolCalls?.size)
        assertEquals("read_file", msg.toolCalls!!.single().function.name)
        assertEquals("""{"path":"src/main/kotlin/Main.kt"}""", msg.toolCalls!!.single().function.arguments)
        assertEquals("toolu_mock_0", msg.toolCalls!!.single().id, "tool-call id round-trips for tool_result pairing")
        // content is prose-only — dispatch no longer round-trips through XML.
        assertEquals("Reading the main file.", msg.content)
        assertFalse(msg.content!!.contains("<read_file>"))
        assertEquals("native", msg.protocol)
    }
}
