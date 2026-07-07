package com.workflow.orchestrator.agent.settings

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.workflow.orchestrator.core.config.ConfigPreset
import com.workflow.orchestrator.core.config.LlmProviderAvailability
import com.workflow.orchestrator.core.settings.ConnectionSettings
import com.workflow.orchestrator.core.util.ProjectIdentifier
import kotlinx.coroutines.CancellationException

/**
 * One-shot provider seed (spec §4 A1). Runs once per project, gated by
 * [AgentSettings.State.llmProviderSeedApplied]. Lives in :agent because
 * AgentSettings is unreachable from :core (dependency direction :agent → :core).
 */
class LlmProviderSeedStartupActivity : ProjectActivity {
    private val log = Logger.getInstance(LlmProviderSeedStartupActivity::class.java)

    override suspend fun execute(project: Project) {
        try {
            val settings = AgentSettings.getInstance(project)
            val state = settings.state
            if (state.llmProviderSeedApplied) return

            val basePath = project.basePath ?: return
            val priorAgentUse =
                ProjectIdentifier.sessionsDir(basePath).exists() || state.agentEnabled

            val decided = LlmProviderSeeder.decide(
                sentinelApplied = state.llmProviderSeedApplied, // belt & suspenders with the early return above
                currentProvider = state.llmProvider,
                priorAgentUse = priorAgentUse,
                sourcegraphUrlConfigured = ConnectionSettings.getInstance().state.sourcegraphUrl.isNotBlank(),
                sourcegraphGranted = LlmProviderAvailability.isSourcegraphAvailable(),
                presetDefaultProvider = ConfigPreset.resolve().defaultLlmProvider(),
            )
            if (decided != null) {
                log.info("[ProviderSeed] llmProvider '${state.llmProvider}' -> '$decided'")
                state.llmProvider = decided
            } else {
                log.info(
                    "[ProviderSeed] no change (provider='${state.llmProvider}', " +
                        "priorAgentUse=$priorAgentUse); stamping seedApplied",
                )
            }
            state.llmProviderSeedApplied = true
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            // Never break startup; sentinel NOT stamped -> retried next startup.
            log.warn("[ProviderSeed] skipped: ${e.message}")
        }
    }
}
