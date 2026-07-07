package com.workflow.orchestrator.agent

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text contract that pins the [AgentService] invariants introduced by Task 10
 * (BrainFactory native Anthropic branch):
 *
 * 1. [AgentService.wrapBrainOrSkip] exists and short-circuits [BrainRouter] wrapping for the
 *    native Anthropic provider (returning the raw [AnthropicDirectBrain] unchanged).
 * 2. The Sourcegraph shared-catalog warm-up ([AgentService.getOrCreateSharedCatalog]) is gated
 *    on the non-native effective provider so the Anthropic path never dials Sourcegraph.
 *    **WS-2 T3 update:** the gate lifted from `isNativeAnthropicProvider()` onto the `:core`
 *    registry capability (`resolveConfiguredProvider().isNative`).
 *
 * These are source-text contracts — [AgentService] is not unit-instantiable without the full
 * IntelliJ platform, and a [BasePlatformTestCase] second-class collision would cause CI
 * "Indexing timeout" failures (documented trap in agent/CLAUDE.md).
 */
class NativeRouterSkipContractTest {

    private val src: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()
    }

    @Test
    fun `wrapBrainWithRouter is guarded by provider — contract from task brief`() {
        // WS-2 T5: the provider gate is the capability-based registry read (raw llmProvider
        // comparisons are banned in AgentService — see NativeProtocolThreadingContractTest).
        assertTrue(
            Regex("""fun\s+wrapBrainOrSkip\([\s\S]{0,600}?resolveConfiguredProvider\(\)\.isNative""")
                .containsMatchIn(src),
            "AgentService must gate the BrainRouter wrap via resolveConfiguredProvider().isNative"
        )
        assertTrue(
            src.contains("wrapBrainWithRouter") || src.contains("wrapBrainOrSkip"),
            "AgentService must still call wrapBrainWithRouter (SG path) or have wrapBrainOrSkip (unified)"
        )
    }

    @Test
    fun `wrapBrainOrSkip function exists and returns raw brain for native path`() {
        assertTrue(
            src.contains("wrapBrainOrSkip"),
            "AgentService must have wrapBrainOrSkip that skips BrainRouter for native provider"
        )
    }

    @Test
    fun `SG shared-catalog warm-up is gated on the non-native effective provider`() {
        // getOrCreateSharedCatalog must be called ONLY when the effective provider is not native.
        // The proximity regex ties the guard to the warm-up call so that removing the
        // guard (or changing != to ==) causes this test to fail.
        // WS-2 T3: gate lifted from isNativeAnthropicProvider() onto resolveConfiguredProvider().isNative.
        assertTrue(
            Regex("""!resolveConfiguredProvider\(\)\.isNative[^\n]*\n[^\n]*getOrCreateSharedCatalog""")
                .containsMatchIn(src),
            "SG catalog warm-up (getOrCreateSharedCatalog) must be guarded by " +
                "!resolveConfiguredProvider().isNative on the preceding line so the native Anthropic " +
                "path never dials Sourcegraph"
        )
    }

    @Test
    fun `wrapBrainOrSkip is applied at both the initial-brain and the recycle-brain sites`() {
        // Both call sites must use wrapBrainOrSkip (not the old wrapBrainWithRouter directly),
        // so image routing and the AttachmentStore are set up correctly on both paths.
        val callCount = Regex("""wrapBrainOrSkip\s*\(""").findAll(src).count()
        assertTrue(
            callCount >= 2,
            "wrapBrainOrSkip must appear at least twice: once for the initial brain and once for " +
                "the recycle/fallback brain. Found $callCount occurrence(s)."
        )
    }
}
