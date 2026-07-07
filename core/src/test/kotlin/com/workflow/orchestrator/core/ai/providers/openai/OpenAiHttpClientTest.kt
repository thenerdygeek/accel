package com.workflow.orchestrator.core.ai.providers.openai

import com.workflow.orchestrator.core.model.ApiResult
import com.workflow.orchestrator.core.model.ErrorType
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.test.assertIs

/**
 * Behavioural tests for [OpenAiHttpClient] using MockWebServer (headless-safe, like
 * `AnthropicHttpClientTest`). Covers the request shape (Bearer auth, `/v1/chat/completions` path),
 * SSE delivery, and the HTTP-status → [ErrorType] classification the loop relies on.
 */
class OpenAiHttpClientTest {

    private fun minimalRequest() = OpenAiChatRequest(
        model = "gpt-4o",
        messages = listOf(OpenAiRequestMessage(role = "user", content = JsonPrimitive("hi"))),
        maxTokens = 100,
    )

    private fun client(server: MockWebServer) =
        OpenAiHttpClient(baseUrl = server.url("").toString().trimEnd('/'), apiKey = "sk-test-key")

    private fun withServer(response: MockResponse, block: suspend (MockWebServer) -> Unit) = runTest {
        val server = MockWebServer()
        server.enqueue(response)
        server.start()
        try {
            block(server)
        } finally {
            server.shutdown()
        }
    }

    private fun error(code: Int, type: String, message: String = "err") = MockResponse()
        .setResponseCode(code)
        .setBody("""{"error":{"message":"$message","type":"$type"}}""")

    @Test
    fun `constructs headless and is an OpenAiHttpTransport`() {
        assertIs<OpenAiHttpTransport>(OpenAiHttpClient("https://api.openai.com", "k"))
    }

    @Test
    fun `posts Bearer auth to the v1 chat completions path`() = withServer(
        MockResponse().setResponseCode(200).setBody("data: [DONE]\n\n"),
    ) { server ->
        client(server).postStream(minimalRequest()) {}
        val recorded = server.takeRequest()
        assertEquals("/v1/chat/completions", recorded.path)
        assertEquals("Bearer sk-test-key", recorded.getHeader("Authorization"))
        assertEquals(
            "application/json",
            recorded.getHeader("content-type")?.substringBefore(";")?.trim(),
        )
        val body = recorded.body.readUtf8()
        assertTrue(body.contains("\"stream\":true"), "stream must be on the wire: $body")
        assertTrue(body.contains("\"include_usage\":true") || !body.contains("stream_options"))
    }

    @Test
    fun `SSE response lines are delivered to onLine`() = withServer(
        MockResponse().setResponseCode(200).setBody("data: {\"choices\":[]}\n\ndata: [DONE]\n\n"),
    ) { server ->
        val lines = mutableListOf<String>()
        val result = client(server).postStream(minimalRequest()) { lines.add(it) }
        assertIs<ApiResult.Success<Unit>>(result)
        assertTrue(lines.any { it.startsWith("data:") }, "data lines must reach onLine")
    }

    @Test
    fun `429 maps to RATE_LIMITED and parses Retry-After`() = withServer(
        error(429, "rate_limit_error").setHeader("Retry-After", "12"),
    ) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.RATE_LIMITED, (result as ApiResult.Error).type)
        assertEquals(12_000L, result.retryAfterMs)
    }

    @Test
    fun `401 maps to AUTH_FAILED`() = withServer(error(401, "authentication_error")) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.AUTH_FAILED, (result as ApiResult.Error).type)
    }

    @Test
    fun `403 maps to FORBIDDEN`() = withServer(error(403, "permission_error")) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.FORBIDDEN, (result as ApiResult.Error).type)
    }

    @Test
    fun `404 maps to NOT_FOUND`() = withServer(error(404, "model_not_found")) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.NOT_FOUND, (result as ApiResult.Error).type)
    }

    @Test
    fun `400 maps to VALIDATION_ERROR`() = withServer(error(400, "invalid_request_error")) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.VALIDATION_ERROR, (result as ApiResult.Error).type)
    }

    @Test
    fun `413 maps to CONTEXT_LENGTH_EXCEEDED`() = withServer(error(413, "payload_too_large")) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.CONTEXT_LENGTH_EXCEEDED, (result as ApiResult.Error).type)
    }

    @Test
    fun `a 400 context_length_exceeded body maps to CONTEXT_LENGTH_EXCEEDED`() = withServer(
        MockResponse().setResponseCode(400).setBody(
            """{"error":{"message":"maximum context length is 8192","code":"context_length_exceeded"}}""",
        ),
    ) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(
            ErrorType.CONTEXT_LENGTH_EXCEEDED,
            (result as ApiResult.Error).type,
            "a context-overflow 400 must route to the compaction path, not generic validation",
        )
    }

    @Test
    fun `500 maps to SERVER_ERROR`() = withServer(error(500, "server_error")) { server ->
        val result = client(server).postStream(minimalRequest()) {}
        assertIs<ApiResult.Error>(result)
        assertEquals(ErrorType.SERVER_ERROR, (result as ApiResult.Error).type)
    }
}
