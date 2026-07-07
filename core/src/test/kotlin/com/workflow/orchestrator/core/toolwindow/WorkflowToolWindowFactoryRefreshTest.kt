package com.workflow.orchestrator.core.toolwindow

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class WorkflowToolWindowFactoryRefreshTest {
    private val src: String by lazy {
        File("src/main/kotlin/com/workflow/orchestrator/core/toolwindow/WorkflowToolWindowFactory.kt").readText()
    }

    @Test fun `setupTitleActions receives and invokes rebuildTabs`() {
        assertTrue(src.contains("setupTitleActions(project, toolWindow, rebuildTabs)"))
    }

    @Test fun `settingsSnapshot includes anthropic key presence`() {
        assertTrue(src.contains("hasToken(ServiceType.ANTHROPIC)") || src.contains("anthropicKey="))
    }
}
