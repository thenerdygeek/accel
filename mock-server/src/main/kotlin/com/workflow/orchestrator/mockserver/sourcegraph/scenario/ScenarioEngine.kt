package com.workflow.orchestrator.mockserver.sourcegraph.scenario

import java.security.MessageDigest

/** A normalized, dialect-agnostic message: the route maps both OpenAI and Cody bodies into this. */
data class EngineMessage(val role: String, val text: String)

/**
 * Dialect-agnostic scenario driver. Given the normalized conversation so far, picks the active
 * scenario (tag → admin default → fallback) and returns the next [Turn] to play, advancing the
 * per-conversation index in [ScenarioState]. The OpenAI and Cody serializers then render the same
 * [Turn] to their respective wire formats.
 *
 * Conversations are keyed by their `[tag]` when one is present (stable across the plugin's
 * resume/auto-wake rebuild), else by a hash of the first user message — see [conversationKey].
 */
class ScenarioEngine(
    private val library: ScenarioLibrary,
    private val state: ScenarioState,
) {

    /** Pick + advance the next [Turn] for the conversation described by [messages]. */
    fun nextTurn(messages: List<EngineMessage>): Turn {
        // Reset/selection trigger is the LATEST user message ONLY: re-issuing a tagged prompt as the
        // newest message replays the scenario from the top. A resume/auto-wake — where the tag lives in
        // an OLDER message and the latest is a wake event or tool result — must NOT reset, so it keeps
        // advancing the same per-tag cursor.
        val latestUserText = messages.lastOrNull { it.role == ROLE_USER }?.text.orEmpty()
        val activationTag = extractScenarioTag(latestUserText)

        val view = state.advance(conversationKey(messages), activationTag)
        val scenario = library.byName(view.scenarioName) ?: library.default()
        val index = view.turnIndex.coerceIn(0, scenario.turns.lastIndex)
        return scenario.turns[index]
    }

    /**
     * Stable per-conversation key.
     *
     * A **tagged** conversation keys by the tag itself (`tag:<name>`) as soon as a known `[tag]` appears
     * in ANY user message. The plugin's resume/auto-wake path rebuilds the first user message with fresh
     * env-details timestamps, which changes the SHA below — so a tagged QA flow would otherwise reset its
     * cursor and replay turn 1. Keying by the (stable) tag makes tagged conversations track
     * deterministically across resumes/rebuilds. First-found across all user messages so it is
     * position-independent (the tag lives in the original prompt, wherever it lands in the rebuilt
     * history). The `tag:` prefix keeps it disjoint from the hex SHA space below.
     *
     * An **untagged** conversation keeps the legacy key: a short SHA-256 of the first user message text
     * (unchanged behavior).
     */
    private fun conversationKey(messages: List<EngineMessage>): String {
        firstScenarioTag(messages)?.let { return "tag:$it" }

        val seed = messages.firstOrNull { it.role == ROLE_USER }?.text
            ?: messages.firstOrNull()?.text
            ?: ""
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    /** First known scenario tag across ALL user messages (first-found order), or null. */
    private fun firstScenarioTag(messages: List<EngineMessage>): String? =
        messages.asSequence()
            .filter { it.role == ROLE_USER }
            .firstNotNullOfOrNull { extractScenarioTag(it.text) }

    /** First `[name]` tag in [text] that names a known scenario, or null. */
    private fun extractScenarioTag(text: String): String? =
        TAG_REGEX.findAll(text)
            .map { it.groupValues[1] }
            .firstOrNull { library.exists(it) }

    companion object {
        const val ROLE_USER = "user"

        // Matches a bracketed lowercase-kebab token, e.g. [multi-tool].
        private val TAG_REGEX = Regex("""\[([a-z0-9][a-z0-9-]*)]""")
    }
}
