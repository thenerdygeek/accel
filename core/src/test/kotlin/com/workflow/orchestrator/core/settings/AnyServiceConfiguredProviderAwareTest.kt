package com.workflow.orchestrator.core.settings

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnyServiceConfiguredProviderAwareTest {
    private fun state(sgUrl: String = "", jiraUrl: String = "") =
        ConnectionSettings.State(sourcegraphUrl = sgUrl, jiraUrl = jiraUrl)

    @Test
    fun `sourcegraph counts only when granted`() {
        val sg = state(sgUrl = "https://sg")
        assertTrue(anyServiceConfigured(sg, sourcegraphGranted = true, anthropicKeyPresent = false))
        assertFalse(anyServiceConfigured(sg, sourcegraphGranted = false, anthropicKeyPresent = false))
    }

    @Test
    fun `anthropic key counts as a configured service`() {
        assertTrue(anyServiceConfigured(state(), sourcegraphGranted = false, anthropicKeyPresent = true))
    }

    @Test
    fun `other services count regardless of llm provider`() {
        val jira = state(jiraUrl = "https://jira")
        assertTrue(anyServiceConfigured(jira, sourcegraphGranted = false, anthropicKeyPresent = false))
    }

    @Test
    fun `nothing configured is false`() {
        assertFalse(anyServiceConfigured(state(), sourcegraphGranted = true, anthropicKeyPresent = false))
    }
}
