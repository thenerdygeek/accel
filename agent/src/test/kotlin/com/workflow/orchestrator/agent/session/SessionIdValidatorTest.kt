package com.workflow.orchestrator.agent.session

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class SessionIdValidatorTest {

    @Test
    fun `accepts normal alphanumeric dash underscore ids (incl UUIDs)`() {
        assertTrue(SessionIdValidator.isValid("abc-123_DEF"))
        assertTrue(SessionIdValidator.isValid("550e8400-e29b-41d4-a716-446655440000"))
        assertTrue(SessionIdValidator.isValid("a1b2c3"))
    }

    @Test
    fun `rejects parent-directory traversal`() {
        assertFalse(SessionIdValidator.isValid(".."))
        assertFalse(SessionIdValidator.isValid("../../etc/passwd"))
        assertFalse(SessionIdValidator.isValid("../other-session"))
    }

    @Test
    fun `rejects path separators`() {
        assertFalse(SessionIdValidator.isValid("a/b"))
        assertFalse(SessionIdValidator.isValid("a\\b"))
        assertFalse(SessionIdValidator.isValid("/etc/passwd"))
    }

    @Test
    fun `rejects empty, blank, and null`() {
        assertFalse(SessionIdValidator.isValid(""))
        assertFalse(SessionIdValidator.isValid("   "))
        assertFalse(SessionIdValidator.isValid(null))
    }

    @Test
    fun `rejects dots and other special characters`() {
        assertFalse(SessionIdValidator.isValid("a.b"))
        assertFalse(SessionIdValidator.isValid("a b"))
        assertFalse(SessionIdValidator.isValid("a;b"))
    }

    @Test
    fun `sessionDirOrNull builds a path only for valid ids`() {
        val base = File("/tmp/agent")
        assertNull(SessionIdValidator.sessionDirOrNull(base, "../escape"))
        assertNull(SessionIdValidator.sessionDirOrNull(base, ""))
        val ok = SessionIdValidator.sessionDirOrNull(base, "sess-1")
        assertTrue(ok != null && ok.path.endsWith("sessions/sess-1"))
    }

    // Source-contract pins: the read/resume/export entry points build `sessions/$sessionId` directly
    // from the webview id and are not unit-instantiable, so assert the guard call is present in each.
    @Test
    fun `showSession, formatSessionAsMarkdown, and resumeSession guard the session id`() {
        val controller = File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt").readText()
        val service = File("src/main/kotlin/com/workflow/orchestrator/agent/AgentService.kt").readText()
        assertTrue(
            Regex("""fun showSession\([\s\S]*?SessionIdValidator\.isValid""").containsMatchIn(controller),
            "AgentController.showSession must guard the session id with SessionIdValidator.isValid",
        )
        assertTrue(
            Regex("""fun formatSessionAsMarkdown\([\s\S]*?SessionIdValidator\.isValid""").containsMatchIn(controller),
            "AgentController.formatSessionAsMarkdown must guard the session id with SessionIdValidator.isValid",
        )
        assertTrue(
            Regex("""fun resumeSession\([\s\S]*?SessionIdValidator\.isValid""").containsMatchIn(service),
            "AgentService.resumeSession must guard the session id with SessionIdValidator.isValid",
        )
    }
}
