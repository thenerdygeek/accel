package com.workflow.orchestrator.core.settings

import com.workflow.orchestrator.core.config.ConfigPreset
import com.workflow.orchestrator.core.config.DefaultConfigPreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsMigrationTest {
    /** A generic value-providing test preset — never A's own real convention. */
    private fun valuePreset(
        branch: String? = "release",
        epicLinkFieldId: String? = "customfield_00000",
    ) = object : ConfigPreset {
        override fun defaultTargetBranch() = branch
        override fun epicLinkFieldId() = epicLinkFieldId
    }

    @Test fun `v0 fresh install is stamped to current version and keeps the neutral defaults`() {
        val state = PluginSettings.State()
        assertEquals(0, state.settingsSchemaVersion)
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, state.defaultTargetBranch)
        assertEquals("", state.epicLinkFieldId)
        // Even a value-providing preset must not affect a fresh install — the version gate
        // (not the preset) is what distinguishes upgraders from brand-new installs.
        assertTrue(SettingsMigration.migrate(state, valuePreset()))
        assertEquals(SettingsMigration.CURRENT_VERSION, state.settingsSchemaVersion)
        // Fresh install: NOT an upgrader -> no legacy seeding.
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, state.defaultTargetBranch)
        assertEquals("", state.epicLinkFieldId)
    }

    @Test fun `v1 upgrader on the neutral defaults is seeded from a value-providing preset`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = 1 // existed before the blanking (0a-stamped)
        // The fields are at the new neutral defaults == they were omitted from the upgrader's XML.
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, state.defaultTargetBranch)
        assertEquals("", state.epicLinkFieldId)
        assertTrue(SettingsMigration.migrate(state, valuePreset()))
        assertEquals("release", state.defaultTargetBranch) // sourced from the preset
        assertEquals("customfield_00000", state.epicLinkFieldId) // sourced from the preset
        assertEquals(SettingsMigration.CURRENT_VERSION, state.settingsSchemaVersion)
    }

    @Test fun `v1 upgrader with an all-null preset (A-alone) seeds nothing`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = 1
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, state.defaultTargetBranch)
        assertEquals("", state.epicLinkFieldId)
        // A-alone: DefaultConfigPreset returns null for every field -> no company convention to
        // preserve, so the upgrade must leave both fields on the neutral default.
        assertTrue(SettingsMigration.migrate(state, DefaultConfigPreset()))
        assertEquals(NEUTRAL_DEFAULT_TARGET_BRANCH, state.defaultTargetBranch)
        assertEquals("", state.epicLinkFieldId)
        assertEquals(SettingsMigration.CURRENT_VERSION, state.settingsSchemaVersion)
    }

    @Test fun `v1 upgrader who explicitly chose non-neutral values is left untouched`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = 1
        state.defaultTargetBranch = "trunk" // explicit value (present in XML)
        state.epicLinkFieldId = "customfield_99999" // explicit value (present in XML)
        // Even though the preset offers different values, the per-field "== neutral" guard must
        // never clobber a value the user (or a prior migration) already set explicitly.
        assertTrue(SettingsMigration.migrate(state, valuePreset()))
        assertEquals("trunk", state.defaultTargetBranch) // preserved, not overwritten
        assertEquals("customfield_99999", state.epicLinkFieldId) // preserved, not overwritten
        assertEquals(SettingsMigration.CURRENT_VERSION, state.settingsSchemaVersion)
    }

    @Test fun `v2 upgrader on the neutral epicLinkFieldId is seeded from the preset`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = 2 // existed before the epicLinkFieldId blanking
        assertEquals("", state.epicLinkFieldId)
        assertTrue(SettingsMigration.migrate(state, valuePreset()))
        assertEquals("customfield_00000", state.epicLinkFieldId) // sourced from the preset
        assertEquals(SettingsMigration.CURRENT_VERSION, state.settingsSchemaVersion)
    }

    @Test fun `already-current state is a no-op`() {
        val state = PluginSettings.State()
        state.settingsSchemaVersion = SettingsMigration.CURRENT_VERSION
        assertFalse(SettingsMigration.migrate(state, valuePreset()))
    }
}
