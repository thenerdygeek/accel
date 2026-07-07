package com.workflow.orchestrator.bamboo.settings

import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BuildsAndHealthChecksConfigurableTest {

    @Test fun `valid and empty name lists pass`() {
        assertNull(BuildsAndHealthChecksConfigurable.customCheckNameError(listOf("Lint", "Format")))
        assertNull(BuildsAndHealthChecksConfigurable.customCheckNameError(emptyList()))
    }

    @Test fun `blank or whitespace-only names are rejected`() {
        assertNotNull(BuildsAndHealthChecksConfigurable.customCheckNameError(listOf("Lint", "")))
        assertNotNull(BuildsAndHealthChecksConfigurable.customCheckNameError(listOf("   ")))
    }

    @Test fun `duplicate names after trimming are rejected and named`() {
        val error = BuildsAndHealthChecksConfigurable.customCheckNameError(listOf("Lint", " Lint "))
        assertNotNull(error)
        assertTrue(error!!.contains("Lint"), error)
    }
}
