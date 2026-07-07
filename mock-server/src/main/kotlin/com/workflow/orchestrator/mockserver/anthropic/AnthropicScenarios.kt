package com.workflow.orchestrator.mockserver.anthropic

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.Scenario
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioToolCall
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.Turn
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.TurnUsage

/**
 * Anthropic-specific default scenarios (real tool names so the loop actually executes them and
 * returns via attempt_completion). Reused by the dialect-agnostic ScenarioEngine/State/Library.
 */
object AnthropicScenarios {

    const val DEFAULT = "native-read-and-finish"

    private fun complete(result: String, p: Int, c: Int) = Turn(
        textChunks = listOf("Done."),
        toolCalls = listOf(ScenarioToolCall("attempt_completion", """{"kind":"done","result":${jsonStr(result)}}""")),
        finishReason = Turn.FINISH_TOOL_CALLS,
        usage = TurnUsage(p, c),
    )

    private fun jsonStr(raw: String) =
        "\"" + raw.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\""

    // Token counts are intentional, monotonic fixture literals (so the token meter is verifiable),
    // not incidental constants — MagicNumber does not apply to this scripted scenario data.
    @Suppress("MagicNumber")
    fun bundled(): List<Scenario> = listOf(
        Scenario(
            DEFAULT,
            listOf(
                Turn(
                    thinking = "The user wants me to read the entry point.",
                    textChunks = listOf("Reading the main file."),
                    toolCalls = listOf(ScenarioToolCall("read_file", """{"path":"src/main/kotlin/Main.kt"}""")),
                    finishReason = Turn.FINISH_TOOL_CALLS,
                    usage = TurnUsage(1200, 80),
                ),
                complete("Reviewed Main.kt.", 1500, 120),
            ),
        ),
        Scenario(
            "native-parallel-tools",
            listOf(
                Turn(
                    textChunks = listOf("Reading both files in parallel."),
                    toolCalls = listOf(
                        ScenarioToolCall("read_file", """{"path":"A.kt"}"""),
                        ScenarioToolCall("read_file", """{"path":"B.kt"}"""),
                    ),
                    finishReason = Turn.FINISH_TOOL_CALLS,
                    usage = TurnUsage(1300, 90),
                ),
                complete("Read A.kt and B.kt.", 1700, 100),
            ),
        ),
        Scenario(
            "native-thinking",
            listOf(
                Turn(
                    thinking = "I should reason carefully before answering.",
                    textChunks = listOf("Here is my analysis."),
                    toolCalls = listOf(
                        ScenarioToolCall("attempt_completion", """{"kind":"done","result":"Analysis complete."}"""),
                    ),
                    finishReason = Turn.FINISH_TOOL_CALLS,
                    usage = TurnUsage(900, 400),
                ),
            ),
        ),
        Scenario(
            "native-redacted-thinking",
            listOf(
                Turn(
                    // REDACTED: sentinel → the serializer emits a redacted_thinking block (opaque data).
                    thinking = "${AnthropicSseSerializer.REDACTED_PREFIX}encrypted-reasoning-blob-xyz",
                    textChunks = listOf("Reasoning was redacted; proceeding."),
                    toolCalls = listOf(
                        ScenarioToolCall("attempt_completion", """{"kind":"done","result":"Done (redacted)."}"""),
                    ),
                    finishReason = Turn.FINISH_TOOL_CALLS,
                    usage = TurnUsage(700, 60),
                ),
            ),
        ),
        Scenario(
            "native-refusal",
            listOf(
                Turn(textChunks = listOf(""), finishReason = "refusal", usage = TurnUsage(50, 1)),
            ),
        ),
    )
}
