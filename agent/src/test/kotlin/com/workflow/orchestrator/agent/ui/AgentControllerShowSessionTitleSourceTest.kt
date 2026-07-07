package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Source-contract pins for W3-K3 (BACKLOG §13 row 1): opening a session from History
 * showed the PREVIOUS session's title in the chat header until something overwrote it —
 * `showSession` swapped the whole conversation view but never pushed the opened session's
 * stored title, so the header kept the last-set value.
 *
 * The fix reads the persisted title (`HistoryItem.task`, the same field the History list
 * renders) off-EDT via the existing `MessageStateHandler.findHistoryItem` helper, then
 * pushes it on EDT with the PLAIN `setSessionTitle` (the animated scramble variant is
 * reserved for fresh AI title generation). A missing/blank title pushes "" so an explicit
 * clear beats a stale title. `resumeViewedSession` needs no separate push — it only ever
 * runs on a session already opened (and therefore already titled) by `showSession`.
 *
 * AgentController is not unit-instantiable (JCEF-bound), so per repo precedent
 * ([AgentControllerShowSessionOffEdtTest], [AgentControllerTitleSanitizeSourceTest]) this
 * pins the source text. Slice boundaries: `fun showSession(` → `fun resumeViewedSession(`
 * (do NOT add new functions between these sentinels — see the sentinel-slice trap note in
 * project memory).
 */
class AgentControllerShowSessionTitleSourceTest {

    private val src = java.io.File(
        "src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt"
    ).readText()

    private val slice = src
        .substringAfter("fun showSession(sessionId: String) {")
        .substringBefore("fun resumeViewedSession(")

    @Test
    fun `showSession pushes the opened session's stored title into the header`() {
        assertTrue(
            slice.contains("dashboard.setSessionTitle(storedTitle)"),
            "showSession must push the stored title — without it the header keeps the previous session's title"
        )
    }

    @Test
    fun `the header push uses the plain title, not the AI-generation scramble variant`() {
        assertFalse(
            slice.contains("setSessionTitleAnimated("),
            "opening a session must NOT play the scramble animation — that is reserved for fresh Haiku generation"
        )
    }

    @Test
    fun `the stored title is read from the persisted History index task field`() {
        assertTrue(
            slice.contains("findHistoryItem("),
            "showSession must read the stored title via MessageStateHandler.findHistoryItem (reuse, not a new loader)"
        )
        assertTrue(
            slice.contains("?.task"),
            "the stored title is HistoryItem.task — the same field the History list renders, so " +
                "header and list stay in sync"
        )
    }

    @Test
    fun `a missing or blank stored title clears the header instead of leaving it stale`() {
        assertTrue(
            slice.contains("isNotBlank()") && slice.contains(".orEmpty()"),
            "a null/blank stored title must resolve to \"\" so the push is an explicit clear, " +
                "not a no-op that leaks the prior title"
        )
    }

    @Test
    fun `the title is read off-EDT and pushed on EDT`() {
        val launchIdx = slice.indexOf("controllerScope.launch(Dispatchers.IO")
        val findIdx = slice.indexOf("findHistoryItem(")
        val invokeIdx = slice.indexOf("invokeLater {")
        val pushIdx = slice.indexOf("dashboard.setSessionTitle(storedTitle)")

        assertTrue(launchIdx >= 0 && findIdx >= 0 && invokeIdx >= 0 && pushIdx >= 0, "all anchors must be present")
        assertTrue(
            findIdx > launchIdx,
            "the History-index read must run INSIDE the IO launch — reading sessions.json on the " +
                "EDT re-introduces the P0-7 freeze"
        )
        assertTrue(
            findIdx < invokeIdx,
            "the title must be resolved off-EDT, before the invokeLater push"
        )
        assertTrue(
            pushIdx > invokeIdx,
            "the setSessionTitle push must run inside the invokeLater block (EDT)"
        )
    }
}
