package com.workflow.orchestrator.mockserver

import com.workflow.orchestrator.mockserver.admin.AuthPlugin
import com.workflow.orchestrator.mockserver.chaos.ChaosConfig
import com.workflow.orchestrator.mockserver.chaos.ChaosConfigKey
import com.workflow.orchestrator.mockserver.chaos.ChaosPlugin
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.system.measureTimeMillis

class MockUtilityRoutesTest {

    private fun ApplicationTestBuilder.setup() {
        application { routing { mockUtilityRoutes() } }
    }

    // ── effectiveSlowMs (pure clamp — testable without real waits) ───────────────────────

    @Test
    fun `effectiveSlowMs defaults when absent or unparseable`() {
        assertEquals(DEFAULT_SLOW_MS, effectiveSlowMs(null))
        assertEquals(DEFAULT_SLOW_MS, effectiveSlowMs("abc"))
    }

    @Test
    fun `effectiveSlowMs passes a normal value through`() {
        assertEquals(150L, effectiveSlowMs("150"))
    }

    @Test
    fun `effectiveSlowMs clamps a negative value to zero`() {
        assertEquals(0L, effectiveSlowMs("-5"))
    }

    @Test
    fun `effectiveSlowMs clamps an absurd value to the cap`() {
        assertEquals(MAX_SLOW_MS, effectiveSlowMs("999999999"))
    }

    // ── /__mock/slow route ───────────────────────────────────────────────────────────────

    @Test
    fun `slow endpoint returns 200 with the expected body`() = testApplication {
        setup()
        val r = client.get("/__mock/slow?ms=0")
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("slow response after 0 ms", r.bodyAsText())
    }

    @Test
    fun `slow endpoint waits at least the requested ms`() = testApplication {
        setup()
        val elapsed = measureTimeMillis {
            val r = client.get("/__mock/slow?ms=150")
            assertEquals(HttpStatusCode.OK, r.status)
        }
        assertTrue(elapsed >= 130, "ms=150 should wait ≥130ms but took ${elapsed}ms")
    }

    @Test
    fun `chaos does not affect the slow endpoint`() = testApplication {
        application {
            // Chaos on at rate 1.0 would perturb any non-exempt route; /__mock must be immune.
            val chaos = ChaosConfig().apply {
                enabled = true
                rate = 1.0
                slowDelayMs = 0L..0L
                timeoutDelayMs = 0L
            }
            attributes.put(ChaosConfigKey, chaos)
            install(ChaosPlugin)
            routing { mockUtilityRoutes() }
        }
        // With the exemption, every response is the clean, deterministic body.
        repeat(15) {
            val r = client.get("/__mock/slow?ms=0")
            assertEquals(HttpStatusCode.OK, r.status)
            assertEquals("slow response after 0 ms", r.bodyAsText())
        }
    }

    @Test
    fun `slow endpoint is reachable without auth`() = testApplication {
        application {
            install(AuthPlugin)
            routing { mockUtilityRoutes() }
        }
        val r = client.get("/__mock/slow?ms=0") // no Authorization / x-api-key header
        assertEquals(HttpStatusCode.OK, r.status)
        assertEquals("slow response after 0 ms", r.bodyAsText())
    }

    // ── slowTriggerMs (pure clamp — testable without real waits) ─────────────────────────

    @Test
    fun `slowTriggerMs is zero when the marker is absent`() {
        assertEquals(0L, slowTriggerMs("just a normal search query"))
    }

    @Test
    fun `slowTriggerMs extracts the marker value`() {
        assertEquals(200L, slowTriggerMs("find __slow(200)__ things"))
    }

    @Test
    fun `slowTriggerMs clamps an absurd marker value to the cap`() {
        assertEquals(MAX_SLOW_MS, slowTriggerMs("__slow(999999999)__"))
    }

    // ── /__mock/searxng/search route ─────────────────────────────────────────────────────

    @Test
    fun `searxng endpoint returns the exact fields the provider parses`() = testApplication {
        setup()
        val r = client.get("/__mock/searxng/search?q=kotlin&format=json&safesearch=1&categories=general")
        assertEquals(HttpStatusCode.OK, r.status)

        // Provider (SearXNGProvider) reads results[].{title,url,content}; assert that exact shape.
        val results = Json.parseToJsonElement(r.bodyAsText()).jsonObject["results"]!!.jsonArray
        assertEquals(3, results.size, "expected 3 deterministic results")
        results.forEach { element ->
            val obj = element.jsonObject
            assertTrue(obj["title"]?.jsonPrimitive?.content?.isNotBlank() == true, "title present")
            assertTrue(obj["content"]?.jsonPrimitive?.content?.isNotBlank() == true, "content present")
            val url = obj["url"]?.jsonPrimitive?.content.orEmpty()
            assertTrue(url.startsWith("https://example.com/"), "url must be an out-of-scope example.com URL: $url")
        }
    }

    @Test
    fun `searxng endpoint is fast without a slow marker`() = testApplication {
        setup()
        val elapsed = measureTimeMillis {
            val r = client.get("/__mock/searxng/search?q=kotlin")
            assertEquals(HttpStatusCode.OK, r.status)
        }
        assertTrue(elapsed < 130, "a marker-less query should be fast but took ${elapsed}ms")
    }

    @Test
    fun `searxng endpoint delays when the query carries a slow marker`() = testApplication {
        setup()
        val elapsed = measureTimeMillis {
            val r = client.get("/__mock/searxng/search?q=kotlin%20__slow(150)__")
            assertEquals(HttpStatusCode.OK, r.status)
        }
        assertTrue(elapsed >= 130, "__slow(150)__ should hold ≥130ms but took ${elapsed}ms")
    }

    @Test
    fun `chaos does not affect the searxng endpoint`() = testApplication {
        application {
            val chaos = ChaosConfig().apply {
                enabled = true
                rate = 1.0
                slowDelayMs = 0L..0L
                timeoutDelayMs = 0L
            }
            attributes.put(ChaosConfigKey, chaos)
            install(ChaosPlugin)
            routing { mockUtilityRoutes() }
        }
        repeat(15) {
            val r = client.get("/__mock/searxng/search?q=kotlin")
            assertEquals(HttpStatusCode.OK, r.status)
            assertTrue(r.bodyAsText().contains("\"results\""), "chaos must not perturb the deterministic body")
        }
    }

    @Test
    fun `searxng endpoint is reachable without auth`() = testApplication {
        application {
            install(AuthPlugin)
            routing { mockUtilityRoutes() }
        }
        val r = client.get("/__mock/searxng/search?q=kotlin") // no Authorization / x-api-key header
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("\"results\""))
    }
}
