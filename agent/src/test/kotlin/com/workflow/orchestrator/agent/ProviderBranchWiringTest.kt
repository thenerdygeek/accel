package com.workflow.orchestrator.agent

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text contracts for Task 12: provider-branch wiring (C2 / I1 / I2 / I4).
 *
 * All four assertions use proximity regexes that tie the native Anthropic value to its guard
 * so a trivially-passing whole-file containsMatchIn cannot satisfy them without the actual
 * branch being present.
 *
 * **WS-1 T5 update:** the I1 (probe URL) and I2 (L2 fallback chain) sites no longer branch on
 * `isNativeAnthropicProvider()` inline — they read `resolveConfiguredProvider().probeUrl()` /
 * `.fallbackChain()`, and the per-provider host/chain values now live in
 * `SourcegraphProviderFactory`/`AnthropicProviderFactory` (`:core`). Their pins are rewritten to
 * assert the capability-based delegation at the `AgentService` call site, plus (for the two
 * relocated values) that the native factory still wires the Anthropic-specific value — pinned
 * behaviorally in `:core`'s `ProviderRegistryTest` (pure — both bodies are platform-free) and,
 * for the exact source line, by reading `AnthropicProviderFactory.kt` here too.
 *
 * **WS-1 T6 update:** the I4 (`AgentService.availableModels`) site and the `AgentController`
 * duplicate gate both migrated off `isNativeAnthropicProvider()` onto
 * `resolveConfiguredProvider().isNative` (the `:core` registry capability). Their pins are
 * rewritten to assert the capability-based delegation; `AgentController`'s OWN private helper
 * (the duplicate — distinct from `AgentService`'s fenced one) is gone, replaced by its own
 * `resolveConfiguredProvider()` that calls `ProviderRegistry.configured(...)` directly.
 *
 * **WS-1 T7 update:** the C2 (sub-agent default model) site migrated off its inline
 * `if (resolveConfiguredProvider().isNative) AnthropicModelCatalog.defaultSubagentModel() else
 * null` branch onto `resolveConfiguredProvider().defaultSubagentModel()` — the new
 * `LlmProviderFactory` capability method (sonnet-floor for Anthropic, `null` for Sourcegraph). Its
 * pin is rewritten to assert the capability-based delegation at the `AgentService` call site, plus
 * that the native factory still wires the static catalog value.
 *
 * **WS-2 T3 update:** the I4 site's model ENUMERATION (previously a direct
 * `AnthropicModelCatalog.MODELS` / `ModelCache.getCached()` read in each branch) now goes through
 * the seam's `listModels()` on the already-resolved provider — see the rewritten I4 test below.
 *
 * These are source-text contracts — [AgentService] and [SpawnAgentTool] are not
 * unit-instantiable without the full IntelliJ platform, and a [BasePlatformTestCase]
 * second-class collision would cause CI "Indexing timeout" failures (documented trap in
 * agent/CLAUDE.md).
 */
class ProviderBranchWiringTest {

    private val spawn: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/tools/builtin/SpawnAgentTool.kt")
            .readText()
    }

    private val agent: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()
    }

    private val controller: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt").readText()
    }

    private val anthropicProviderFactory: String by lazy {
        File(
            "../core/src/main/kotlin/com/workflow/orchestrator/core/ai/providers/anthropic/AnthropicProviderFactory.kt"
        ).readText()
    }

    // ── 4b-A T14 / WS-1 T6: picker/display follows the EFFECTIVE provider ────
    @Test
    fun `AgentController picker follows the effective provider, never the raw setting`() {
        // The picker must agree with the brain BrainFactory actually builds — a stale
        // "sourcegraph" setting with no grantor runs Anthropic, so display/load/change
        // must all key on the registry capability (WS-1 T6: resolveConfiguredProvider().isNative).
        val rawComparisons = Regex("""llmProvider\s*[!=]=\s*"anthropic"""")
            .findAll(controller).count()
        assertTrue(
            rawComparisons == 0,
            "AgentController must not compare llmProvider to \"anthropic\" directly " +
                "(found $rawComparisons) — route through resolveConfiguredProvider().isNative."
        )
        val helperIsRegistryBacked = Regex(
            "resolveConfiguredProvider\\(\\)\\s*:\\s*com\\.workflow\\.orchestrator\\.core\\.ai\\.providers\\." +
                "LlmProviderFactory\\s*=[\\s\\S]{0,400}?ProviderRegistry\\.configured[\\s\\S]{0,200}?" +
                "isSourcegraphAvailable"
        ).containsMatchIn(controller)
        assertTrue(
            helperIsRegistryBacked,
            "AgentController.resolveConfiguredProvider() must resolve via " +
                "ProviderRegistry.configured(llmProvider, isSourcegraphAvailable())."
        )
        // The picker verbs each sit behind the registry capability.
        listOf("loadAnthropicModelList", "anthropicModel = model").forEach { token ->
            assertTrue(
                Regex("resolveConfiguredProvider\\(\\)\\.isNative[\\s\\S]{0,400}?" + Regex.escape(token))
                    .containsMatchIn(controller),
                "'$token' must be guarded by resolveConfiguredProvider().isNative within 400 chars."
            )
        }
    }

    // ── C2: sub-agent default model ───────────────────────────────────────────

    /**
     * When native Anthropic is active, the sub-agent default model must come from the static
     * [AnthropicModelCatalog.defaultSubagentModel()] (returns a bare model id such as
     * "claude-sonnet-4-6"), not from [ModelCache.pickSonnetNonThinking] which produces a
     * Sourcegraph-formatted ref that 400s on api.anthropic.com.
     *
     * Commit 732fd3d59 moved the call OUT of SpawnAgentTool (to avoid a mock-Project trap in
     * SpawnAgentToolTest) INTO AgentService, which pushes the resolved bare model id via
     * [spawnAgentTool.nativeSubagentDefaultModel].
     *
     * **WS-1 T7 update:** the per-provider VALUE now lives behind the registry capability —
     * `LlmProviderFactory.defaultSubagentModel()` (sonnet-floor for Anthropic, `null` for
     * Sourcegraph, pinned behaviorally in `:core`'s `ProviderRegistryTest`) — rather than an inline
     * `if (resolveConfiguredProvider().isNative) AnthropicModelCatalog.defaultSubagentModel() else
     * null` branch in `AgentService`. Assertions are rewritten accordingly:
     *  - [AgentService] delegates to `resolveConfiguredProvider().defaultSubagentModel()` with no
     *    provider-literal branch left at the assignment.
     *  - [AnthropicProviderFactory] still wires the static catalog call — the value relocated here
     *    from the old `AgentService` inline branch, it didn't disappear.
     *  - [SpawnAgentTool] still references the pushed field [nativeSubagentDefaultModel] (unchanged
     *    — it never calls the registry itself, preserving the bare-mock-Project safety the `:718`
     *    comment documents).
     */
    @Test
    fun `subagent default model is sourced from the capability-based provider registry`() {
        assertTrue(
            Regex(
                """nativeSubagentDefaultModel\s*=\s*resolveConfiguredProvider\(\)\.defaultSubagentModel\(\)"""
            ).containsMatchIn(agent),
            "AgentService must push nativeSubagentDefaultModel from " +
                "resolveConfiguredProvider().defaultSubagentModel() (WS-1 T7) — no provider-literal " +
                "branching may remain at this assignment site"
        )
        assertTrue(
            anthropicProviderFactory.contains("AnthropicModelCatalog.defaultSubagentModel()"),
            "AnthropicProviderFactory.defaultSubagentModel() must still wire " +
                "AnthropicModelCatalog.defaultSubagentModel() — the sonnet-floor sub-agent default " +
                "relocated here from the old AgentService inline branch"
        )
        // SpawnAgentTool must reference the field pushed by AgentService (not call the catalog directly).
        assertTrue(
            spawn.contains("nativeSubagentDefaultModel"),
            "SpawnAgentTool must reference nativeSubagentDefaultModel (the field pushed by AgentService)"
        )
    }

    // ── I1: OFFLINE probe URL ─────────────────────────────────────────────────

    /**
     * The OFFLINE probe URL must switch from the Sourcegraph URL to the Anthropic API URL when
     * running on the native provider so [NetworkStateService.checkNow] probes the right host.
     *
     * WS-1 T5: `AgentService` no longer branches on the provider name here — it reads
     * `resolveConfiguredProvider().probeUrl()`, and the per-provider host now lives in
     * `SourcegraphProviderFactory`/`AnthropicProviderFactory` (`:core`). This pin instead asserts
     * (a) the `AgentService` call site is the capability-based delegation, with no `if`/`else`
     * provider branch left at the assignment, and (b) the native factory still wires
     * `anthropicApiUrl` — the value the old inline branch used, now relocated.
     */
    @Test
    fun `llmProbeUrl is sourced from the capability-based provider registry`() {
        assertTrue(
            Regex("""llmProbeUrl\s*=\s*resolveConfiguredProvider\(\)\.probeUrl\(\)""").containsMatchIn(agent),
            "llmProbeUrl must be sourced from resolveConfiguredProvider().probeUrl() (WS-1 T5) — " +
                "no provider-literal branching may remain at this assignment site"
        )
        assertTrue(
            anthropicProviderFactory.contains("anthropicApiUrl"),
            "AnthropicProviderFactory.probeUrl() must still wire anthropicApiUrl — the native " +
                "probe host relocated here from the old AgentService inline branch, it didn't disappear"
        )
    }

    // ── I2: L2 fallback chain ─────────────────────────────────────────────────

    /**
     * The L2 fallback chain must be sourced from [AnthropicModelCatalog.fallbackChain()] (bare
     * ids) when on the native provider. Using [ModelCache.buildFallbackChain] on the native path
     * produces Sourcegraph-formatted refs that are invalid on api.anthropic.com.
     *
     * WS-1 T5: the `resolveFallbackChain` lambda body is now a single capability call —
     * `resolveConfiguredProvider().fallbackChain()` — with the per-provider dispatch relocated into
     * `SourcegraphProviderFactory`/`AnthropicProviderFactory` (`:core`, pinned behaviorally by
     * `ProviderRegistryTest`). This pin asserts the `AgentService` delegation shape, plus that the
     * native factory still wires `AnthropicModelCatalog.fallbackChain()`.
     */
    @Test
    fun `L2 fallback chain is sourced from the capability-based provider registry`() {
        assertTrue(
            Regex(
                """resolveFallbackChain\(strategy\)\s*\{[\s\S]{0,450}resolveConfiguredProvider\(\)\.fallbackChain\(\)"""
            ).containsMatchIn(agent),
            "resolveFallbackChain's lambda must delegate to resolveConfiguredProvider().fallbackChain() " +
                "(WS-1 T5) — no provider-literal branching may remain inside it"
        )
        assertTrue(
            anthropicProviderFactory.contains("AnthropicModelCatalog.fallbackChain()"),
            "AnthropicProviderFactory.fallbackChain() must still wire AnthropicModelCatalog.fallbackChain() " +
                "— the native L2 chain relocated here from the old AgentService inline branch"
        )
    }

    // ── I4: availableModels ───────────────────────────────────────────────────

    /**
     * [SystemPrompt.availableModels] must NOT be sourced from [ModelCache.getCached()] on the
     * native provider — that cache is Sourcegraph-only and returns an empty or stale list on
     * api.anthropic.com. The native branch must use the seam's model listing instead.
     *
     * WS-1 T6: the gate migrated from `isNativeAnthropicProvider()` to the `:core` registry
     * capability (`resolveConfiguredProvider().isNative`) — no provider-name literal remains at
     * this call site.
     *
     * **WS-2 T3 update:** both branches now enumerate via `provider.listModels()` (the seam's
     * model-enumeration method) instead of a direct `AnthropicModelCatalog.MODELS` /
     * `ModelCache.getCached()` reference — native gets the seam's static-catalog mapping, SG gets
     * the same `ModelCache.getCached()` list read through the registry. Proximity regex: the
     * `provider.isNative` guard must appear near a `provider.listModels()` call so a disjoint
     * guard fails the test.
     */
    @Test
    fun `availableModels is sourced from the seam's listModels, not a hardcoded catalog reference`() {
        assertTrue(
            Regex(
                """availableModels\s*=\s*resolveConfiguredProvider\(\)\.let\s*\{\s*provider\s*->""" +
                    """[\s\S]{0,200}if\s*\(\s*provider\.isNative\s*\)[\s\S]{0,300}provider\.listModels\(\)"""
            ).containsMatchIn(agent),
            "availableModels must resolve the provider once via resolveConfiguredProvider().let { provider -> ... } " +
                "and branch on provider.isNative, sourcing native models from provider.listModels() (WS-2 T3) " +
                "instead of a raw AnthropicModelCatalog.MODELS enumeration"
        )
        assertTrue(
            agent.contains("formatModelsForPrompt(provider.listModels())"),
            "The non-native (Sourcegraph) branch must also read through provider.listModels() " +
                "(WS-2 T3, equivalent to ModelCache.getCached()), not call ModelCache.getCached() directly"
        )
    }
}
