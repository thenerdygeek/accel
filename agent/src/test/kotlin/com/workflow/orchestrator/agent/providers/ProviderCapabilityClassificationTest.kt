package com.workflow.orchestrator.agent.providers

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * WS-2 T1 (spec §5.1) — classification pin for every `resolveConfiguredProvider().isNative`
 * consumer, per the plan's grep-verified three-bucket split:
 *
 * - **(a) native-tool-calling → `.capabilities.nativeToolCalling`:** no consumer today (inert until
 *   WS-3's OpenAI factory) — nothing to pin here.
 * - **(b) Anthropic-structured → keep `.isNative`:** `AgentService.wrapBrainOrSkip` (BrainRouter-skip
 *   / inline-image gate) and the recycle/fallback `brainFactory` construction. The resume
 *   `nativeActive` gate is also (b)-semantics but is the fenced site migrated in T4 — not pinned
 *   here.
 * - **(c) per-provider saved-model + model-picker selection → fenced to WS-3-beta:** the four
 *   `AgentController` sites (saved-model read x2, picker branch x2) stay on `.isNative` as a
 *   2-provider stand-in, each annotated `// WS-3 JOIN (T2 join-point notes)`.
 *
 * Source-text contracts (not unit tests): [AgentService]/[AgentController] are not
 * unit-instantiable without the full IntelliJ platform (documented `:agent` CLAUDE.md trap).
 */
class ProviderCapabilityClassificationTest {

    private val agentService: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()
    }

    private val agentController: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt").readText()
    }

    // ── (b) Anthropic-structured sites — must stay on `.isNative`, unannotated (not fenced to WS-3) ──

    @Test
    fun `wrapBrainOrSkip BrainRouter-skip gate stays on isNative (bucket b)`() {
        assertTrue(
            Regex("""private fun wrapBrainOrSkip\([\s\S]{0,700}?resolveConfiguredProvider\(\)\.isNative""")
                .containsMatchIn(agentService),
            "wrapBrainOrSkip's BrainRouter-skip gate must stay on resolveConfiguredProvider().isNative " +
                "— it means Anthropic-structured wire/persistence (WS-2 T1 bucket b), not native-tool-calling.",
        )
    }

    @Test
    fun `recycle-fallback brainFactory construction gate stays on isNative (bucket b)`() {
        assertTrue(
            Regex("""val newBrain = if \(resolveConfiguredProvider\(\)\.isNative\)""").containsMatchIn(agentService),
            "The recycle/fallback brainFactory construction gate must stay on " +
                "resolveConfiguredProvider().isNative (Anthropic-structured semantics, WS-2 T1 bucket b).",
        )
    }

    // ── (c) per-provider saved-model + picker sites — fenced to WS-3, each carries the join annotation ──

    private val ws3JoinAnnotation = "WS-3 JOIN (T2 join-point notes): per-provider saved-model"

    @Test
    fun `saved-model read sites (pushInitialState + selectedModelId) both carry the WS-3 join annotation`() {
        val rawSite = "state.anthropicModel else state.sourcegraphChatModel"
        val totalSites = Regex(Regex.escape(rawSite)).findAll(agentController).count()
        val annotatedSites = Regex(
            Regex.escape(ws3JoinAnnotation) + """[\s\S]{0,200}?""" + Regex.escape(rawSite)
        ).findAll(agentController).count()
        assertEquals(2, totalSites, "expected exactly the 2 known saved-model-read sites (:2039, :5360)")
        assertEquals(
            totalSites,
            annotatedSites,
            "every '$rawSite' site must carry the '$ws3JoinAnnotation' annotation within 200 chars " +
                "(WS-2 T1 bucket c — fenced to WS-3-beta per-provider saved-model work).",
        )
    }

    @Test
    fun `picker branch call site (loadModelList) carries the WS-3 join annotation`() {
        assertTrue(
            Regex(
                Regex.escape(ws3JoinAnnotation) +
                    """[\s\S]{0,150}?if \(resolveConfiguredProvider\(\)\.isNative\) \{""" +
                    """\s*\n\s*loadAnthropicModelList\(\)"""
            ).containsMatchIn(agentController),
            "loadModelList's native-picker branch must carry the '$ws3JoinAnnotation' annotation " +
                "(WS-2 T1 bucket c — fenced to WS-3-beta per-provider saved-model work).",
        )
    }

    @Test
    fun `picker branch write site (changeModel) carries the WS-3 join annotation`() {
        assertTrue(
            Regex(
                Regex.escape(ws3JoinAnnotation) +
                    """[\s\S]{0,150}?if \(resolveConfiguredProvider\(\)\.isNative\) \{""" +
                    """\s*\n\s*settings\.state\.anthropicModel = model"""
            ).containsMatchIn(agentController),
            "changeModel's native-picker branch must carry the '$ws3JoinAnnotation' annotation " +
                "(WS-2 T1 bucket c — fenced to WS-3-beta per-provider saved-model work).",
        )
    }
}
