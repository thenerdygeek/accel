package com.workflow.orchestrator.mockserver.anthropic

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.Turn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive

/**
 * Renders one dialect-agnostic [Turn] to the Anthropic Messages-API SSE event stream that the
 * plugin's `AnthropicSseParser` consumes. Block-index discipline matters: the parser keys tool/
 * thinking state by `content_block` `index`, so blocks are emitted at successive indices —
 * text (if any) → thinking (if any) → tool_use[i]. tool_use ids/signatures/stop_details/cache
 * tokens are SYNTHESIZED here (the shared [Turn] model does not carry them).
 */
object AnthropicSseSerializer {

    /** Sentinel prefix on Turn.thinking that makes the serializer emit a `redacted_thinking` block. */
    const val REDACTED_PREFIX = "REDACTED:"

    /** Streamed-text chunk size (small deltas so progressive rendering is observable), matching the real wire. */
    private const val CHUNK_SIZE = 24

    private val JSON = Json.Default

    private fun esc(s: String): String = JSON.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(s))

    /** Each element is a complete SSE event (event: + data: + blank line). */
    // The frames below embed real-wire Anthropic JSON templates verbatim on single lines so the shape
    // stays byte-faithful (line-wrapping or dropping fields would hurt the wire fidelity this mock
    // exists to provide); the two ktlint wrapping rules are therefore suppressed for this function only.
    @Suppress("MaximumLineLength", "ArgumentListWrapping")
    fun frames(
        turn: Turn,
        model: String,
        inputTokens: Int = turn.usage.promptTokens,
        cacheReadTokens: Int = 0,
        cacheCreationTokens: Int = 0,
    ): List<String> {
        val out = mutableListOf<String>()
        fun ev(name: String, data: String) { out += "event: $name\ndata: $data\n\n" }

        ev(
            "message_start",
            """{"type":"message_start","message":{"id":"msg_mock_1","model":"$model",""" +
                """"usage":{"input_tokens":$inputTokens,"cache_read_input_tokens":$cacheReadTokens,""" +
                """"cache_creation_input_tokens":$cacheCreationTokens}}}""",
        )

        var index = 0

        // 1. Assistant prose text (one text block streamed in chunks).
        val prose = turn.textChunks.joinToString("").ifBlank { null }
        if (prose != null) {
            ev("content_block_start", """{"type":"content_block_start","index":$index,"content_block":{"type":"text","text":""}}""")
            prose.chunked(CHUNK_SIZE).forEach { piece ->
                ev("content_block_delta", """{"type":"content_block_delta","index":$index,"delta":{"type":"text_delta","text":${esc(piece)}}}""")
            }
            ev("content_block_stop", """{"type":"content_block_stop","index":$index}""")
            index++
        }

        // 2. Thinking block. A `REDACTED:` sentinel prefix on turn.thinking emits a
        // `redacted_thinking` block (opaque `data`, no deltas — matches the real wire
        // {"type":"redacted_thinking","data":"…"}); otherwise a normal thinking block with a
        // synthesized signature_delta. The sentinel keeps the shared Turn model unextended.
        turn.thinking?.takeIf { it.isNotBlank() }?.let { think ->
            if (think.startsWith(REDACTED_PREFIX)) {
                val data = think.removePrefix(REDACTED_PREFIX)
                ev("content_block_start", """{"type":"content_block_start","index":$index,"content_block":{"type":"redacted_thinking","data":${esc(data)}}}""")
                ev("content_block_stop", """{"type":"content_block_stop","index":$index}""")
            } else {
                ev("content_block_start", """{"type":"content_block_start","index":$index,"content_block":{"type":"thinking","thinking":""}}""")
                think.chunked(CHUNK_SIZE).forEach { piece ->
                    ev("content_block_delta", """{"type":"content_block_delta","index":$index,"delta":{"type":"thinking_delta","thinking":${esc(piece)}}}""")
                }
                ev("content_block_delta", """{"type":"content_block_delta","index":$index,"delta":{"type":"signature_delta","signature":"mocksig-$index"}}""")
                ev("content_block_stop", """{"type":"content_block_stop","index":$index}""")
            }
            index++
        }

        // 3. tool_use blocks (2+ = parallel), each with a distinct index + id.
        turn.toolCalls.forEachIndexed { i, tc ->
            ev(
                "content_block_start",
                """{"type":"content_block_start","index":$index,"content_block":{"type":"tool_use","id":"toolu_mock_$i","name":${esc(tc.name)}}}""",
            )
            // Stream the JSON args as partial_json (single fragment is a valid stream).
            ev("content_block_delta", """{"type":"content_block_delta","index":$index,"delta":{"type":"input_json_delta","partial_json":${esc(tc.argumentsJson)}}}""")
            ev("content_block_stop", """{"type":"content_block_stop","index":$index}""")
            index++
        }

        // 4. message_delta with the mapped stop_reason (+ stop_details on refusal) and output usage.
        val stopReason = mapStopReason(turn.finishReason)
        val stopDetails = if (stopReason == "refusal") ""","stop_details":{"type":"refusal"}""" else ""
        ev(
            "message_delta",
            """{"type":"message_delta","delta":{"stop_reason":"$stopReason"$stopDetails},""" +
                """"usage":{"output_tokens":${turn.usage.completionTokens},"cache_read_input_tokens":$cacheReadTokens,""" +
                """"cache_creation_input_tokens":$cacheCreationTokens}}""",
        )
        ev("message_stop", """{"type":"message_stop"}""")
        return out
    }

    fun serialize(
        turn: Turn,
        model: String,
        inputTokens: Int = turn.usage.promptTokens,
        cacheReadTokens: Int = 0,
        cacheCreationTokens: Int = 0,
    ): String = frames(turn, model, inputTokens, cacheReadTokens, cacheCreationTokens).joinToString("")

    /** Map the dialect-agnostic finishReason to an Anthropic stop_reason (native values pass through). */
    private fun mapStopReason(finishReason: String): String = when (finishReason) {
        Turn.FINISH_TOOL_CALLS -> "tool_use"
        Turn.FINISH_STOP -> "end_turn"
        Turn.FINISH_LENGTH -> "max_tokens"
        // Native Anthropic stop_reasons authored directly in custom scenarios pass through.
        "tool_use", "end_turn", "max_tokens", "refusal", "pause_turn",
        "model_context_window_exceeded" -> finishReason
        else -> "end_turn"
    }
}
