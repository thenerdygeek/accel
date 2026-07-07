package com.workflow.orchestrator.agent.tools.integration

import com.workflow.orchestrator.agent.tools.ToolResult

/**
 * Input validation helpers for integration tools.
 * Returns a ToolResult error if validation fails, null if valid.
 *
 * Each validator provides actionable feedback so the LLM knows
 * exactly how to fix the issue.
 */
object ToolValidation {

    private val JIRA_KEY_PATTERN = Regex("[A-Z][A-Z0-9]+-\\d+")
    private val BAMBOO_PLAN_KEY_PATTERN = Regex("[A-Z][A-Z0-9]+-[A-Z][A-Z0-9]+")
    private val BAMBOO_BUILD_KEY_PATTERN = Regex("[A-Z][A-Z0-9]+-[A-Z][A-Z0-9]+(-[A-Z][A-Z0-9]+)*-\\d+")

    fun validateJiraKey(key: String): ToolResult? {
        if (key.isBlank()) {
            return error("Jira key cannot be empty. Expected format: PROJ-123")
        }
        if (!JIRA_KEY_PATTERN.matches(key)) {
            return error("Invalid Jira key '$key'. Expected format: PROJ-123 (uppercase project, dash, number)")
        }
        return null
    }

    fun validateBambooPlanKey(planKey: String): ToolResult? {
        if (planKey.isBlank()) {
            return error("Bamboo plan key cannot be empty. Expected format: PROJ-PLAN")
        }
        if (!BAMBOO_PLAN_KEY_PATTERN.matches(planKey)) {
            return error("Invalid Bamboo plan key '$planKey'. Expected format: PROJ-PLAN (e.g., MYAPP-BUILD)")
        }
        return null
    }

    fun validateBambooBuildKey(buildKey: String): ToolResult? {
        if (buildKey.isBlank()) {
            return error("Bamboo build key cannot be empty. Expected format: PROJ-PLAN-123")
        }
        if (!BAMBOO_BUILD_KEY_PATTERN.matches(buildKey)) {
            return error("Invalid Bamboo build key '$buildKey'. Expected format: PROJ-PLAN-123 (plan-level) or PROJ-PLAN-JOB-123 (job-level, e.g., MYAPP-BUILD123-BART-6)")
        }
        return null
    }

    fun validateNotBlank(value: String?, paramName: String): ToolResult? {
        if (value.isNullOrBlank()) {
            return error("'$paramName' cannot be empty.")
        }
        return null
    }

    // Metacharacters git's ref-name rules forbid outright (control chars + space are handled separately).
    private const val GIT_REF_ILLEGAL_CHARS = "~^:?*[\\"

    // ASCII control characters git's ref-name rules forbid: everything below space (0x20) plus DEL (0x7F).
    private const val ASCII_SPACE_CODE = 0x20
    private const val ASCII_DEL_CODE = 0x7F

    /**
     * Validates a git branch name against git's `check-ref-format` rules, so an agent
     * can't create a structurally-invalid branch that fails opaquely at the VCS API.
     * Returns null when valid, an actionable error [ToolResult] otherwise.
     *
     * Rejected (per `git check-ref-format`): blank; a leading '-' (git refuses it and it
     * is an argv-injection vector for any downstream shell-based git call); leading or
     * trailing '/'; consecutive '//'; the sequence '..'; a trailing '.'; the sequence
     * '@{'; the single character '@'; a backslash; ASCII control characters, space, and
     * the metacharacters '~ ^ : ? * ['; any '/'-separated path component that starts with
     * '.' or ends with '.lock'.
     */
    fun validateGitBranchName(name: String?, paramName: String = "branch_name"): ToolResult? {
        if (name.isNullOrBlank()) {
            return error("'$paramName' cannot be empty.")
        }
        fun invalid(reason: String): ToolResult =
            error("Invalid $paramName '$name': $reason. Branch names must follow git's ref-name rules.")

        for (ch in name) {
            val isControl = ch.code < ASCII_SPACE_CODE || ch.code == ASCII_DEL_CODE
            when {
                isControl -> return invalid("contains a control character")
                ch == ' ' -> return invalid("contains a space")
                ch in GIT_REF_ILLEGAL_CHARS -> return invalid("contains the illegal character '$ch'")
            }
        }
        if (name.startsWith("-")) return invalid("must not start with '-'")
        if (name.startsWith("/") || name.endsWith("/")) return invalid("must not start or end with '/'")
        if (name.contains("//")) return invalid("must not contain consecutive slashes '//'")
        if (name.contains("..")) return invalid("must not contain '..'")
        if (name.contains("@{")) return invalid("must not contain the sequence '@{'")
        if (name == "@") return invalid("must not be the single character '@'")
        if (name.endsWith(".")) return invalid("must not end with '.'")
        for (component in name.split('/')) {
            if (component.startsWith(".")) return invalid("path component '$component' must not start with '.'")
            if (component.endsWith(".lock")) return invalid("path component '$component' must not end with '.lock'")
        }
        return null
    }

    /**
     * Standard error result for a missing required parameter.
     * Used by every meta-tool when a required parameter is absent for the chosen action.
     */
    fun missingParam(name: String): ToolResult =
        ToolResult.error("Error: '$name' parameter required", "Error: missing $name")

    fun validateTimeSpent(timeSpent: String): ToolResult? {
        if (timeSpent.isBlank()) {
            return error("'time_spent' cannot be empty. Use Jira format: '2h', '30m', '1d', '1h 30m'")
        }
        if (!timeSpent.matches(Regex("(\\d+[wdhm]\\s*)+", RegexOption.IGNORE_CASE))) {
            return error("Invalid time format '$timeSpent'. Use Jira format: '2h', '30m', '1d 4h', '1w 2d'")
        }
        return null
    }

    private fun error(message: String): ToolResult = ToolResult(
        content = "Validation error: $message",
        summary = message,
        tokenEstimate = ToolResult.ERROR_TOKEN_ESTIMATE,
        isError = true
    )
}
