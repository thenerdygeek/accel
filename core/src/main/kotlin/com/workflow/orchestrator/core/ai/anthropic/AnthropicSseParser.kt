package com.workflow.orchestrator.core.ai.anthropic

import com.workflow.orchestrator.core.ai.protocol.AnthropicNativeProtocol
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject

/**
 * Pure (no OkHttp) line-by-line SSE state machine for the Anthropic Messages streaming API.
 *
 * Phase 4a Task 6. Consumes a [Sequence<String>] of raw SSE lines and drives [parse]'s
 * [emitText] callback for each piece of content. Tool-use input JSON is accumulated
 * per block index and serialized via [ToolUseXmlSerializer] into canonical XML at
 * `message_stop`. Thinking blocks are wrapped in one contiguous `<thinking>…</thinking>`
 * span per block (open on first delta, close on `content_block_stop`).
 *
 * Phase 4b-B Task 6 additionally surfaces the same content in STRUCTURED form on [Result]
 * (prose text, thinking+signature/redacted blocks, tool_use id/name/inputJson) so the native
 * brain can populate `ChatMessage.toolCalls` for Case-A dispatch. The live [emitText] stream
 * (prose + `<thinking>` + XML for the UI/edit-preview) is UNCHANGED — the accumulators run
 * alongside it.
 *
 * Event routing:
 *  - `text_delta`         → `emitText(delta.text)` + accumulate prose
 *  - `thinking_delta`     → open `<thinking>` tag on first delta; emit raw text;
 *                           close at `content_block_stop`; accumulate thinking text
 *  - `signature_delta`    → capture signature onto the current thinking block (structured only)
 *  - `input_json_delta`   → accumulate `partial_json` per block index
 *  - `message_delta`      → capture `stop_reason` + `usage.output_tokens`
 *  - `message_stop`       → emit `ToolUseXmlSerializer.toXml` for each tool-use
 *  - `event: error`       → classify via [AnthropicNativeProtocol.classifyStreamLine]
 *  - `ping`, `message_start`, unknown → ignored gracefully
 */
object AnthropicSseParser {

    /** One structured `tool_use` block: the call id, tool name, and accumulated input JSON. */
    data class ParsedToolUse(val id: String, val name: String, val inputJson: String)

    /**
     * One structured thinking block. [signature] is present only for signed extended-thinking
     * blocks; [redacted] is true for `redacted_thinking` blocks whose [thinking] holds the
     * opaque server payload (no signature, no deltas).
     */
    data class ParsedThinking(val thinking: String, val signature: String?, val redacted: Boolean)

    /**
     * Result returned by [parse].
     *
     * @property finishReason  Anthropic `stop_reason` from `message_delta`
     *                         (e.g. `"tool_use"`, `"end_turn"`); null if the
     *                         stream ended without a `message_delta`.
     * @property usageOutputTokens  Output token count from `message_delta.usage`.
     * @property errorClass  Inner `error.type` from an `event: error` frame
     *                       (e.g. `"overloaded_error"`); null when no error seen.
     * @property usageInputTokens  Non-cached input token count from
     *                             `message_start.message.usage.input_tokens`.
     * @property usageCacheReadTokens  Cache-read input tokens (`cache_read_input_tokens`),
     *                                 present on both `message_start` and `message_delta`.
     * @property usageCacheCreationTokens  Cache-creation input tokens
     *                                     (`cache_creation_input_tokens`).
     * @property proseText  Concatenated `text_delta` content (assistant prose only — no XML,
     *                      no thinking). Dispatch reads `toolCalls`, not this.
     * @property thinkingBlocks  Structured thinking blocks in stream (index) order.
     * @property toolUseBlocks  Structured tool_use blocks in stream (index) order.
     * @property stopDetails  Raw JSON string of `message_delta.delta.stop_details`
     *                        (e.g. `{"type":"refusal"}`); populated only on a `refusal`
     *                        stop_reason, null otherwise. The native brain folds it into a
     *                        user-facing refusal explanation.
     */
    data class Result(
        val finishReason: String?,
        val usageOutputTokens: Int,
        val errorClass: String?,
        val usageInputTokens: Int = 0,
        val usageCacheReadTokens: Int = 0,
        val usageCacheCreationTokens: Int = 0,
        val proseText: String = "",
        val thinkingBlocks: List<ParsedThinking> = emptyList(),
        val toolUseBlocks: List<ParsedToolUse> = emptyList(),
        val stopDetails: String? = null,
    )

    // ── Internal DTOs ──────────────────────────────────────────────────────────

    @Serializable
    private data class SseFrame(
        val type: String = "",
        val index: Int? = null,
        @SerialName("content_block") val contentBlock: SseContentBlock? = null,
        val delta: SseDelta? = null,
        val usage: SseUsage? = null,
        val message: SseMessage? = null,
    )

    @Serializable
    private data class SseMessage(val usage: SseUsage? = null)

    @Serializable
    private data class SseContentBlock(
        val type: String = "",
        val id: String? = null,
        val name: String? = null,
        val data: String? = null, // redacted_thinking payload (opaque; present on content_block_start)
    )

    @Serializable
    private data class SseDelta(
        val type: String = "",
        val text: String? = null,
        val thinking: String? = null,
        val signature: String? = null,
        @SerialName("stop_reason") val stopReason: String? = null,
        @SerialName("partial_json") val partialJson: String? = null,
        // Populated by Anthropic only on a `refusal` stop_reason; null otherwise.
        @SerialName("stop_details") val stopDetails: kotlinx.serialization.json.JsonElement? = null,
    )

    @Serializable
    private data class SseUsage(
        @SerialName("input_tokens") val inputTokens: Int? = null,
        @SerialName("output_tokens") val outputTokens: Int? = null,
        @SerialName("cache_read_input_tokens") val cacheReadInputTokens: Int? = null,
        @SerialName("cache_creation_input_tokens") val cacheCreationInputTokens: Int? = null,
    )

    private data class ToolUseState(val id: String, val name: String, val json: StringBuilder)
    private data class ThinkingState(val text: StringBuilder, var signature: String?, val redacted: Boolean = false)

    private val LENIENT = Json { ignoreUnknownKeys = true }
    private val PROTOCOL = AnthropicNativeProtocol()

    // ── Public API ─────────────────────────────────────────────────────────────

    /**
     * Parse a sequence of raw SSE lines emitted by the Anthropic Messages API.
     *
     * Each SSE message is an `event: X` line followed by a `data: {...}` line.
     * Blank lines and unrecognised prefixes are ignored gracefully.
     *
     * @param lines    Raw SSE lines (this method strips `event: ` / `data: ` prefixes).
     * @param emitText Callback invoked for each chunk of content: prose text, thinking
     *                 block open/close wrappers, thinking text, and serialized XML for
     *                 tool-use blocks.
     * @return [Result] with finishReason, output-token count, optional errorClass, and the
     *         structured prose / thinking / tool_use accumulators.
     */
    fun parse(lines: Sequence<String>, emitText: (String) -> Unit): Result {
        var currentEvent: String? = null

        // Indices of blocks whose type is "thinking".
        val thinkingBlocks = mutableSetOf<Int>()
        // Indices of thinking blocks for which we have emitted the opening <thinking> tag.
        val thinkingOpen = mutableSetOf<Int>()

        // Accumulated state for each tool-use block, keyed by content_block index.
        val toolUseBlocks = mutableMapOf<Int, ToolUseState>()

        // Structured accumulators (Phase 4b-B Task 6) — run alongside the live emitText path.
        val proseAcc = StringBuilder()
        val thinkingStates = linkedMapOf<Int, ThinkingState>()

        var finishReason: String? = null
        var stopDetails: String? = null
        var usageOutputTokens = 0
        var usageInputTokens = 0
        var usageCacheRead = 0
        var usageCacheCreation = 0
        var errorClass: String? = null

        for (raw in lines) {
            when {
                raw.startsWith("event: ") -> currentEvent = raw.removePrefix("event: ").trim()
                raw.startsWith("data: ") -> processDataLine(
                    event = currentEvent,
                    data = raw.removePrefix("data: ").trim(),
                    emitText = emitText,
                    thinkingBlocks = thinkingBlocks,
                    thinkingOpen = thinkingOpen,
                    toolUseBlocks = toolUseBlocks,
                    proseAcc = proseAcc,
                    thinkingStates = thinkingStates,
                    onFinishReason = { finishReason = it },
                    onStopDetails = { stopDetails = it },
                    onOutputTokens = { usageOutputTokens = it },
                    onInputTokens = { usageInputTokens = it },
                    onCacheRead = { usageCacheRead = it },
                    onCacheCreation = { usageCacheCreation = it },
                    onErrorClass = { errorClass = it },
                )
            }
        }

        val thinkingResult = thinkingStates.entries.sortedBy { it.key }.map {
            ParsedThinking(it.value.text.toString(), it.value.signature, redacted = it.value.redacted)
        }
        val toolUseResult = toolUseBlocks.entries.sortedBy { it.key }.map {
            ParsedToolUse(it.value.id, it.value.name, it.value.json.toString())
        }
        return Result(
            finishReason, usageOutputTokens, errorClass,
            usageInputTokens, usageCacheRead, usageCacheCreation,
            proseText = proseAcc.toString(),
            thinkingBlocks = thinkingResult,
            toolUseBlocks = toolUseResult,
            stopDetails = stopDetails,
        )
    }

    // ── Private helpers ────────────────────────────────────────────────────────

    @Suppress("LongParameterList")
    private fun processDataLine(
        event: String?,
        data: String,
        emitText: (String) -> Unit,
        thinkingBlocks: MutableSet<Int>,
        thinkingOpen: MutableSet<Int>,
        toolUseBlocks: MutableMap<Int, ToolUseState>,
        proseAcc: StringBuilder,
        thinkingStates: MutableMap<Int, ThinkingState>,
        onFinishReason: (String) -> Unit,
        onStopDetails: (String) -> Unit,
        onOutputTokens: (Int) -> Unit,
        onInputTokens: (Int) -> Unit,
        onCacheRead: (Int) -> Unit,
        onCacheCreation: (Int) -> Unit,
        onErrorClass: (String?) -> Unit,
    ) {
        when (event) {
            "content_block_start" -> handleBlockStart(data, thinkingBlocks, toolUseBlocks, thinkingStates)
            "content_block_delta" ->
                handleBlockDelta(data, emitText, thinkingBlocks, thinkingOpen, toolUseBlocks, proseAcc, thinkingStates)
            "content_block_stop" -> handleBlockStop(data, emitText, thinkingOpen)
            // message_start's usage lives on the nested `message` object, not the top-level frame.
            "message_start" -> decodeOrNull<SseFrame>(data)?.message?.usage?.let { u ->
                u.inputTokens?.let(onInputTokens)
                u.cacheReadInputTokens?.let(onCacheRead)
                u.cacheCreationInputTokens?.let(onCacheCreation)
            }
            "message_delta" ->
                handleMessageDelta(data, onFinishReason, onStopDetails, onOutputTokens, onCacheRead, onCacheCreation)
            "message_stop" -> handleMessageStop(toolUseBlocks, emitText)
            "error" -> onErrorClass(PROTOCOL.classifyStreamLine(data))
            // ping, unknown → ignored
        }
    }

    private fun handleBlockStart(
        data: String,
        thinkingBlocks: MutableSet<Int>,
        toolUseBlocks: MutableMap<Int, ToolUseState>,
        thinkingStates: MutableMap<Int, ThinkingState>,
    ) {
        decodeOrNull<SseFrame>(data)?.let { frame ->
            val idx = frame.index ?: return
            val block = frame.contentBlock ?: return
            when (block.type) {
                "thinking" -> {
                    thinkingBlocks.add(idx) // drives the live <thinking> wrapper (unchanged)
                    thinkingStates[idx] = ThinkingState(StringBuilder(), signature = null)
                }
                // Opaque payload arrives inline on content_block_start; no deltas follow.
                "redacted_thinking" ->
                    thinkingStates[idx] = ThinkingState(
                        StringBuilder(block.data ?: ""),
                        signature = null,
                        redacted = true,
                    )
                "tool_use" -> block.name?.let { name ->
                    toolUseBlocks[idx] = ToolUseState(block.id ?: "", name, StringBuilder())
                }
            }
        }
    }

    @Suppress("LongParameterList")
    private fun handleBlockDelta(
        data: String,
        emitText: (String) -> Unit,
        thinkingBlocks: MutableSet<Int>,
        thinkingOpen: MutableSet<Int>,
        toolUseBlocks: MutableMap<Int, ToolUseState>,
        proseAcc: StringBuilder,
        thinkingStates: MutableMap<Int, ThinkingState>,
    ) {
        decodeOrNull<SseFrame>(data)?.let { frame ->
            val idx = frame.index ?: return
            val delta = frame.delta ?: return
            when (delta.type) {
                "text_delta" -> {
                    emitText(delta.text ?: "") // live UI (unchanged)
                    proseAcc.append(delta.text ?: "") // structured prose accumulator
                }
                "thinking_delta" -> {
                    if (idx in thinkingBlocks && idx !in thinkingOpen) {
                        emitText("<thinking>")
                        thinkingOpen.add(idx)
                    }
                    emitText(delta.thinking ?: "")
                    thinkingStates[idx]?.text?.append(delta.thinking ?: "")
                }
                "signature_delta" ->
                    thinkingStates[idx]?.signature = delta.signature
                "input_json_delta" ->
                    toolUseBlocks[idx]?.json?.append(delta.partialJson ?: "")
            }
        }
    }

    private fun handleBlockStop(
        data: String,
        emitText: (String) -> Unit,
        thinkingOpen: MutableSet<Int>,
    ) {
        decodeOrNull<SseFrame>(data)?.let { frame ->
            val idx = frame.index ?: return
            if (idx in thinkingOpen) {
                emitText("</thinking>")
                thinkingOpen.remove(idx)
            }
        }
    }

    private fun handleMessageDelta(
        data: String,
        onFinishReason: (String) -> Unit,
        onStopDetails: (String) -> Unit,
        onOutputTokens: (Int) -> Unit,
        onCacheRead: (Int) -> Unit,
        onCacheCreation: (Int) -> Unit,
    ) {
        decodeOrNull<SseFrame>(data)?.let { frame ->
            frame.delta?.stopReason?.let(onFinishReason)
            // Raw JSON string; present only on refusal (guard: Anthropic omits it otherwise).
            frame.delta?.stopDetails?.let { onStopDetails(it.toString()) }
            frame.usage?.outputTokens?.let(onOutputTokens)
            frame.usage?.cacheReadInputTokens?.let(onCacheRead)
            frame.usage?.cacheCreationInputTokens?.let(onCacheCreation)
        }
    }

    private fun handleMessageStop(
        toolUseBlocks: Map<Int, ToolUseState>,
        emitText: (String) -> Unit,
    ) {
        for ((_, state) in toolUseBlocks) {
            val parsed = runCatching {
                LENIENT.parseToJsonElement(state.json.toString()).jsonObject
            }.getOrNull() ?: continue // tolerate malformed accumulated SSE JSON
            emitText(ToolUseXmlSerializer.toXml(state.name, parsed)) // collision guard propagates
        }
    }

    private inline fun <reified T> decodeOrNull(json: String): T? = runCatching {
        LENIENT.decodeFromJsonElement<T>(LENIENT.parseToJsonElement(json))
    }.getOrNull()
}
