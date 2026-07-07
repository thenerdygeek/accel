package com.workflow.orchestrator.agent.brain

import com.intellij.openapi.project.Project
import com.workflow.orchestrator.core.branding.ProductName
import com.workflow.orchestrator.core.notifications.WorkflowNotificationService
import java.util.concurrent.atomic.AtomicBoolean

/** Once-per-IDE-session (in-memory, never persisted) fallback notice — spec §4 A2. */
object ProviderFallbackNotifier {
    private val notified = AtomicBoolean(false)

    fun notifyOnce(project: Project) {
        if (notified.compareAndSet(false, true)) {
            WorkflowNotificationService.getInstance(project).notifyWarning(
                WorkflowNotificationService.GROUP_AGENT,
                "Sourcegraph provider unavailable",
                "Sourcegraph requires the company plugin — using Anthropic for this session. " +
                    "Add an Anthropic API key in Settings > ${ProductName.DISPLAY} > Agent if not configured.",
            )
        }
    }

    internal fun resetForTests() = notified.set(false)
}
