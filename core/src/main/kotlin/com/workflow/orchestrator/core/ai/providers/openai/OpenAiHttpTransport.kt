package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.model.ApiResult

/**
 * Transport abstraction for the OpenAI Chat Completions streaming endpoint — the direct sibling of
 * `AnthropicHttpTransport`.
 *
 * Separating the interface from [OpenAiHttpClient] lets [OpenAiDirectBrain] receive a fake transport
 * in unit tests (hand-built SSE streams) without a real HTTP client, and lets WS-3-beta's factory
 * inject an alternate transport for Azure/gateway host quirks.
 */
interface OpenAiHttpTransport {

    /**
     * POSTs [request] to `{baseUrl}/v1/chat/completions` and streams the raw SSE response lines by
     * invoking [onLine] for each line received (including blank separators and the `data:` prefix —
     * callers feed them unchanged into [OpenAiSseParser]).
     *
     * Returns [ApiResult.Success] (Unit) when the stream is fully consumed, or [ApiResult.Error] with
     * a classified [com.workflow.orchestrator.core.model.ErrorType] on any HTTP or network failure.
     */
    suspend fun postStream(
        request: OpenAiChatRequest,
        onLine: (String) -> Unit,
    ): ApiResult<Unit>
}
