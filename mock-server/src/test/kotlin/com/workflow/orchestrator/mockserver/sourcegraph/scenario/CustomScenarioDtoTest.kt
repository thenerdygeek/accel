package com.workflow.orchestrator.mockserver.sourcegraph.scenario

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CustomScenarioDtoTest {

    // Same lenient config the states use to decode POSTed custom scenarios.
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun scenarioFrom(body: String): Scenario =
        json.decodeFromString<CustomScenarioRequest>(body).toScenario()

    @Test
    fun `delayMs parses and round-trips into the built Turn`() {
        val scenario = scenarioFrom(
            """{"name":"slow","turns":[{"text":"hi","delayMs":200}]}""",
        )
        assertEquals(200L, scenario.turns.single().delayMs)
    }

    @Test
    fun `absent delayMs defaults to zero`() {
        val scenario = scenarioFrom(
            """{"name":"plain","turns":[{"text":"hi"}]}""",
        )
        assertEquals(0L, scenario.turns.single().delayMs)
    }

    @Test
    fun `absurd delayMs is clamped to the cap`() {
        val scenario = scenarioFrom(
            """{"name":"huge","turns":[{"text":"hi","delayMs":500000000}]}""",
        )
        assertEquals(Turn.MAX_DELAY_MS, scenario.turns.single().delayMs)
    }

    @Test
    fun `negative delayMs is clamped to zero`() {
        val scenario = scenarioFrom(
            """{"name":"neg","turns":[{"text":"hi","delayMs":-5}]}""",
        )
        assertEquals(0L, scenario.turns.single().delayMs)
    }

    @Test
    fun `unknown fields are tolerated alongside delayMs`() {
        // The lenient parser must still ignore unknown keys with the new field present.
        val scenario = scenarioFrom(
            """{"name":"mixed","turns":[{"text":"hi","delayMs":50,"bogusField":true}]}""",
        )
        assertEquals(50L, scenario.turns.single().delayMs)
    }
}
