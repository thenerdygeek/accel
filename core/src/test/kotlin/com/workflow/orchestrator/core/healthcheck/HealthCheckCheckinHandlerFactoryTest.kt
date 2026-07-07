package com.workflow.orchestrator.core.healthcheck

import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.CheckinProjectPanel
import com.intellij.openapi.vcs.checkin.CheckinHandler
import com.intellij.ui.components.JBCheckBox
import com.workflow.orchestrator.core.settings.PluginSettings
import io.mockk.*
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class HealthCheckCheckinHandlerFactoryTest {

    @AfterEach
    fun cleanup() = unmockkAll()

    @Test
    fun `beforeCheckin returns COMMIT when health check disabled`() {
        val project = mockk<Project>()
        val panel = mockk<CheckinProjectPanel>()
        every { panel.project } returns project

        val settings = mockk<PluginSettings>()
        val state = mockk<PluginSettings.State>()
        every { state.healthCheckEnabled } returns false
        every { state.healthCheckBlockingMode } returns "hard"
        mockkObject(PluginSettings)
        every { PluginSettings.getInstance(project) } returns settings
        every { settings.state } returns state

        val handler = HealthCheckCheckinHandler(panel)
        assertEquals(CheckinHandler.ReturnResult.COMMIT, handler.beforeCheckin())
    }

    @Test
    fun `beforeCheckin returns COMMIT when mode is off`() {
        val project = mockk<Project>()
        val panel = mockk<CheckinProjectPanel>()
        every { panel.project } returns project

        val settings = mockk<PluginSettings>()
        val state = mockk<PluginSettings.State>()
        every { state.healthCheckEnabled } returns true
        every { state.healthCheckBlockingMode } returns "off"
        mockkObject(PluginSettings)
        every { PluginSettings.getInstance(project) } returns settings
        every { settings.state } returns state

        val handler = HealthCheckCheckinHandler(panel)
        assertEquals(CheckinHandler.ReturnResult.COMMIT, handler.beforeCheckin())
    }

    @Test
    fun `per-commit un-tick survives a panel rebuild and beforeCheckin honors it`() {
        val project = mockk<Project>()
        val panel = mockk<CheckinProjectPanel>()
        every { panel.project } returns project

        val settings = mockk<PluginSettings>()
        val state = mockk<PluginSettings.State>()
        every { state.healthCheckEnabled } returns true // opted in via settings
        every { state.healthCheckBlockingMode } returns "hard"
        mockkObject(PluginSettings)
        every { PluginSettings.getInstance(project) } returns settings
        every { settings.state } returns state

        val handler = HealthCheckCheckinHandler(panel)

        // First render: checkbox reflects the settings opt-in.
        val firstBox = checkboxOf(handler)
        assertTrue(firstBox.isSelected)

        // User un-ticks for this commit -> per-commit override = false.
        firstBox.doClick()
        assertFalse(firstBox.isSelected)

        // Platform rebuilds the options panel on the SAME handler: the new checkbox must reflect the
        // override (unchecked), not the still-true setting — otherwise the UI would show the gate on
        // while beforeCheckin silently skips.
        val rebuiltBox = checkboxOf(handler)
        assertFalse(rebuiltBox.isSelected)

        // And the decision is consistent: skipped for this commit despite healthCheckEnabled = true.
        assertEquals(CheckinHandler.ReturnResult.COMMIT, handler.beforeCheckin())
    }

    private fun checkboxOf(handler: HealthCheckCheckinHandler): JBCheckBox =
        handler.getBeforeCheckinConfigurationPanel().component.components
            .filterIsInstance<JBCheckBox>()
            .first()
}
