package com.workflow.orchestrator.core.ai.providers

import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Behavioral characterization of [SourcegraphProviderFactory.resolveModel] — the model-selection
 * precedence extracted out of `AgentService.createBrain` (Phase 3 cut D), relocated from
 * `agent/brain/BrainFactory` into `:core` (WS-1 T1 correction: `:core`'s provider seam cannot
 * reference `:agent`'s `BrainFactory`, so the single-sourced pure precedence moved here;
 * `agent/brain/BrainFactory.resolveModel` now delegates to this object). The assertions below are
 * unchanged from the original `agent/brain/BrainModelResolutionTest` — only the qualified names
 * changed to match the new location.
 *
 * The precedence is: caller override > saved user selection > auto-picked best > factory fallback.
 * The middle two rungs encode the 2026-05-06 regression fix — the user's saved chip selection MUST
 * win over `ModelCache.pickBest()` (which prefers Opus-thinking), or a Sonnet user is silently
 * billed ~5x. `fetchBest` (the expensive `ModelCache` fetch + pickBest) must NOT run when an
 * override or a saved selection already resolves the model.
 */
class BrainModelResolutionTest {

    @Test
    fun `caller override wins and short-circuits the fetch`() = runTest {
        var fetchCalled = false
        val resolution = SourcegraphProviderFactory.resolveModel(
            modelOverride = "anthropic::claude-opus",
            savedModel = "anthropic::claude-sonnet",
            fetchBest = {
                fetchCalled = true
                "anthropic::auto-best"
            },
        )
        assertEquals(SourcegraphProviderFactory.ModelResolution.Use("anthropic::claude-opus"), resolution)
        assertFalse(fetchCalled, "override must short-circuit before the expensive fetch")
    }

    @Test
    fun `saved selection wins over auto-pick when no override`() = runTest {
        var fetchCalled = false
        val resolution = SourcegraphProviderFactory.resolveModel(
            modelOverride = null,
            savedModel = "anthropic::claude-sonnet",
            fetchBest = {
                fetchCalled = true
                "anthropic::claude-opus-thinking"
            },
        )
        assertEquals(
            SourcegraphProviderFactory.ModelResolution.Use("anthropic::claude-sonnet"),
            resolution,
            "the user's saved chip selection must win over ModelCache.pickBest (5x over-billing regression)",
        )
        assertFalse(fetchCalled, "saved selection must short-circuit before the expensive fetch")
    }

    @Test
    fun `blank override and blank saved selection fall through to auto-pick`() = runTest {
        val resolution = SourcegraphProviderFactory.resolveModel(
            modelOverride = "  ",
            savedModel = "",
            fetchBest = { "anthropic::auto-best" },
        )
        assertEquals(SourcegraphProviderFactory.ModelResolution.Use("anthropic::auto-best"), resolution)
    }

    @Test
    fun `factory fallback when nothing is configured and auto-pick finds nothing`() = runTest {
        val resolution = SourcegraphProviderFactory.resolveModel(
            modelOverride = null,
            savedModel = null,
            fetchBest = { null },
        )
        assertTrue(
            resolution is SourcegraphProviderFactory.ModelResolution.FactoryFallback,
            "no override, no saved model, and no fetchable best → factory fallback, was $resolution",
        )
    }
}
