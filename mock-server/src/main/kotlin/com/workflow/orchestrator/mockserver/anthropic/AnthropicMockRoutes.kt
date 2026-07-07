package com.workflow.orchestrator.mockserver.anthropic

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.EngineMessage
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.applyDelay
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Anthropic Messages API mock (Phase 4b D6) — a scenario engine mirroring the Sourcegraph one.
 *
 * Speaks EXACTLY the SSE line shapes the plugin's AnthropicSseParser consumes (via
 * [AnthropicSseSerializer]) and can emit tool_use, PARALLEL tool_use, thinking (with signature),
 * redacted_thinking, refusal (+stop_details) and stop-reason variants. The default
 * `native-read-and-finish` scenario subsumes the old text echo; custom scenarios are authored via
 * `POST /__admin/anthropic/scenario/custom` (wired in `MockServerMain`).
 *
 * Auth mimicry: 401 on a blank/missing x-api-key (any non-blank value passes), so the plugin's
 * key-required UX is exercisable keylessly with e.g. "sk-ant-mock".
 */
private val LENIENT = Json { ignoreUnknownKeys = true }

fun Route.anthropicRoutes(state: AnthropicState) {
    post("/v1/messages") {
        val apiKey = call.request.headers["x-api-key"]
        if (apiKey.isNullOrBlank()) {
            call.respondText(
                """{"type":"error","error":{"type":"authentication_error","message":"missing x-api-key"}}""",
                ContentType.Application.Json,
                HttpStatusCode.Unauthorized,
            )
            return@post
        }
        val body = call.receiveText()
        val root = runCatching { LENIENT.parseToJsonElement(body).jsonObject }.getOrNull()
        val model = root?.get("model")?.jsonPrimitive?.content ?: "claude-mock"

        // Normalize Anthropic messages[] → dialect-agnostic EngineMessages (role + first text block).
        val engineMessages: List<EngineMessage> = root?.get("messages")?.jsonArray?.mapNotNull { m ->
            val obj = m.jsonObject
            val role = obj["role"]?.jsonPrimitive?.content ?: return@mapNotNull null
            val content = obj["content"]
            val text = when {
                content is kotlinx.serialization.json.JsonPrimitive -> content.content
                content != null -> content.jsonArray.firstNotNullOfOrNull { b ->
                    b.jsonObject.takeIf { it["type"]?.jsonPrimitive?.content == "text" }
                        ?.get("text")?.jsonPrimitive?.content
                }.orEmpty()
                else -> ""
            }
            EngineMessage(role = role, text = text)
        }.orEmpty()

        val turn = state.engine.nextTurn(engineMessages)
        turn.applyDelay() // QA rig: hold the reply in flight before the first byte (Turn.delayMs).

        call.respondTextWriter(ContentType.parse("text/event-stream")) {
            AnthropicSseSerializer.frames(turn, model).forEach { frame ->
                write(frame)
                flush()
            }
        }
    }
}
