package com.workflow.orchestrator.mockserver.anthropic

import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.system.measureTimeMillis

class AnthropicMockRoutesTest {

    private fun ApplicationTestBuilder.setup(state: AnthropicState = AnthropicState()) {
        application {
            install(ContentNegotiation) { json() }
            routing { anthropicRoutes(state) }
        }
    }

    @Test
    fun `blank api key returns 401`() = testApplication {
        setup()
        val r = client.post("/v1/messages") { setBody("""{"model":"claude-opus-4-8","messages":[]}""") }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
    }

    @Test
    fun `default scenario streams a native tool_use turn`() = testApplication {
        setup()
        val r = client.post("/v1/messages") {
            header("x-api-key", "sk-ant-mock")
            contentType(ContentType.Application.Json)
            setBody("""{"model":"claude-opus-4-8","messages":[{"role":"user","content":"read main"}]}""")
        }
        assertEquals(HttpStatusCode.OK, r.status)
        val sse = r.bodyAsText()
        assertTrue(sse.contains("\"type\":\"tool_use\""))
        assertTrue(sse.contains("\"name\":\"read_file\""))
        assertTrue(sse.contains("\"stop_reason\":\"tool_use\""))
        assertTrue(sse.contains("event: message_stop"))
    }

    @Test
    fun `custom scenario registration + activation is streamed`() = testApplication {
        val state = AnthropicState()
        val res = state.registerCustomScenario(
            // `textChunks` is the canonical CustomTurn field (a List<String>); `text` is accepted as
            // single-chunk sugar (CustomScenarioDto.kt:50-51,80) but we use the list form here.
            """{"name":"wire-custom","turns":[{"textChunks":["poking"],""" +
                """"toolCalls":[{"name":"glob_files","arguments":{"pattern":"**/*.kt"}}]}]}""",
        )
        assertTrue(res is AnthropicState.RegisterResult.Ok)
        setup(state)
        val sse = client.post("/v1/messages") {
            header("x-api-key", "sk-ant-mock")
            contentType(ContentType.Application.Json)
            setBody("""{"model":"claude-opus-4-8","messages":[{"role":"user","content":"anything"}]}""")
        }.bodyAsText()
        assertTrue(sse.contains("\"name\":\"glob_files\""))
    }

    @Test
    fun `custom scenario with delayMs registers despite an unknown field`() {
        // Unknown-field tolerance must survive the new delayMs field on the production lenient parser.
        val state = AnthropicState()
        val res = state.registerCustomScenario(
            """{"name":"slow","turns":[{"text":"hi","delayMs":200,"bogusField":true}]}""",
        )
        assertTrue(res is AnthropicState.RegisterResult.Ok)
    }

    @Test
    fun `a turn with delayMs holds the response in flight`() = testApplication {
        val state = AnthropicState()
        state.registerCustomScenario("""{"name":"slow","turns":[{"text":"hi","delayMs":200}]}""")
        setup(state)
        val elapsed = measureTimeMillis {
            val r = client.post("/v1/messages") {
                header("x-api-key", "sk-ant-mock")
                contentType(ContentType.Application.Json)
                setBody("""{"model":"claude-opus-4-8","messages":[{"role":"user","content":"go"}]}""")
            }
            assertEquals(HttpStatusCode.OK, r.status)
        }
        assertTrue(elapsed >= 180, "delayMs=200 turn should hold ≥180ms but took ${elapsed}ms")
    }

    @Test
    fun `a zero-delay turn responds fast`() = testApplication {
        setup() // default scenario, delayMs 0
        val elapsed = measureTimeMillis {
            client.post("/v1/messages") {
                header("x-api-key", "sk-ant-mock")
                contentType(ContentType.Application.Json)
                setBody("""{"model":"claude-opus-4-8","messages":[{"role":"user","content":"go"}]}""")
            }
        }
        assertTrue(elapsed < 180, "0-delay turn should be fast but took ${elapsed}ms")
    }
}
