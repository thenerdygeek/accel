package com.workflow.orchestrator.agent.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class LlmProviderSeederTest {
    // Spec §4 A1 upgrade matrix — one test per cell. decide() returns the NEW provider
    // value or null for "leave unchanged". Cell 8 (sentinel already stamped) is part of
    // decide()'s contract via the sentinelApplied param — executable below. Cells 3/4/5
    // are byte-identical decide() inputs BY DESIGN (post-flip, never-touched /
    // explicit-sourcegraph / explicit-anthropic upgraders all load "anthropic" and are
    // indistinguishable — that indistinguishability IS the documented accepted edge).

    @Test
    fun `cell1 fresh A-alone stays anthropic`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = false,
                sourcegraphUrlConfigured = false,
                sourcegraphGranted = false,
                presetDefaultProvider = null,
            ),
        )
    }

    @Test
    fun `cell2 fresh A+B seeds sourcegraph via preset`() {
        assertEquals(
            "sourcegraph",
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = false,
                sourcegraphUrlConfigured = false,
                sourcegraphGranted = true,
                presetDefaultProvider = "sourcegraph",
            ),
        )
    }

    @Test
    fun `cell3 and cell4 upgrader on A+B with SG url is preserved on sourcegraph`() {
        // never-touched and explicit-sourcegraph upgraders are indistinguishable post-flip
        // (BaseState omits default-equal values) — both load "anthropic" and must re-seed.
        assertEquals(
            "sourcegraph",
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = true,
                sourcegraphUrlConfigured = true,
                sourcegraphGranted = true,
                presetDefaultProvider = "sourcegraph",
            ),
        )
    }

    @Test
    fun `cell5 explicit-anthropic upgrader with SG url and B is the documented accepted edge`() {
        assertEquals(
            "sourcegraph",
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = true,
                sourcegraphUrlConfigured = true,
                sourcegraphGranted = true,
                presetDefaultProvider = "sourcegraph",
            ),
        )
    }

    @Test
    fun `cell6 upgrader A-alone is NOT churned — availability guard blocks the seed`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = true,
                sourcegraphUrlConfigured = true,
                sourcegraphGranted = false,
                presetDefaultProvider = null,
            ),
        )
    }

    @Test
    fun `cell7 on-disk sourcegraph is never rewritten by the seeder`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "sourcegraph",
                priorAgentUse = true,
                sourcegraphUrlConfigured = true,
                sourcegraphGranted = false,
                presetDefaultProvider = null,
            ),
        )
    }

    @Test
    fun `upgrader without SG url is not seeded`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = true,
                sourcegraphUrlConfigured = false,
                sourcegraphGranted = true,
                presetDefaultProvider = "sourcegraph",
            ),
        )
    }

    @Test
    fun `fresh install ignores a preset naming an ungranted sourcegraph`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = false,
                sourcegraphUrlConfigured = false,
                sourcegraphGranted = false,
                presetDefaultProvider = "sourcegraph",
            ),
        )
    }

    @Test
    fun `fresh install with preset equal to current is a no-op`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = false,
                currentProvider = "anthropic",
                priorAgentUse = false,
                sourcegraphUrlConfigured = false,
                sourcegraphGranted = true,
                presetDefaultProvider = "anthropic",
            ),
        )
    }

    @Test
    fun `cell8 a stamped sentinel makes decide a no-op regardless of every other input`() {
        assertNull(
            LlmProviderSeeder.decide(
                sentinelApplied = true,
                currentProvider = "anthropic",
                priorAgentUse = true,
                sourcegraphUrlConfigured = true,
                sourcegraphGranted = true,
                presetDefaultProvider = "sourcegraph",
            ),
        )
    }

    @Test
    fun `sentinel defaults to false on fresh state`() {
        assertFalse(AgentSettings.State().llmProviderSeedApplied)
    }
}
