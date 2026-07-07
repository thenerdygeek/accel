package com.workflow.orchestrator.agent.listeners

import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.ProjectActivity
import com.intellij.openapi.wm.ToolWindowManager
import com.workflow.orchestrator.agent.session.ApiMessage
import com.workflow.orchestrator.agent.session.HistoryItem
import com.workflow.orchestrator.agent.session.MessageStateHandler
import com.workflow.orchestrator.agent.session.ResumeHelper
import com.workflow.orchestrator.agent.session.SessionLock
import com.workflow.orchestrator.agent.session.UiMessage
import com.workflow.orchestrator.agent.settings.AgentSettings
import com.workflow.orchestrator.agent.ui.AgentControllerRegistry
import com.workflow.orchestrator.core.notifications.WorkflowNotificationService
import com.workflow.orchestrator.core.ui.TimeFormatter
import com.workflow.orchestrator.core.util.ProjectIdentifier
import java.io.File

/**
 * Checks for interrupted agent sessions on IDE startup.
 * Gap 10: Shows a notification balloon if an active session exists from a previous IDE run.
 *
 * Reads sessions.json (global index maintained by MessageStateHandler) and looks for
 * sessions without a lock file that have recent timestamps — indicating an interrupted session.
 * The balloon carries a Resume action that activates the Workflow tool window, selects the
 * Agent content, and resumes the session via the AgentController.
 */
class AgentStartupActivity : ProjectActivity {

    companion object {
        private val LOG = Logger.getInstance(AgentStartupActivity::class.java)

        /**
         * Pure: the first genuinely-interrupted session. Three gates, cheapest first so the
         * per-candidate [looksInterrupted] file read only runs for survivors:
         *  1. NOT live — its lock is not actively held (not open in this or another IDE window).
         *  2. No terminal status — it never recorded `COMPLETED`/`CANCELLED`/`ERROR`. (A "Dismiss"
         *     records `CANCELLED`, which is how a dismissed session stops qualifying.)
         *  3. Its persisted tail actually looks mid-run ([looksInterrupted]).
         *
         * Gate 3 is essential, not defensive: `HistoryItem.status` was only recorded from the S7
         * change onward, so EVERY pre-S7 session — completed or not — has `status == null` and
         * passes gate 2. Without the tail check a user upgrading with a history of completed
         * sessions would be offered one "interrupted" session per startup. Age is deliberately NOT
         * a gate: a session interrupted days ago is still offered, so a crash-on-Friday /
         * reopen-on-Monday does not strand the work (S11). Unit-tested headlessly.
         */
        fun selectInterruptedSession(
            history: List<HistoryItem>,
            isLive: (String) -> Boolean,
            looksInterrupted: (String) -> Boolean,
        ): HistoryItem? = history.firstOrNull { !isLive(it.id) && it.status == null && looksInterrupted(it.id) }

        /**
         * Pure: does a session's persisted tail look like it stopped MID-RUN (crashed) rather
         * than finished? Two signals, matching the resume path's own interrupted-detection:
         *  - a trailing UI message still marked `partial` — the IDE died mid-stream, before the
         *    assistant turn was finalized; OR
         *  - the API history ends on a USER / tool-result turn with no assistant reply after it —
         *    reuses [ResumeHelper.popTrailingUserMessage], the same "interrupted mid-submission"
         *    notion the resume flow pops.
         *
         * A cleanly-completed session matches NEITHER: `collapseLastCompletionToolPair` folds the
         * `attempt_completion` [assistant, tool_result] pair into a single trailing ASSISTANT turn,
         * so its persisted api tail is assistant (not user) and its last UI message is not partial.
         */
        fun looksInterrupted(uiMessages: List<UiMessage>, apiHistory: List<ApiMessage>): Boolean {
            if (uiMessages.lastOrNull()?.partial == true) return true
            return ResumeHelper.popTrailingUserMessage(apiHistory).poppedContent.isNotEmpty()
        }
    }

    override suspend fun execute(project: Project) {
        // Only check if agent is enabled
        val settings = try {
            AgentSettings.getInstance(project)
        } catch (_: Exception) {
            return
        }
        if (!settings.state.agentEnabled) return

        // Check for interrupted sessions via sessions.json global index
        try {
            val basePath = project.basePath ?: return
            val baseDir = ProjectIdentifier.agentDir(basePath)

            // Sweep orphan top-level session dirs that weren't recorded in the index —
            // typically crashes between per-session writes and the index update, or
            // residue from older plugin versions. Bounded to dirs older than 30 days
            // so we never touch in-flight sessions.
            try {
                val orphans = MessageStateHandler.cleanupOrphanSessions(baseDir)
                if (orphans > 0) LOG.info("AgentStartupActivity: cleaned up $orphans orphan session director(ies)")
            } catch (e: Exception) {
                LOG.warn("AgentStartupActivity: orphan cleanup failed (non-fatal)", e)
            }

            val history = MessageStateHandler.loadGlobalIndex(baseDir)

            val interrupted = selectInterruptedSession(
                history,
                // Probe the OS advisory lock, not file existence: the `.lock` file lingers
                // after a clean release or a crash, so its mere presence would permanently
                // mask a resumable session from this check.
                isLive = { id -> SessionLock.isHeld(File(baseDir, "sessions/$id")) },
                // Only sessions that pass the cheap filters above reach this per-candidate read
                // of the session's persisted tail (see selectInterruptedSession gate 3). Bounded
                // IO, off the EDT (this activity runs off-EDT).
                looksInterrupted = { id ->
                    val dir = File(baseDir, "sessions/$id")
                    looksInterrupted(
                        MessageStateHandler.loadUiMessages(dir),
                        MessageStateHandler.loadApiHistory(dir),
                    )
                },
            )

            if (interrupted != null) {
                val title = interrupted.task.ifBlank { "Untitled session" }
                LOG.info("AgentStartupActivity: found interrupted session '${interrupted.id}' — '$title'")

                val group = NotificationGroupManager.getInstance()
                    .getNotificationGroup(WorkflowNotificationService.GROUP_AGENT)
                if (group == null) {
                    LOG.warn(
                        "AgentStartupActivity: notification group " +
                            "'${WorkflowNotificationService.GROUP_AGENT}' not registered; skipping resume prompt"
                    )
                } else {
                    // Age-honest copy: name how long ago it was interrupted when available.
                    // The gate that once hid old sessions is gone, so a fixed "just now"
                    // phrasing would lie for a session interrupted days ago.
                    val ago = TimeFormatter.relative(interrupted.ts)
                    val agoClause = if (ago.isBlank()) "" else " $ago"
                    val notification = group.createNotification(
                        "Interrupted Agent Session",
                        "Agent session \"${title.take(60)}\" was interrupted$agoClause.",
                        NotificationType.INFORMATION,
                    )
                    val resumeAction = NotificationAction.createSimple("Resume") {
                        val tw = ToolWindowManager.getInstance(project).getToolWindow("Workflow")
                        tw?.activate {
                            val cm = ToolWindowManager.getInstance(project).getToolWindow("Workflow")?.contentManager
                            cm?.contents?.find { it.displayName == "Agent" }?.let { cm.setSelectedContent(it) }
                            AgentControllerRegistry.getInstance(project).controller?.resumeSession(interrupted.id)
                        }
                        notification.expire()
                    }
                    // Dismiss records a terminal status so this session stops qualifying as
                    // interrupted — the balloon can never nag for it again. Reuses the same
                    // cross-process index mutator family as toggleFavorite / updateSessionTitle
                    // (field-preserving; no live handler needed). Resuming stays a user action:
                    // there is deliberately NO auto-resume (it would spend LLM tokens). Off the
                    // EDT because the mutator takes the sessions.json cross-process file lock.
                    val dismissAction = NotificationAction.createSimple("Dismiss") {
                        ApplicationManager.getApplication().executeOnPooledThread {
                            MessageStateHandler.updateSessionStatus(baseDir, interrupted.id, "CANCELLED")
                        }
                        notification.expire()
                    }
                    notification.addAction(resumeAction)
                    notification.addAction(dismissAction)
                    notification.notify(project)
                }
            } else {
                LOG.info("AgentStartupActivity: no interrupted sessions found")
            }
        } catch (e: Exception) {
            LOG.warn("AgentStartupActivity: failed to check for interrupted sessions", e)
        }
    }
}
