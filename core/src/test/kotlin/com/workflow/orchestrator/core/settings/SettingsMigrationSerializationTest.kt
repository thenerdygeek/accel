package com.workflow.orchestrator.core.settings

import com.intellij.util.xmlb.XmlSerializer
import com.workflow.orchestrator.core.config.ConfigPreset
import com.workflow.orchestrator.core.config.DefaultConfigPreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsMigrationSerializationTest {
    /** A generic value-providing test preset — never A's own real convention. */
    private fun valuePreset() = object : ConfigPreset {
        override fun defaultTargetBranch() = "release"
        override fun epicLinkFieldId() = "customfield_00000"
    }

    @Test fun `fresh install round-trips at the neutral defaults (omitted from XML)`() {
        val state = PluginSettings.State() // v0 fresh
        SettingsMigration.migrate(state, valuePreset()) // 0 -> current, no seeding regardless of preset

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, PluginSettings.State::class.java)

        // sentinel serializes (differs from default 0)
        assertEquals(SettingsMigration.CURRENT_VERSION, restored.settingsSchemaVersion)
        // defaultTargetBranch/epicLinkFieldId equal their defaults -> omitted from XML -> restored at the default.
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, restored.defaultTargetBranch)
        assertEquals("", restored.epicLinkFieldId)
    }

    @Test fun `upgrader's preset-seeded values serialize and survive a round-trip`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = 1 // upgrader
        SettingsMigration.migrate(state, valuePreset()) // seeds "release" + "customfield_00000"

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, PluginSettings.State::class.java)

        assertEquals(SettingsMigration.CURRENT_VERSION, restored.settingsSchemaVersion)
        // Seeded values now differ from the neutral defaults, so they ARE written to XML and persist.
        assertEquals("release", restored.defaultTargetBranch)
        assertEquals("customfield_00000", restored.epicLinkFieldId)
    }

    @Test fun `upgrader with an all-null preset (A-alone) round-trips at the neutral defaults`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = 1 // upgrader, but A-alone: no company convention to preserve
        SettingsMigration.migrate(state, DefaultConfigPreset())

        val element = XmlSerializer.serialize(state)
        val restored = XmlSerializer.deserialize(element, PluginSettings.State::class.java)

        assertEquals(SettingsMigration.CURRENT_VERSION, restored.settingsSchemaVersion)
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, restored.defaultTargetBranch)
        assertEquals("", restored.epicLinkFieldId)
    }
}
