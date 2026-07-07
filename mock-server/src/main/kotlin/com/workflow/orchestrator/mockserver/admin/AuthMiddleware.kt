package com.workflow.orchestrator.mockserver.admin

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*

val AuthPlugin = createApplicationPlugin(name = "AuthPlugin") {
    onCall { call ->
        val path = call.request.local.uri
        // /__mock utility routes are token-less like /__admin (a scripted web-fetch hits them without auth).
        if (path.startsWith("/__admin") || path.startsWith("/__mock") || path == "/health") return@onCall

        val authHeader = call.request.headers["Authorization"]
        // Anthropic-style clients authenticate via x-api-key, not Authorization.
        val apiKeyHeader = call.request.headers["x-api-key"]
        if (authHeader.isNullOrBlank() && apiKeyHeader.isNullOrBlank()) {
            call.respondText(
                """{"message":"Authentication required"}""",
                ContentType.Application.Json,
                HttpStatusCode.Unauthorized
            )
        }
    }
}
