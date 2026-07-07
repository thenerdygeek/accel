package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.ai.dto.FunctionCall
import com.workflow.orchestrator.core.ai.dto.StreamChunk
import com.workflow.orchestrator.core.ai.dto.ToolCall
import com.workflow.orchestrator.core.ai.dto.UsageInfo
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * Line-fed SSE state machine for the OpenAI Chat Completions streaming API (spec §6, requirement 2 —
 * the incremental `tool_calls` accumulator).
 *
 * Unlike `AnthropicSseParser` (a batch `Sequence` pull-parser needing a producer/consumer bridge),
 * this is **push-fed** one raw line at a time via [feed], so the brain can drive it straight from the
 * transport's `onLine` callback with a single channel (see [OpenAiDirectBrain]). [parse] is a batch
 * convenience over the same state for tests.
 *
 * Frame handling (matching the mock `OpenAiSseSerializer` frame shapes exactly):
 *  - `delta.content`            → appended to prose + streamed via `onText` (progressive UI)
 *  - `delta.role`              → captured (defaults `"assistant"`)
 *  - `delta.tool_calls[index]` → **accumulated by `index` across frames**: the first frame for an
 *                                index carries `id` + `function.name` (+ maybe an initial `arguments`
 *                                fragment); later frames carry `function.arguments` fragments only,
 *                                concatenated in arrival order until the call closes.
 *  - `choices[].finish_reason` → captured (last non-null wins); reported RAW — the brain maps it.
 *  - trailing `usage` frame     → captured (arrives with empty `choices`; gated by the request's
 *                                `stream_options.include_usage`)
 *  - `data: [DONE]` sentinel    → ignored
 *  - `data: {"error":…}` frame  → captured as [Result.streamError] (some gateways/Azure signal a
 *                                mid-stream failure in-band on HTTP 200)
 *  - blank separators / malformed JSON → tolerated (ignored)
 */
class OpenAiSseParser {

    /** Mutable per-index accumulation of one streamed tool call. */
    private class ToolCallAcc {
        var id: String? = null
        var name: String? = null
        val arguments = StringBuilder()
    }

    private val prose = StringBuilder()
    private val toolCallsByIndex = mutableMapOf<Int, ToolCallAcc>()
    private var role = "assistant"
    private var finishReason: String? = null
    private var usage: UsageInfo? = null
    private var streamError: OpenAiError? = null

    /**
     * Aggregated stream outcome.
     *
     * @property proseText     Concatenated assistant `delta.content` (no tool-call JSON).
     * @property role          Assistant role from the opening frame (`"assistant"` by default).
     * @property toolCalls     Assembled tool calls in `index` order; malformed (nameless) calls dropped,
     *                         a missing `id` synthesised as `"call_<index>"` (local models sometimes omit it).
     * @property finishReason  RAW OpenAI `finish_reason` (`"stop"`/`"length"`/`"tool_calls"`/`"content_filter"`);
     *                         null if the stream ended without one. The brain maps it to loop semantics.
     * @property usage         Trailing usage frame, or null when `include_usage` was off / unsupported.
     * @property streamError   In-band error frame, or null. When present the brain fails the call.
     */
    data class Result(
        val proseText: String,
        val role: String,
        val toolCalls: List<ToolCall>,
        val finishReason: String?,
        val usage: UsageInfo?,
        val streamError: OpenAiError?,
    )

    /**
     * Feed one raw SSE line. Non-`data:` lines, blank separators, the `[DONE]` sentinel, and
     * unparseable payloads are ignored. [onText] fires for each non-empty prose fragment.
     */
    fun feed(line: String, onText: (String) -> Unit) {
        val payload = dataPayload(line) ?: return
        val obj = runCatching { LENIENT.parseToJsonElement(payload) }.getOrNull() as? JsonObject ?: return

        val errorEl = obj["error"]
        if (errorEl != null && errorEl !is JsonNull) {
            streamError = runCatching { LENIENT.decodeFromJsonElement(OpenAiError.serializer(), errorEl) }
                .getOrNull() ?: OpenAiError(message = errorEl.toString())
            return
        }

        val chunk = runCatching { LENIENT.decodeFromJsonElement(StreamChunk.serializer(), obj) }.getOrNull() ?: return
        applyChunk(chunk, onText)
    }

    private fun applyChunk(chunk: StreamChunk, onText: (String) -> Unit) {
        for (choice in chunk.choices) {
            choice.finishReason?.takeIf { it.isNotBlank() }?.let { finishReason = it }
            val delta = choice.delta
            delta.role?.let { role = it }
            delta.content?.takeIf { it.isNotEmpty() }?.let {
                prose.append(it)
                onText(it)
            }
            delta.toolCalls?.forEach { tc ->
                val acc = toolCallsByIndex.getOrPut(tc.index) { ToolCallAcc() }
                tc.id?.let { acc.id = it }
                tc.function?.name?.let { acc.name = it }
                tc.function?.arguments?.let { acc.arguments.append(it) }
            }
        }
        chunk.usage?.let { usage = it }
    }

    /** Snapshot the accumulated stream outcome. Safe to call once the stream is fully fed. */
    fun result(): Result {
        val calls = toolCallsByIndex.entries.sortedBy { it.key }.mapNotNull { (index, acc) ->
            val name = acc.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            ToolCall(
                id = acc.id?.takeIf { it.isNotBlank() } ?: "call_$index",
                function = FunctionCall(name = name, arguments = acc.arguments.toString().ifBlank { "{}" }),
            )
        }
        return Result(prose.toString(), role, calls, finishReason, usage, streamError)
    }

    private fun dataPayload(line: String): String? {
        if (!line.startsWith("data:")) return null
        val payload = line.removePrefix("data:").trim()
        return payload.takeUnless { it.isEmpty() || it == DONE_SENTINEL }
    }

    companion object {
        private val LENIENT = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
        private const val DONE_SENTINEL = "[DONE]"

        /** Batch convenience: feed every line, then snapshot — the test-friendly entry point. */
        fun parse(lines: Sequence<String>, onText: (String) -> Unit): Result {
            val parser = OpenAiSseParser()
            lines.forEach { parser.feed(it, onText) }
            return parser.result()
        }
    }
}
