package com.workflow.orchestrator.agent.ui

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Pins the JCEF chat-panel context-menu handler.
 *
 * Original bug (BACKLOG §13): the native Chromium menu (Back / Forward / Reload /
 * Inspect …) appeared in chat regions. Fix: register a CefContextMenuHandler that
 * suppresses the default menu.
 *
 * Regression + fix (BACKLOG §19-D): the first fix cleared the menu UNCONDITIONALLY,
 * which also killed right-click Cut/Copy/Paste on the editable chat input. The handler
 * must now branch on [org.cef.callback.CefContextMenuParams.isEditable]: on an editable
 * field keep the standard edit commands (stripping only nav/inspect items), and on a
 * non-editable region keep the full suppression. The live UI glue is smoke-verified
 * in-IDE; this locks in the wiring so it can't silently regress. Mirror panels (editor
 * tabs) each build their own AgentCefPanel through the same createBrowser(), so this
 * single registration covers them too.
 */
class AgentCefPanelContextMenuSuppressionContractTest {
    private val src = File("src/main/kotlin/com/workflow/orchestrator/agent/ui/AgentCefPanel.kt").readText()

    /** Body of the addContextMenuHandler(...) call, bounded to its 8-space-indented close. */
    private val registration = src.substringAfter("addContextMenuHandler(").substringBefore("\n        )")

    @Test fun `a context-menu handler is registered on the panel jbCefClient`() {
        assertTrue(src.contains("b.jbCefClient.addContextMenuHandler("), "handler registered on client")
        assertTrue(registration.contains("CefContextMenuHandlerAdapter"), "uses the CEF handler adapter")
    }

    @Test fun `the handler is bound to this browser like the load handler`() {
        // Mirror the load handler: pass b.cefBrowser so teardown rides on browser.dispose().
        assertTrue(registration.contains("b.cefBrowser"), "handler bound to this browser")
    }

    @Test fun `the handler branches on editable context in onBeforeContextMenu`() {
        assertTrue(registration.contains("onBeforeContextMenu"), "overrides onBeforeContextMenu")
        assertTrue(
            registration.contains("params?.isEditable"),
            "detects editable context via CefContextMenuParams.isEditable",
        )
    }

    @Test fun `a non-editable region still suppresses the whole native menu`() {
        // The else (non-editable) branch clears everything — chat/message regions.
        assertTrue(registration.contains("model.clear()"), "clears the native menu model on non-editable regions")
    }

    @Test fun `an editable field keeps the standard edit commands and strips the rest`() {
        // Whitelist-removal: keep native edit command ids, remove everything else.
        assertTrue(registration.contains("EDIT_COMMAND_IDS"), "gates removal on the edit-command allowlist")
        assertTrue(registration.contains("removeAt"), "removes non-edit items rather than clearing all")
        // The allowlist must include the core Cut/Copy/Paste/Select All commands.
        assertTrue(src.contains("MENU_ID_CUT"), "allowlist keeps Cut")
        assertTrue(src.contains("MENU_ID_COPY"), "allowlist keeps Copy")
        assertTrue(src.contains("MENU_ID_PASTE"), "allowlist keeps Paste")
        assertTrue(src.contains("MENU_ID_SELECT_ALL"), "allowlist keeps Select All")
    }
}
