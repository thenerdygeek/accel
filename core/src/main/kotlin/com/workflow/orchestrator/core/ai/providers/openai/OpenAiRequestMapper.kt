package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.ContentPart
import com.workflow.orchestrator.core.ai.dto.StreamOptions
import com.workflow.orchestrator.core.ai.dto.ToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

/**
 * Maps the neutral OpenAI-compatible [ChatMessage] / [ToolDefinition] history into an
 * [OpenAiChatRequest] for the OpenAI Chat Completions streaming endpoint (spec §6, requirement 1 —
 * the request-side tool serializer).
 *
 * Mapping rules (contrast with `AnthropicRequestMapper`, which hoists system + rewrites tool results
 * into content blocks):
 * 1. `system` messages stay **in** the `messages` array as `{role:"system", content:<string>}` —
 *    OpenAI has no top-level `system` field.
 * 2. `tool` messages map to `{role:"tool", tool_call_id, content}` (the OpenAI tool-result shape).
 * 3. `assistant` messages carry `content` (nullable) plus a `tool_calls[]` array reconstructed from
 *    [ChatMessage.toolCalls] — the OpenAI history shape for a prior tool-calling turn.
 * 4. `user` messages with [ChatMessage.parts] become a multimodal `content` **array**
 *    (`{type:"text"}` / `{type:"image_url", image_url:{url:"data:<mime>;base64,…"}}`); images are
 *    hydrated via the [imageBytes] resolver and silently skipped when it returns null (attachment not
 *    in this session — same tolerance as `AnthropicRequestMapper`). Text-only turns use a plain
 *    string `content`.
 * 5. `tools` are advertised natively (`tools:[{type:"function", function:{…}}]`) — the neutral
 *    [ToolDefinition] already IS that shape, so it is passed through unchanged. `tool_choice` is
 *    omitted, which OpenAI treats as the default `"auto"` when tools are present.
 */
object OpenAiRequestMapper {

    private val PARTS_JSON = Json { explicitNulls = false }

    /**
     * Builds an [OpenAiChatRequest] from the supplied conversation state.
     *
     * @param messages    Full conversation history (neutral OpenAI-compat roles).
     * @param tools       Tool definitions to advertise, or null/empty for a tool-free request.
     * @param model       Model id as the endpoint expects it (e.g. `"gpt-4o"`, `"llama3.1"`).
     * @param maxTokens   Optional output cap; omitted from the wire when null (OpenAI has no hard cap).
     * @param temperature Sampling temperature forwarded verbatim (OpenAI accepts it, unlike the
     *                    thinking-gated Anthropic path).
     * @param includeUsage When true, sets `stream_options:{include_usage:true}` so the trailing
     *                    usage-only frame is emitted (spec §6, requirement 3). Default true.
     * @param imageBytes  Resolver `sha256 → Pair(mediaType, base64)?`; null result skips the image.
     */
    fun build(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        model: String,
        maxTokens: Int?,
        temperature: Double,
        includeUsage: Boolean = true,
        imageBytes: (String) -> Pair<String, String>?,
    ): OpenAiChatRequest = OpenAiChatRequest(
        model = model,
        messages = messages.map { mapMessage(it, imageBytes) },
        tools = tools?.takeIf { it.isNotEmpty() },
        maxTokens = maxTokens,
        temperature = temperature,
        stream = true,
        streamOptions = if (includeUsage) StreamOptions(includeUsage = true) else null,
    )

    private fun mapMessage(
        msg: ChatMessage,
        imageBytes: (String) -> Pair<String, String>?,
    ): OpenAiRequestMessage = when (msg.role) {
        "tool" -> mapToolMessage(msg)
        "assistant" -> mapAssistantMessage(msg)
        else -> mapUserOrSystemMessage(msg, imageBytes)
    }

    /**
     * `tool` → `{role:"tool", tool_call_id, content}`. Prefers the flat OpenAI-shape fields
     * ([ChatMessage.toolCallId] + [ChatMessage.content]); falls back to the first native
     * `tool_result_blocks` entry so a resumed native session down-converts rather than dropping the
     * result (the full down-convert matrix is WS-2's concern — this is minimal tolerance).
     */
    private fun mapToolMessage(msg: ChatMessage): OpenAiRequestMessage {
        val block = msg.toolResultBlocks?.firstOrNull()
        return OpenAiRequestMessage(
            role = "tool",
            content = JsonPrimitive(msg.content ?: block?.content ?: ""),
            toolCallId = msg.toolCallId ?: block?.toolUseId,
        )
    }

    /** `assistant` → prose `content` (nullable) + reconstructed native `tool_calls[]`. */
    private fun mapAssistantMessage(msg: ChatMessage): OpenAiRequestMessage = OpenAiRequestMessage(
        role = "assistant",
        content = msg.content?.let { JsonPrimitive(it) },
        toolCalls = msg.toolCalls
            ?.map {
                OpenAiRequestToolCall(
                    id = it.id,
                    function = OpenAiRequestFunctionCall(it.function.name, it.function.arguments),
                )
            }
            ?.takeIf { it.isNotEmpty() },
    )

    /**
     * `user`/`system` (and any other role) → text or multimodal content. A [ChatMessage.parts] list
     * becomes an OpenAI content-parts array; otherwise a plain string.
     */
    private fun mapUserOrSystemMessage(
        msg: ChatMessage,
        imageBytes: (String) -> Pair<String, String>?,
    ): OpenAiRequestMessage {
        val content: JsonElement? = when {
            msg.parts != null -> PARTS_JSON.encodeToJsonElement(mapParts(msg.parts, imageBytes))
            msg.content != null -> JsonPrimitive(msg.content)
            else -> null
        }
        return OpenAiRequestMessage(role = msg.role, content = content)
    }

    private fun mapParts(
        parts: List<ContentPart>,
        imageBytes: (String) -> Pair<String, String>?,
    ): List<OpenAiContentPart> = parts.mapNotNull { part ->
        when (part) {
            is ContentPart.Text -> OpenAiContentPart.Text(part.text)
            is ContentPart.Image -> imageBytes(part.sha256)?.let { (mime, base64) ->
                OpenAiContentPart.ImageUrl(OpenAiImageUrl("data:$mime;base64,$base64"))
            }
        }
    }
}
