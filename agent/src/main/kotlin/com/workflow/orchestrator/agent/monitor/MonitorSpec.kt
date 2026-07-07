package com.workflow.orchestrator.agent.monitor

import kotlinx.serialization.Serializable

/** Serializable description of a running monitor, persisted to monitors.json so monitors can be
 *  re-armed on session resume with the SAME id. params hold the raw tool params (all strings). */
@Serializable
data class MonitorSpec(
    val id: String,
    val sourceType: String,          // "shell" | "bamboo" | "pull_request" | "jira_ticket" | "jira_sprint" | "sonar_gate" | "sonar_issues"
    val description: String,
    val params: Map<String, String>, // e.g. {"command":..,"filter":..} / {"plan_key":..,"level":..} / {"pr_id":..,"aspects":..} / {"project_key":..,"min_severity":..}
) {
    /**
     * Human-readable identity for this monitor, used as the async-event card label so the live/resume
     * UI attributes an auto-wake to a meaningful name instead of the opaque `{sourceType}-{8char}` id.
     * Prefers the explicit [description]; for a shell monitor with no description it falls back to the
     * `command` (plus its `filter`). The [id] is the ultimate fallback so the label is never blank.
     */
    fun humanLabel(): String {
        if (description.isNotBlank()) return description
        if (sourceType == "shell") {
            val command = params["command"]?.trim().orEmpty()
            val filter = params["filter"]?.trim().orEmpty()
            return when {
                command.isBlank() -> id
                filter.isBlank() -> command
                else -> "$command ~ $filter"
            }
        }
        return id
    }
}
