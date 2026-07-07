package com.workflow.orchestrator.core.healthcheck.checks

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.OSProcessHandler
import com.intellij.execution.process.ProcessAdapter
import com.intellij.execution.process.ProcessEvent
import com.intellij.openapi.util.SystemInfo
import com.workflow.orchestrator.core.settings.PluginSettings
import com.workflow.orchestrator.core.settings.PrecommitCheckConfig
import com.workflow.orchestrator.core.util.ProcessEnvironment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A user-defined pre-commit check that runs an arbitrary command through the platform shell.
 * Constructed per run by `HealthCheckService` from [PluginSettings.State.precommitCustomChecks];
 * [index] is the position in that list and gives each check a stable, unique [id] and default order.
 *
 * Semantics (match the built-in checks): a zero exit is a pass, any non-zero exit or a timeout is a
 * failure that participates in the same global blocking mode. The command runs in the project root
 * with a secret-stripped environment ([ProcessEnvironment]). Custom checks are opaque, so unlike the
 * built-ins they are not gated on which files changed — every enabled one runs whenever checks run.
 */
class CustomCommandCheck(
    private val config: PrecommitCheckConfig,
    private val index: Int,
) : HealthCheck {

    override val id: String = "custom:$index"
    override val displayName: String =
        config.name?.takeIf { it.isNotBlank() } ?: "Custom check ${index + 1}"
    override val order: Int = CUSTOM_ORDER_BASE + index

    override fun isEnabled(settings: PluginSettings.State): Boolean = config.enabled

    override suspend fun execute(context: HealthCheckContext): HealthCheck.CheckResult =
        withContext(Dispatchers.IO) {
            val command = config.command?.trim().orEmpty()
            if (command.isEmpty()) {
                return@withContext HealthCheck.CheckResult(
                    passed = true,
                    message = "$displayName has no command (skipped)"
                )
            }

            val handler = try {
                OSProcessHandler(buildCommandLine(context.project.basePath, command))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext HealthCheck.CheckResult(
                    passed = false,
                    message = "$displayName could not start: ${e.message}"
                )
            }

            // Only the tail is ever surfaced, so keep a bounded buffer — a chatty/runaway command
            // must not accumulate its whole output in memory until the timeout.
            val output = StringBuilder()
            handler.addProcessListener(object : ProcessAdapter() {
                override fun onTextAvailable(event: ProcessEvent, outputType: com.intellij.openapi.util.Key<*>) {
                    output.append(event.text)
                    if (output.length > MAX_BUFFERED_OUTPUT) {
                        output.delete(0, output.length - OUTPUT_TAIL_CHARS)
                    }
                }
            })

            try {
                handler.startNotify()
                val timeoutSeconds = PluginSettings.getInstance(context.project).state.healthCheckTimeoutSeconds
                val timeoutMs = timeoutSeconds * MILLIS_PER_SECOND
                val completed = handler.waitFor(timeoutMs)
                if (!completed) {
                    handler.destroyProcess()
                    return@withContext HealthCheck.CheckResult(
                        passed = false,
                        message = "$displayName timed out"
                    )
                }
                val exitCode = handler.exitCode ?: -1
                if (exitCode == 0) {
                    HealthCheck.CheckResult(passed = true, message = "$displayName passed")
                } else {
                    HealthCheck.CheckResult(
                        passed = false,
                        message = "$displayName failed (exit code $exitCode)${outputTail(output)}"
                    )
                }
            } catch (e: CancellationException) {
                handler.destroyProcess()
                throw e
            }
        }

    private fun outputTail(output: StringBuilder): String {
        val text = output.toString().trim()
        if (text.isEmpty()) return ""
        val tail = text.takeLast(OUTPUT_TAIL_CHARS)
        return ": ${if (tail.length < text.length) "…$tail" else tail}"
    }

    companion object {
        /** Custom checks sort after the built-ins (10/20/30/40). */
        private const val CUSTOM_ORDER_BASE = 100

        /** How much of a failed check's output to fold into the summary message. */
        private const val OUTPUT_TAIL_CHARS = 300

        /** Buffer ceiling before trimming back to the tail — bounds memory for chatty commands. */
        private const val MAX_BUFFERED_OUTPUT = OUTPUT_TAIL_CHARS * 4

        private const val MILLIS_PER_SECOND = 1000L

        /** Wraps [command] in the platform shell. Pure and independent of a Project, for testability. */
        internal fun buildCommandLine(basePath: String?, command: String): GeneralCommandLine {
            val shell = if (SystemInfo.isWindows) {
                listOf("cmd.exe", "/c", command)
            } else {
                listOf("/bin/sh", "-c", command)
            }
            return GeneralCommandLine(shell)
                .withWorkDirectory(basePath)
                .withEnvironment(ProcessEnvironment.sanitized())
        }
    }
}
