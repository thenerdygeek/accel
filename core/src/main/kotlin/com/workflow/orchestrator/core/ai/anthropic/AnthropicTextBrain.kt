package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.dto.ChatCompletionResponse
import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.Choice
import com.workflow.orchestrator.core.ai.dto.StreamChoice
import com.workflow.orchestrator.core.ai.dto.StreamChunk
import com.workflow.orchestrator.core.ai.dto.StreamDelta
import com.workflow.orchestrator.core.ai.dto.ToolDefinition
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import kotlinx.serialization.json.JsonElement

/**
 * Minimal Anthropic-backed [LlmBrain] for NON-AGENT text generation (commit messages,
 * PR descriptions, branch slugs, sanitization) — spec §4 A3. Buffer-then-emit: SSE lines
 * are buffered, parsed once at completion, and the full text is delivered as a single
 * [StreamChunk]. The agent loop uses the progressive `AnthropicDirectBrain` instead.
 *
 * This class deliberately does NOT reproduce `AnthropicDirectBrain`'s producer/consumer
 * channel bridge — non-agent text features show a spinner, not token streaming. The
 * result-assembly shapes ([buildResponse] / [singleChunk] / error mapping) mirror
 * `AnthropicDirectBrain` so downstream consumers (`.choices.first().message.content`)
 * see identical output.
 *
 * ## Accepted cosmetic regressions (reviewed, intentional)
 * - `interruptStream()` / `cancelActiveRequest()` are the no-op [LlmBrain] defaults: an
 *   in-flight request completes server-side; the UI still cancels its own view.
 * - `temperature` is the no-op default: the Anthropic request carries no sampling field.
 *
 * Phase 4b-A Task 5.
 */
class AnthropicTextBrain(
    override val modelId: String,
    private val transport: AnthropicHttpTransport,
    private val defaultMaxTokens: Int = 8_000,
) : LlmBrain {

    override suspend fun chatStream(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        maxTokens: Int?,
        onChunk: suspend (StreamChunk) -> Unit,
    ): ApiResult<ChatCompletionResponse> {
        val request = AnthropicRequestMapper.build(
            messages = messages,
            tools = null, // text generation is tool-free by contract
            model = modelId,
            maxTokens = maxTokens ?: defaultMaxTokens,
            thinkingEnabled = false,
            effort = "low",
            imageBytes = { null },
        )
        val lines = mutableListOf<String>()
        val post = transport.postStream(request) { line -> lines.add(line) }
        if (post is ApiResult.Error) {
            return post // ApiResult<out T> is covariant, Error : ApiResult<Nothing> — compiles as-is
        }
        val text = StringBuilder()
        val parsed = AnthropicSseParser.parse(lines.asSequence()) { piece -> text.append(piece) }
        if (parsed.errorClass != null) {
            return errorFromParse(parsed)
        }
        val accumulated = text.toString()
        val response = buildResponse(accumulated, parsed)
        if (accumulated.isNotEmpty()) {
            onChunk(singleChunk(accumulated))
        }
        return ApiResult.Success(response)
    }

    override suspend fun chat(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        maxTokens: Int?,
        toolChoice: JsonElement?,
    ): ApiResult<ChatCompletionResponse> = chatStream(messages, tools, maxTokens) { /* no-op */ }

    override fun estimateTokens(text: String): Int = text.length / CHARS_PER_TOKEN

    // ── Private helpers (result-assembly mirrors AnthropicDirectBrain.kt:186-201) ────────

    /** Maps an Anthropic `event: error` frame (via [AnthropicSseParser.Result.errorClass]) to an error. */
    private fun errorFromParse(parsed: AnthropicSseParser.Result): ApiResult.Error = ApiResult.Error(
        type = ErrorType.SERVER_ERROR,
        message = "Anthropic stream error: ${parsed.errorClass}",
    )

    /** Assembles the full response — `message.content` carries the accumulated text (every chat() consumer reads it). */
    private fun buildResponse(accumulated: String, parsed: AnthropicSseParser.Result): ChatCompletionResponse =
        ChatCompletionResponse(
            id = "anthropic-text",
            choices = listOf(
                Choice(
                    index = 0,
                    message = ChatMessage(role = "assistant", content = accumulated),
                    finishReason = parsed.finishReason,
                ),
            ),
        )

    /** The single buffer-then-emit chunk delivered to [onChunk] once at completion. */
    private fun singleChunk(text: String): StreamChunk = StreamChunk(
        choices = listOf(
            StreamChoice(delta = StreamDelta(content = text)),
        ),
    )

    private companion object {
        /** Rough chars-per-token divisor for budget estimation (matches the OpenAI-compat heuristic). */
        const val CHARS_PER_TOKEN = 4
    }
}
