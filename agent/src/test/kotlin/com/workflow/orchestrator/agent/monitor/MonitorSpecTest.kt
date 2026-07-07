package com.workflow.orchestrator.agent.monitor

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Pins [MonitorSpec.humanLabel] — the human-readable card label used by L7 attribution so the
 * live/resume UI shows a meaningful monitor name instead of the opaque `{sourceType}-{8char}` id.
 */
class MonitorSpecTest {

    private fun shell(description: String, command: String? = null, filter: String? = null): MonitorSpec {
        val params = buildMap {
            if (command != null) put("command", command)
            if (filter != null) put("filter", filter)
        }
        return MonitorSpec(id = "shell-abc", sourceType = "shell", description = description, params = params)
    }

    @Test
    fun `humanLabel prefers the explicit description`() {
        assertEquals("watch my build", shell("watch my build", command = "tail -f log", filter = "ERROR").humanLabel())
    }

    @Test
    fun `humanLabel falls back to command plus filter for a blank-description shell spec`() {
        assertEquals("tail -f log ~ ERROR", shell("", command = "tail -f log", filter = "ERROR").humanLabel())
    }

    @Test
    fun `humanLabel falls back to command only when the shell filter is blank`() {
        assertEquals("tail -f log", shell("", command = "tail -f log").humanLabel())
    }

    @Test
    fun `humanLabel falls back to the id for a blank-description non-shell spec`() {
        val spec = MonitorSpec(
            id = "bamboo-xyz",
            sourceType = "bamboo",
            description = "",
            params = mapOf("plan_key" to "PROJ"),
        )
        assertEquals("bamboo-xyz", spec.humanLabel())
    }

    @Test
    fun `humanLabel falls back to the id for a blank-description shell spec with no command`() {
        assertEquals("shell-abc", shell("").humanLabel())
    }
}
