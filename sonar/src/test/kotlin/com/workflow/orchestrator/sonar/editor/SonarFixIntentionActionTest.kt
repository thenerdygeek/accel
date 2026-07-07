package com.workflow.orchestrator.sonar.editor

import com.workflow.orchestrator.core.branding.ProductName
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class SonarFixIntentionActionTest {

    @Test
    fun `getText returns expected label`() {
        val action = SonarFixIntentionAction()
        assertEquals("Fix with AI Agent (${com.workflow.orchestrator.core.branding.ProductName.DISPLAY})", action.text)
    }

    @Test
    fun `getFamilyName returns the product display name`() {
        val action = SonarFixIntentionAction()
        assertEquals(ProductName.DISPLAY, action.familyName)
    }

    @Test
    fun `startInWriteAction returns false`() {
        val action = SonarFixIntentionAction()
        assertFalse(action.startInWriteAction())
    }
}
