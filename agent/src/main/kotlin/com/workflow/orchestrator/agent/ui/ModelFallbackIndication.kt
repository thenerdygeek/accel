package com.workflow.orchestrator.agent.ui

import com.workflow.orchestrator.agent.loop.AgentLoop

/**
 * Pure decision for the model-fallback indicator (the yellow border + Zap chip). Extracted from the
 * two `onModelSwitch` controller callbacks (executeTask + resumeSession) so the SET/NOOP truth table
 * is unit-testable and shared byte-for-byte across both sites.
 *
 * Background (L8 bug): `onModelSwitch(from, to, reason)` fires from three sites in `AgentLoop`:
 *  - **recycle** (`from == to`, "Brain recycled …") — a fresh OkHttp pool on the SAME model, fired
 *    on ANY timeout and **ungated by `networkErrorStrategy`**, so it surfaces even with the fallback
 *    setting OFF. Lighting the border here was the user-reported "fires with the setting off" bug.
 *  - **user change** (`from != to`, [AgentLoop.USER_REQUESTED_MODEL_CHANGE_REASON]) — the manual
 *    picker path; `AgentController.changeModel` already set the authoritative border state (cleared)
 *    before requesting the swap, so re-deriving it here would fight that.
 *  - **L2 tier escalation** (`from != to`, "Same-tier recovery exhausted — escalating tier") — the
 *    only genuine automatic downgrade; this is what the border is meant to advertise.
 *
 * The old controller code lit the border in the `else` branch (so recycle + user-change both lit it)
 * and cleared it only on a dead `reason.startsWith("Escalating back")` branch that nothing emitted.
 *
 * **No mid-session CLEAR — L2 is one-way; the session boundaries self-heal.** There is no automatic
 * escalate-back path, so the only genuine SET (a tier downgrade) legitimately persists for the rest
 * of the turn. Clearing the border on return to the preferred model is handled entirely at the
 * webview session-lifecycle boundaries (`clearChat` / `startSession` / `completeSession` /
 * `hydrateFromUiMessages` reset `inputState.modelFallbackReason`) plus the manual `changeModel`
 * path — a new / resumed / completed session reconstructs its brain from settings (the preferred
 * model, since a fallback brain is never persisted). Hence this decision only ever SETs or NOOPs.
 */
object ModelFallbackIndication {

    enum class Decision { SET, NOOP }

    fun decide(from: String, to: String, reason: String): Decision = when {
        // Same-model recycle: the model did not change, so the indicator must not move.
        from == to -> Decision.NOOP
        // Manual picker change — changeModel owns the indicator state on this path.
        isUserRequested(reason) -> Decision.NOOP
        // Genuine automatic tier downgrade to a different, lower model.
        else -> Decision.SET
    }

    private fun isUserRequested(reason: String) =
        reason.equals(AgentLoop.USER_REQUESTED_MODEL_CHANGE_REASON, ignoreCase = true)
}
