package com.workflow.orchestrator.core.config

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LlmProviderAvailabilityTest {
    private fun grantor(grants: Boolean) = object : LlmProviderAvailability {
        override fun grantsSourcegraph(): Boolean = grants
    }

    @Test
    fun `empty extension list grants nothing`() {
        assertFalse(LlmProviderAvailability.anyGrants(emptyList()))
    }

    @Test
    fun `single grantor grants`() {
        assertTrue(LlmProviderAvailability.anyGrants(listOf(grantor(true))))
    }

    @Test
    fun `any true wins over false — OR semantics, not lowest-order`() {
        assertTrue(LlmProviderAvailability.anyGrants(listOf(grantor(false), grantor(true))))
    }

    @Test
    fun `all false does not grant`() {
        assertFalse(LlmProviderAvailability.anyGrants(listOf(grantor(false), grantor(false))))
    }
}
