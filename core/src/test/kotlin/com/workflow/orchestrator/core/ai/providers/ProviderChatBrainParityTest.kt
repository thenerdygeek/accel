package com.workflow.orchestrator.core.ai.providers

import com.intellij.openapi.project.Project
import com.workflow.orchestrator.core.ai.AnthropicModelCatalog
import com.workflow.orchestrator.core.ai.OpenAiCompatBrain
import com.workflow.orchestrator.core.ai.anthropic.AnthropicHttpTransport
import com.workflow.orchestrator.core.ai.providers.anthropic.AnthropicDirectBrain
import com.workflow.orchestrator.core.ai.providers.anthropic.AnthropicProviderFactory
import com.workflow.orchestrator.core.services.AttachmentReader
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * The WS-1 T3 **createChatBrain ↔ inline-branch parity pin** — the complement to
 * `ProviderEquivalencePinTest` (which pins provider *selection* but is blind to what values reach the
 * constructed brain). This asserts that, under NON-default settings, the registry-built brain carries
 * the exact same observable config the old `BrainFactory.create()` inline branches produced — the
 * session's real [AttachmentReader], the user's actual thinking/effort toggles, the resolved model,
 * and the tool/param sets — so the T2 placeholder (`AttachmentReader.NONE` / `{ true }` / `"high"`)
 * cannot silently survive the collapse.
 *
 * **Headless strategy.** Each factory's `createChatBrain` does platform I/O (credential + URL reads,
 * and — for the native path — a real [com.workflow.orchestrator.core.ai.anthropic.AnthropicHttpClient]
 * whose constructor touches the IDE proxy/trust). So the pin exercises the pure `assembleChatBrain`
 * seam (the factory's actual brain-construction expression) directly — injecting a fake transport for
 * the native path — and a source-text contract guarantees `createChatBrain` routes through it, closing
 * the "a placeholder re-inlined in createChatBrain" gap without any `BasePlatformTestCase`.
 */
class ProviderChatBrainParityTest {

    private val fakeReader = object : AttachmentReader {
        // Distinct from AttachmentReader.NONE (which returns null/null) so a placeholder-vs-live mixup
        // is observable, not merely reference-inequality.
        override fun readBytes(sha256: String): ByteArray? = ByteArray(1)
        override fun findExtension(sha256: String): String? = "png"
    }

    /** NON-default ctx: thinking OFF, effort "low", a real reader — the drift the pin must catch. */
    private fun nonDefaultCtx(
        modelOverride: String? = null,
        savedModel: String? = "claude-sonnet-4-6",
    ): ChatBrainContext = ChatBrainContext(
        project = mockk<Project>(relaxed = true), // unused by assembleChatBrain / resolveChatModelId
        modelOverride = modelOverride,
        savedModel = savedModel,
        toolNames = { setOf("read_file", "edit_file") },
        paramNames = { setOf("path", "content") },
        attachmentReader = fakeReader,
        thinkingEnabled = { false },
        effort = { "low" },
        apiDebugDir = null,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <T> readPrivate(target: Any, field: String): T {
        val f = target.javaClass.getDeclaredField(field)
        f.isAccessible = true
        return f.get(target) as T
    }

    // ── Anthropic: the LIVE reader/thinking/effort must reach the native brain ──────────────────

    @Test
    fun `anthropic assembleChatBrain threads the live reader, thinking and effort into the brain`() {
        val brain: AnthropicDirectBrain = AnthropicProviderFactory.assembleChatBrain(
            modelId = "claude-sonnet-4-6",
            http = mockk<AnthropicHttpTransport>(relaxed = true),
            ctx = nonDefaultCtx(),
        )

        assertEquals("claude-sonnet-4-6", brain.modelId)
        assertEquals(setOf("read_file", "edit_file"), brain.toolNameSet)
        assertEquals(setOf("path", "content"), brain.paramNameSet)

        // The T2 placeholders were AttachmentReader.NONE / { true } / "high"; the live values must win.
        assertSame(
            fakeReader,
            readPrivate<AttachmentReader>(brain, "attachmentReader"),
            "the session AttachmentReader must reach the brain (not the AttachmentReader.NONE placeholder)",
        )
        assertFalse(
            readPrivate<() -> Boolean>(brain, "thinkingEnabled").invoke(),
            "thinking-off must reach the brain (not the { true } placeholder)",
        )
        assertEquals(
            "low",
            readPrivate<() -> String>(brain, "effort").invoke(),
            "effort=low must reach the brain (not the \"high\" placeholder)",
        )
    }

    @Test
    fun `anthropic resolveChatModelId honours override then saved then catalog default`() {
        assertEquals(
            "override-model",
            AnthropicProviderFactory.resolveChatModelId(nonDefaultCtx(modelOverride = "override-model")),
        )
        assertEquals(
            "claude-sonnet-4-6",
            AnthropicProviderFactory.resolveChatModelId(nonDefaultCtx(modelOverride = "   ")),
            "a blank override must fall through to the saved anthropicModel",
        )
        assertEquals(
            AnthropicModelCatalog.defaultModel(),
            AnthropicProviderFactory.resolveChatModelId(nonDefaultCtx(modelOverride = null, savedModel = null)),
        )
    }

    // ── Sourcegraph: the resolved model + tool/param sets must reach the SG brain ───────────────

    @Test
    fun `sourcegraph assembleChatBrain threads the resolved model and tool-param sets into the brain`() {
        val brain: OpenAiCompatBrain = SourcegraphProviderFactory.assembleChatBrain(
            sgUrl = "https://sourcegraph.example",
            tokenProvider = { null },
            modelId = "anthropic::claude-sonnet",
            ctx = nonDefaultCtx(),
        )

        assertEquals("anthropic::claude-sonnet", brain.modelId)
        assertEquals(setOf("read_file", "edit_file"), brain.toolNameSet)
        assertEquals(setOf("path", "content"), brain.paramNameSet)
    }

    // ── Source-text contracts: createChatBrain must delegate to the pinned assembleChatBrain seam ──

    private fun factorySource(relative: String): String =
        File("src/main/kotlin/com/workflow/orchestrator/core/ai/providers/$relative").readText()

    @Test
    fun `anthropic createChatBrain delegates construction to assembleChatBrain with no re-inlined placeholder`() {
        val src = factorySource("anthropic/AnthropicProviderFactory.kt")
        // Exactly one AnthropicDirectBrain(...) construction, inside the pure assembleChatBrain seam
        // the pin above exercises — so createChatBrain cannot smuggle the T2 placeholder back in.
        assertEquals(
            1,
            Regex("AnthropicDirectBrain\\(").findAll(src).count(),
            "AnthropicDirectBrain must be constructed in exactly one place (assembleChatBrain)",
        )
        assertTrue(
            src.contains("return assembleChatBrain("),
            "createChatBrain must delegate brain construction to assembleChatBrain",
        )
        assertFalse(
            src.contains("AttachmentReader.NONE"),
            "no AttachmentReader.NONE placeholder may remain — the live ctx.attachmentReader is threaded",
        )
    }

    @Test
    fun `sourcegraph createChatBrain delegates construction to assembleChatBrain`() {
        val src = factorySource("SourcegraphProviderFactory.kt")
        // createTextBrain also builds an OpenAiCompatBrain, so no exact-count assertion here — the
        // delegation-presence contract is enough to prove the chat path routes through the pinned seam.
        assertTrue(
            src.contains("return assembleChatBrain("),
            "createChatBrain must delegate brain construction to assembleChatBrain",
        )
    }
}
