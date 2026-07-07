package com.workflow.orchestrator.agent.ai

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AnthropicDirectBrainStopReasonTest {
    // AnthropicDirectBrain moved to :core (WS-1 T2 hard gate); read it from the sibling module.
    private val brainSrc =
        File("../core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/anthropic/AnthropicDirectBrain.kt")
            .readText()
    private val loopSrc = File("src/main/kotlin/com/workflow/orchestrator/agent/loop/AgentLoop.kt").readText()

    @Test
    fun `brain normalizes max_tokens to length and maps context-window overflow to a typed error`() {
        assertTrue(brainSrc.contains("\"max_tokens\" -> \"length\""))
        assertTrue(brainSrc.contains("model_context_window_exceeded"))
        assertTrue(brainSrc.contains("ErrorType.CONTEXT_LENGTH_EXCEEDED"))
    }

    @Test
    fun `loop surfaces refusal without retry and bounds pause_turn`() {
        assertTrue(loopSrc.contains("choice.finishReason == \"refusal\""))
        assertTrue(loopSrc.contains("FailureReason.API_ERROR"))
        assertTrue(loopSrc.contains("choice.finishReason == \"pause_turn\""))
        assertTrue(loopSrc.contains("MAX_PAUSE_TURN_RETRIES"))
    }
}
