package com.workflow.orchestrator.core.ai.providers

import com.workflow.orchestrator.core.ai.dto.ModelInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * Pure unit tests for [SourcegraphProviderFactory.pickModelForPurpose] — the WS-1 T4 per-purpose
 * catalog tier pick hoisted from the old `LlmBrainFactory.createForTextGeneration`/
 * `createForSanitization` bodies. No platform I/O (plain [ModelInfo] fakes), unlike
 * [SourcegraphProviderFactory.createTextBrain] itself, which reaches `ConnectionSettings`/
 * `CredentialStore`/`AiSettings` (live-verified per the T4 gate, not unit-tested directly — same
 * reason `ProviderRegistryTest` characterizes `isAvailable()`-gated paths via fakes).
 */
class SourcegraphTextModelTierTest {

    private val sonnetThinking = ModelInfo(
        id = "anthropic::2024-10-22::claude-sonnet-4-5-thinking-20250601",
        ownedBy = "anthropic",
        created = 4000,
    )
    private val sonnetNonThinking = ModelInfo(
        id = "anthropic::2024-10-22::claude-sonnet-4-20250514",
        ownedBy = "anthropic",
        created = 3000,
    )
    private val haiku = ModelInfo(
        id = "anthropic::2024-10-22::claude-haiku-3-20250514",
        ownedBy = "anthropic",
        created = 2000,
    )
    private val opusThinking = ModelInfo(
        id = "anthropic::2024-10-22::claude-opus-4-5-thinking-20250514",
        ownedBy = "anthropic",
        created = 5000,
    )

    // ── GENERAL: no catalog tier — the caller always falls to resolveGeneralTextModel ──

    @Test
    fun `GENERAL has no catalog tier`() {
        val models = listOf(opusThinking, sonnetNonThinking, haiku)
        assertNull(SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.GENERAL, models))
    }

    // ── TEXT_GENERATION: latest non-thinking Sonnet, even when a "better" tier exists ──

    @Test
    fun `TEXT_GENERATION picks non-thinking Sonnet even when Opus-thinking is present`() {
        val models = listOf(opusThinking, sonnetNonThinking, haiku)
        val pick = SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.TEXT_GENERATION, models)
        assertEquals(sonnetNonThinking.id, pick?.id)
    }

    @Test
    fun `TEXT_GENERATION is null when no Sonnet is in the catalog`() {
        val models = listOf(opusThinking, haiku)
        assertNull(SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.TEXT_GENERATION, models))
    }

    // ── SANITIZATION: Haiku first, then non-thinking Sonnet, then cheapest ──

    @Test
    fun `SANITIZATION prefers Haiku over Sonnet and Opus`() {
        val models = listOf(opusThinking, sonnetNonThinking, haiku)
        val pick = SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.SANITIZATION, models)
        assertEquals(haiku.id, pick?.id)
    }

    @Test
    fun `SANITIZATION falls back to non-thinking Sonnet when no Haiku is available`() {
        val models = listOf(opusThinking, sonnetThinking, sonnetNonThinking)
        val pick = SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.SANITIZATION, models)
        assertEquals(sonnetNonThinking.id, pick?.id)
    }

    @Test
    fun `SANITIZATION falls back to pickCheapest when no Haiku or Sonnet exists at all`() {
        // No Sonnet in the catalog at all: pickSonnetNonThinking's own "any Sonnet, including
        // thinking" fallback also comes up empty, so SANITIZATION reaches pickCheapest's
        // Haiku-then-Sonnet-then-anything tier, landing on the sole remaining model (Opus).
        val models = listOf(opusThinking)
        val pick = SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.SANITIZATION, models)
        assertEquals(opusThinking.id, pick?.id)
    }

    @Test
    fun `SANITIZATION is null when the catalog is empty`() {
        assertNull(SourcegraphProviderFactory.pickModelForPurpose(TextPurpose.SANITIZATION, emptyList()))
    }
}
