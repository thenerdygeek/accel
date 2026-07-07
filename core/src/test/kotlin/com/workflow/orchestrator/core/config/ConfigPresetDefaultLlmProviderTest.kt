package com.workflow.orchestrator.core.config

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ConfigPresetDefaultLlmProviderTest {
    @Test
    fun `interface default is null`() {
        val preset = object : ConfigPreset {}
        assertNull(preset.defaultLlmProvider())
    }

    @Test
    fun `DefaultConfigPreset provides no llm provider`() {
        assertNull(DefaultConfigPreset().defaultLlmProvider())
    }

    @Test
    fun `an overriding preset value is returned`() {
        val preset = object : ConfigPreset {
            override fun defaultLlmProvider(): String? = "sourcegraph"
        }
        assertEquals("sourcegraph", preset.defaultLlmProvider())
    }
}
