package com.workflow.orchestrator.core.ai.providers

import com.workflow.orchestrator.core.ai.providers.anthropic.AnthropicProviderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * WS-2 T1 (spec §5.1) — pins the DECLARED [ProviderCapabilities] each real factory carries.
 *
 * **Rescope note (review fix 3):** [ProviderCapabilities]/[StreamShape]/the `capabilities` property
 * already exist on the seam from WS-1 (`LlmProviderFactory.kt`) and both factories already populate
 * them — this test is the missing behavioral pin for those already-populated values, not a
 * type-introduction test. Pure/headless: both `capabilities` vals are plain data, no IntelliJ
 * platform coupling, so no `BasePlatformTestCase` is needed.
 *
 * **Zero behavior change (WS-2 T1 deliverable):** for BOTH real providers today,
 * `capabilities.nativeToolCalling == isNative` — `nativeToolCalling` is inert until WS-3's OpenAI
 * factory (`nativeToolCalling=true`, `isNative=false`) lands. This test pins that equivalence so a
 * future drift between the two flags is caught immediately, not just the raw field values.
 */
class ProviderCapabilitiesTest {

    @Test
    fun `SourcegraphProviderFactory declares the XML-in-content fallback capability set`() {
        assertEquals(
            ProviderCapabilities(
                nativeToolCalling = false,
                thinking = false,
                streamingShape = StreamShape.SSE_OPENAI,
                vision = true,
            ),
            SourcegraphProviderFactory.capabilities,
        )
    }

    @Test
    fun `AnthropicProviderFactory declares the native structured tool-calling capability set`() {
        assertEquals(
            ProviderCapabilities(
                nativeToolCalling = true,
                thinking = true,
                streamingShape = StreamShape.SSE_ANTHROPIC,
                vision = true,
            ),
            AnthropicProviderFactory.capabilities,
        )
    }

    @Test
    fun `nativeToolCalling agrees with isNative for both registered providers today`() {
        // WS-2 T1: no consumer means "has native tool-calling" distinctly from "Anthropic-structured"
        // yet — the two flags happen to coincide for the two providers registered today. This pin
        // is what makes that "zero behavior change" claim checkable rather than asserted.
        assertEquals(SourcegraphProviderFactory.isNative, SourcegraphProviderFactory.capabilities.nativeToolCalling)
        assertEquals(AnthropicProviderFactory.isNative, AnthropicProviderFactory.capabilities.nativeToolCalling)
    }
}
