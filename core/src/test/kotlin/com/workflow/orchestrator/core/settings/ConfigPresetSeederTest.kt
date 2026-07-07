package com.workflow.orchestrator.core.settings

import com.workflow.orchestrator.core.config.ConfigPreset
import com.workflow.orchestrator.core.config.DefaultConfigPreset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ConfigPresetSeederTest {
    private fun preset(
        bambooVar: String? = null,
        chips: List<String>? = null,
        branch: String? = null,
        copyright: String? = null,
        epicLinkFieldId: String? = null,
        requirePrTicketLink: Boolean? = null,
    ) = object : ConfigPreset {
        override fun bambooBuildVariableName() = bambooVar
        override fun quickClipboardChips() = chips
        override fun defaultTargetBranch() = branch
        override fun copyrightTemplate() = copyright
        override fun epicLinkFieldId() = epicLinkFieldId
        override fun requirePrTicketLink() = requirePrTicketLink
    }

    @Test fun `seeds neutral fields from a value-providing preset and sets the sentinel`() {
        val s = PluginSettings.State()
        val chips = listOf("chip.one", "chip.two", "chip.three")
        val mutated = ConfigPresetSeeder.seed(s, preset("BUILD_VAR", chips, "release"))
        assertTrue(mutated)
        assertEquals("BUILD_VAR", s.bambooBuildVariableName)
        assertEquals(chips, s.quickClipboardChips)
        assertEquals("release", s.defaultTargetBranch)
        assertTrue(s.configPresetApplied)
    }

    @Test fun `seeds epicLinkFieldId from a value-providing preset`() {
        val s = PluginSettings.State()
        assertEquals("", s.epicLinkFieldId)
        val mutated = ConfigPresetSeeder.seed(s, preset(epicLinkFieldId = "customfield_00000"))
        assertTrue(mutated)
        assertEquals("customfield_00000", s.epicLinkFieldId)
        assertTrue(s.configPresetApplied)
    }

    @Test fun `seeds requirePrTicketLink from a value-providing preset`() {
        val s = PluginSettings.State()
        assertFalse(s.requirePrTicketLink)
        val mutated = ConfigPresetSeeder.seed(s, preset(requirePrTicketLink = true))
        assertTrue(mutated)
        assertTrue(s.requirePrTicketLink)
        assertTrue(s.configPresetApplied)
    }

    @Test fun `does NOT clobber user-set fields (guard)`() {
        val s = PluginSettings.State().apply {
            bambooBuildVariableName = "MyVar"
            defaultTargetBranch = "trunk"
            quickClipboardChips = mutableListOf("only.mine")
            epicLinkFieldId = "customfield_99999"
        }
        ConfigPresetSeeder.seed(
            s,
            preset(
                "BUILD_VAR",
                listOf("chip.one"),
                "release",
                epicLinkFieldId = "customfield_00000",
            ),
        )
        assertEquals("MyVar", s.bambooBuildVariableName)
        assertEquals("trunk", s.defaultTargetBranch)
        assertEquals(listOf("only.mine"), s.quickClipboardChips)
        assertEquals("customfield_99999", s.epicLinkFieldId)
    }

    @Test fun `is one-shot — does not re-seed once applied (no chip resurrection)`() {
        val s = PluginSettings.State()
        // First seed applies and stamps the sentinel.
        ConfigPresetSeeder.seed(s, preset(chips = listOf("chip.one", "chip.two")))
        // User removes a seeded chip.
        s.quickClipboardChips = mutableListOf("chip.two")
        val mutated = ConfigPresetSeeder.seed(s, preset(chips = listOf("chip.one", "chip.two")))
        assertFalse(mutated)
        // NOT resurrected.
        assertEquals(listOf("chip.two"), s.quickClipboardChips)
    }

    @Test fun `is one-shot — does not re-seed requirePrTicketLink once applied (no resurrection)`() {
        val s = PluginSettings.State()
        // First seed applies (true) and stamps the sentinel.
        ConfigPresetSeeder.seed(s, preset(requirePrTicketLink = true))
        assertTrue(s.requirePrTicketLink)
        // User turns the gate back off.
        s.requirePrTicketLink = false
        val mutated = ConfigPresetSeeder.seed(s, preset(requirePrTicketLink = true))
        assertFalse(mutated)
        // NOT resurrected.
        assertFalse(s.requirePrTicketLink)
    }

    @Test fun `DefaultConfigPreset provides nothing — does not set the sentinel (B-after-A still seeds)`() {
        val s = PluginSettings.State()
        val mutated = ConfigPresetSeeder.seed(s, DefaultConfigPreset())
        assertFalse(mutated)
        // Sentinel stays false so a later B install still seeds.
        assertFalse(s.configPresetApplied)
    }
}
