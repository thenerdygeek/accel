package com.workflow.orchestrator.agent.session

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToChatMessageProviderAwareTest {

    private fun nativeAssistant() = ApiMessage(
        role = ApiRole.ASSISTANT,
        content = listOf(
            ContentBlock.Thinking("reasoning", "sig-1"),
            ContentBlock.Text("I'll read it."),
            ContentBlock.ToolUse("toolu_1", "read_file", """{"path":"F.kt"}"""),
        ),
        protocol = "native",
    )

    @Test
    fun `native persisted + native active populates structured fields`() {
        val cm = nativeAssistant().toChatMessage(nativeActive = true)
        assertEquals("native", cm.protocol)
        assertEquals(1, cm.thinkingBlocks?.size)
        assertEquals("sig-1", cm.thinkingBlocks?.first()?.signature)
        assertEquals(1, cm.toolUseBlocks?.size)
        assertEquals("read_file", cm.toolUseBlocks?.first()?.name)
        assertEquals("I'll read it.", cm.content)
    }

    @Test
    fun `native persisted + SG active down-converts (tool_use to XML, thinking dropped)`() {
        val cm = nativeAssistant().toChatMessage(nativeActive = false)
        assertNull(cm.protocol, "down-converted message must not carry native protocol onto the SG wire")
        assertNull(cm.toolUseBlocks)
        assertNull(cm.thinkingBlocks)
        assertTrue(cm.content!!.contains("<read_file>"), "tool_use must render as XML for the SG dialect")
        assertTrue(!cm.content!!.contains("reasoning"), "thinking must be dropped off-provider")
    }

    @Test
    fun `native tool_result + SG active becomes a TOOL RESULT tool-role message`() {
        val toolResult = ApiMessage(
            role = ApiRole.USER,
            content = listOf(ContentBlock.ToolResult("toolu_1", "file bytes", isError = false)),
            protocol = "native",
        )
        val cm = toolResult.toChatMessage(nativeActive = false)
        assertEquals("tool", cm.role)
        assertEquals("toolu_1", cm.toolCallId)
    }

    @Test
    fun `legacy protocol null is unchanged both ways`() {
        val legacy = ApiMessage(role = ApiRole.ASSISTANT, content = listOf(ContentBlock.Text("hi")))
        assertEquals("hi", legacy.toChatMessage(nativeActive = true).content)
        assertEquals("hi", legacy.toChatMessage(nativeActive = false).content)
    }

    @Test
    fun `mixed legacy+native history rebuilds correctly under an active native provider (B8 resume)`() {
        // Simulates the AgentService:3376 resume rebuild over a List<ApiMessage> mixing a legacy
        // (protocol=null) turn and a native (protocol="native") turn — the D5 "no retroactive
        // conversion" contract: legacy replays as prose, native populates structured fields.
        val legacyXml = "<read_file><path>Old.kt</path></read_file>"
        val history = listOf(
            // legacy, protocol null
            ApiMessage(role = ApiRole.ASSISTANT, content = listOf(ContentBlock.Text(legacyXml))),
            ApiMessage(role = ApiRole.USER, content = listOf(ContentBlock.Text("continue"))),
            nativeAssistant(), // protocol="native" with Thinking/Text/ToolUse
        )
        val rebuilt = history.map { it.toChatMessage(nativeActive = true) }
        assertEquals(3, rebuilt.size)
        // Legacy turn: prose flatten, no structured fields.
        assertNull(rebuilt[0].protocol)
        assertNull(rebuilt[0].toolUseBlocks)
        assertTrue(
            rebuilt[0].content!!.contains("<read_file>"),
            "legacy XML replays as prose (no retroactive conversion)",
        )
        // Native turn: structured fields populated.
        assertEquals("native", rebuilt[2].protocol)
        assertEquals(1, rebuilt[2].toolUseBlocks?.size)
        assertEquals("read_file", rebuilt[2].toolUseBlocks?.first()?.name)
        assertEquals(1, rebuilt[2].thinkingBlocks?.size)
    }

    @Test
    fun `thinking-only native turn populates thinkingBlocks so it does not resume dead`() {
        // Carry-over from the T4 review: a native turn with ONLY thinking (no prose, no tool_use)
        // must NOT resume as a dead ChatMessage(content="") — thinkingBlocks must be populated so the
        // request mapper can replay the extended-thinking block on the native path.
        val thinkingOnly = ApiMessage(
            role = ApiRole.ASSISTANT,
            content = listOf(ContentBlock.Thinking("just reasoning", "sig-only")),
            protocol = "native",
        )
        val cm = thinkingOnly.toChatMessage(nativeActive = true)
        assertEquals("native", cm.protocol)
        assertEquals(1, cm.thinkingBlocks?.size)
        assertEquals("sig-only", cm.thinkingBlocks?.first()?.signature)
        assertNull(cm.toolUseBlocks, "no tool_use blocks in a thinking-only turn")
        assertEquals("", cm.content, "no prose, but the turn is alive via thinkingBlocks")
    }
}
