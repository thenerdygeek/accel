package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * L3 (user-reported): every auto-wake (monitor event, background-process completion, cross-IDE
 * delegation result) resumes the loop via [AgentController.resumeSession], NOT [executeTask].
 * `resumeSession` → `prepareForReplay` sets `busy=true` + `inputLocked=true` and NEVER enables
 * steering mode. After the loop rebuilds history, `onUiMessagesLoaded → postStateToWebview`
 * hydrates the webview, and the store's `hydrateFromUiMessages` self-heals
 * `busy:false, steeringMode:false, locked:false` — but on the resume path Kotlin never re-asserts
 * the turn-start affordance, so the live-loop input shows the idle "Ask anything…" placeholder
 * (and on pre-Bug-3 builds was hard-disabled) instead of "Type to steer…".
 *
 * Fix: in `resumeSession`, right AFTER `postStateToWebview(uiMessages)` in the `onUiMessagesLoaded`
 * callback, re-assert `setBusy(true)` + `setSteeringMode(true)` + `setInputLocked(false)` — matching
 * `executeTask`'s turn-start dance. The callback fires only on the non-null-job resume paths (all
 * the null-job failure returns happen before `onUiMessagesLoaded` is invoked), so this is scoped to
 * live resumes. Guarded on `loopWaitingForInput` so a loop that has already parked on user input
 * (`onLoopAwaitingUserInput` set busy=false) is never clobbered back to busy=true.
 *
 * AgentController is not unit-instantiable (`AgentService.getInstance(project)` + a JCEF dashboard),
 * so per repo precedent ([AgentControllerResumeParkSourceTest], [AgentControllerSessionActiveSourceTest])
 * this pins the source text of the affected function.
 */
class AgentControllerAutoWakeResumeReassertTest {

    private val src = java.io.File(
        "src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentController.kt"
    ).readText()

    /** Whole body of `resumeSession` — `prepareForReplay` is the next declaration. */
    private val fn = src
        .substringAfter("fun resumeSession(sessionId: String, userText: String? = null) {")
        .substringBefore("private fun prepareForReplay(")

    /** The `onUiMessagesLoaded` callback lambda only (the seam where hydration is pushed). */
    private val callback = fn
        .substringAfter("onUiMessagesLoaded = { uiMessages ->")
        .substringBefore("onRetry =")

    @Test
    fun `resume re-asserts busy + steering + unlock inside the onUiMessagesLoaded callback`() {
        assertTrue(
            callback.contains("postStateToWebview(uiMessages)"),
            "the onUiMessagesLoaded callback must still hydrate the webview via postStateToWebview"
        )
        assertTrue(
            callback.contains("dashboard.setBusy(true)"),
            "resume must re-assert setBusy(true) after hydration so the live-loop input isn't idle"
        )
        assertTrue(
            callback.contains("dashboard.setSteeringMode(true)"),
            "resume must re-assert setSteeringMode(true) so the input shows the 'Type to steer…' affordance"
        )
        assertTrue(
            callback.contains("dashboard.setInputLocked(false)"),
            "resume must re-assert setInputLocked(false) so the input is typeable during the woken loop"
        )
    }

    @Test
    fun `re-assert happens AFTER postStateToWebview so the bridge applies hydration first`() {
        val hydrateIdx = callback.indexOf("postStateToWebview(uiMessages)")
        val busyIdx = callback.indexOf("dashboard.setBusy(true)")
        assertTrue(hydrateIdx >= 0 && busyIdx >= 0, "both hydration + re-assert must be present in the callback")
        assertTrue(
            busyIdx > hydrateIdx,
            "the re-assert must be pushed AFTER postStateToWebview — the JCEF bridge executes pushes in " +
                "order, and hydrateFromUiMessages self-heals the flags to false, so a re-assert BEFORE it " +
                "would be immediately overwritten"
        )
    }

    @Test
    fun `re-assert is guarded on loopWaitingForInput so a parked loop is not clobbered busy`() {
        val guardIdx = callback.indexOf("!loopWaitingForInput")
        val busyIdx = callback.indexOf("dashboard.setBusy(true)")
        assertTrue(guardIdx >= 0, "the re-assert must be guarded by !loopWaitingForInput")
        assertTrue(
            guardIdx < busyIdx,
            "the loopWaitingForInput guard must gate the setBusy(true) re-assert — if the loop already " +
                "parked on user input (busy=false), the re-assert must NOT flip it back to busy=true"
        )
    }
}
