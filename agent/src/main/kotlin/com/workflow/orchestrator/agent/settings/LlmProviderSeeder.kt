package com.workflow.orchestrator.agent.settings

/**
 * Pure decision for the one-shot provider seed (spec §4 A1). Kept free of IDE types so
 * the full upgrade matrix is testable headlessly (no BasePlatformTestCase — issue #51).
 */
object LlmProviderSeeder {
    const val PROVIDER_SOURCEGRAPH = "sourcegraph"
    const val PROVIDER_ANTHROPIC = "anthropic"

    /**
     * @return the provider value to write, or null to leave [currentProvider] unchanged.
     * The caller stamps the sentinel in ALL cases (including null). [sentinelApplied]
     * short-circuits to null — the one-shot guarantee is part of this tested contract
     * (matrix cell 8), not just the activity's fast-path early return.
     */
    fun decide(
        sentinelApplied: Boolean,
        currentProvider: String?,
        priorAgentUse: Boolean,
        sourcegraphUrlConfigured: Boolean,
        sourcegraphGranted: Boolean,
        presetDefaultProvider: String?,
    ): String? {
        if (sentinelApplied) return null
        if (priorAgentUse) {
            // Upgrader: preserve Sourcegraph behavior for users who were on the old
            // default. Post-flip, never-touched and explicit-anthropic load identically
            // ("anthropic"); the SG-URL guard scopes the seed to users who actually used
            // SG for the LLM, and the availability guard never seeds a provider the gate
            // would immediately block (spec: seed↔gate must not fight).
            val shouldRestoreSourcegraph =
                currentProvider == PROVIDER_ANTHROPIC &&
                    sourcegraphUrlConfigured &&
                    sourcegraphGranted
            return if (shouldRestoreSourcegraph) PROVIDER_SOURCEGRAPH else null
        }
        // Fresh install: apply the company preset when present and grantable (R2).
        val preset = presetDefaultProvider ?: return null
        if (preset == PROVIDER_SOURCEGRAPH && !sourcegraphGranted) return null
        return preset.takeIf { it != currentProvider }
    }
}
