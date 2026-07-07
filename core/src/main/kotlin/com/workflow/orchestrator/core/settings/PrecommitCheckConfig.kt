package com.workflow.orchestrator.core.settings

import com.intellij.openapi.components.BaseState

/**
 * A user-defined pre-commit check: an arbitrary shell command run before commit as part of the
 * health-check gate. Persisted as an element of [PluginSettings.State.precommitCustomChecks].
 *
 * These are additive to the built-in checks (Maven compile/test, copyright, Sonar gate). They run
 * sequentially in list order after the built-ins, and participate in the same global
 * [PluginSettings.State.healthCheckBlockingMode] (hard/soft/off) as every other check — a non-zero
 * exit is a failure. Empty by default, so an install that adds none behaves exactly as before.
 */
class PrecommitCheckConfig : BaseState() {
    /** User-facing label shown in the failure summary and Settings table. */
    var name by string("")

    /** The command line, run via the platform shell (`/bin/sh -c` or `cmd /c`) in the project root. */
    var command by string("")

    /** When false, the check is kept in the list but skipped at commit time. */
    var enabled by property(true)
}
