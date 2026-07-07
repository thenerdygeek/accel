package com.workflow.orchestrator.core.healthcheck.checks

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.workflow.orchestrator.core.settings.PluginSettings
import com.workflow.orchestrator.core.settings.PrecommitCheckConfig
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test

class CustomCommandCheckTest {

    @AfterEach
    fun cleanup() = unmockkAll()

    private fun config(name: String, command: String, enabled: Boolean = true) =
        PrecommitCheckConfig().apply {
            this.name = name
            this.command = command
            this.enabled = enabled
        }

    @Test fun `buildCommandLine wraps in the platform shell with workdir and command`() {
        val cmd = CustomCommandCheck.buildCommandLine("/tmp/proj", "echo hi")

        assertEquals("/tmp/proj", cmd.workDirectory?.path)
        val params = cmd.parametersList.parameters
        if (SystemInfo.isWindows) {
            assertEquals("cmd.exe", cmd.exePath.substringAfterLast('\\').substringAfterLast('/'))
            assertEquals(listOf("/c", "echo hi"), params)
        } else {
            assertEquals("/bin/sh", cmd.exePath)
            assertEquals(listOf("-c", "echo hi"), params)
        }
    }

    @Test fun `id and displayName are stable and fall back when name blank`() {
        val named = CustomCommandCheck(config("Lint", "true"), index = 0)
        assertEquals("custom:0", named.id)
        assertEquals("Lint", named.displayName)

        val blank = CustomCommandCheck(config("", "true"), index = 2)
        assertEquals("custom:2", blank.id)
        assertEquals("Custom check 3", blank.displayName)
    }

    @Test fun `isEnabled reflects the config flag`() {
        assertTrue(CustomCommandCheck(config("a", "true", enabled = true), 0).isEnabled(mockk()))
        assertFalse(CustomCommandCheck(config("a", "true", enabled = false), 0).isEnabled(mockk()))
    }

    @Test fun `zero exit passes and non-zero exit fails`() = runTest {
        assumeFalse(SystemInfo.isWindows, "shell exit-code test is POSIX-only")
        val context = contextWithTimeout(60)

        val pass = CustomCommandCheck(config("ok", "exit 0"), 0).execute(context)
        assertTrue(pass.passed, pass.message)

        val fail = CustomCommandCheck(config("boom", "exit 3"), 1).execute(context)
        assertFalse(fail.passed)
        assertTrue(fail.message.contains("exit code 3"), fail.message)
    }

    @Test fun `large output is bounded but the failing tail is still surfaced`() = runTest {
        assumeFalse(SystemInfo.isWindows, "shell test is POSIX-only")
        // Emits ~500 lines (well past the buffer cap) then fails; the tail must survive the trimming.
        val command = "for i in $(seq 1 500); do echo LINE\$i; done; exit 1"
        val result = CustomCommandCheck(config("chatty", command), 0).execute(contextWithTimeout(60))
        assertFalse(result.passed)
        assertTrue(result.message.contains("LINE500"), result.message)
    }

    @Test fun `blank command is a skip-pass`() = runTest {
        val result = CustomCommandCheck(config("empty", "   "), 0).execute(contextWithTimeout(60))
        assertTrue(result.passed)
        assertTrue(result.message.contains("no command"), result.message)
    }

    private fun contextWithTimeout(seconds: Int): HealthCheckContext {
        val project = mockk<Project>()
        every { project.basePath } returns System.getProperty("java.io.tmpdir")

        val settings = mockk<PluginSettings>()
        val state = mockk<PluginSettings.State>()
        every { state.healthCheckTimeoutSeconds } returns seconds
        mockkObject(PluginSettings)
        every { PluginSettings.getInstance(project) } returns settings
        every { settings.state } returns state

        return HealthCheckContext(project, emptyList(), "main")
    }
}
