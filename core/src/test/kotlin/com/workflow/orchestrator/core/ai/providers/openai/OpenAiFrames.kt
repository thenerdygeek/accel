package com.workflow.orchestrator.core.ai.providers.openai

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Builders for OpenAI Chat Completions SSE frames, matching the mock `OpenAiSseSerializer`'s exact
 * wire shapes. Shared by [OpenAiSseParserTest] and [OpenAiDirectBrainTest] so both drive the parser
 * against the same oracle. Building frames from short calls (rather than giant literals) keeps every
 * source line readable.
 */
internal object OpenAiFrames {

    private fun choiceFrame(finish: String? = null, delta: JsonObjectBuilder.() -> Unit = {}): String =
        buildJsonObject {
            putJsonArray("choices") {
                addJsonObject {
                    put("index", 0)
                    putJsonObject("delta", delta)
                    put("finish_reason", finish?.let { JsonPrimitive(it) } ?: JsonNull)
                }
            }
        }.toString()

    /** Opening frame establishing the assistant role. */
    fun role(): String = choiceFrame { put("role", "assistant") }

    /** A `delta.content` text chunk. */
    fun content(text: String): String = choiceFrame { put("content", text) }

    /** The terminal frame carrying `finish_reason` and an empty delta. */
    fun finish(reason: String): String = choiceFrame(finish = reason)

    /** First frame of a streamed tool call — id + name (+ optional initial [args] fragment). */
    fun toolStart(index: Int, id: String, name: String, args: String = ""): String =
        choiceFrame { toolCallEntry(index, id, name, args) }

    /** Like [toolStart] but omits `id` — a local model that never sends one. */
    fun toolStartNoId(index: Int, name: String, args: String = ""): String =
        choiceFrame { toolCallEntry(index, null, name, args) }

    /** A continuation frame carrying only an `arguments` [fragment] for [index]. */
    fun toolArgs(index: Int, fragment: String): String =
        choiceFrame {
            putJsonArray("tool_calls") {
                addJsonObject {
                    put("index", index)
                    putJsonObject("function") { put("arguments", fragment) }
                }
            }
        }

    /** The trailing usage-only frame (empty choices), gated by `stream_options.include_usage`. */
    fun usage(prompt: Int, completion: Int): String =
        buildJsonObject {
            putJsonArray("choices") {}
            putJsonObject("usage") {
                put("prompt_tokens", prompt)
                put("completion_tokens", completion)
                put("total_tokens", prompt + completion)
            }
        }.toString()

    /** An in-band error frame (some gateways signal a mid-stream failure on HTTP 200). */
    fun error(message: String, type: String, code: String? = null): String =
        buildJsonObject {
            putJsonObject("error") {
                put("message", message)
                put("type", type)
                code?.let { put("code", it) }
            }
        }.toString()

    /** Frames → a single SSE body (blank-line separated) terminated by the `[DONE]` sentinel. */
    fun body(vararg frames: String): String =
        frames.joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"

    /** Frames → the raw line list a real transport delivers (`data:` line + blank separator). */
    fun lines(vararg frames: String): List<String> =
        frames.flatMap { listOf("data: $it", "") } + listOf("data: [DONE]", "")

    private fun JsonObjectBuilder.toolCallEntry(index: Int, id: String?, name: String, args: String) {
        putJsonArray("tool_calls") {
            addJsonObject {
                put("index", index)
                id?.let { put("id", it) }
                put("type", "function")
                putJsonObject("function") {
                    put("name", name)
                    put("arguments", args)
                }
            }
        }
    }
}
