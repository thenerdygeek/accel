package com.workflow.orchestrator.core.ai.providers.openai

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Unit tests for [OpenAiSseParser] against hand-built SSE streams (via [OpenAiFrames]) that match the
 * mock `OpenAiSseSerializer`'s exact frame shapes: per-index `tool_calls` assembly (chunked +
 * interleaved), single-frame tool calls, the gated trailing usage frame, `finish_reason` capture,
 * in-band error frames, and malformed-fragment tolerance.
 */
class OpenAiSseParserTest {

    private class Parsed(val result: OpenAiSseParser.Result, val streamedText: String)

    private fun parse(body: String): Parsed {
        val text = StringBuilder()
        val result = OpenAiSseParser.parse(body.lineSequence()) { text.append(it) }
        return Parsed(result, text.toString())
    }

    // ── prose + usage + finish ──────────────────────────────────────────────────

    @Test
    fun `content deltas stream progressively and usage plus finish_reason are captured`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.role(),
                OpenAiFrames.content("Hel"),
                OpenAiFrames.content("lo"),
                OpenAiFrames.finish("stop"),
                OpenAiFrames.usage(prompt = 10, completion = 5),
            ),
        )
        assertEquals("Hello", p.streamedText, "each content fragment must stream through onText")
        assertEquals("Hello", p.result.proseText)
        assertEquals("assistant", p.result.role)
        assertEquals("stop", p.result.finishReason)
        assertNotNull(p.result.usage)
        assertEquals(10, p.result.usage!!.promptTokens)
        assertEquals(15, p.result.usage!!.totalTokens)
        assertTrue(p.result.toolCalls.isEmpty())
    }

    @Test
    fun `usage stays null when the stream omits the usage frame`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.content("hi"),
                OpenAiFrames.finish("stop"),
            ),
        )
        assertNull(p.result.usage, "no usage frame → usage must be null")
    }

    // ── per-index tool-call assembly ─────────────────────────────────────────────

    @Test
    fun `a chunked tool call assembles id, name, and concatenated arguments`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.toolStart(index = 0, id = "call_mock_0", name = "read_file"),
                OpenAiFrames.toolArgs(index = 0, fragment = """{"path":"""),
                OpenAiFrames.toolArgs(index = 0, fragment = """"a.kt"}"""),
                OpenAiFrames.finish("tool_calls"),
            ),
        )
        assertEquals(1, p.result.toolCalls.size)
        val tc = p.result.toolCalls[0]
        assertEquals("call_mock_0", tc.id)
        assertEquals("read_file", tc.function.name)
        assertEquals("""{"path":"a.kt"}""", tc.function.arguments)
        assertEquals("tool_calls", p.result.finishReason)
    }

    @Test
    fun `a single-frame tool call is assembled from one delta`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.toolStart(index = 0, id = "call_0", name = "list_files", args = """{"dir":"."}"""),
                OpenAiFrames.finish("tool_calls"),
            ),
        )
        assertEquals(1, p.result.toolCalls.size)
        assertEquals("list_files", p.result.toolCalls[0].function.name)
        assertEquals("""{"dir":"."}""", p.result.toolCalls[0].function.arguments)
    }

    @Test
    fun `two tool calls interleaved by index across frames stay separated and ordered`() {
        val p = parse(
            OpenAiFrames.body(
                // First frames for both indices (id + name)…
                OpenAiFrames.toolStart(index = 0, id = "call_a", name = "read_file"),
                OpenAiFrames.toolStart(index = 1, id = "call_b", name = "grep"),
                // …then interleaved argument fragments (index 1 before finishing index 0).
                OpenAiFrames.toolArgs(index = 1, fragment = """{"q":"x"}"""),
                OpenAiFrames.toolArgs(index = 0, fragment = """{"path":"a"}"""),
                OpenAiFrames.finish("tool_calls"),
            ),
        )
        assertEquals(2, p.result.toolCalls.size)
        assertEquals("call_a", p.result.toolCalls[0].id)
        assertEquals("read_file", p.result.toolCalls[0].function.name)
        assertEquals("""{"path":"a"}""", p.result.toolCalls[0].function.arguments)
        assertEquals("call_b", p.result.toolCalls[1].id)
        assertEquals("grep", p.result.toolCalls[1].function.name)
        assertEquals("""{"q":"x"}""", p.result.toolCalls[1].function.arguments)
    }

    @Test
    fun `a tool call missing id gets a synthesised call_index id`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.toolStartNoId(index = 0, name = "read_file", args = "{}"),
                OpenAiFrames.finish("tool_calls"),
            ),
        )
        assertEquals(1, p.result.toolCalls.size)
        assertEquals("call_0", p.result.toolCalls[0].id, "a local model omitting id gets a synthetic id")
        assertEquals("read_file", p.result.toolCalls[0].function.name)
    }

    @Test
    fun `blank arguments default to an empty JSON object`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.toolStart(index = 0, id = "c0", name = "noop"),
                OpenAiFrames.finish("tool_calls"),
            ),
        )
        assertEquals("{}", p.result.toolCalls[0].function.arguments)
    }

    // ── error frames + malformed tolerance ───────────────────────────────────────

    @Test
    fun `an in-band error frame is captured as streamError`() {
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.content("partial"),
                OpenAiFrames.error(message = "upstream exploded", type = "server_error", code = "internal"),
            ),
        )
        assertNotNull(p.result.streamError)
        assertEquals("upstream exploded", p.result.streamError!!.message)
        assertEquals("internal", p.result.streamError!!.code)
    }

    @Test
    fun `malformed and non-data lines are tolerated`() {
        val valid = OpenAiFrames.body(OpenAiFrames.content("ok"), OpenAiFrames.finish("stop"))
        val body = "event: ping\n\n" + "data: {not valid json\n\n" + valid
        val p = parse(body)
        assertEquals("ok", p.result.proseText)
        assertEquals("stop", p.result.finishReason)
        assertNull(p.result.streamError)
    }

    @Test
    fun `a nameless tool-call accumulation is dropped as malformed`() {
        // Only argument fragments ever arrive for index 0 — no first frame with a name.
        val p = parse(
            OpenAiFrames.body(
                OpenAiFrames.toolArgs(index = 0, fragment = """{"x":1}"""),
                OpenAiFrames.finish("stop"),
            ),
        )
        assertTrue(p.result.toolCalls.isEmpty(), "a tool call that never received a name must be dropped")
    }
}
