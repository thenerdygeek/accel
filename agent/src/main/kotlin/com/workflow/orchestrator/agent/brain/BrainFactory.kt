package com.workflow.orchestrator.agent.brain

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.workflow.orchestrator.agent.settings.AgentSettings
import com.workflow.orchestrator.agent.tool.SessionAttachmentAccess
import com.workflow.orchestrator.core.ai.LlmBrain
import com.workflow.orchestrator.core.ai.providers.ChatBrainContext
import com.workflow.orchestrator.core.ai.providers.ProviderRegistry
import com.workflow.orchestrator.core.config.LlmProviderAvailability
import com.workflow.orchestrator.core.services.AttachmentReader

/**
 * Constructs the per-task LLM brain — extracted from `AgentService.createBrain` (Phase 3 cut D).
 *
 * **WS-1 T3:** [create] no longer branches per-provider. It resolves the provider via the `:core`
 * [ProviderRegistry] and delegates brain construction to the chosen factory's `createChatBrain` —
 * the native/Sourcegraph construction now lives entirely in `SourcegraphProviderFactory` /
 * `AnthropicProviderFactory`. This class remains the fork seam for the `:agent`-side inputs the
 * `:core` factories cannot read (settings, the session attachment store, the api-debug dir): it
 * assembles a [ChatBrainContext] carrying those live values.
 *
 * The tool/param name sets are injected as providers (rather than a direct `ToolRegistry`
 * reference) so the factory depends only on what it uses and stays trivially constructible.
 */
class BrainFactory(
    private val project: Project,
    private val toolNames: () -> Set<String>,
    private val paramNames: () -> Set<String>,
    /**
     * Provider for the session-scoped `SessionAttachmentAccess` (wraps the per-session
     * `AttachmentStore`). Its `store` backs native-Anthropic image hydration through the `:core`
     * [AttachmentReader] seam. Returns null outside a live session or when Sourcegraph is the
     * provider. `AgentService` wires this to
     * `{ activeAttachmentStore?.let { SessionAttachmentAccess(it) } }`.
     */
    private val attachmentAccess: () -> SessionAttachmentAccess? = { null },
    /**
     * Provider for the raw session directory (e.g. `sessions/{sid}`). The factory derives the
     * `api-debug/` sub-directory from it for the native path's request dumps when
     * [AgentSettings.State.writeApiDebugDumps] is true. Null outside a live session.
     */
    private val sessionDebugDir: () -> java.io.File? = { null },
) {

    private val log = Logger.getInstance(BrainFactory::class.java)

    /**
     * Create a fresh [LlmBrain] for a task execution. Never cached — always picks up the latest
     * settings (model, URL, token).
     *
     * Resolves the effective provider through [ProviderRegistry] (its coercion is single-sourced in
     * `:core`'s `resolveConfiguredFactory`, pinned by `ProviderRegistryTest` — the legacy `:agent`-side
     * `resolveEffectiveProvider` mirror and its WS-1 T3 equivalence pin are deleted in WS-2 T5),
     * threads the `:agent`-side live values into a [ChatBrainContext], and delegates construction to
     * that provider's factory. The provider-specific "No X configured" error surfaces from inside the
     * factory's `createChatBrain`, exactly as the old inline branches raised it.
     */
    suspend fun create(modelOverride: String? = null): LlmBrain {
        val agentSettings = AgentSettings.getInstance(project)
        val sourcegraphGranted = LlmProviderAvailability.isSourcegraphAvailable()
        val provider = ProviderRegistry.configured(agentSettings.state.llmProvider, sourcegraphGranted)

        // Fallback notice — fire ONLY when the persisted setting names a KNOWN (registered) provider
        // that got coerced to a different one (today: a stale "sourcegraph" choice on an A-alone
        // install → anthropic). An unknown/unregistered persisted id (blank, or a future "openai"
        // before its factory is registered) also resolves to the default, but SILENTLY — it is not a
        // provider the user selected in this install, so no notice (WS-2 T2 generalized N-id coercion
        // + the T3-m2/T8 unmatched-fallback fix). Once-per-IDE-session, in-memory (spec §6.1).
        if (ProviderRegistry.coercedKnownProvider(agentSettings.state.llmProvider, sourcegraphGranted)) {
            ProviderFallbackNotifier.notifyOnce(project)
        }

        // The single ChatBrainContext.savedModel field is provider-specific: the `:core` factory
        // cannot read `:agent`'s two saved-model settings, so this caller maps its persisted saved
        // model to the resolved provider — anthropic → anthropicModel, else → sourcegraphChatModel
        // (matches the old per-branch reads). provider.id is the provider's own declared identity.
        val savedModel = when (provider.id) {
            "anthropic" -> agentSettings.state.anthropicModel
            else -> agentSettings.state.sourcegraphChatModel
        }

        val ctx = ChatBrainContext(
            project = project,
            modelOverride = modelOverride,
            savedModel = savedModel,
            toolNames = toolNames,
            paramNames = paramNames,
            // The session's real AttachmentStore (implements AttachmentReader) — the exact seam the
            // old native branch passed as `access.store`; NONE (text-only) when no session store is
            // in scope, matching the old throwaway-temp-store safety net.
            attachmentReader = attachmentAccess()?.store ?: AttachmentReader.NONE,
            // Live AgentSettings toggles, re-read per request on the native path (SG ignores them).
            thinkingEnabled = { agentSettings.state.anthropicThinkingEnabled },
            effort = { agentSettings.state.anthropicEffort ?: "high" },
            // api-debug/ sub-dir, gated on writeApiDebugDumps (null when off / no session) — the gate
            // stays here because writeApiDebugDumps is an `:agent` setting.
            apiDebugDir = sessionDebugDir()
                ?.let { java.io.File(it, "api-debug") }
                ?.takeIf { agentSettings.state.writeApiDebugDumps },
        )

        log.info("[Agent] Creating brain via provider '${provider.id}' (override=${modelOverride ?: "none"})")
        return provider.createChatBrain(ctx)
    }
}
