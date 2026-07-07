package com.workflow.orchestrator.core.autodetect

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.workflow.orchestrator.core.api.InternalApi

/**
 * Application-level EP broadcasting the raw Bamboo-plan constants map [AutoDetectOrchestrator]
 * detects for a scope, so a depending plugin can consume build-variable keys A itself has no
 * opinion on. A keeps zero sinks registered — the broadcast is a no-op unless something is
 * listening. public + @InternalApi (unfrozen — a sink implementor recompiles in lockstep with
 * [AutoDetectOrchestrator]'s constants-map shape).
 *
 * The EP itself is application-level (like [com.workflow.orchestrator.core.config.ConfigPreset]),
 * so a registered sink is a plugin-wide singleton — [project] is passed explicitly on every call
 * rather than constructor-injected, the same pattern
 * [com.workflow.orchestrator.core.toolwindow.WorkflowTabProvider.isAvailable] uses, so a sink can
 * still resolve a per-project storage service.
 */
@InternalApi
interface AutoDetectConstantsSink {
    /**
     * Called once per detected scope after [AutoDetectOrchestrator] resolves a Bamboo plan's
     * constants. [repoName] is null for the global/project-state scope, or the repo's name for a
     * per-repo scope. [constants] is the raw detected map (`PROJECT_KEY`, `PLAN_KEY`, and whatever
     * other bamboo-specs build variables the plan declares) — A itself keeps no opinion on which
     * keys matter.
     */
    fun accept(project: Project, repoName: String?, constants: Map<String, String>)

    companion object {
        val EP: ExtensionPointName<AutoDetectConstantsSink> =
            ExtensionPointName.create("com.workflow.orchestrator.autoDetectConstantsSink")
    }
}
