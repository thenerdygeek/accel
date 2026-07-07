package com.workflow.orchestrator.mockserver.sourcegraph

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.Turn
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.contentFragments
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Renders one [Turn] to the OpenAI-compatible SSE shape consumed by `SourcegraphChatClient`
 * (`POST /.api/llm/chat/completions`, `stream:true`).
 *
 * The plugin accumulates `choices[].delta.content` and extracts tool calls from that text via
 * `AssistantMessageParser` (XML-in-content). So tool calls are emitted as XML inside `delta.content`;
 * native `delta.tool_calls` frames are ALSO emitted to match a real Sourcegraph gateway's documented
 * shape, but the current plugin ignores them. `finish_reason` follows, then — only when the request
 * opted in via `stream_options.include_usage` — a final `usage` chunk, then the `data: [DONE]` sentinel.
 */
object OpenAiSseSerializer {

    /**
     * Each element is a complete SSE event (ends with a blank line); the route flushes per event.
     *
     * [includeUsage] mirrors the real API: the trailing usage-only chunk (step 5) is only sent when
     * the request set `stream_options: {"include_usage": true}`; defaults to `true` here for direct
     * (non-route) callers such as tests.
     */
    fun frames(turn: Turn, model: String, id: String, includeUsage: Boolean = true): List<String> {
        val created = System.currentTimeMillis() / 1000
        val frames = mutableListOf<String>()

        fun dataFrame(buildChoicesAndUsage: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String {
            val obj = buildJsonObject {
                put("id", id)
                put("object", "chat.completion.chunk")
                put("created", created)
                put("model", model)
                buildChoicesAndUsage()
            }
            return "data: $obj\n\n"
        }

        /** One `delta.tool_calls[0]` frame for tool [index], with the caller supplying its fields. */
        fun toolCallFrame(index: Int, buildEntry: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): String =
            dataFrame {
                putJsonArray("choices") {
                    addJsonObject {
                        put("index", 0)
                        putJsonObject("delta") {
                            putJsonArray("tool_calls") {
                                addJsonObject {
                                    put("index", index)
                                    buildEntry()
                                }
                            }
                        }
                        put("finish_reason", JsonNull)
                    }
                }
            }

        // 1. Opening frame establishes the assistant role.
        frames += dataFrame {
            putJsonArray("choices") {
                addJsonObject {
                    put("index", 0)
                    putJsonObject("delta") { put("role", "assistant") }
                    put("finish_reason", JsonNull)
                }
            }
        }

        // 2. Text / thinking / tool-call XML — one content chunk per fragment.
        turn.contentFragments().forEach { fragment ->
            frames += dataFrame {
                putJsonArray("choices") {
                    addJsonObject {
                        put("index", 0)
                        putJsonObject("delta") { put("content", fragment) }
                        put("finish_reason", JsonNull)
                    }
                }
            }
        }

        // 3. Native tool_calls frames (belt-and-suspenders; current plugin parses the XML above).
        //    Real OpenAI streams `function.arguments` incrementally, grouped by `index`: one frame
        //    carrying id+type+function.name (arguments:""), then N more carrying argument fragments
        //    only. Turn.OPENAI_ARGS_SINGLE_FRAME (0) restores the old single-frame-per-call shape.
        turn.toolCalls.forEachIndexed { i, tc ->
            if (turn.openAiArgChunkSize <= Turn.OPENAI_ARGS_SINGLE_FRAME) {
                frames += toolCallFrame(i) {
                    put("id", "call_mock_$i")
                    put("type", "function")
                    putJsonObject("function") {
                        put("name", tc.name)
                        put("arguments", tc.argumentsJson)
                    }
                }
            } else {
                frames += toolCallFrame(i) {
                    put("id", "call_mock_$i")
                    put("type", "function")
                    putJsonObject("function") {
                        put("name", tc.name)
                        put("arguments", "")
                    }
                }
                tc.argumentsJson.chunked(turn.openAiArgChunkSize).forEach { fragment ->
                    frames += toolCallFrame(i) {
                        putJsonObject("function") { put("arguments", fragment) }
                    }
                }
            }
        }

        // 4. Finish frame.
        frames += dataFrame {
            putJsonArray("choices") {
                addJsonObject {
                    put("index", 0)
                    putJsonObject("delta") {}
                    put("finish_reason", turn.finishReason)
                }
            }
        }

        // 5. Final usage frame — OpenAI sends usage with empty choices ONLY when the request set
        //    stream_options.include_usage; the route parses that flag and passes it in as [includeUsage].
        if (includeUsage) {
            frames += dataFrame {
                putJsonArray("choices") {}
                putJsonObject("usage") {
                    put("prompt_tokens", turn.usage.promptTokens)
                    put("completion_tokens", turn.usage.completionTokens)
                    put("total_tokens", turn.usage.totalTokens)
                }
            }
        }

        // 6. Sentinel.
        frames += "data: [DONE]\n\n"
        return frames
    }

    /** Convenience: the full SSE body as one string (used by tests). */
    fun serialize(turn: Turn, model: String, id: String = "chatcmpl-mock", includeUsage: Boolean = true): String =
        frames(turn, model, id, includeUsage).joinToString("")
}
