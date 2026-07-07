package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.api.InternalApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Request-side wire DTOs for the OpenAI Chat Completions dialect (`POST {baseUrl}/v1/chat/completions`,
 * `stream:true`) — the shape shared by OpenAI, Azure OpenAI, Ollama, LM Studio, vLLM, and
 * OpenAI-compatible gateways (spec §6).
 *
 * **Deliberate reuse (not duplicated here).** The response/streaming shapes are the neutral loop
 * vocabulary in `core/ai/dto/` and are consumed verbatim, exactly as the Anthropic provider reuses
 * them:
 *  - streaming frames → [com.workflow.orchestrator.core.ai.dto.StreamChunk] /
 *    `StreamChoice` / `StreamDelta` / `StreamToolCallDelta` / `StreamFunctionDelta`
 *    (already the exact OpenAI `choices[].delta.tool_calls[index]` shape),
 *  - final response → [com.workflow.orchestrator.core.ai.dto.ChatCompletionResponse] /
 *    `Choice` / `ChatMessage` / `ToolCall` / `UsageInfo` (the [com.workflow.orchestrator.core.ai.LlmBrain]
 *    contract types the loop reads),
 *  - request tool defs → [com.workflow.orchestrator.core.ai.dto.ToolDefinition] (already the OpenAI
 *    `{type:"function", function:{name,description,parameters}}` shape),
 *  - usage opt-in → [com.workflow.orchestrator.core.ai.dto.StreamOptions].
 *
 * Only the **request messages** get bespoke DTOs, because OpenAI's multimodal `content` is a
 * string-OR-parts union that the neutral flat `ChatMessage.content: String?` + `parts` sibling cannot
 * express on the wire ([OpenAiRequestMessage.content] is a [JsonElement] the mapper fills with either a
 * `JsonPrimitive` string or a content-parts `JsonArray`), and the **error envelope**, which has no
 * neutral equivalent (used to classify HTTP error bodies + in-band stream error frames).
 *
 * `@InternalApi`: WS-3-alpha internals, no registry/factory wiring yet (that is WS-3-beta).
 */
@InternalApi
@Serializable
data class OpenAiChatRequest(
    val model: String,
    val messages: List<OpenAiRequestMessage>,
    val tools: List<com.workflow.orchestrator.core.ai.dto.ToolDefinition>? = null,
    @SerialName("tool_choice") val toolChoice: JsonElement? = null,
    val temperature: Double = 0.0,
    @SerialName("max_tokens") val maxTokens: Int? = null,
    val stream: Boolean = true,
    @SerialName("stream_options") val streamOptions: com.workflow.orchestrator.core.ai.dto.StreamOptions? = null,
)

/**
 * One request message in the OpenAI dialect.
 *
 * [content] is a `JsonElement` because OpenAI's content is a union: a plain string for text-only
 * turns, or an array of `{type:"text"|"image_url", …}` parts for multimodal turns. The mapper builds
 * the right element ([OpenAiRequestMapper]); the DTO stays a single field so it serializes to the
 * exact wire shape either way. Null (assistant-with-tool_calls, no prose) is omitted by
 * `explicitNulls=false`.
 */
@Serializable
data class OpenAiRequestMessage(
    val role: String,
    val content: JsonElement? = null,
    @SerialName("tool_calls") val toolCalls: List<OpenAiRequestToolCall>? = null,
    @SerialName("tool_call_id") val toolCallId: String? = null,
    val name: String? = null,
)

/** An assistant turn's replayed tool call in request history (mirrors the OpenAI response shape). */
@Serializable
data class OpenAiRequestToolCall(
    val id: String,
    val type: String = "function",
    val function: OpenAiRequestFunctionCall,
)

@Serializable
data class OpenAiRequestFunctionCall(
    val name: String,
    /** Tool arguments as a JSON **string** (OpenAI serializes function arguments as an escaped string). */
    val arguments: String,
)

/**
 * A single multimodal content part. Closed polymorphism over the `type` discriminator (kotlinx's
 * default class-discriminator key is `type`, which is exactly OpenAI's field), mirroring the neutral
 * `core/ai/dto/ContentPart` pattern — so `text` → `{"type":"text","text":…}` and `image_url` →
 * `{"type":"image_url","image_url":{"url":…}}`.
 */
@Serializable
sealed interface OpenAiContentPart {

    @Serializable
    @SerialName("text")
    data class Text(val text: String) : OpenAiContentPart

    @Serializable
    @SerialName("image_url")
    data class ImageUrl(@SerialName("image_url") val imageUrl: OpenAiImageUrl) : OpenAiContentPart
}

/** The `image_url` object; [url] carries a `data:<mime>;base64,<payload>` URI for inline images. */
@Serializable
data class OpenAiImageUrl(val url: String)

/**
 * OpenAI error body envelope — `{"error":{"message","type","code","param"}}`. Parsed from a non-2xx
 * HTTP body (to enrich the classified [com.workflow.orchestrator.core.model.ApiResult.Error] message)
 * and from an in-band `data: {"error":…}` stream frame (some gateways/Azure surface a mid-stream
 * failure this way instead of an HTTP status). No neutral equivalent exists, so it lives here.
 */
@Serializable
data class OpenAiErrorEnvelope(val error: OpenAiError? = null)

@Serializable
data class OpenAiError(
    val message: String? = null,
    val type: String? = null,
    val code: String? = null,
    val param: String? = null,
)
