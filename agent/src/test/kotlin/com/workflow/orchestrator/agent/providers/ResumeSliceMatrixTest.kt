package com.workflow.orchestrator.agent.providers

import com.workflow.orchestrator.agent.session.ApiMessage
import com.workflow.orchestrator.agent.session.ApiRole
import com.workflow.orchestrator.agent.session.ContentBlock
import com.workflow.orchestrator.agent.session.toChatMessage
import com.workflow.orchestrator.core.ai.AssistantMessageParser
import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.ModelCatalogService
import com.workflow.orchestrator.core.ai.ToolUseContent
import com.workflow.orchestrator.core.ai.dto.ModelInfo
import com.workflow.orchestrator.core.ai.protocol.ToolProtocol
import com.workflow.orchestrator.core.ai.providers.ChatBrainContext
import com.workflow.orchestrator.core.ai.providers.LlmProviderFactory
import com.workflow.orchestrator.core.ai.providers.ProviderCapabilities
import com.workflow.orchestrator.core.ai.providers.StreamShape
import com.workflow.orchestrator.core.ai.providers.TextBrainContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * WS-2 T4 — the §5.3 **capability-combo × resume** slice (spec §4.5 pin-before-touch). This is the
 * load-bearing pin for the resume-fence migration: the resume block computes
 * `nativeActive = resolveConfiguredProvider().isNative` and replays the persisted history through
 * [ApiMessage.toChatMessage] (`nativeActive`). This test drives that same projection from a
 * FAKE [LlmProviderFactory] (the seam the migration reads), across the two capability shapes the
 * registry actually ships — a `nativeToolCalling=true` / native provider and a
 * `nativeToolCalling=false` / XML-fallback provider — and asserts the EXACT R2 down-convert
 * semantics (review fix 5), not just "never crashes":
 *
 *  - **native-under-NON-native** (`isNative=false` ⇒ `nativeActive=false`): a persisted `tool_use`
 *    block becomes **re-extractable inline XML** — it parses back through [AssistantMessageParser]
 *    into the original tool call (the resumed SG dialect can dispatch it again); a `tool_result`
 *    block becomes a `role="tool"` message; **`thinking` blocks are DROPPED** (off-provider
 *    signatures are meaningless).
 *  - **native-under-native** (`isNative=true` ⇒ `nativeActive=true`): the typed blocks are lifted
 *    into [com.workflow.orchestrator.core.ai.dto.ChatMessage]'s structured fields, byte-identical to
 *    today's native resume (no XML down-convert).
 *
 * Plain JUnit5 + fakes on purpose — the down-convert path ([ApiMessage.toChatMessage] +
 * [com.workflow.orchestrator.agent.session.ToolUseXmlRenderer]) is pure, so no `BasePlatformTestCase`
 * fixture is needed (a second such class in this module's test JVM hits the headless Indexing-timeout
 * trap; agent/CLAUDE.md).
 */
class ResumeSliceMatrixTest {

    /**
     * Minimal [LlmProviderFactory] fake declaring only the capability flags the resume gate reads
     * ([LlmProviderFactory.isNative] + [LlmProviderFactory.capabilities]). The brain-construction /
     * catalog members are never exercised by the pure down-convert path, so they fail loudly if a
     * future refactor starts touching them from a resume-slice test.
     */
    private class FakeProvider(
        override val id: String,
        override val isNative: Boolean,
        nativeToolCalling: Boolean,
    ) : LlmProviderFactory {
        override val order: Int = 0
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            nativeToolCalling = nativeToolCalling,
            thinking = isNative,
            streamingShape = if (isNative) StreamShape.SSE_ANTHROPIC else StreamShape.SSE_OPENAI,
            vision = true,
        )
        override fun toolProtocol(): ToolProtocol = error("not exercised by the resume-slice pin")
        override fun modelCatalog(): ModelCatalogService? = null
        override fun listModels(): List<ModelInfo> = emptyList()
        override fun probeUrl(): String? = null
        override fun fallbackChain(): List<String> = emptyList()
        override fun defaultSubagentModel(): String? = null
        override fun isAvailable(): Boolean = false
        override suspend fun createChatBrain(ctx: ChatBrainContext): LlmBrain =
            error("not exercised by the resume-slice pin")
        override suspend fun createTextBrain(ctx: TextBrainContext): LlmBrain =
            error("not exercised by the resume-slice pin")
    }

    /** native-tools provider (Anthropic shape): `isNative=true`, `nativeToolCalling=true`. */
    private val nativeToolsProvider = FakeProvider("anthropic", isNative = true, nativeToolCalling = true)

    /** XML-fallback provider (Sourcegraph shape): `isNative=false`, `nativeToolCalling=false`. */
    private val xmlFallbackProvider = FakeProvider("sourcegraph", isNative = false, nativeToolCalling = false)

    /** A persisted native ASSISTANT turn: thinking(+signature) → prose → tool_use. */
    private fun nativeAssistantTurn() = ApiMessage(
        role = ApiRole.ASSISTANT,
        content = listOf(
            ContentBlock.Thinking("secret reasoning", "sig-xyz"),
            ContentBlock.Text("I'll read it."),
            ContentBlock.ToolUse("toolu_1", "read_file", """{"path":"F.kt"}"""),
        ),
        protocol = "native",
    )

    /** A persisted native tool-result turn (role=USER carrying a tool_result block). */
    private fun nativeToolResultTurn() = ApiMessage(
        role = ApiRole.USER,
        content = listOf(ContentBlock.ToolResult("toolu_1", "file bytes here", isError = false)),
        protocol = "native",
    )

    // ── native-under-NON-native (XML-fallback provider ⇒ nativeActive=false) ──────────────

    @Test
    fun `xml-fallback provider replays a native tool_use as re-extractable inline XML`() {
        assertFalse(xmlFallbackProvider.capabilities.nativeToolCalling, "guard: this is the XML-fallback shape")
        val nativeActive = xmlFallbackProvider.isNative // exactly what the resume block projects

        val cm = nativeAssistantTurn().toChatMessage(nativeActive)

        assertNull(cm.protocol, "down-converted turn must NOT carry protocol=native onto the SG wire")
        assertNull(cm.toolUseBlocks, "structured tool_use blocks must not survive the down-convert")
        assertNull(cm.thinkingBlocks, "structured thinking blocks must not survive the down-convert")

        // The load-bearing R2 assertion: the tool_use down-converts to XML that the SG dialect's
        // parser can EXTRACT AGAIN into the original tool call — not just a string that "contains" a tag.
        val parsed = AssistantMessageParser.parse(
            text = cm.content!!,
            toolNames = setOf("read_file"),
            paramNames = setOf("path"),
        )
        val toolUses = parsed.filterIsInstance<ToolUseContent>()
        assertEquals(1, toolUses.size, "the down-converted XML must re-extract to exactly one tool call")
        assertEquals("read_file", toolUses.single().name)
        assertEquals("F.kt", toolUses.single().params["path"])
        assertFalse(toolUses.single().partial, "the re-extracted tool call must be complete, not partial")

        assertTrue(cm.content!!.contains("I'll read it."), "prose survives the down-convert")
    }

    @Test
    fun `xml-fallback provider DROPS thinking on a native resume`() {
        val cm = nativeAssistantTurn().toChatMessage(xmlFallbackProvider.isNative)
        assertFalse(
            cm.content!!.contains("secret reasoning"),
            "off-provider thinking (signature meaningless) must be dropped from the SG-dialect content",
        )
    }

    @Test
    fun `xml-fallback provider turns a native tool_result into a role=tool message`() {
        val cm = nativeToolResultTurn().toChatMessage(xmlFallbackProvider.isNative)
        assertEquals("tool", cm.role)
        assertEquals("toolu_1", cm.toolCallId)
        assertEquals("file bytes here", cm.content)
    }

    // ── native-under-native (native-tools provider ⇒ nativeActive=true) ───────────────────

    @Test
    fun `native-tools provider lifts a native turn into structured fields byte-identical`() {
        assertTrue(nativeToolsProvider.capabilities.nativeToolCalling, "guard: this is the native-tools shape")
        val cm = nativeAssistantTurn().toChatMessage(nativeToolsProvider.isNative)

        assertEquals("native", cm.protocol)
        assertEquals("I'll read it.", cm.content, "prose is preserved verbatim on the native path")

        // Thinking lifted byte-identical (text + signature), NOT down-converted or dropped.
        assertEquals(1, cm.thinkingBlocks?.size)
        assertEquals("secret reasoning", cm.thinkingBlocks?.single()?.thinking)
        assertEquals("sig-xyz", cm.thinkingBlocks?.single()?.signature)

        // tool_use lifted byte-identical (id + name + raw input JSON), NOT rendered to XML.
        assertEquals(1, cm.toolUseBlocks?.size)
        assertEquals("toolu_1", cm.toolUseBlocks?.single()?.id)
        assertEquals("read_file", cm.toolUseBlocks?.single()?.name)
        assertEquals("""{"path":"F.kt"}""", cm.toolUseBlocks?.single()?.inputJson)

        // No XML leaked into the prose on the native path.
        assertFalse(cm.content!!.contains("<read_file>"), "native path must not XML-render the tool_use")
    }

    @Test
    fun `native-tools provider carries a native tool_result's is_error in structured blocks`() {
        val errored = ApiMessage(
            role = ApiRole.USER,
            content = listOf(ContentBlock.ToolResult("toolu_9", "boom", isError = true)),
            protocol = "native",
        )
        val cm = errored.toChatMessage(nativeToolsProvider.isNative)
        assertEquals("tool", cm.role)
        assertEquals("native", cm.protocol)
        assertEquals(1, cm.toolResultBlocks?.size)
        assertEquals("toolu_9", cm.toolResultBlocks?.single()?.toolUseId)
        assertTrue(cm.toolResultBlocks?.single()?.isError == true, "is_error must survive the native lift")
    }

    // ── the matrix cross-check: the SAME persisted turn resumes DIFFERENTLY per provider capability ──

    @Test
    fun `the same native turn resumes structured under native and as XML under xml-fallback`() {
        val turn = nativeAssistantTurn()
        val underNative = turn.toChatMessage(nativeToolsProvider.isNative)
        val underXml = turn.toChatMessage(xmlFallbackProvider.isNative)

        assertEquals("native", underNative.protocol)
        assertNull(underXml.protocol)
        assertEquals(1, underNative.toolUseBlocks?.size)
        assertNull(underXml.toolUseBlocks)
        assertTrue(underXml.content!!.contains("<read_file>"), "XML-fallback down-converts the tool_use")
        assertFalse(underNative.content!!.contains("<read_file>"), "native lifts it structurally")
    }
}
