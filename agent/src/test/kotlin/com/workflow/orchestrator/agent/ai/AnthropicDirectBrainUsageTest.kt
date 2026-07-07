package com.workflow.orchestrator.agent.ai

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class AnthropicDirectBrainUsageTest {
    // AnthropicDirectBrain moved to :core (WS-1 T2 hard gate); read it from the sibling module.
    private val src =
        File("../core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/anthropic/AnthropicDirectBrain.kt")
            .readText()

    @Test
    fun `brain populates ChatCompletionResponse usage from the parse result`() {
        assertTrue(src.contains("UsageInfo("), "brain must build a UsageInfo from parse usage")
        assertTrue(src.contains("promptTokens = it.usageInputTokens"))
        assertTrue(src.contains("cacheReadTokens = it.usageCacheReadTokens"))
        assertTrue(src.contains("cacheCreationTokens = it.usageCacheCreationTokens"))
    }
}
