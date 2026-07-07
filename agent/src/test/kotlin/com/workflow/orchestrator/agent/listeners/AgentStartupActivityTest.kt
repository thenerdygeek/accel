package com.workflow.orchestrator.agent.listeners

import com.workflow.orchestrator.agent.session.ApiMessage
import com.workflow.orchestrator.agent.session.ApiRole
import com.workflow.orchestrator.agent.session.ContentBlock
import com.workflow.orchestrator.agent.session.HistoryItem
import com.workflow.orchestrator.agent.session.MessageStateHandler
import com.workflow.orchestrator.agent.session.SessionLock
import com.workflow.orchestrator.agent.session.UiMessage
import com.workflow.orchestrator.agent.session.UiMessageType
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class AgentStartupActivityTest {

    @TempDir
    lateinit var tempDir: Path

    private val alwaysInterrupted: (String) -> Boolean = { true }

    private fun item(id: String, ts: Long, status: String? = null) =
        HistoryItem(id = id, ts = ts, task = "t", status = status)

    private fun api(role: ApiRole, text: String) = ApiMessage(role, listOf(ContentBlock.Text(text)))

    private fun uiSay(text: String, partial: Boolean) =
        UiMessage(ts = 1L, type = UiMessageType.SAY, text = text, partial = partial)

    // ---- selectInterruptedSession: cheap filters (pure) ------------------------

    @Test
    fun `offers an unlocked status-null session regardless of age (S11)`() {
        val threeDaysAgo = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000
        val history = listOf(item("old-interrupted", threeDaysAgo))
        val picked = AgentStartupActivity.selectInterruptedSession(history, { false }, alwaysInterrupted)
        assertEquals("old-interrupted", picked?.id, "an interrupted session must be offered regardless of age")
    }

    @Test
    fun `only a status-null session qualifies — terminal statuses are skipped`() {
        val now = System.currentTimeMillis()
        val history = listOf(
            item("completed", now - 1000, status = "COMPLETED"),
            item("cancelled", now - 1000, status = "CANCELLED"),
            item("errored", now - 1000, status = "ERROR"),
            item("interrupted", now - 1000, status = null),
        )
        val picked = AgentStartupActivity.selectInterruptedSession(history, { false }, alwaysInterrupted)
        assertEquals("interrupted", picked?.id, "a session that recorded a terminal status must not be offered")
    }

    @Test
    fun `the mid-run tail check runs only for candidates passing the cheap filters`() {
        val now = System.currentTimeMillis()
        val history = listOf(
            item("live", now, status = null), // live → cheap filter rejects
            item("completed", now, status = "COMPLETED"), // terminal → cheap filter rejects
            item("candidate", now, status = null), // only this one reaches the tail check
        )
        val probed = mutableListOf<String>()
        AgentStartupActivity.selectInterruptedSession(
            history,
            isLive = { it == "live" },
            looksInterrupted = {
                probed.add(it)
                true
            },
        )
        assertEquals(listOf("candidate"), probed, "only the cheap-filter survivors may incur the tail read")
    }

    @Test
    fun `a live session whose lock is actively held is skipped`() {
        val baseDir = tempDir.toFile()
        val id = "live-1"
        val sessionDir = File(baseDir, "sessions/$id").also { it.mkdirs() }
        val lock = SessionLock.tryAcquire(sessionDir)!!
        try {
            val history = listOf(item(id, System.currentTimeMillis() - 2000))
            val picked = AgentStartupActivity.selectInterruptedSession(
                history,
                { sid -> SessionLock.isHeld(File(baseDir, "sessions/$sid")) },
                alwaysInterrupted,
            )
            assertNull(picked, "a session whose lock is actively held must be skipped as live")
        } finally {
            lock.release()
        }
    }

    @Test
    fun `leftover lock file no longer masks an interrupted session (S11 regression)`() {
        val baseDir = tempDir.toFile()
        val id = "interrupted-1"
        val sessionDir = File(baseDir, "sessions/$id").also { it.mkdirs() }
        SessionLock.tryAcquire(sessionDir)!!.release()
        assertTrue(File(sessionDir, ".lock").exists(), "leftover .lock file must be present")

        val history = listOf(item(id, System.currentTimeMillis() - 2000))
        val picked = AgentStartupActivity.selectInterruptedSession(
            history,
            { sid -> SessionLock.isHeld(File(baseDir, "sessions/$sid")) },
            alwaysInterrupted,
        )
        assertEquals(id, picked?.id, "an unheld leftover .lock file must NOT mask the interrupted session")
    }

    // ---- looksInterrupted: the mid-run tail signal (pure) ----------------------

    @Test
    fun `looksInterrupted is false for a completed session (assistant-terminal api, no partial)`() {
        // collapseLastCompletionToolPair folds the attempt_completion pair into a trailing
        // ASSISTANT turn, so a cleanly-completed session's api tail is assistant, not user.
        val ui = listOf(uiSay("all done", partial = false))
        val apiHistory = listOf(api(ApiRole.USER, "do X"), api(ApiRole.ASSISTANT, "done"))
        assertFalse(
            AgentStartupActivity.looksInterrupted(ui, apiHistory),
            "a completed session (assistant-terminal api, no trailing partial) is not interrupted",
        )
    }

    @Test
    fun `looksInterrupted is true for a trailing partial ui message (crash mid-stream)`() {
        val ui = listOf(uiSay("do X", partial = false), uiSay("half-stream", partial = true))
        val apiHistory = listOf(api(ApiRole.USER, "do X"))
        assertTrue(
            AgentStartupActivity.looksInterrupted(ui, apiHistory),
            "a trailing partial ui message means the stream never finalized → interrupted",
        )
    }

    @Test
    fun `looksInterrupted is true when api history ends on a user or tool-result turn`() {
        val ui = listOf(uiSay("do X", partial = false))
        val apiHistory = listOf(api(ApiRole.ASSISTANT, "calling tool"), api(ApiRole.USER, "tool result"))
        assertTrue(
            AgentStartupActivity.looksInterrupted(ui, apiHistory),
            "an api tail ending on a user/tool-result turn with no assistant reply is interrupted",
        )
    }

    @Test
    fun `looksInterrupted is false for empty persistence`() {
        assertFalse(AgentStartupActivity.looksInterrupted(emptyList(), emptyList()), "no messages → nothing to resume")
    }

    // ---- regression pin: legacy completed session (status-null) NOT offered ----

    @Test
    fun `legacy completed session (status-null, completed tail) is NOT offered (upgrade regression)`() {
        val baseDir = tempDir.toFile()
        val id = "legacy-completed"
        val threeDaysAgo = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000
        // Pre-S7 completed session: no status recorded; its persisted api tail is assistant.
        seedSession(
            baseDir,
            id,
            ui = listOf(uiSay("all done", partial = false)),
            apiHistory = listOf(api(ApiRole.USER, "do X"), api(ApiRole.ASSISTANT, "done")),
        )
        writeIndex(baseDir, listOf(item(id, threeDaysAgo, status = null)))

        val picked = AgentStartupActivity.selectInterruptedSession(
            MessageStateHandler.loadGlobalIndex(baseDir),
            isLive = { sid -> SessionLock.isHeld(File(baseDir, "sessions/$sid")) },
            looksInterrupted = fileTailProbe(baseDir),
        )
        assertNull(picked, "a legacy completed (status==null) session must NOT be offered as interrupted")
    }

    @Test
    fun `a genuinely interrupted session on disk (api ends on tool-result) IS offered`() {
        val baseDir = tempDir.toFile()
        val id = "crashed-between-turns"
        seedSession(
            baseDir,
            id,
            ui = listOf(uiSay("running a tool", partial = false)),
            apiHistory = listOf(api(ApiRole.ASSISTANT, "call tool"), api(ApiRole.USER, "tool result")),
        )
        writeIndex(baseDir, listOf(item(id, System.currentTimeMillis() - 2000, status = null)))

        val picked = AgentStartupActivity.selectInterruptedSession(
            MessageStateHandler.loadGlobalIndex(baseDir),
            isLive = { sid -> SessionLock.isHeld(File(baseDir, "sessions/$sid")) },
            looksInterrupted = fileTailProbe(baseDir),
        )
        assertEquals(id, picked?.id, "a session whose api tail ends mid-run must be offered")
    }

    // ---- Dismiss → CANCELLED, field-preserving, stops re-firing -----------------

    @Test
    fun `Dismiss records CANCELLED so a second detection pass no longer offers the session`() {
        val baseDir = tempDir.toFile().also { it.mkdirs() }
        val id = "interrupted-2"
        val ts = System.currentTimeMillis() - 5000
        val original = HistoryItem(id = id, ts = ts, task = "Fix the parser", tokensIn = 1234, modelId = "opus")
        seedSession(
            baseDir,
            id,
            ui = listOf(uiSay("mid", partial = true)),
            apiHistory = listOf(api(ApiRole.USER, "go")),
        )
        writeIndex(baseDir, listOf(original))

        val firstPass = AgentStartupActivity.selectInterruptedSession(
            MessageStateHandler.loadGlobalIndex(baseDir),
            { false },
            fileTailProbe(baseDir),
        )
        assertEquals(id, firstPass?.id, "an interrupted session must be offered on first startup")

        MessageStateHandler.updateSessionStatus(baseDir, id, "CANCELLED")

        val reloaded = MessageStateHandler.loadGlobalIndex(baseDir).first { it.id == id }
        assertEquals("CANCELLED", reloaded.status, "Dismiss must record CANCELLED")
        // Field-preserving: the History card keeps its title / tokens / ts / model.
        assertEquals("Fix the parser", reloaded.task, "task must be preserved")
        assertEquals(1234L, reloaded.tokensIn, "tokensIn must be preserved")
        assertEquals(ts, reloaded.ts, "ts must be preserved")
        assertEquals("opus", reloaded.modelId, "modelId must be preserved")

        val secondPass = AgentStartupActivity.selectInterruptedSession(
            MessageStateHandler.loadGlobalIndex(baseDir),
            { false },
            fileTailProbe(baseDir),
        )
        assertNull(secondPass, "a dismissed (CANCELLED) session must not be offered again")
    }

    // ---- source contracts ------------------------------------------------------

    @Test
    fun `the 10-minute recency gate constant is gone`() {
        assertFalse(readSource().contains("RECENT_THRESHOLD_MS"), "the arbitrary recency gate must be removed")
    }

    @Test
    fun `notification wires both a Resume and a Dismiss action`() {
        val src = readSource()
        assertTrue(src.contains("getToolWindow(\"Workflow\")"), "Resume must activate the Workflow tool window")
        assertTrue(src.contains("resumeSession("), "Resume must call resumeSession(id)")
        assertTrue(src.contains("\"Dismiss\""), "must add a Dismiss action")
        assertTrue(src.contains("updateSessionStatus("), "Dismiss must reuse the shared index status mutator")
    }

    // ---- helpers ---------------------------------------------------------------

    /** The production wiring: read a candidate session's persisted tail off disk. */
    private fun fileTailProbe(baseDir: File): (String) -> Boolean = { sid ->
        val dir = File(baseDir, "sessions/$sid")
        AgentStartupActivity.looksInterrupted(
            MessageStateHandler.loadUiMessages(dir),
            MessageStateHandler.loadApiHistory(dir),
        )
    }

    private fun seedSession(baseDir: File, id: String, ui: List<UiMessage>, apiHistory: List<ApiMessage>) {
        val dir = File(baseDir, "sessions/$id").also { it.mkdirs() }
        val json = Json { prettyPrint = true }
        File(dir, "ui_messages.json").writeText(json.encodeToString(ListSerializer(UiMessage.serializer()), ui))
        File(dir, "api_conversation_history.json")
            .writeText(json.encodeToString(ListSerializer(ApiMessage.serializer()), apiHistory))
    }

    private fun writeIndex(baseDir: File, items: List<HistoryItem>) {
        baseDir.mkdirs()
        val json = Json { prettyPrint = true }
        File(baseDir, "sessions.json").writeText(json.encodeToString(ListSerializer(HistoryItem.serializer()), items))
    }

    private fun readSource(): String {
        val roots = listOf("agent/src/main/kotlin/", "src/main/kotlin/")
        return roots.map { File(it + "com/workflow/orchestrator/agent/listeners/AgentStartupActivity.kt") }
            .first { it.exists() }.readText()
    }
}
