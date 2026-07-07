package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.TokenEstimator
import com.workflow.orchestrator.core.ai.dto.ChatCompletionResponse
import com.workflow.orchestrator.core.ai.dto.ChatMessage
import com.workflow.orchestrator.core.ai.dto.Choice
import com.workflow.orchestrator.core.ai.dto.StreamChoice
import com.workflow.orchestrator.core.ai.dto.StreamChunk
import com.workflow.orchestrator.core.ai.dto.StreamDelta
import com.workflow.orchestrator.core.ai.dto.ToolDefinition
import com.workflow.orchestrator.core.api.InternalApi
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import com.workflow.orchestrator.core.services.AttachmentReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import java.util.Base64

/**
 * [LlmBrain] implementation for the OpenAI Chat Completions dialect (spec §6). Mirrors
 * `AnthropicDirectBrain`'s contract — streaming callbacks, tool round-trip, cancellation, error
 * classification onto the shared [ErrorType] taxonomy — over the OpenAI stack
 * [OpenAiRequestMapper] → [OpenAiHttpTransport] → [OpenAiSseParser].
 *
 * WS-3-alpha internals only: config is **constructor-injected** ([modelId] + a transport; the
 * [create] convenience builds the real [OpenAiHttpClient] from `baseUrl`/`apiKey`/`model`). No
 * settings reads, no `ProviderRegistry` — the factory + registry wiring is WS-3-beta.
 *
 * **Progressive streaming, one bridge.** OpenAI's `chatStream` [onChunk] is `suspend` but the parser
 * is fed from the transport's non-suspend `onLine` callback. A single UNLIMITED
 * [kotlinx.coroutines.channels.Channel] bridges them: a producer coroutine runs `postStream`, feeding
 * each line into [OpenAiSseParser.feed] whose `onText` does a non-blocking `trySend` of a content
 * [StreamChunk]; the suspend consumer drains the channel, invoking [onChunk] as text streams in. The
 * producer's `finally` always closes the channel, so the consumer loop always ends — including on
 * abort. (This is simpler than the native brain's two-bridge design because the OpenAI parser is
 * push-fed, so there is no pull-`Sequence` to bridge.)
 *
 * **Cancellation.** The producer is held in [activeJob]; [interruptStream]/[cancelActiveRequest]
 * cancel it, cascading to the transport's in-flight OkHttp call via its `invokeOnCompletion` hook.
 */
@InternalApi
class OpenAiDirectBrain(
    override val modelId: String,
    private val http: OpenAiHttpTransport,
    private val attachmentReader: AttachmentReader = AttachmentReader.NONE,
    override var toolNameSet: Set<String> = emptySet(),
    override var paramNameSet: Set<String> = emptySet(),
) : LlmBrain {

    /** Sampling temperature forwarded to every request. OpenAI accepts it (no thinking gate). */
    override var temperature: Double = 0.0

    @Volatile
    private var activeJob: Job? = null

    override suspend fun chatStream(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        maxTokens: Int?,
        onChunk: suspend (StreamChunk) -> Unit,
    ): ApiResult<ChatCompletionResponse> = coroutineScope {
        val request = OpenAiRequestMapper.build(
            messages = messages,
            tools = tools,
            model = modelId,
            maxTokens = maxTokens,
            temperature = temperature,
            imageBytes = buildImageBytesLambda(),
        )

        val parser = OpenAiSseParser()
        val chunkChannel = Channel<StreamChunk>(Channel.UNLIMITED)
        var transportResult: ApiResult<Unit> = ApiResult.Success(Unit)

        val producer = launch(Dispatchers.IO) {
            try {
                transportResult = http.postStream(request) { line ->
                    parser.feed(line) { text ->
                        val delta = StreamDelta(content = text)
                        chunkChannel.trySend(StreamChunk(choices = listOf(StreamChoice(delta = delta))))
                    }
                }
            } finally {
                chunkChannel.close()
            }
        }
        activeJob = producer

        for (chunk in chunkChannel) {
            onChunk(chunk)
        }
        producer.join()

        val transport = transportResult
        if (transport is ApiResult.Error) return@coroutineScope transport

        val r = parser.result()
        r.streamError?.let { err ->
            val detail = err.message ?: err.type ?: "unknown"
            return@coroutineScope ApiResult.Error(classifyStreamError(err), "OpenAI stream error: $detail")
        }

        ApiResult.Success(
            ChatCompletionResponse(
                id = "openai-direct",
                choices = listOf(
                    Choice(
                        index = 0,
                        message = ChatMessage(
                            role = r.role,
                            content = r.proseText.ifBlank { null },
                            toolCalls = r.toolCalls.ifEmpty { null },
                        ),
                        finishReason = mapFinishReason(r.finishReason, r.toolCalls.isNotEmpty()),
                    ),
                ),
                usage = r.usage,
            ),
        )
    }

    /**
     * Non-streaming fallback: delegates to [chatStream] with a no-op [onChunk]. The transport is
     * streaming-only; we don't add a second non-streaming HTTP path (mirrors `AnthropicDirectBrain`).
     */
    override suspend fun chat(
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>?,
        maxTokens: Int?,
        toolChoice: JsonElement?,
    ): ApiResult<ChatCompletionResponse> = chatStream(messages, tools, maxTokens) { /* no-op */ }

    override fun estimateTokens(text: String): Int = TokenEstimator.estimate(text)

    override fun interruptStream() {
        activeJob?.cancel()
    }

    override fun cancelActiveRequest() {
        activeJob?.cancel()
    }

    /**
     * Reconciles OpenAI's `finish_reason` with the loop's finish semantics. OpenAI's `"stop"` /
     * `"length"` / `"tool_calls"` already ARE the loop's vocabulary and pass through unchanged; a
     * `"content_filter"` also passes through (the loop treats an unknown reason as a terminal stop).
     * The one fix-up: OpenAI-compatible locals (Ollama / vLLM) sometimes report `"stop"` — or omit
     * `finish_reason` — on a turn that actually carried tool calls, so we promote to `"tool_calls"`
     * whenever calls were parsed, ensuring the loop dispatches them.
     */
    private fun mapFinishReason(raw: String?, hasToolCalls: Boolean): String? = when {
        hasToolCalls && (raw == null || raw == "stop") -> "tool_calls"
        else -> raw
    }

    private fun classifyStreamError(err: OpenAiError): ErrorType {
        val overflow = err.code == "context_length_exceeded" ||
            (err.message?.contains("context length", ignoreCase = true) == true)
        return if (overflow) ErrorType.CONTEXT_LENGTH_EXCEEDED else ErrorType.SERVER_ERROR
    }

    /**
     * Builds the `imageBytes` resolver [OpenAiRequestMapper.build] expects: `sha256 → (mediaType,
     * base64)?`, resolving bytes + extension through the session's [AttachmentReader] and
     * base64-encoding with the standard encoder. Null when no attachment matches (text-only or an
     * image from a different session) — the mapper then skips the image part.
     */
    private fun buildImageBytesLambda(): (String) -> Pair<String, String>? {
        return fun(sha256: String): Pair<String, String>? {
            val bytes = attachmentReader.readBytes(sha256) ?: return null
            val ext = attachmentReader.findExtension(sha256) ?: return null
            return extToMime(ext) to Base64.getEncoder().encodeToString(bytes)
        }
    }

    companion object {
        /**
         * Convenience factory building the real proxy-aware [OpenAiHttpClient] from the injected
         * endpoint config — the seam WS-3-beta's `OpenAiProviderFactory` will call.
         */
        fun create(
            baseUrl: String,
            apiKey: String,
            model: String,
            toolNames: Set<String> = emptySet(),
            paramNames: Set<String> = emptySet(),
            attachmentReader: AttachmentReader = AttachmentReader.NONE,
        ): OpenAiDirectBrain = OpenAiDirectBrain(
            modelId = model,
            http = OpenAiHttpClient(baseUrl = baseUrl, apiKey = apiKey),
            attachmentReader = attachmentReader,
            toolNameSet = toolNames,
            paramNameSet = paramNames,
        )

        /** Reverse-maps a stored file extension to an IANA media type (mirrors `AttachmentStore`). */
        internal fun extToMime(ext: String): String = when (ext.lowercase()) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            else -> "application/octet-stream"
        }
    }
}
