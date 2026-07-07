package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text pin: verifies the critical structural properties of [AgentService.resumeSession]:
 * 1. Uses [AsyncEventResumeSynthesis] for card synthesis.
 * 2. Binds `drainedGroups` once (exactly one drainGrouped() call — no double-drain).
 * 3. Deduplicates against the in-memory `savedUiMessages` (not a fresh disk reload).
 * 4. Card synthesis is inside the cs.launch job, onto the resume-local handler (not appendAsyncEventCardToSession).
 */
class AsyncEventResumeSynthesisPinTest {

    private val agentServiceSource: String by lazy {
        val f = File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt")
        check(f.exists()) { "AgentService.kt not found at ${f.absolutePath}" }
        f.readText()
    }

    @Test
    fun `resumeSession contains AsyncEventResumeSynthesis`() {
        assertTrue(
            agentServiceSource.contains("AsyncEventResumeSynthesis"),
            "AgentService.resumeSession must reference AsyncEventResumeSynthesis",
        )
    }

    @Test
    fun `resumeSession contains drainedGroups binding`() {
        assertTrue(
            agentServiceSource.contains("drainedGroups"),
            "AgentService.resumeSession must bind drainedGroups",
        )
    }

    @Test
    fun `resumeSession deduplicates against savedUiMessages asyncEventData ids`() {
        assertTrue(
            agentServiceSource.contains("savedUiMessages.mapNotNull { it.asyncEventData?.id }"),
            "AgentService.resumeSession must dedup against savedUiMessages.mapNotNull { it.asyncEventData?.id }",
        )
    }

    @Test
    fun `resumeSession calls drainGrouped exactly once`() {
        val count = agentServiceSource.split("drainGrouped()").size - 1
        assertEquals(
            1, count,
            "AgentService.resumeSession must call drainGrouped() exactly once (found $count occurrences in source)",
        )
    }

    // ── L7: wake cards ride the ONE hydration push; the resume ask is attributed ──────────────────

    @Test
    fun `resumeSession peeks durable queue items for the wake cards`() {
        assertTrue(
            agentServiceSource.contains("peekDurable()"),
            "resumeSession must peek durable queue items (non-consuming) to synthesize the wake cards",
        )
    }

    @Test
    fun `resumeSession folds the wake cards into the hydration push (peek precedes onUiMessagesLoaded)`() {
        val peekIdx = agentServiceSource.indexOf("peekDurable()")
        val hydrateIdx = agentServiceSource.indexOf("onUiMessagesLoaded?.invoke(hydrationMessages)")
        assertTrue(peekIdx >= 0, "resumeSession must peek durable items")
        assertTrue(hydrateIdx >= 0, "resumeSession must push hydration via onUiMessagesLoaded(hydrationMessages)")
        assertTrue(
            peekIdx < hydrateIdx,
            "the durable peek + wake-card synthesis MUST run before the hydration push so cards render live at wake",
        )
    }

    @Test
    fun `resumeSession keeps wake cards out of savedUiMessages so the resume ask type stays correct`() {
        // The hydration payload is a separate list; savedUiMessages must NOT be reassigned to include
        // the ASYNC_EVENT cards (they have ask=null / ts=event-time and would flip a completed-task
        // resume to a plain resume + skew the time-ago). Guard against a regression that folds them in.
        assertFalse(
            agentServiceSource.contains("savedUiMessages = savedUiMessages + wakeCards"),
            "wake cards must ride hydrationMessages, never be folded back into savedUiMessages",
        )
    }

    @Test
    fun `resumeSession attributes the resume ask via buildResumeAskText`() {
        assertTrue(
            agentServiceSource.contains("ResumeHelper.buildResumeAskText(agoText, wakeCards)"),
            "resumeSession must build the resume ask line via ResumeHelper.buildResumeAskText",
        )
    }
}
