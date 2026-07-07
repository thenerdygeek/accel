package com.workflow.orchestrator.bamboo.settings

import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.options.SearchableConfigurable
import com.intellij.openapi.project.Project
import com.intellij.ui.ToolbarDecorator
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.dsl.builder.*
import com.intellij.ui.table.TableView
import com.intellij.util.ui.ColumnInfo
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.ListTableModel
import com.workflow.orchestrator.core.settings.ConnectionStatusBanner
import com.workflow.orchestrator.core.settings.PluginSettings
import com.workflow.orchestrator.core.settings.PrecommitCheckConfig
import com.workflow.orchestrator.core.settings.clearPlanValidationCache
import java.awt.Dimension
import javax.swing.JComponent

/**
 * "Builds & Pre-commit Checks" settings page — Bamboo build configuration and the pre-commit check
 * gate (built-in Maven/Sonar/copyright checks the user selects, plus user-added custom commands).
 *
 * Sections (in order):
 *  1. Connection status banner (Bamboo)
 *  2. Bamboo (plan key, poll interval)
 *  3. Pre-commit checks (master opt-in + blocking mode + built-in sub-checks + a custom-command table)
 *  4. Advanced (maven goals, skip branch regex, timeout, copyright regex — collapsed)
 *
 * The master opt-in defaults OFF; the built-in sub-checks and the custom-check table are only
 * editable once it is on. The custom-check table is not tracked by the DialogPanel binding, so its
 * modified/apply/reset are combined with the panel's in the overrides below.
 */
class BuildsAndHealthChecksConfigurable(private val project: Project) : SearchableConfigurable {

    private var dialogPanel: com.intellij.openapi.ui.DialogPanel? = null

    private val customChecksModel = ListTableModel<PrecommitCheckConfig>(
        EnabledColumn(),
        NameColumn(),
        CommandColumn(),
    )

    override fun getId(): String = "workflow.orchestrator.builds_health"
    override fun getDisplayName(): String = "Builds & Pre-commit Checks"

    override fun createComponent(): JComponent {
        val settings = PluginSettings.getInstance(project)
        loadCustomChecksFromSettings(settings)
        val customChecksTable = buildCustomChecksTable()

        val innerPanel = panel {
            // === 1. Connection status banner ===
            ConnectionStatusBanner.render(
                this, project,
                listOf(ConnectionStatusBanner.Requirement.BAMBOO)
            )

            // === 2. Bamboo ===
            group("Bamboo") {
                row("Bamboo plan key:") {
                    textField()
                        .bindText(
                            { settings.state.bambooPlanKey ?: "" },
                            { settings.state.bambooPlanKey = it }
                        )
                        .columns(COLUMNS_LARGE)
                        .comment("e.g., PROJ-BUILD. Auto-detected from PR build status if blank.")
                }
                row("Build poll interval (seconds):") {
                    intTextField(range = 5..3600)
                        .bindIntText(settings.state::buildPollIntervalSeconds)
                }
                row {
                    checkBox("Deep scan Bamboo plans (slower; needed for plans with inline repo definitions)")
                        .bindSelected(settings.state::bambooDeepScanEnabled)
                        .comment(
                            "When enabled, auto-detection falls back to fetching all plans and scanning " +
                            "their specs YAML. Disable to keep auto-detection fast (uses local bamboo-specs " +
                            "and Bitbucket build-status history only)."
                        )
                }
                row {
                    button("Clear Bamboo plan-validation cache") {
                        settings.clearPlanValidationCache()
                    }.comment(
                        "Removes all cached plan-existence results. Use when a Bamboo plan is renamed or " +
                        "deleted and auto-detection is still picking up the stale key."
                    )
                }
            }

            // === 3. Pre-commit checks ===
            group("Pre-commit Checks") {
                lateinit var enableCheckbox: Cell<JBCheckBox>
                row {
                    enableCheckbox = checkBox("Run pre-commit checks on commit")
                        .bindSelected(settings.state::healthCheckEnabled)
                        .comment("Off by default. When on, the checks below run before each commit.")
                }
                indent {
                    row("Blocking mode:") {
                        comboBox(listOf("hard", "soft", "off"))
                            .bindItem(
                                { settings.state.healthCheckBlockingMode },
                                { settings.state.healthCheckBlockingMode = it ?: "soft" }
                            )
                            .comment("hard = block commit, soft = warn only, off = disabled")
                    }.enabledIf(enableCheckbox.selected)

                    // Built-in checks
                    row {
                        checkBox("Maven compile")
                            .bindSelected(settings.state::healthCheckCompileEnabled)
                    }.enabledIf(enableCheckbox.selected)
                    row {
                        checkBox("Maven test")
                            .bindSelected(settings.state::healthCheckTestEnabled)
                    }.enabledIf(enableCheckbox.selected)
                    row {
                        checkBox("Copyright headers")
                            .bindSelected(settings.state::healthCheckCopyrightEnabled)
                    }.enabledIf(enableCheckbox.selected)
                    row {
                        checkBox("Sonar quality gate (uses cached status)")
                            .bindSelected(settings.state::healthCheckSonarGateEnabled)
                    }.enabledIf(enableCheckbox.selected)

                    // Custom checks
                    row {
                        label("Custom checks:")
                    }.enabledIf(enableCheckbox.selected)
                    row {
                        cell(customChecksTable)
                            .align(AlignX.FILL)
                            .comment(
                                "Commands run in order after the built-ins, in the project root. A " +
                                "non-zero exit blocks or warns per the blocking mode above."
                            )
                    }.enabledIf(enableCheckbox.selected)
                }
            }

            // === 4. Advanced (collapsed by default) ===
            collapsibleGroup("Advanced") {
                row("Maven goals:") {
                    textField()
                        .bindText(
                            { settings.state.healthCheckMavenGoals ?: "" },
                            { settings.state.healthCheckMavenGoals = it }
                        )
                        .columns(40)
                }
                row("Skip for branches (regex):") {
                    textField()
                        .bindText(
                            { settings.state.healthCheckSkipBranchPattern ?: "" },
                            { settings.state.healthCheckSkipBranchPattern = it }
                        )
                        .columns(40)
                        .comment("e.g., hotfix/.* — leave blank to run on all branches")
                }
                row("Timeout (seconds):") {
                    intTextField(range = 10..3600)
                        .bindIntText(settings.state::healthCheckTimeoutSeconds)
                }
                row("Copyright header pattern (regex):") {
                    textField()
                        .bindText(
                            { settings.state.copyrightHeaderPattern ?: "" },
                            { settings.state.copyrightHeaderPattern = it }
                        )
                        .columns(40)
                        .comment("e.g., Copyright \\(c\\) \\d{4} MyCompany")
                }
                row("Copyright header template:") {
                    textArea()
                        .bindText(
                            { settings.state.copyrightTemplate ?: "" },
                            { settings.state.copyrightTemplate = it }
                        )
                        .rows(4)
                        .columns(60)
                        .align(AlignX.FILL)
                        .comment(
                            "Inserted into files missing a copyright header when you run the copyright fix. " +
                            "Use {year} for the current year. Comment-wrapping is applied per file language."
                        )
                }
            }.expanded = false
        }
        dialogPanel = innerPanel

        return JBScrollPane(innerPanel).apply {
            border = null
        }
    }

    override fun isModified(): Boolean =
        (dialogPanel?.isModified() ?: false) || customChecksModified()

    override fun apply() {
        dialogPanel?.apply()
        val items = customChecksModel.items
        customCheckNameError(items.map { it.name.orEmpty() })?.let { throw ConfigurationException(it) }
        PluginSettings.getInstance(project).state.precommitCustomChecks =
            items.map { it.copy() }.toMutableList()
    }

    override fun reset() {
        dialogPanel?.reset()
        loadCustomChecksFromSettings(PluginSettings.getInstance(project))
    }

    override fun disposeUIResources() {
        dialogPanel = null
    }

    // ── Custom-check table plumbing ──────────────────────────────────────────

    private fun buildCustomChecksTable(): JComponent {
        val table = TableView(customChecksModel)
        table.setShowGrid(false)
        table.columnModel.getColumn(0).maxWidth = JBUI.scale(ENABLED_COLUMN_WIDTH)
        val panel = ToolbarDecorator.createDecorator(table)
            .setAddAction {
                customChecksModel.addRow(PrecommitCheckConfig().apply { enabled = true })
                val last = customChecksModel.rowCount - 1
                table.selectionModel.setSelectionInterval(last, last)
            }
            .setRemoveAction {
                table.selectedRows.sortedDescending().forEach { customChecksModel.removeRow(it) }
            }
            .createPanel()
        panel.preferredSize = Dimension(panel.preferredSize.width, JBUI.scale(TABLE_HEIGHT))
        return panel
    }

    private fun loadCustomChecksFromSettings(settings: PluginSettings) {
        customChecksModel.items = settings.state.precommitCustomChecks.map { it.copy() }
    }

    private fun customChecksModified(): Boolean {
        val persisted = PluginSettings.getInstance(project).state.precommitCustomChecks
        val current = customChecksModel.items
        if (persisted.size != current.size) return true
        return persisted.zip(current).any { (p, c) ->
            p.name != c.name || p.command != c.command || p.enabled != c.enabled
        }
    }

    private fun PrecommitCheckConfig.copy(): PrecommitCheckConfig {
        val src = this
        return PrecommitCheckConfig().apply {
            name = src.name
            command = src.command
            enabled = src.enabled
        }
    }

    private class EnabledColumn : ColumnInfo<PrecommitCheckConfig, Boolean>("On") {
        override fun valueOf(item: PrecommitCheckConfig): Boolean = item.enabled
        override fun isCellEditable(item: PrecommitCheckConfig): Boolean = true
        override fun setValue(item: PrecommitCheckConfig, value: Boolean) { item.enabled = value }
        override fun getColumnClass(): Class<*> = java.lang.Boolean::class.java
    }

    private class NameColumn : ColumnInfo<PrecommitCheckConfig, String>("Name") {
        override fun valueOf(item: PrecommitCheckConfig): String = item.name ?: ""
        override fun isCellEditable(item: PrecommitCheckConfig): Boolean = true
        override fun setValue(item: PrecommitCheckConfig, value: String) { item.name = value }
    }

    private class CommandColumn : ColumnInfo<PrecommitCheckConfig, String>("Command") {
        override fun valueOf(item: PrecommitCheckConfig): String = item.command ?: ""
        override fun isCellEditable(item: PrecommitCheckConfig): Boolean = true
        override fun setValue(item: PrecommitCheckConfig, value: String) { item.command = value }
    }

    companion object {
        private const val ENABLED_COLUMN_WIDTH = 40
        private const val TABLE_HEIGHT = 120

        /**
         * Validates custom-check [names] (as entered): each must be non-blank and unique after
         * trimming. Returns a user-facing error message, or null when the list is valid. Pure, so
         * it is unit-tested without the Settings UI infrastructure.
         */
        internal fun customCheckNameError(names: List<String>): String? {
            val trimmed = names.map { it.trim() }
            if (trimmed.any { it.isBlank() }) return "Every custom pre-commit check needs a name."
            val duplicates = trimmed.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
            if (duplicates.isNotEmpty()) {
                return "Duplicate custom check name(s): ${duplicates.joinToString(", ")}"
            }
            return null
        }
    }
}
