package com.workflow.orchestrator.konsist

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * WS-1 T6 / R3 guard (spec §6.2, MEDIUM-3) — mirrors [SourcegraphReferenceWhitelistTest]'s
 * mechanism. Call sites reading a provider-name literal (`"anthropic"` / `"sourcegraph"`) or
 * referencing `AnthropicModelCatalog` directly, rather than going through the `:core` provider
 * seam (`LlmProviderFactory` / `ProviderRegistry`), are a design smell outside the seam's own
 * home (`core/ai/providers/`). The compiler alone can't catch these — referencing
 * `AnthropicModelCatalog` from `AgentController`/`SpawnAgentTool` compiles fine even where it is
 * NOT yet routed through the registry — so this is a file-level whitelist gate: adding a provider
 * literal / `AnthropicModelCatalog` reference to a NEW file fails this test.
 *
 * **Whitelist as of WS-2 T5 (final).** The set below is the surviving legacy:
 *  - `AgentService.kt` — the `isNativeAnthropicProvider()` def (the `"anthropic"` string-compare)
 *    and its WS-1 T3 equivalence pin (`ProviderEquivalencePinTest`) are deleted in WS-2 T5; every
 *    former call site routes through the `:core` seam: the catalog-selection gates
 *    (`selectModelCatalog`/`sharedCatalog` construction) via `resolveConfiguredProvider().isNative`
 *    in WS-2 T3, and the resume fence (`availableModels`/`nativeActive`) via
 *    `resolveConfiguredProvider()`/`listModels()` in WS-2 T4 — no `AnthropicModelCatalog.MODELS`
 *    enumeration remains at any call site. The file STAYS whitelisted post-T5: a backtick-quoted
 *    `"anthropic"` mention in the `anthropicModelCatalog` KDoc plus the lazily-cached
 *    `AnthropicModelCatalogService()` construction it documents are still genuine (if orthogonal)
 *    matches (co-located out of `AgentService` when next touched).
 *  - `BrainFactory.kt` — the `resolveEffectiveProvider()` coercion mirror is deleted alongside
 *    `AgentService`'s def in WS-2 T5 (same commit). The file STAYS whitelisted: `create()`'s
 *    `savedModel` mapping (`"anthropic" -> agentSettings.state.anthropicModel`) is an unrelated,
 *    still-live literal.
 *  - The `core/ai/` catalog location (`AnthropicModelCatalog(Service)`, `ModelCatalogService`,
 *    `ModelCache`, `ModelModels.kt`) — co-location into `core/ai/providers/` is deferred
 *    (WS-1 T2/MEDIUM-2); these are the seam's own (temporarily unmoved) home, not call sites.
 *  - `AgentParentConfigurable.kt` — the settings dropdown migrates in WS-1 T8, not here.
 *  - Pre-existing, provider-seam-unrelated literal couplings (HTTP interceptor host
 *    classification, `ConfigPreset` KDoc, API-doc family ids, `ProjectContextTool`'s own
 *    effective-provider read, `AgentTabProvider`'s banner gating) — real but orthogonal to the
 *    provider-construction seam this plan hardens. (The former `:plugin-b` `CompanyBConfigPreset.kt`
 *    entry is pruned here — public-clean-A plan Task 2 — its module moved to repo B.)
 *
 * The whitelist does NOT go empty at WS-2 T5 — `AgentService.kt`/`BrainFactory.kt` both carry
 * genuine literals unrelated to the deleted symbols (above). Future work may still tighten the
 * remaining entries; this test's own `whitelist has no dead entries` case catches over-retention.
 */
class ProviderLiteralWhitelistTest {

    private val whitelist = setOf(
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/brain/BrainFactory.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/AgentParentConfigurable.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/AgentSettings.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/settings/LlmProviderSeeder.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/apidocs/ApiDocLoader.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/apidocs/ApiDocModel.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/tools/builtin/ProjectContextTool.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt",
        "agent/src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentTabProvider.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/AnthropicModelCatalog.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/AnthropicModelCatalogService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/dto/ModelModels.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/ModelCache.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/ai/ModelCatalogService.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/config/ConfigPreset.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/CachingInterceptor.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/HttpMetricsInterceptor.kt",
        "core/src/main/kotlin/com/workflow/orchestrator/core/http/MutationInvalidationInterceptor.kt",
    )

    private val scannedRoots = listOf("core", "agent", "jira", "bamboo", "sonar", "pullrequest")

    /** The seam's own home — files here are expected to name providers/the catalog freely. */
    private val exemptPathFragment = "core/ai/providers/"

    private val literalPatterns = listOf(
        Regex("\"anthropic\""),
        Regex("\"sourcegraph\""),
        Regex("AnthropicModelCatalog"),
    )

    private fun repoRoot(): File {
        var dir = File("").absoluteFile
        while (true) {
            if (File(dir, "settings.gradle.kts").exists()) return dir
            dir = dir.parentFile ?: error("repo root not found")
        }
    }

    private fun currentOffenders(): Set<String> {
        val root = repoRoot()
        return scannedRoots.flatMap { module ->
            File(root, "$module/src/main").walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .filterNot { it.relativeTo(root).invariantSeparatorsPath.contains(exemptPathFragment) }
                .filter { file -> literalPatterns.any { it.containsMatchIn(file.readText()) } }
                .map { it.relativeTo(root).invariantSeparatorsPath }
                .toList()
        }.toSet()
    }

    @Test
    fun `no NEW production file outside core-ai-providers references a provider literal or AnthropicModelCatalog`() {
        val newcomers = currentOffenders() - whitelist
        assertTrue(
            newcomers.isEmpty(),
            "New provider-literal / AnthropicModelCatalog couplings outside core/ai/providers/ " +
                "(route through LlmProviderFactory/ProviderRegistry instead, or justify a " +
                "whitelist addition in review): $newcomers",
        )
    }

    @Test
    fun `whitelist has no dead entries`() {
        val dead = whitelist - currentOffenders()
        assertTrue(dead.isEmpty(), "Prune resolved couplings from the whitelist: $dead")
    }
}
