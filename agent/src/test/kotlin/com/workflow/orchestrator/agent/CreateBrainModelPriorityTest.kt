// Copyright 2025-2026 Workflow Orchestrator Contributors
// SPDX-License-Identifier: Apache-2.0
package com.workflow.orchestrator.agent

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Paths

/**
 * Source-text regression guard for the model-selection priority at the `BrainFactory.create` seam.
 *
 * Bug reproduced 2026-05-06: a user picked Sonnet in the model chip, but every fresh task created a
 * brain that called `ModelCache.pickBest()` (Opus-thinking first) BEFORE consulting the saved
 * `sourcegraphChatModel`. The saved selection was silently overridden → the API ran Opus → ~5x
 * over-billing for a Sonnet user. The fix: saved selection wins; pickBest is a first-launch fallback.
 *
 * **WS-1 T3 moved the precedence itself.** The pure `override > saved > pickBest > factory-fallback`
 * chain now lives in `:core` (`SourcegraphProviderFactory.resolveModel`) and is pinned behaviorally by
 * `BrainModelResolutionTest` (relocated to `:core`); `create()` no longer calls `ModelCache.pickBest`.
 * What `create()` still owns — and what this test now guards — is that it reads the user's saved chip
 * (`state.sourcegraphChatModel`) and threads it into `ChatBrainContext.savedModel`, so the resolver
 * actually RECEIVES the saved selection that must beat pickBest. If `create()` stops passing it, the
 * resolver falls straight to pickBest and the 5x regression returns.
 */
class CreateBrainModelPriorityTest {

    private val brainFactorySrc: String by lazy {
        // Resolve robustly regardless of Gradle's working directory (project root vs module).
        val rel = "src/main/kotlin/com/workflow/orchestrator/agent/brain/BrainFactory.kt"
        val candidates = listOf(
            Paths.get(rel),
            Paths.get("agent", rel),
            Paths.get("..", "agent", rel),
        )
        val found = candidates.firstOrNull { Files.exists(it) }
            ?: error("Could not locate BrainFactory.kt; tried: $candidates from cwd=${System.getProperty("user.dir")}")
        Files.readString(found)
    }

    @Test
    fun `create threads the saved sourcegraphChatModel into ChatBrainContext savedModel`() {
        val src = brainFactorySrc
        val createStart = src.indexOf("suspend fun create(")
        assertTrue(createStart >= 0, "create() not found in BrainFactory.kt")

        val savedModelReadIdx = src.indexOf("state.sourcegraphChatModel", createStart)
        val savedModelAssignIdx = src.indexOf("savedModel = savedModel", createStart)

        assertTrue(
            savedModelReadIdx >= 0,
            "PRIORITY REGRESSION: create() must read AgentSettings.sourcegraphChatModel — the user's " +
                "saved chip. Without it, the resolver never sees the saved selection and falls to pickBest.",
        )
        assertTrue(
            savedModelAssignIdx >= 0,
            "create() must pass the saved model into ChatBrainContext.savedModel so " +
                "SourcegraphProviderFactory.resolveModel receives it (saved must beat pickBest).",
        )
    }

    @Test
    fun `create no longer calls pickBest directly — the precedence moved to core`() {
        // pickBest now lives in SourcegraphProviderFactory.resolveModel (:core), pinned by
        // BrainModelResolutionTest. A pickBest reappearing in create() would mean the precedence
        // logic drifted back into :agent, splitting the single source of the regression guard.
        assertFalse(
            brainFactorySrc.contains("ModelCache.pickBest("),
            "create() must delegate model resolution to the :core provider factory, not call pickBest itself",
        )
    }
}
