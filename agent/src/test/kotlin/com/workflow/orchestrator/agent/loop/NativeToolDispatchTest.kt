package com.workflow.orchestrator.agent.loop

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class NativeToolDispatchTest {
    // AnthropicDirectBrain moved to :core (WS-1 T2 hard gate); read it from the sibling module.
    private val brainSrc =
        File("../core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/anthropic/AnthropicDirectBrain.kt")
            .readText()

    @Test
    fun `brain converts structured tool_use into ChatMessage toolCalls for Case A dispatch`() {
        assertTrue(brainSrc.contains("toolUseBlocks?.map"), "brain must map structured tool_use to toolCalls")
        assertTrue(brainSrc.contains("ToolCall("))
        assertTrue(brainSrc.contains("protocol = \"native\""))
        // T9 made content conditional (`messageContent`): prose for tool/normal turns, a
        // refusal explanation only on stop_reason=refusal. Dispatch is still via toolCalls,
        // and the non-refusal content still falls back to prose (never the tool XML).
        assertTrue(
            brainSrc.contains("content = messageContent"),
            "content must be messageContent (prose for tool/normal turns; dispatch is via toolCalls, not content)",
        )
        assertTrue(
            brainSrc.contains("r?.proseText ?: accumulated"),
            "non-refusal content must fall back to prose (dispatch is via toolCalls, not content)",
        )
    }
}
