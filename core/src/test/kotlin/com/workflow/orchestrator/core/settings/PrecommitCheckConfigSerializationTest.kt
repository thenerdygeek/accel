package com.workflow.orchestrator.core.settings

import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrecommitCheckConfigSerializationTest {

    private fun check(name: String, command: String, enabled: Boolean = true) =
        PrecommitCheckConfig().apply {
            this.name = name
            this.command = command
            this.enabled = enabled
        }

    private fun roundTrip(state: PluginSettings.State): PluginSettings.State =
        XmlSerializer.deserialize(XmlSerializer.serialize(state), PluginSettings.State::class.java)

    @Test fun `custom checks round-trip name, command, and enabled through XML`() {
        val state = PluginSettings.State()
        state.precommitCustomChecks = mutableListOf(
            check("Lint", "npm run lint", enabled = true),
            check("Secrets scan", "gitleaks detect", enabled = false),
        )

        val restored = roundTrip(state)

        assertEquals(2, restored.precommitCustomChecks.size)
        val lint = restored.precommitCustomChecks[0]
        assertEquals("Lint", lint.name)
        assertEquals("npm run lint", lint.command)
        assertTrue(lint.enabled)
        val secrets = restored.precommitCustomChecks[1]
        assertEquals("Secrets scan", secrets.name)
        assertEquals("gitleaks detect", secrets.command)
        assertFalse(secrets.enabled)
    }

    @Test fun `empty custom-check list is the default and order is preserved`() {
        val state = PluginSettings.State()
        assertTrue(state.precommitCustomChecks.isEmpty())

        state.precommitCustomChecks = mutableListOf(
            check("one", "a"),
            check("two", "b"),
            check("three", "c"),
        )

        assertEquals(listOf("one", "two", "three"), roundTrip(state).precommitCustomChecks.map { it.name })
    }
}
