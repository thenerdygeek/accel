package com.workflow.orchestrator.core.ai.providers

import com.workflow.orchestrator.core.ai.AnthropicModelCatalog
import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.ModelCache
import com.workflow.orchestrator.core.ai.ModelCatalogService
import com.workflow.orchestrator.core.ai.dto.ModelInfo
import com.workflow.orchestrator.core.ai.protocol.AnthropicNativeProtocol
import com.workflow.orchestrator.core.ai.protocol.ToolProtocol
import com.workflow.orchestrator.core.ai.protocol.XmlToolProtocol
import com.workflow.orchestrator.core.ai.providers.anthropic.AnthropicProviderFactory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Pure unit tests for the configured/available split (WS-1 T1, spec §4.1).
 *
 * [resolveConfiguredFactory] is tested against FAKE [LlmProviderFactory] instances across the full
 * `llmProvider × grantsSourcegraph` matrix — the fakes carry no IntelliJ platform coupling, so this
 * exercises the coercion logic in isolation. [ProviderRegistry] registers BOTH
 * [SourcegraphProviderFactory] and [AnthropicProviderFactory] as of WS-1 T2 (the hard gate — spec
 * §4.2/§4.3), so the `ProviderRegistry.configured(...)` checks below cover the full matrix:
 * sourcegraph-and-granted resolves to SG; everything else (a coerced stale/blank/unknown setting, or
 * an explicit "anthropic") resolves to the registered Anthropic factory.
 *
 * `ProviderRegistry.available(...)` (and `SourcegraphProviderFactory.isAvailable()` directly) is
 * NOT exercised here: it reaches into live IntelliJ platform services (`ConnectionSettings`,
 * `CredentialStore`), unavailable in a headless pure-JUnit5 test — the same reason
 * `BrainFactoryProviderBranchTest` characterizes `BrainFactory`'s platform-coupled branches via
 * source-text contracts rather than direct invocation. The availability-GATING composition
 * (`configured(...).takeIf { it.isAvailable() }`) is instead verified against fakes below, and the
 * real wiring is live-verified in T3's runIde milestone (spec §4.5.5).
 */
class ProviderRegistryTest {

    /** No IntelliJ platform coupling — [isAvailable] is caller-controlled for the test. */
    private class FakeFactory(
        override val id: String,
        private val available: Boolean = true,
    ) : LlmProviderFactory {
        override val order: Int = 0
        override val isNative: Boolean = id == "anthropic"
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            nativeToolCalling = false,
            thinking = false,
            streamingShape = StreamShape.SSE_OPENAI,
            vision = false,
        )
        override fun toolProtocol(): ToolProtocol = error("not exercised by this test")
        override fun modelCatalog(): ModelCatalogService? = null
        override fun listModels(): List<ModelInfo> = emptyList()
        override fun probeUrl(): String? = null
        override fun fallbackChain(): List<String> = emptyList()
        override fun defaultSubagentModel(): String? = null
        override fun isAvailable(): Boolean = available
        override suspend fun createChatBrain(ctx: ChatBrainContext): LlmBrain = error("not exercised by this test")
        override suspend fun createTextBrain(ctx: TextBrainContext): LlmBrain = error("not exercised by this test")
    }

    private fun resolve(
        all: List<LlmProviderFactory>,
        configuredId: String?,
        sourcegraphGranted: Boolean,
    ): LlmProviderFactory = resolveConfiguredFactory(all, configuredId, sourcegraphGranted)

    // ── resolveConfiguredFactory: the coercion matrix (pure — fakes, no platform coupling) ──

    @Test
    fun `sourcegraph configured and granted resolves to sourcegraph`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val resolved = resolve(listOf(sg, anthropic), configuredId = "sourcegraph", sourcegraphGranted = true)
        assertSame(sg, resolved)
    }

    @Test
    fun `sourcegraph configured but not granted coerces to anthropic`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val resolved = resolve(listOf(sg, anthropic), configuredId = "sourcegraph", sourcegraphGranted = false)
        assertSame(anthropic, resolved)
    }

    @Test
    fun `blank configured id coerces to anthropic regardless of grant`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val grantedResult = resolve(listOf(sg, anthropic), configuredId = "", sourcegraphGranted = true)
        val ungrantedResult = resolve(listOf(sg, anthropic), configuredId = "", sourcegraphGranted = false)
        assertSame(anthropic, grantedResult)
        assertSame(anthropic, ungrantedResult)
    }

    @Test
    fun `null configured id coerces to anthropic regardless of grant`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val grantedResult = resolve(listOf(sg, anthropic), configuredId = null, sourcegraphGranted = true)
        val ungrantedResult = resolve(listOf(sg, anthropic), configuredId = null, sourcegraphGranted = false)
        assertSame(anthropic, grantedResult)
        assertSame(anthropic, ungrantedResult)
    }

    @Test
    fun `unknown configured id coerces to anthropic regardless of grant`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val grantedResult = resolve(listOf(sg, anthropic), configuredId = "openai", sourcegraphGranted = true)
        val ungrantedResult = resolve(listOf(sg, anthropic), configuredId = "openai", sourcegraphGranted = false)
        assertSame(anthropic, grantedResult)
        assertSame(anthropic, ungrantedResult)
    }

    @Test
    fun `coerced-to id not yet registered falls back to the base default (first entry)`() {
        // WS-1 T1 shape: coercion picks "anthropic" but only sourcegraph is registered yet
        // (AnthropicProviderFactory lands in T2) — the base default (first entry) covers it.
        val sg = FakeFactory("sourcegraph")
        val resolved = resolve(listOf(sg), configuredId = "anything-else", sourcegraphGranted = false)
        assertSame(sg, resolved)
    }

    // ── WS-2 T2 / WS-3 join point: a THIRD registered id is structurally valid — it resolves to its
    // own factory with NO coercion (grant-independent, since only sourcegraph is grant-gated); an
    // UNREGISTERED id resolves to the DETERMINISTIC anthropic default, never last() (the T8
    // unmatched-fallback latent bug). A synthetic third fake stands in for WS-3's OpenAI. ──

    @Test
    fun `a registered third id resolves to its own factory with no coercion`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val openai = FakeFactory("openai")
        val resolved = resolve(listOf(sg, anthropic, openai), configuredId = "openai", sourcegraphGranted = false)
        assertSame(openai, resolved)
    }

    @Test
    fun `a registered third id is grant-independent — resolves to itself whether or not sourcegraph is granted`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val openai = FakeFactory("openai")
        val all = listOf(sg, anthropic, openai)
        assertSame(openai, resolve(all, configuredId = "openai", sourcegraphGranted = true))
        assertSame(openai, resolve(all, configuredId = "openai", sourcegraphGranted = false))
    }

    @Test
    fun `an unregistered id resolves to the anthropic default — never last(), even with a third id appended`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val openai = FakeFactory("openai") // appended LAST — must NOT become the fallback for an unknown id
        val resolved = resolve(listOf(sg, anthropic, openai), configuredId = "mistral", sourcegraphGranted = true)
        assertSame(anthropic, resolved)
    }

    // ── isKnownProviderCoerced / ProviderRegistry.coercedKnownProvider (T2 fallback-notice gating):
    // fires ONLY when a KNOWN (registered) id was coerced away. An unknown/unregistered persisted id
    // resolves to the default SILENTLY (the T3-m2 latent false-positive / T8 unmatched-fallback fix),
    // and a registered id that resolves to itself is not a coercion. ──

    private fun coerced(all: List<LlmProviderFactory>, configuredId: String?, sourcegraphGranted: Boolean): Boolean =
        isKnownProviderCoerced(all, configuredId, sourcegraphGranted)

    @Test
    fun `coercion notice fires for a known id coerced away — ungranted sourcegraph`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        assertTrue(coerced(listOf(sg, anthropic), configuredId = "sourcegraph", sourcegraphGranted = false))
    }

    @Test
    fun `coercion notice does NOT fire for a known id that resolves to itself`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val all = listOf(sg, anthropic)
        assertFalse(coerced(all, configuredId = "sourcegraph", sourcegraphGranted = true))
        assertFalse(coerced(all, configuredId = "anthropic", sourcegraphGranted = true))
        assertFalse(coerced(all, configuredId = "anthropic", sourcegraphGranted = false))
    }

    @Test
    fun `coercion notice does NOT fire for an unknown or blank or null persisted id — the T8 unmatched-fallback fix`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val all = listOf(sg, anthropic)
        // Each resolves to the default silently — not a provider the user selected in THIS install.
        assertFalse(coerced(all, configuredId = "openai", sourcegraphGranted = true))
        assertFalse(coerced(all, configuredId = "", sourcegraphGranted = false))
        assertFalse(coerced(all, configuredId = null, sourcegraphGranted = false))
    }

    @Test
    fun `coercion notice does NOT fire for a registered third id resolving to itself`() {
        val sg = FakeFactory("sourcegraph")
        val anthropic = FakeFactory("anthropic")
        val openai = FakeFactory("openai")
        assertFalse(coerced(listOf(sg, anthropic, openai), configuredId = "openai", sourcegraphGranted = false))
    }

    @Test
    fun `ProviderRegistry coercedKnownProvider fires only for a stale ungranted sourcegraph — the two shipped ids`() {
        // Real registry (SG + Anthropic), id-only reads: byte-identical notice gate at its single source.
        assertTrue(ProviderRegistry.coercedKnownProvider("sourcegraph", sourcegraphGranted = false))
        assertFalse(ProviderRegistry.coercedKnownProvider("sourcegraph", sourcegraphGranted = true))
        assertFalse(ProviderRegistry.coercedKnownProvider("anthropic", sourcegraphGranted = true))
        assertFalse(ProviderRegistry.coercedKnownProvider("anthropic", sourcegraphGranted = false))
        assertFalse(ProviderRegistry.coercedKnownProvider("unknown-provider", sourcegraphGranted = true))
        assertFalse(ProviderRegistry.coercedKnownProvider("", sourcegraphGranted = false))
    }

    // ── available(): nullability gated by isAvailable() (fakes — the real wiring is live-verified) ──

    @Test
    fun `available is null when the resolved factory is not available`() {
        val sg = FakeFactory("sourcegraph", available = false)
        val resolved = resolve(listOf(sg), configuredId = "sourcegraph", sourcegraphGranted = true)
            .takeIf { it.isAvailable() }
        assertNull(resolved)
    }

    @Test
    fun `available returns the resolved factory when it is available`() {
        val sg = FakeFactory("sourcegraph", available = true)
        val resolved = resolve(listOf(sg), configuredId = "sourcegraph", sourcegraphGranted = true)
            .takeIf { it.isAvailable() }
        assertSame(sg, resolved)
    }

    // ── ProviderRegistry.configured(): both SG and Anthropic registered (WS-1 T2) ──

    @Test
    fun `configured resolves to sourcegraph only when sourcegraph is configured and granted`() {
        val resolved = ProviderRegistry.configured("sourcegraph", sourcegraphGranted = true)
        assertSame(SourcegraphProviderFactory, resolved)
    }

    @Test
    fun `configured coerces sourcegraph-without-grant to the anthropic factory`() {
        val resolved = ProviderRegistry.configured("sourcegraph", sourcegraphGranted = false)
        assertSame(AnthropicProviderFactory, resolved)
    }

    @Test
    fun `configured resolves an explicit anthropic setting to the anthropic factory regardless of grant`() {
        assertSame(AnthropicProviderFactory, ProviderRegistry.configured("anthropic", sourcegraphGranted = true))
        assertSame(AnthropicProviderFactory, ProviderRegistry.configured("anthropic", sourcegraphGranted = false))
    }

    @Test
    fun `configured coerces a blank setting to the anthropic factory`() {
        val resolved = ProviderRegistry.configured("", sourcegraphGranted = false)
        assertSame(AnthropicProviderFactory, resolved)
    }

    @Test
    fun `configured coerces an unknown setting to the anthropic factory`() {
        val resolved = ProviderRegistry.configured("unknown-provider", sourcegraphGranted = true)
        assertSame(AnthropicProviderFactory, resolved)
    }

    // ── resolveAvailableForText(): WS-1 T4 — hoists the deleted LlmBrainFactory.selectLlmBackend
    // truth table (was core/ai/LlmBrainFactory.kt:22-30, pinned by the deleted
    // LlmBackendSelectorTest). Pure + fakes, same reason `available()` above is fake-only:
    // ProviderRegistry.availableForText() calls isAvailable() on the REAL registered singletons,
    // which reach into live IntelliJ platform services unavailable in a headless pure-JUnit5 test.
    //
    // NOT pinned here: AnthropicProviderFactory.isAvailable()'s own blank-token predicate
    // (`!getToken(ANTHROPIC).isNullOrBlank()`, WS-1 T4 review fix — a stored-but-blank token must
    // read as unavailable, matching the old LlmBrainFactory.anthropicConfigured() gate). The fakes
    // here control `isAvailable()` directly, so they can't catch drift in that real predicate, and
    // exercising the real one needs a live CredentialStore/PasswordSafe (Application) — `:core`
    // already has one `BasePlatformTestCase` class (`WorkflowContextEditorIntegrationTest`); adding
    // a second risks the documented "Indexing timeout" collision (see `:agent`'s CLAUDE.md), so this
    // is skipped per that module precedent. Real wiring is live-verified per the T4 gate.

    private fun resolveText(all: List<LlmProviderFactory>, sourcegraphGranted: Boolean): LlmProviderFactory? =
        resolveAvailableForText(all, sourcegraphGranted)

    @Test
    fun `availableForText resolves sourcegraph when granted and available — company behavior preserved`() {
        val sg = FakeFactory("sourcegraph", available = true)
        val anthropic = FakeFactory("anthropic", available = true)
        val resolved = resolveText(listOf(sg, anthropic), sourcegraphGranted = true)
        assertSame(sg, resolved)
    }

    @Test
    fun `availableForText falls through to anthropic when sourcegraph is not granted`() {
        val sg = FakeFactory("sourcegraph", available = true)
        val anthropic = FakeFactory("anthropic", available = true)
        val resolved = resolveText(listOf(sg, anthropic), sourcegraphGranted = false)
        assertSame(anthropic, resolved)
    }

    @Test
    fun `availableForText falls through to anthropic when sourcegraph is granted but unavailable`() {
        val sg = FakeFactory("sourcegraph", available = false)
        val anthropic = FakeFactory("anthropic", available = true)
        val resolved = resolveText(listOf(sg, anthropic), sourcegraphGranted = true)
        assertSame(anthropic, resolved)
    }

    @Test
    fun `availableForText is null when nothing is available`() {
        val sg = FakeFactory("sourcegraph", available = false)
        val anthropic = FakeFactory("anthropic", available = false)
        assertNull(resolveText(listOf(sg, anthropic), sourcegraphGranted = true))
        assertNull(resolveText(listOf(sg, anthropic), sourcegraphGranted = false))
    }

    // ── Real-factory wiring pins (WS-1 T5): `AgentService` no longer branches per-provider at
    // its `toolProtocol()`/`fallbackChain()` call sites — it reads these two methods off
    // `ProviderRegistry.configured(...)` directly. These bodies are pure (no platform I/O), so
    // the per-provider mapping they used to express inline in `AgentService` is pinned HERE
    // instead, at its new single source. `probeUrl()`/`isAvailable()` stay platform-coupled
    // (`ConnectionSettings`/`CredentialStore`) and are not exercised here — same reason
    // `available()` above is fake-only.

    @Test
    fun `AnthropicProviderFactory toolProtocol is the native structured protocol`() {
        assertTrue(AnthropicProviderFactory.toolProtocol() is AnthropicNativeProtocol)
    }

    @Test
    fun `SourcegraphProviderFactory toolProtocol is the XML-in-content protocol`() {
        assertTrue(SourcegraphProviderFactory.toolProtocol() is XmlToolProtocol)
    }

    @Test
    fun `AnthropicProviderFactory fallbackChain forwards to the static Anthropic catalog`() {
        assertEquals(AnthropicModelCatalog.fallbackChain(), AnthropicProviderFactory.fallbackChain())
    }

    @Test
    fun `SourcegraphProviderFactory fallbackChain forwards to ModelCache`() {
        assertEquals(ModelCache.buildFallbackChain(ModelCache.getCached()), SourcegraphProviderFactory.fallbackChain())
    }

    // ── defaultSubagentModel() (WS-1 T7): AgentService's sub-agent default-model push site now
    // delegates to this capability instead of an inline `if (isNative) AnthropicModelCatalog... else
    // null` branch (source-text pinned by ProviderBranchWiringTest); the VALUE mapping is pinned here.

    @Test
    fun `AnthropicProviderFactory defaultSubagentModel forwards to the static sonnet-floor catalog default`() {
        assertEquals(AnthropicModelCatalog.defaultSubagentModel(), AnthropicProviderFactory.defaultSubagentModel())
    }

    @Test
    fun `SourcegraphProviderFactory defaultSubagentModel is null — resolved at the agent call site instead`() {
        assertNull(SourcegraphProviderFactory.defaultSubagentModel())
    }

    // ── listModels() (WS-2 T3): the seam's model-enumeration method, replacing the direct
    // AnthropicModelCatalog.MODELS reads at the three non-fenced call sites (AgentService,
    // AgentController, AgentParentConfigurable).

    @Test
    fun `AnthropicProviderFactory listModels forwards the static catalog ids in order`() {
        assertEquals(
            AnthropicModelCatalog.MODELS.map { it.id },
            AnthropicProviderFactory.listModels().map { it.id },
        )
    }

    @Test
    fun `SourcegraphProviderFactory listModels forwards ModelCache getCached`() {
        assertEquals(ModelCache.getCached(), SourcegraphProviderFactory.listModels())
    }
}
