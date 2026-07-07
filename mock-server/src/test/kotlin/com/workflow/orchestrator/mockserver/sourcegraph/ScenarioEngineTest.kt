package com.workflow.orchestrator.mockserver.sourcegraph

import com.workflow.orchestrator.mockserver.sourcegraph.scenario.EngineMessage
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioEngine
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioLibrary
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioState
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.ScenarioToolCall
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.Turn
import com.workflow.orchestrator.mockserver.sourcegraph.scenario.TurnUsage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScenarioEngineTest {

    private fun engineWith(default: String = ScenarioLibrary.DEFAULT_SCENARIO): Pair<ScenarioEngine, ScenarioLibrary> {
        val library = ScenarioLibrary()
        val state = ScenarioState(default)
        return ScenarioEngine(library, state) to library
    }

    private fun user(text: String) = listOf(EngineMessage("user", text))

    @Test
    fun `advances turn index across successive requests in one conversation`() {
        val (engine, library) = engineWith()
        val scenario = library.byName("read-and-finish")!!

        // Turn 1: only the original user message.
        val t0 = engine.nextTurn(user("please review the project"))
        assertEquals(scenario.turns[0], t0)

        // Turn 2: a tool result was appended; the first user message (the conversation key) is stable.
        val t1 = engine.nextTurn(
            listOf(
                EngineMessage("user", "please review the project"),
                EngineMessage("assistant", "<read_file>...</read_file>"),
                EngineMessage("user", "RESULT of read_file: ..."),
            ),
        )
        assertEquals(scenario.turns[1], t1)
    }

    @Test
    fun `prompt tag selects and resets the scenario`() {
        val (engine, library) = engineWith()
        val expected = library.byName("multi-tool")!!.turns[0]
        val turn = engine.nextTurn(user("[multi-tool] please survey the repo"))
        assertEquals(expected, turn)
        assertEquals("read_file", turn.toolCalls.single().name)
        assertTrue(turn.toolCalls.single().argumentsJson.contains("README.md"))
    }

    @Test
    fun `re-tagging the same conversation resets to turn 0`() {
        val (engine, library) = engineWith()
        engine.nextTurn(user("[edit-scratch] go")) // turn 0
        engine.nextTurn(user("[edit-scratch] go")) // turn 1 (same key, tag re-resets to 0 then advances)
        // Both prior calls reset to 0 because the tag is present each time, so each serves turn 0.
        val again = engine.nextTurn(user("[edit-scratch] go"))
        assertEquals(library.byName("edit-scratch")!!.turns[0], again)
    }

    @Test
    fun `a tagged conversation keeps its cursor when the first user message is rebuilt`() {
        // The live repro: the plugin's resume/auto-wake path rebuilds the first user message with fresh
        // env-details timestamps. Under SHA keying that reset the cursor and replayed turn 1 (spurious
        // re-issued monitor start). Per-tag keying must track the cursor across the rebuild.
        val (engine, library) = engineWith()
        val scenario = library.byName("multi-tool")!!

        // Request 1 — original prompt (env-details timestamp T1) → turn 0.
        assertEquals(scenario.turns[0], engine.nextTurn(user("[multi-tool] survey the repo <env: T1>")))

        // Request 2 — resume: first user message REBUILT with a fresh timestamp; the tag survives, and
        // the latest message is an untagged continuation. Must CONTINUE at turn 1, not reset.
        val t1 = engine.nextTurn(
            listOf(
                EngineMessage("user", "[multi-tool] survey the repo <env: T2>"), // rebuilt, new timestamp
                EngineMessage("assistant", "<read_file>...</read_file>"),
                EngineMessage("user", "RESULT of read_file: ..."),
            ),
        )
        assertEquals(scenario.turns[1], t1)
    }

    @Test
    fun `untagged conversations are unchanged - a rebuilt first message is a new conversation`() {
        // Untagged flows deliberately keep the legacy SHA key: a mutated first message is a NEW
        // conversation (back to turn 0). Only tagged conversations get the stable per-tag cursor.
        val (engine, library) = engineWith()
        val scenario = library.byName(ScenarioLibrary.DEFAULT_SCENARIO)!!

        assertEquals(scenario.turns[0], engine.nextTurn(user("do the thing <env: T1>")))
        val rebuilt = engine.nextTurn(
            listOf(
                EngineMessage("user", "do the thing <env: T2>"), // different SHA → different conversation
                EngineMessage("user", "RESULT ..."),
            ),
        )
        assertEquals(scenario.turns[0], rebuilt)
    }

    @Test
    fun `two different tags maintain independent cursors`() {
        val (engine, library) = engineWith()
        val multi = library.byName("multi-tool")!!
        val edit = library.byName("edit-scratch")!!

        // multi-tool conversation → turn 0 (advances its cursor to 1).
        assertEquals(multi.turns[0], engine.nextTurn(user("[multi-tool] go <T1>")))
        // A DIFFERENT tag is an independent cursor → its own turn 0.
        assertEquals(edit.turns[0], engine.nextTurn(user("[edit-scratch] go <T1>")))
        // Back to multi-tool (resume: tag in a non-latest message) → continues at turn 1, not reset.
        val multiT1 = engine.nextTurn(
            listOf(
                EngineMessage("user", "[multi-tool] go <T2>"),
                EngineMessage("user", "RESULT ..."),
            ),
        )
        assertEquals(multi.turns[1], multiT1)
    }

    @Test
    fun `a tag in a non-latest message still keys the conversation`() {
        val (engine, library) = engineWith()
        val scenario = library.byName("run-command-stream")!!

        // Original: the tag is in the sole user message → turn 0.
        assertEquals(scenario.turns[0], engine.nextTurn(user("[run-command-stream] inspect <T1>")))

        // Resume: the tag now lives ONLY in an earlier message; the latest is an untagged wake event
        // (the bracketed "[wake]" token is not a known scenario, so it neither keys nor resets).
        val t1 = engine.nextTurn(
            listOf(
                EngineMessage("user", "[run-command-stream] inspect <T2>"),
                EngineMessage("assistant", "ran the command"),
                EngineMessage("user", "[wake] monitor fired: build finished"),
            ),
        )
        assertEquals(scenario.turns[1], t1)
    }

    @Test
    fun `admin default scenario is used when no tag present`() {
        val (engine, library) = engineWith(default = "run-command-stream")
        val turn = engine.nextTurn(user("just do the thing"))
        assertEquals(library.byName("run-command-stream")!!.turns[0], turn)
        assertEquals("run_command", turn.toolCalls.single().name)
    }

    @Test
    fun `falls back to read-and-finish by default`() {
        val (engine, library) = engineWith()
        val turn = engine.nextTurn(user("hello"))
        assertEquals(library.byName(ScenarioLibrary.DEFAULT_SCENARIO)!!.turns[0], turn)
    }

    @Test
    fun `unknown tag falls through to the default scenario`() {
        val (engine, library) = engineWith()
        val turn = engine.nextTurn(user("[does-not-exist] hi"))
        assertEquals(library.byName(ScenarioLibrary.DEFAULT_SCENARIO)!!.turns[0], turn)
    }

    @Test
    fun `every scenario terminates with attempt_completion`() {
        val library = ScenarioLibrary()
        library.all().forEach { scenario ->
            val last = scenario.turns.last()
            assertTrue(
                last.toolCalls.any { it.name == "attempt_completion" },
                "Scenario '${scenario.name}' must end with attempt_completion",
            )
        }
    }

    @Test
    fun `error-retry begins with an error turn and still recovers to completion`() {
        val library = ScenarioLibrary()
        val scenario = library.byName("error-retry")!!
        assertTrue(scenario.turns.first().error != null)
        assertTrue(scenario.turns.first().toolCalls.isEmpty())
        assertTrue(scenario.turns.last().toolCalls.any { it.name == "attempt_completion" })
    }

    @Test
    fun `OpenAI serializer renders a well-formed tool-call turn`() {
        val library = ScenarioLibrary()
        val turn = library.byName("read-and-finish")!!.turns[0]
        val sse = OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID)
        assertTrue(sse.contains("data: "))
        assertTrue(sse.contains("\"role\":\"assistant\""))
        assertTrue(sse.contains("<read_file>"))            // XML-in-content (load-bearing)
        assertTrue(sse.contains("\"finish_reason\":\"tool_calls\""))
        assertTrue(sse.contains("\"prompt_tokens\":1200"))
        assertTrue(sse.contains("data: [DONE]"))
    }

    @Test
    fun `Cody serializer renders a well-formed tool-call turn`() {
        val library = ScenarioLibrary()
        val turn = library.byName("read-and-finish")!!.turns[0]
        val sse = CodySseSerializer.serialize(turn)
        assertTrue(sse.contains("\"deltaText\""))
        assertTrue(sse.contains("<read_file>"))
        assertTrue(sse.contains("\"stopReason\":\"tool_use\""))
        assertTrue(sse.contains("event: done"))
    }

    @Test
    fun `both serializers render a text-only turn`() {
        val turn = Turn(textChunks = listOf("hello world"), finishReason = Turn.FINISH_STOP)
        val openai = OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID)
        assertTrue(openai.contains("hello world"))
        assertTrue(openai.contains("\"finish_reason\":\"stop\""))
        assertTrue(openai.contains("data: [DONE]"))

        val cody = CodySseSerializer.serialize(turn)
        assertTrue(cody.contains("hello world"))
        assertTrue(cody.contains("\"stopReason\":\"end_turn\""))
        assertTrue(cody.contains("event: done"))
    }

    @Test
    fun `OpenAI serializer chunks tool-call arguments across multiple frames, grouped by index`() {
        val turn = Turn(
            toolCalls = listOf(
                ScenarioToolCall("read_file", """{"path":"src/main/kotlin/Main.kt"}"""),
                ScenarioToolCall("list_files", """{"path":"."}"""),
            ),
            finishReason = Turn.FINISH_TOOL_CALLS,
        )
        val deltas = toolCallDeltas(OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID))
        val byIndex = deltas.groupBy { it["index"]!!.jsonPrimitive.int }
        assertEquals(2, byIndex.size, "one tool call's frames must not bleed into the other's index")

        fun reassemble(index: Int) = byIndex.getValue(index).joinToString("") {
            it["function"]?.jsonObject?.get("arguments")?.jsonPrimitive?.content ?: ""
        }
        assertEquals("""{"path":"src/main/kotlin/Main.kt"}""", reassemble(0))
        assertEquals("""{"path":"."}""", reassemble(1))
        assertEquals("read_file", byIndex.getValue(0).first()["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals("list_files", byIndex.getValue(1).first()["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        // Only the leading frame per index carries id/type/name; later fragments carry arguments only.
        byIndex.values.forEach { frames ->
            frames.drop(1).forEach { assertFalse(it["function"]!!.jsonObject.containsKey("name")) }
        }
    }

    @Test
    fun `OPENAI_ARGS_SINGLE_FRAME restores the old one-frame-per-tool-call shape`() {
        val turn = Turn(
            toolCalls = listOf(ScenarioToolCall("read_file", """{"path":"src/main/kotlin/Main.kt"}""")),
            finishReason = Turn.FINISH_TOOL_CALLS,
            openAiArgChunkSize = Turn.OPENAI_ARGS_SINGLE_FRAME,
        )
        val deltas = toolCallDeltas(OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID))
        val only = deltas.single()
        assertEquals("call_mock_0", only["id"]?.jsonPrimitive?.content)
        assertEquals("read_file", only["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)
        assertEquals(
            """{"path":"src/main/kotlin/Main.kt"}""",
            only["function"]!!.jsonObject["arguments"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `OpenAI serializer omits the usage chunk iff includeUsage is false`() {
        val turn = Turn(textChunks = listOf("hi"), finishReason = Turn.FINISH_STOP, usage = TurnUsage(10, 5))
        val withUsage = OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID, includeUsage = true)
        val withoutUsage = OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID, includeUsage = false)
        assertTrue(withUsage.contains("\"prompt_tokens\":10"))
        assertFalse(withoutUsage.contains("\"prompt_tokens\""))
        assertTrue(withoutUsage.contains("data: [DONE]"))
    }

    /** Flattened `delta.tool_calls[]` entries across every SSE data frame (excluding `[DONE]`). */
    private fun toolCallDeltas(sse: String) = sse.lineSequence()
        .filter { it.startsWith("data: ") && it != "data: [DONE]" }
        .map { Json.parseToJsonElement(it.removePrefix("data: ")).jsonObject }
        .mapNotNull { it["choices"]!!.jsonArray.firstOrNull()?.jsonObject?.get("delta")?.jsonObject?.get("tool_calls") }
        .flatMap { it.jsonArray }
        .map { it.jsonObject }
        .toList()

    @Test
    fun `Cody serializer emits an in-band error frame for an error turn`() {
        val library = ScenarioLibrary()
        val errorTurn = library.byName("error-retry")!!.turns.first()
        val cody = CodySseSerializer.serialize(errorTurn)
        assertTrue(cody.contains("event: error"))
        assertTrue(cody.contains("\"error\""))
        assertTrue(cody.contains("event: done"))
        assertFalse(cody.contains("attempt_completion"))
    }

    @Test
    fun `built-in feature-area scenarios are registered with the expected first tool`() {
        val library = ScenarioLibrary()
        assertEquals("monitor", library.byName("monitors")!!.turns[0].toolCalls.single().name)
        assertEquals("delegation", library.byName("delegation")!!.turns[0].toolCalls.single().name)
        // Background is *started* via run_command(background:true); background_process manages it.
        val bg = library.byName("background-process")!!
        assertEquals("run_command", bg.turns[0].toolCalls.single().name)
        assertTrue(bg.turns[0].toolCalls.single().argumentsJson.contains("\"background\":true"))
        assertEquals("background_process", bg.turns[1].toolCalls.single().name)
        // Compaction reports near-window prompt usage to nudge the compaction marker.
        assertTrue(library.byName("compaction")!!.turns[0].usage.promptTokens >= 116_000)
    }

    @Test
    fun `plan-mode turn 1 presents a plan and does not auto-terminate`() {
        val library = ScenarioLibrary()
        val plan = library.byName("plan-mode")!!
        assertEquals(2, plan.turns.size, "plan-mode is two turns: present-plan then post-approve act")

        val turn1 = plan.turns[0]
        // Must NOT auto-terminate — no attempt_completion in the plan-presentation turn.
        assertFalse(turn1.toolCalls.any { it.name == "attempt_completion" })
        // Enters plan mode AND presents the plan; needs_more_exploration=false → AgentLoop suspends.
        assertTrue(turn1.toolCalls.any { it.name == "enable_plan_mode" })
        val planRespond = turn1.toolCalls.single { it.name == "plan_mode_respond" }
        assertTrue(planRespond.argumentsJson.contains("\"needs_more_exploration\":false"))
        assertEquals(Turn.FINISH_STOP, turn1.finishReason)

        // Turn 2 (consumed only after Approve) carries the act tool + the terminal attempt_completion.
        val turn2 = plan.turns[1]
        assertTrue(turn2.toolCalls.any { it.name == "create_file" })
        assertTrue(turn2.toolCalls.any { it.name == "attempt_completion" })
    }

    // ── Dynamic custom scenarios ────────────────────────────────────────────────────

    @Test
    fun `custom scenario JSON round-trips - parse, activate, advance, terminate`() {
        val state = SourcegraphState()
        val body = """
            {
              "name": "cowork-flow",
              "turns": [
                {
                  "thinking": "let me look",
                  "text": "reading the file",
                  "toolCalls": [ { "name": "read_file", "arguments": { "path": "A.kt" } } ]
                },
                {
                  "text": "all done",
                  "toolCalls": [ { "name": "attempt_completion", "argumentsJson": "{\"kind\":\"done\",\"result\":\"ok\"}" } ]
                }
              ]
            }
        """.trimIndent()

        val result = state.registerCustomScenario(body)
        assertTrue(result is SourcegraphState.RegisterResult.Ok)
        val ok = result as SourcegraphState.RegisterResult.Ok
        assertEquals("cowork-flow", ok.name)
        assertEquals(2, ok.turnCount)

        // Registered + activated: an untagged conversation now plays the custom scenario.
        val t0 = state.engine.nextTurn(listOf(EngineMessage("user", "go")))
        assertEquals("read_file", t0.toolCalls.single().name)
        // finishReason was inferred (turn has tool calls → tool_calls).
        assertEquals(Turn.FINISH_TOOL_CALLS, t0.finishReason)
        // `arguments` object normalized to XML-in-content.
        assertTrue(OpenAiSseSerializer.serialize(t0, MOCK_MODEL_ID).contains("<path>A.kt</path>"))

        val t1 = state.engine.nextTurn(listOf(EngineMessage("user", "go"), EngineMessage("user", "RESULT: ...")))
        assertEquals("attempt_completion", t1.toolCalls.single().name)
        // `argumentsJson` string form also normalized.
        assertTrue(t1.toolCalls.single().argumentsJson.contains("\"result\":\"ok\""))
    }

    @Test
    fun `custom scenario accepts unknown tool names`() {
        val state = SourcegraphState()
        val body = """
            {"name":"weird","turns":[
              {"toolCalls":[{"name":"totally_made_up_tool","arguments":{"x":1}}]},
              {"toolCalls":[{"name":"attempt_completion","arguments":{"kind":"done","result":"k"}}]}
            ]}
        """.trimIndent()
        assertTrue(state.registerCustomScenario(body) is SourcegraphState.RegisterResult.Ok)
        val turn = state.engine.nextTurn(listOf(EngineMessage("user", "x")))
        assertEquals("totally_made_up_tool", turn.toolCalls.single().name)
        assertTrue(OpenAiSseSerializer.serialize(turn, MOCK_MODEL_ID).contains("<totally_made_up_tool>"))
    }

    @Test
    fun `custom scenario registration rejects malformed input`() {
        val state = SourcegraphState()
        assertTrue(state.registerCustomScenario("not json") is SourcegraphState.RegisterResult.Error)
        assertTrue(
            state.registerCustomScenario("""{"name":"empty","turns":[]}""")
                is SourcegraphState.RegisterResult.Error,
        )
    }

    @Test
    fun `name-plus-turnsJson overload registers from a bare turns array`() {
        val state = SourcegraphState()
        val turnsArray = """[ {"toolCalls":[{"name":"attempt_completion","arguments":{"kind":"done","result":"k"}}]} ]"""
        val result = state.registerCustomScenario("bare", turnsArray)
        assertTrue(result is SourcegraphState.RegisterResult.Ok)
        assertEquals("bare", (result as SourcegraphState.RegisterResult.Ok).name)
        assertTrue(state.listScenarios().contains("bare"))
    }
}
