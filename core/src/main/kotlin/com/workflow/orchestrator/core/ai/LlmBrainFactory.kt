package com.workflow.orchestrator.core.ai

import com.intellij.openapi.project.Project
import com.workflow.orchestrator.core.ai.providers.ProviderRegistry
import com.workflow.orchestrator.core.ai.providers.TextBrainContext
import com.workflow.orchestrator.core.ai.providers.TextPurpose
import com.workflow.orchestrator.core.config.LlmProviderAvailability

/**
 * Entry point for the non-agent AI-text features (commit messages, PR descriptions, insights,
 * branch-name generation). **WS-1 T4:** no longer branches per-provider itself — it resolves the
 * available provider via [ProviderRegistry.availableForText] (hoists the old `selectLlmBackend`
 * truth table into `:core`'s single provider seam) and delegates construction to that provider's
 * `createTextBrain`, threading [purpose] so each provider can tier its model choice (Sourcegraph:
 * Sonnet-non-thinking for text generation, Haiku-first for sanitization; Anthropic: sonnet-floor
 * subagent model regardless of purpose — both bodies moved into their respective provider factory
 * (`core/ai/providers/`).
 *
 * Selection is availability-driven, NOT gated on `AgentSettings.llmProvider` — `:core` cannot read
 * that `:agent` setting, and this is intentional (spec §4 A3): a Plugin-B user with Sourcegraph
 * granted+configured gets Sourcegraph for AI-text features even if they set the AGENT itself to
 * Anthropic.
 */
object LlmBrainFactory {

    /** Create an LlmBrain for general non-agent text generation, resolving the model dynamically. */
    suspend fun create(project: Project): LlmBrain = createViaRegistry(project, TextPurpose.GENERAL)

    /**
     * Create an LlmBrain using the latest non-thinking Sonnet — for text generation tasks (commit
     * messages, PR descriptions). Falls back to [create] if Sonnet is not available.
     */
    suspend fun createForTextGeneration(project: Project): LlmBrain =
        createViaRegistry(project, TextPurpose.TEXT_GENERATION)

    /**
     * Create an LlmBrain using the cheapest available model (Haiku if available, then non-thinking
     * Sonnet) for single-shot web content sanitization tasks. Falls back to [create] if no
     * Haiku/Sonnet is available.
     */
    suspend fun createForSanitization(project: Project): LlmBrain =
        createViaRegistry(project, TextPurpose.SANITIZATION)

    fun isAvailable(): Boolean = ProviderRegistry.availableForText(sourcegraphGranted()) != null

    private suspend fun createViaRegistry(project: Project, purpose: TextPurpose): LlmBrain {
        val provider = ProviderRegistry.availableForText(sourcegraphGranted())
            ?: error("No AI provider configured. Configure Sourcegraph or add an Anthropic API key in Settings.")
        return provider.createTextBrain(TextBrainContext(project = project, purpose = purpose))
    }

    private fun sourcegraphGranted(): Boolean = LlmProviderAvailability.isSourcegraphAvailable()
}
