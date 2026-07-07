package com.workflow.orchestrator.core.ai.providers.openai

import com.intellij.openapi.diagnostic.Logger
import com.workflow.orchestrator.core.http.IdeProxy
import com.workflow.orchestrator.core.http.IdeTrust
import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.SocketTimeoutException
import java.time.Duration
import kotlin.coroutines.coroutineContext

/**
 * Proxy-aware OkHttp transport for the OpenAI Chat Completions streaming endpoint — the structural
 * sibling of `AnthropicHttpClient`.
 *
 * Built on the `:web` triad ([IdeProxy]/[IdeTrust]) so it honours corporate SSL-inspection CAs and
 * IDE-configured proxies, and intentionally isolated from
 * [com.workflow.orchestrator.core.http.HttpClientFactory] (LLM traffic must not share the shared
 * connection pool / interceptor chain).
 *
 * Wire-format contract:
 * - Serialises [OpenAiChatRequest] with `Json { explicitNulls = false; encodeDefaults = true }` so
 *   `stream:true` + `temperature` are always present while null fields (`tools`, `max_tokens`,
 *   `tool_call_id`, …) are omitted rather than emitted as `null`.
 * - Auth: `Authorization: Bearer <apiKey>` (the standard OpenAI / Ollama / vLLM / LM Studio scheme;
 *   Azure's `api-key` header variant is a WS-3-beta host refinement).
 * - Endpoint: `{baseUrl}/v1/chat/completions` (POST). [baseUrl] is used verbatim after a trailing
 *   `/` trim, so a gateway base that already includes `/v1` should be configured WITHOUT it.
 *
 * Error mapping (non-2xx), classified onto the shared [ErrorType] taxonomy:
 * - 429 → [ErrorType.RATE_LIMITED] (Retry-After seconds → retryAfterMs)
 * - 413, or any body signalling a context-length overflow → [ErrorType.CONTEXT_LENGTH_EXCEEDED]
 * - 400 → [ErrorType.VALIDATION_ERROR]
 * - 401 → [ErrorType.AUTH_FAILED]
 * - 403 → [ErrorType.FORBIDDEN]
 * - 404 → [ErrorType.NOT_FOUND]
 * - other 4xx → [ErrorType.VALIDATION_ERROR]; 5xx → [ErrorType.SERVER_ERROR]
 * - [SocketTimeoutException] → [ErrorType.TIMEOUT]; [IOException] → [ErrorType.NETWORK_ERROR]
 */
class OpenAiHttpClient(
    baseUrl: String,
    private val apiKey: String,
    connectTimeoutSeconds: Long = 30,
    readTimeoutSeconds: Long = 180,
) : OpenAiHttpTransport {

    private val log = Logger.getInstance(OpenAiHttpClient::class.java)

    private val endpoint = "${baseUrl.trimEnd('/')}/v1/chat/completions"

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(Duration.ofSeconds(connectTimeoutSeconds))
        .readTimeout(Duration.ofSeconds(readTimeoutSeconds))
        .proxySelector(IdeProxy.selector())
        .proxyAuthenticator(IdeProxy.proxyAuthenticator())
        .let { IdeTrust.applyTo(it) }
        .build()

    /** Drops null fields; keeps defaults so `stream`/`temperature` are always on the wire. */
    private val wireJson = Json {
        explicitNulls = false
        encodeDefaults = true
    }

    /** Lenient parse of the OpenAI error body (best-effort message enrichment / overflow detection). */
    private val errorJson = Json { ignoreUnknownKeys = true }

    @OptIn(InternalCoroutinesApi::class)
    override suspend fun postStream(
        request: OpenAiChatRequest,
        onLine: (String) -> Unit,
    ): ApiResult<Unit> = withContext(Dispatchers.IO) {
        val bodyJson = wireJson.encodeToString(OpenAiChatRequest.serializer(), request)

        val httpRequest = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $apiKey")
            .header("content-type", "application/json")
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = client.newCall(httpRequest)
        // Propagate coroutine cancellation to OkHttp so the brain's interruptStream() /
        // cancelActiveRequest() abort the in-flight call instead of blocking up to readTimeout.
        coroutineContext[Job]?.invokeOnCompletion(onCancelling = true) { cause -> if (cause != null) call.cancel() }

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: ""
                    log.debug("[OpenAiHttpClient] Non-2xx response: ${response.code}")
                    return@withContext mapHttpError(response.code, errorBody, response)
                }

                // readUtf8Line() handles LF and CRLF; source() is already buffered.
                response.body?.source()?.let { source ->
                    while (!source.exhausted()) {
                        coroutineContext.ensureActive() // stop promptly if cancelled
                        val line = source.readUtf8Line() ?: break
                        onLine(line)
                    }
                }
                ApiResult.Success(Unit)
            }
        } catch (e: SocketTimeoutException) {
            log.debug("[OpenAiHttpClient] Timeout: ${e.message}")
            ApiResult.Error(ErrorType.TIMEOUT, "Request timed out: ${e.message}", cause = e)
        } catch (e: IOException) {
            log.debug("[OpenAiHttpClient] IO error: ${e.message}")
            ApiResult.Error(ErrorType.NETWORK_ERROR, "Network error: ${e.message}", cause = e)
        }
    }

    private fun mapHttpError(statusCode: Int, body: String, response: Response): ApiResult.Error {
        val parsed = runCatching { errorJson.decodeFromString(OpenAiErrorEnvelope.serializer(), body) }
            .getOrNull()?.error
        val detail = parsed?.message ?: body.take(MAX_ERROR_BODY_CHARS)
        val message = "HTTP $statusCode: $detail"

        // A context-length overflow can arrive as a 400 (not only 413); detect it off the error body
        // so the loop's compaction path fires either way rather than degrading to a generic validation error.
        if (statusCode == HTTP_PAYLOAD_TOO_LARGE || looksLikeContextOverflow(parsed, body)) {
            return ApiResult.Error(ErrorType.CONTEXT_LENGTH_EXCEEDED, message)
        }
        return when (statusCode) {
            HTTP_TOO_MANY_REQUESTS ->
                ApiResult.Error(ErrorType.RATE_LIMITED, message, retryAfterMs = parseRetryAfter(response))
            HTTP_BAD_REQUEST -> ApiResult.Error(ErrorType.VALIDATION_ERROR, message)
            HTTP_UNAUTHORIZED -> ApiResult.Error(ErrorType.AUTH_FAILED, message)
            HTTP_FORBIDDEN -> ApiResult.Error(ErrorType.FORBIDDEN, message)
            HTTP_NOT_FOUND -> ApiResult.Error(ErrorType.NOT_FOUND, message)
            in HTTP_SERVER_ERROR_RANGE -> ApiResult.Error(ErrorType.SERVER_ERROR, message)
            else -> ApiResult.Error(ErrorType.VALIDATION_ERROR, message)
        }
    }

    private fun looksLikeContextOverflow(error: OpenAiError?, body: String): Boolean {
        if (error?.code == "context_length_exceeded") return true
        val haystack = (error?.message ?: body)
        return CONTEXT_OVERFLOW_MARKERS.any { haystack.contains(it, ignoreCase = true) }
    }

    /** Parses `Retry-After` (delta-seconds) into milliseconds, or null if absent/invalid. */
    private fun parseRetryAfter(response: Response): Long? =
        response.header("Retry-After")?.trim()?.toLongOrNull()?.let { it * MILLIS_PER_SECOND }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        const val HTTP_BAD_REQUEST = 400
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        const val HTTP_PAYLOAD_TOO_LARGE = 413
        const val HTTP_TOO_MANY_REQUESTS = 429
        val HTTP_SERVER_ERROR_RANGE = 500..599

        const val MILLIS_PER_SECOND = 1_000L
        const val MAX_ERROR_BODY_CHARS = 500

        val CONTEXT_OVERFLOW_MARKERS = listOf(
            "context_length_exceeded",
            "context length",
            "maximum context",
            "reduce the length",
        )
    }
}
