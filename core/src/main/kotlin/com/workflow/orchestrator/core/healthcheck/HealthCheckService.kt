package com.workflow.orchestrator.core.healthcheck

import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.application.readAction
import com.workflow.orchestrator.core.events.EventBus
import com.workflow.orchestrator.core.events.WorkflowEvent
import com.workflow.orchestrator.core.healthcheck.checks.*
import com.workflow.orchestrator.core.settings.PluginSettings
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterIsInstance

@Service(Service.Level.PROJECT)
class HealthCheckService(
    private val project: Project,
    private val cs: CoroutineScope,
) {

    private val sonarGateCheck = SonarGateCheck()

    private val checks = listOf(
        MavenCompileCheck(),
        MavenTestCheck(),
        CopyrightCheck(),
        sonarGateCheck
    )

    /**
     * Builds the user-defined custom checks from settings. A `var` so tests can inject stub checks
     * instead of running real shell processes; production always uses the default mapper. Indices
     * are assigned over the FULL list (before enable-filtering) so each check keeps a stable, unique
     * id even when earlier entries are disabled.
     */
    internal var customCheckProvider: (PluginSettings.State) -> List<HealthCheck> = { state ->
        state.precommitCustomChecks.mapIndexed { index, config -> CustomCommandCheck(config, index) }
    }

    private data class ChangeClassification(
        val hasProductionCode: Boolean,
        val hasTestCode: Boolean,
        val hasResources: Boolean,
        val hasBuildConfig: Boolean
    )

    private suspend fun classifyChanges(changedFiles: List<com.intellij.openapi.vfs.VirtualFile>): ChangeClassification =
        readAction {
            val fileIndex = com.intellij.openapi.roots.ProjectFileIndex.getInstance(project)
            var hasProd = false; var hasTest = false; var hasRes = false; var hasBuild = false

            for (file in changedFiles) {
                when {
                    file.name == "pom.xml" || file.name.endsWith(".gradle.kts") -> hasBuild = true
                    fileIndex.isInTestSourceContent(file) -> hasTest = true
                    fileIndex.isInSourceContent(file) && !fileIndex.isInTestSourceContent(file) -> hasProd = true
                    fileIndex.isInContent(file) && !fileIndex.isInSourceContent(file) -> hasRes = true
                }
            }
            ChangeClassification(hasProd, hasTest, hasRes, hasBuild)
        }

    /** Filters the enabled built-in checks down to those relevant to the changed files. */
    private suspend fun classifyBuiltins(
        enabledChecks: List<HealthCheck>,
        context: HealthCheckContext
    ): List<HealthCheck> {
        if (context.changedFiles.isEmpty()) return enabledChecks
        val classification = classifyChanges(context.changedFiles)
        return enabledChecks.filter { check ->
            when (check.id) {
                "maven-compile" -> classification.hasProductionCode || classification.hasBuildConfig
                "maven-test" -> classification.hasProductionCode || classification.hasTestCode || classification.hasBuildConfig
                "copyright" -> classification.hasProductionCode
                "sonar-gate" -> true
                else -> true
            }
        }
    }

    init {
        // Subscribe to QualityGateResult events to update SonarGateCheck's cached status
        cs.launch(Dispatchers.IO) {
            project.getService(EventBus::class.java).events
                .filterIsInstance<WorkflowEvent.QualityGateResult>()
                .collect { event ->
                    sonarGateCheck.setLastKnownGateStatus(event.passed)
                }
        }
    }

    suspend fun runChecks(context: HealthCheckContext): HealthCheckResult {
        val settings = PluginSettings.getInstance(project).state
        if (!settings.healthCheckEnabled) return HealthCheckResult.skipped()

        val branch = context.branch
        val skipPattern = settings.healthCheckSkipBranchPattern
        if (!skipPattern.isNullOrBlank()) {
            try {
                if (Regex(skipPattern).matches(branch)) {
                    return HealthCheckResult.skipped("Branch matches skip pattern")
                }
            } catch (_: java.util.regex.PatternSyntaxException) {
                // Invalid regex in settings — ignore skip pattern, continue with checks
            }
        }

        // Built-ins are gated on which files changed; custom checks are opaque commands, so every
        // enabled one runs whenever checks run.
        val builtinToRun = classifyBuiltins(checks.filter { it.isEnabled(settings) }, context)
        val customToRun = customCheckProvider(settings).filter { it.isEnabled(settings) }
        val checksToRun = builtinToRun + customToRun

        val eventBus = project.getService(EventBus::class.java)
        eventBus.emit(
            WorkflowEvent.HealthCheckStarted(checks = checksToRun.map { it.id })
        )

        val startTime = System.currentTimeMillis()
        val perCheckTimeoutMs = settings.healthCheckTimeoutSeconds * 1000L
        val totalTimeoutMs = minOf(perCheckTimeoutMs * checksToRun.size, TOTAL_TIMEOUT_CAP_MS)

        suspend fun runOne(check: HealthCheck): Pair<String, HealthCheck.CheckResult> {
            val result = try {
                withTimeoutOrNull(perCheckTimeoutMs) {
                    check.execute(context)
                } ?: HealthCheck.CheckResult(
                    passed = false,
                    message = "${check.displayName} timed out after ${settings.healthCheckTimeoutSeconds}s"
                )
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                HealthCheck.CheckResult(
                    passed = false,
                    message = "${check.displayName} failed: ${e.message}"
                )
            }
            return check.id to result
        }

        val results: Map<String, HealthCheck.CheckResult> = withTimeoutOrNull(totalTimeoutMs) {
            supervisorScope {
                // Built-ins run concurrently; custom checks run sequentially, in list order.
                val builtinResults = builtinToRun.map { check -> async { runOne(check) } }.awaitAll()
                val customResults = customToRun.map { check -> runOne(check) }
                (builtinResults + customResults).toMap()
            }
        } ?: checksToRun.associate { check ->
            check.id to HealthCheck.CheckResult(
                passed = false,
                message = "${check.displayName} timed out (total health check time exceeded ${totalTimeoutMs / 1000}s cap)"
            )
        }

        val passed = results.values.all { it.passed }
        val durationMs = System.currentTimeMillis() - startTime

        eventBus.emit(
            WorkflowEvent.HealthCheckFinished(
                passed = passed,
                results = results.mapValues { it.value.passed },
                durationMs = durationMs
            )
        )

        return HealthCheckResult(passed, results, durationMs = durationMs)
    }

    companion object {
        /** Hard cap on total health check wall time (all checks combined). */
        private const val TOTAL_TIMEOUT_CAP_MS = 120_000L

        fun getInstance(project: Project): HealthCheckService =
            project.getService(HealthCheckService::class.java)
    }
}
