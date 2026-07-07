package com.workflow.orchestrator.agent.loop

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Source-text guardrails that pin the run_command streaming wiring contract so
 * it cannot regress silently.
 *
 * The original regression was introduced when SingleAgentSession.kt was deleted
 * (commit c92b0b51) without migrating the currentToolCallId.set/remove block into
 * AgentLoop, and when clearActiveLoopState nulled the callback without re-arming it.
 * These three tests make that class of regression fail loudly at test time instead
 * of manifesting as a silent "exit code 0 / (No output)" in the chat UI.
 *
 * Pattern: identical to RunInvocationLeakTest — read source as String, assert
 * presence/absence of structural signatures. No JCEF, no process spawning needed.
 */
class RunCommandStreamingWiringTest {

    // ───────────────────────────────────────────────────────────────────────
    // Test 1 — AgentLoop must carry the streaming tool-call id into tool.execute()
    //          via the coroutine context (AgentToolCallScope), gated on
    //          STREAMING_TOOLS. Post agent:F-28 the id rides the context (hop-safe)
    //          instead of bare ThreadLocal set/remove; the context element cleans up
    //          on scope exit so no manual finally is needed.
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun `AgentLoop installs AgentToolCallScope around execute gated on STREAMING_TOOLS`() {
        val text = readSource("loop", "AgentLoop.kt")

        assertTrue(
            text.contains("AgentToolCallScope.runWith(sessionId, toolCallId, toolName in STREAMING_TOOLS)"),
            "AgentLoop.kt must install the tool-call ids around tool.execute() via " +
                "AgentToolCallScope.runWith(sessionId, toolCallId, toolName in STREAMING_TOOLS). " +
                "Without this the reader inside RunCommandTool falls back to a synthetic 'run-cmd-N' " +
                "id and streaming chunks are keyed under the wrong id — React's Terminal looks up " +
                "toolOutputStreams[toolCall.id] (LLM id) and finds nothing. The `toolName in " +
                "STREAMING_TOOLS` gate keeps the tool-call id off non-streaming tools."
        )

        // The bare ThreadLocal set/remove block must be GONE — it was the agent:F-28 bug (a suspend
        // tool that hopped dispatchers lost the value on the worker thread).
        assertFalse(
            text.contains("RunCommandTool.currentToolCallId.set("),
            "AgentLoop.kt must NOT set RunCommandTool.currentToolCallId via a bare ThreadLocal.set() — " +
                "that is the agent:F-28 hazard. Propagation is now via AgentToolCallScope (asContextElement)."
        )

        // run_command must still be a member of STREAMING_TOOLS so the wiring stays active for it.
        assertTrue(
            text.contains(""""run_command""""),
            "AgentLoop.kt must list \"run_command\" in the STREAMING_TOOLS set so the " +
                "streaming-id wiring is still active for the primary streaming tool."
        )
    }

    // ───────────────────────────────────────────────────────────────────────
    // Test 1b — AgentToolCallScope must propagate the ids hop-safely
    //           (asContextElement) and gate the streaming ids on the flag.
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun `AgentToolCallScope uses asContextElement and gates streaming ids`() {
        val text = readSource("loop", "AgentToolCallScope.kt")

        assertTrue(
            text.contains("asContextElement"),
            "AgentToolCallScope.kt must use ThreadLocal.asContextElement so the tool-call/session " +
                "ids ride the coroutine context and survive a dispatcher hop (agent:F-28)."
        )
        assertTrue(
            text.contains("if (streaming)"),
            "AgentToolCallScope.kt must gate the RunCommandTool tool-call/session ids on the " +
                "`streaming` flag (mirrors `toolName in STREAMING_TOOLS`); the BackgroundProcessTool " +
                "session id is carried for every tool."
        )
        assertTrue(
            text.contains("BackgroundProcessTool.currentSessionId.asContextElement") &&
                text.contains("RunCommandTool.currentToolCallId.asContextElement") &&
                text.contains("RunCommandTool.currentSessionId.asContextElement"),
            "AgentToolCallScope.kt must carry all three ids the readers depend on."
        )
    }

    // ───────────────────────────────────────────────────────────────────────
    // Test 2 — AgentController.clearActiveLoopState must NOT null the
    //          streamCallback. The callback is wired once in init; nulling
    //          it breaks every run_command after the first cancel/newChat.
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun `AgentController clearActiveLoopState does not null RunCommandTool streamCallback`() {
        val text = readSource("ui", "AgentController.kt")

        // Locate the clearActiveLoopState function body.
        // We check that the streamCallback null assignment doesn't appear anywhere in
        // the file, since there's no other legitimate site for it — the callback is
        // permanently wired in wireCallbacks() (called from init) and the batcher
        // it targets lives for the controller's lifetime.
        assertFalse(
            text.contains("RunCommandTool.streamCallback = null"),
            "AgentController.kt must not null RunCommandTool.streamCallback anywhere. " +
                "The callback is set once in wireCallbacks() (called from init) and the " +
                "PerToolStreamBatcher it points to lives for the controller's lifetime. " +
                "Nulling it in clearActiveLoopState (called by cancel/newChat/dispose) " +
                "breaks streaming for every subsequent run_command in the same session. " +
                "toolStreamBatcher.flush() already safely drains buffered output on cancel."
        )

        // The callback must still be set somewhere (wireCallbacks in init).
        assertTrue(
            text.contains("RunCommandTool.streamCallback = {"),
            "AgentController.kt must still wire RunCommandTool.streamCallback to the " +
                "toolStreamBatcher in wireCallbacks() (called from init). If this line is " +
                "gone, streaming is completely dead for all run_command calls."
        )
    }

    // ───────────────────────────────────────────────────────────────────────
    // Test 3 — RunCommandTool reader threads must not silently swallow
    //          exceptions. Silent swallows hide I/O failures that make
    //          outputLines appear empty, causing the "(No output)" sentinel
    //          to appear even for commands that should have produced output.
    // ───────────────────────────────────────────────────────────────────────

    @Test
    fun `RunCommandTool reader threads log exceptions instead of swallowing them`() {
        val text = readSource("tools/builtin", "RunCommandTool.kt")

        // Exactly one `catch (_: Exception)` is permitted: the `parseEnvParam` helper
        // that silently ignores malformed JSON from the LLM (emptyMap() fallback is correct
        // there). Any additional occurrences mean a reader thread was reverted to the
        // silent-swallow form, which hides I/O failures and leaves outputLines empty.
        val silentCatchCount = Regex("""catch\s*\(_:\s*Exception\)""").findAll(text).count()
        assertTrue(
            silentCatchCount <= 1,
            "RunCommandTool.kt has $silentCatchCount silent `catch (_: Exception)` blocks " +
                "but at most 1 is permitted (the parseEnvParam JSON fallback). Reader-thread " +
                "catches must use `catch (e: Exception)` + LOG.warn so I/O failures are " +
                "visible in the agent JSONL log instead of leaving outputLines silently empty."
        )

        assertTrue(
            text.contains("LOG.warn"),
            "RunCommandTool.kt reader-thread catch blocks must call LOG.warn so that any " +
                "abnormal termination (closed stdout, encoding error, etc.) is visible in " +
                "~/.workflow-orchestrator/{proj}/logs/agent-YYYY-MM-DD.jsonl."
        )
    }

    // ───────────────────────────────────────────────────────────────────────
    // Helpers
    // ───────────────────────────────────────────────────────────────────────

    /**
     * Reads a Kotlin source file from the agent module's main source set.
     * Resolves relative to `user.dir` — works under both Gradle (user.dir = agent/)
     * and IntelliJ test runner (user.dir = repo root).
     */
    private fun readSource(subPackage: String, name: String): String {
        val userDir = System.getProperty("user.dir")
            ?: error("user.dir system property is not set")
        val root = File(userDir)
        val rel = "src/main/kotlin/com/workflow/orchestrator/agent/$subPackage/$name"
        val moduleRooted = File(root, rel)
        val repoRooted = File(root, "agent/$rel")
        val path = when {
            moduleRooted.isFile -> moduleRooted
            repoRooted.isFile -> repoRooted
            else -> error(
                "Source file '$name' not found at either expected path:\n" +
                    "  1. ${moduleRooted.absolutePath}\n" +
                    "  2. ${repoRooted.absolutePath}\n" +
                    "user.dir=$userDir — module layout may have changed."
            )
        }
        return path.readText()
    }
}
