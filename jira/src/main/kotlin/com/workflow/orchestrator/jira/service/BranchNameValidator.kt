package com.workflow.orchestrator.jira.service

object BranchNameValidator {

    private val INVALID_CHARS = Regex("[^a-z0-9/\\-]")

    /**
     * Default Jira issue-type → branch-prefix vocabulary. Mirrors the default of
     * [com.workflow.orchestrator.core.settings.PluginSettings.State.issueTypeToPrefixMap] so
     * behavior is identical out of the box when the setting is absent/blank.
     */
    val DEFAULT_ISSUE_TYPE_PREFIXES: Map<String, String> = mapOf(
        "bug" to "bugfix",
        "story" to "feature",
        "user story" to "feature",
        "task" to "task",
        "sub-task" to "task",
        "subtask" to "task",
        "improvement" to "improvement",
        "epic" to "epic",
        "spike" to "spike",
        "hotfix" to "hotfix"
    )

    /**
     * Parses the comma-separated `issueType=prefix`
     * [com.workflow.orchestrator.core.settings.PluginSettings.State.issueTypeToPrefixMap] setting.
     * Each pair is split on the first `=`; issue-type keys are trimmed and lowercased, prefixes
     * are trimmed. Malformed pairs (no `=`, blank key, or blank value) are skipped. A null or
     * effectively-empty configuration falls back to [DEFAULT_ISSUE_TYPE_PREFIXES].
     */
    fun parseIssueTypePrefixMap(raw: String?): Map<String, String> {
        val parsed = raw
            ?.split(',')
            ?.mapNotNull { entry ->
                val idx = entry.indexOf('=')
                if (idx <= 0) return@mapNotNull null
                val key = entry.substring(0, idx).trim().lowercase()
                val value = entry.substring(idx + 1).trim()
                if (key.isBlank() || value.isBlank()) null else key to value
            }
            ?.toMap()
            .orEmpty()
        return parsed.ifEmpty { DEFAULT_ISSUE_TYPE_PREFIXES }
    }

    /**
     * Maps Jira issue type names to conventional branch prefixes.
     * Unknown types default to "feature". [mapping] is normally
     * [PluginSettings.issueTypeToPrefixMap][com.workflow.orchestrator.core.settings.PluginSettings.State.issueTypeToPrefixMap]
     * parsed via [parseIssueTypePrefixMap].
     */
    fun issueTypeToPrefix(issueTypeName: String?, mapping: Map<String, String> = DEFAULT_ISSUE_TYPE_PREFIXES): String {
        if (issueTypeName == null) return "feature"
        return mapping[issueTypeName.lowercase()] ?: "feature"
    }

    /**
     * Generates a branch name from the pattern and issue details.
     *
     * Supported placeholders:
     * - {ticketId} — the Jira ticket key (e.g. PROJ-123)
     * - {summary} — sanitized ticket summary
     * - {type} — issue type prefix (bugfix, feature, task, improvement, etc.)
     * - {ai-summary} — replaced separately by AI-generated slug (caller must pre-replace)
     *
     * @param aiSummary If non-null, replaces {ai-summary} in the pattern
     */
    fun generateBranchName(
        pattern: String,
        ticketId: String,
        summary: String,
        maxSummaryLength: Int = 50,
        issueTypeName: String? = null,
        aiSummary: String? = null,
        issueTypePrefixMap: Map<String, String> = DEFAULT_ISSUE_TYPE_PREFIXES
    ): String {
        val sanitizedSummary = summary
            .lowercase()
            .replace(INVALID_CHARS, "-")
            .replace(Regex("-+"), "-")
            .trim('-')
            .take(maxSummaryLength)
            .trimEnd('-')

        val typePrefix = issueTypeToPrefix(issueTypeName, issueTypePrefixMap)

        var result = pattern
            .replace("{ticketId}", ticketId)
            .replace("{summary}", sanitizedSummary)
            .replace("{type}", typePrefix)

        if (aiSummary != null) {
            result = result.replace("{ai-summary}", aiSummary)
        }

        return result
    }

    /**
     * Whether the given pattern contains the {ai-summary} placeholder.
     */
    fun requiresAiSummary(pattern: String): Boolean =
        pattern.contains("{ai-summary}")
}
