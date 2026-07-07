package com.workflow.orchestrator.mockserver

import io.ktor.http.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.coroutines.delay
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Applied when the `ms` query param is absent or unparseable. */
const val DEFAULT_SLOW_MS: Long = 10_000L

/** Upper bound for the slow-endpoint wait, so it can never hang the mock indefinitely. */
const val MAX_SLOW_MS: Long = 300_000L

/**
 * Deterministic `/__mock` utility routes, hosted on the Anthropic mock server (port 8580).
 *
 * `GET /__mock/slow?ms=N` waits exactly N ms then returns a small `text/plain` body. It exists so the
 * QA rig has a genuinely long-running, NON-suppressed agent tool target (a scripted web-fetch) for the
 * move-to-background + background-completion round-trip — something a slow `run_command` can't exercise
 * because its move-to-background UI is suppressed.
 *
 * `GET /__mock/searxng/search?q=<query>&format=json&…` is a SearXNG-compatible search mock so the
 * plugin's `web_search` tool works against the rig (the SearXNG provider allows loopback, unlike the
 * web_fetch SSRF guard). Point the plugin's `webSearchSearxngUrl` setting at
 * `http://localhost:8580/__mock/searxng`; the provider appends `/search?q=…` itself. It returns a few
 * fixed `example.com` results (shape per `web/.../SearXNGProvider.kt`: `{results:[{title,url,content}]}`)
 * and, if the query contains a `__slow(N)__` marker, suspend-delays N ms (clamped) before responding.
 *
 * `/__mock` is exempted from both `ChaosPlugin` and `AuthPlugin` (the same bypass `/__admin` uses), so
 * a chaos-injected error or an auth gate can never perturb these endpoints' timing or reachability.
 */
fun Route.mockUtilityRoutes() {
    get("/__mock/slow") {
        val ms = effectiveSlowMs(call.request.queryParameters["ms"])
        delay(ms)
        call.respondText("slow response after $ms ms", ContentType.Text.Plain)
    }

    get("/__mock/searxng/search") {
        val delayMs = slowTriggerMs(call.request.queryParameters["q"].orEmpty())
        if (delayMs > 0) delay(delayMs)
        call.respondText(SEARXNG_RESULTS_JSON, ContentType.Application.Json)
    }
}

/**
 * Resolve the effective wait for `/__mock/slow`: [DEFAULT_SLOW_MS] when [raw] is absent or not a number,
 * otherwise the parsed value clamped to `0..`[MAX_SLOW_MS]. Pure so the clamp is testable without waits.
 */
internal fun effectiveSlowMs(raw: String?): Long {
    val parsed = raw?.toLongOrNull() ?: return DEFAULT_SLOW_MS
    return parsed.coerceIn(0L, MAX_SLOW_MS)
}

private val SLOW_TRIGGER = Regex("""__slow\((\d+)\)__""")

/**
 * Extract a `__slow(N)__` marker from a SearXNG [query] → N clamped to `0..`[MAX_SLOW_MS]; 0 when the
 * marker is absent. A digit run too large for a Long (extreme) still resolves to the cap, never an
 * unbounded wait. Pure so the clamp is testable without real waits.
 */
internal fun slowTriggerMs(query: String): Long {
    val digits = SLOW_TRIGGER.find(query)?.groupValues?.get(1) ?: return 0L
    val raw = digits.toLongOrNull() ?: MAX_SLOW_MS
    return raw.coerceIn(0L, MAX_SLOW_MS)
}

/** Fixed SearXNG hits — `example.com` URLs so any follow-up fetch is obviously out of scope. */
private val SEARXNG_RESULTS_JSON: String = buildJsonObject {
    putJsonArray("results") {
        addJsonObject {
            put("title", "Mock result 1 — Workflow Orchestrator")
            put("url", "https://example.com/result-1")
            put("content", "First deterministic SearXNG mock hit for the QA rig.")
        }
        addJsonObject {
            put("title", "Mock result 2 — Agent web_search")
            put("url", "https://example.com/result-2")
            put("content", "Second deterministic hit; the body text the provider maps to a snippet.")
        }
        addJsonObject {
            put("title", "Mock result 3 — example.com")
            put("url", "https://example.com/result-3")
            put("content", "Third deterministic hit so maxResults truncation is observable.")
        }
    }
}.toString()
