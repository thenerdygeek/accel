package com.workflow.orchestrator.mockserver.anthropic

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.CustomScenarioRequest
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioEngine
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioLibrary
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioState
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.toScenario
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Mirror of [com.workflow.orchestrator.mockserver.sourcegraph.SourcegraphState] for the Anthropic dialect. */
class AnthropicState(
    val library: ScenarioLibrary = ScenarioLibrary(AnthropicScenarios.bundled()),
    defaultScenario: String = AnthropicScenarios.DEFAULT,
) {
    val scenarioState = ScenarioState(defaultScenario)
    val engine = ScenarioEngine(library, scenarioState)

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun setDefaultScenario(name: String): Boolean {
        if (!library.exists(name)) return false
        scenarioState.defaultScenario = name
        return true
    }

    fun listScenarios(): List<String> = library.names()
    fun resetTurnIndices() = scenarioState.reset()

    sealed interface RegisterResult {
        data class Ok(val name: String, val turnCount: Int) : RegisterResult
        data class Error(val message: String) : RegisterResult
    }

    fun registerCustomScenario(requestJson: String): RegisterResult {
        val request = runCatching { json.decodeFromString<CustomScenarioRequest>(requestJson) }
            .getOrElse { return RegisterResult.Error("invalid scenario JSON: ${it.message}") }
        if (request.name.isBlank()) return RegisterResult.Error("scenario name is required")
        if (request.turns.isEmpty()) return RegisterResult.Error("scenario must have at least one turn")
        val scenario = request.toScenario()
        library.register(scenario)
        scenarioState.defaultScenario = scenario.name
        scenarioState.reset()
        return RegisterResult.Ok(scenario.name, scenario.turns.size)
    }

    fun stateSummary(): JsonObject = buildJsonObject {
        put("defaultScenario", scenarioState.defaultScenario)
        put("activeConversations", scenarioState.conversationCount())
        putJsonArray("scenarios") { listScenarios().forEach { add(JsonPrimitive(it)) } }
    }
}
