package com.workflow.orchestrator.agent.ui

import com.workflow.orchestrator.core.branding.ProductName
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AgentProviderReadinessTest {
    @Test
    fun `sourcegraph provider with url is ready`() {
        assertNull(
            agentProviderEmptyStateMessage(
                "sourcegraph",
                sourcegraphUrlConfigured = true,
                anthropicKeyConfigured = false,
            ),
        )
    }

    @Test
    fun `sourcegraph provider without url shows the sourcegraph message`() {
        assertEquals(
            "No Sourcegraph connection configured.\nConnect to Sourcegraph in Settings to use Agent features.",
            agentProviderEmptyStateMessage(
                "sourcegraph",
                sourcegraphUrlConfigured = false,
                anthropicKeyConfigured = true,
            ),
        )
    }

    @Test
    fun `anthropic provider with key is ready — blank SG url must NOT block the tab`() {
        assertNull(
            agentProviderEmptyStateMessage(
                "anthropic",
                sourcegraphUrlConfigured = false,
                anthropicKeyConfigured = true,
            ),
        )
    }

    @Test
    fun `anthropic provider without key prompts for the key`() {
        assertEquals(
            "No Anthropic API key configured.\nAdd one in Settings > ${ProductName.DISPLAY} > Agent.",
            agentProviderEmptyStateMessage(
                "anthropic",
                sourcegraphUrlConfigured = true,
                anthropicKeyConfigured = false,
            ),
        )
    }
}
