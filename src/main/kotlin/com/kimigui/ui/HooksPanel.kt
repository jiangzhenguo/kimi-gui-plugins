package com.kimigui.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.kimigui.hook.HookConfigStore
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel
import javax.swing.table.AbstractTableModel

/**
 * Hooks tab: manages the `[[hooks]]` rules in `~/.kimi-code/config.toml`
 * (add / edit / delete). Changes take effect in new sessions.
 */
class HooksPanel(private val project: Project) {

    private var hooks: MutableList<HookConfigStore.Hook> = mutableListOf()

    private val model = object : AbstractTableModel() {
        private val columns = arrayOf("Event", "Matcher", "Command", "Timeout")

        override fun getRowCount(): Int = hooks.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = false

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val h = hooks[rowIndex]
            return when (columnIndex) {
                0 -> h.event
                1 -> h.matcher.ifBlank { "(all)" }
                2 -> h.command
                else -> h.timeout?.toString() ?: "30"
            }
        }
    }

    private val table = JBTable(model).apply {
        setShowGrid(false)
        setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4)
        add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(JButton("Refresh", AllIcons.Actions.Refresh).apply { addActionListener { reload() } })
            add(JButton("Add", AllIcons.General.Add).apply { addActionListener { addHook() } })
            add(JButton("Edit", AllIcons.Actions.Edit).apply { addActionListener { editSelected() } })
            add(JButton("Delete", AllIcons.Actions.GC).apply { addActionListener { deleteSelected() } })
        }, BorderLayout.NORTH)
        add(JBScrollPane(table), BorderLayout.CENTER)
        add(JBLabel("Hooks run scripts on agent events; changes take effect in new sessions.").apply {
            foreground = com.intellij.util.ui.UIUtil.getContextHelpForeground()
            border = JBUI.Borders.empty(4, 2, 0, 0)
        }, BorderLayout.SOUTH)
    }

    init {
        reload()
    }

    private fun reload() {
        hooks = HookConfigStore.load().toMutableList()
        model.fireTableDataChanged()
    }

    private fun addHook() {
        editDialog(null)?.let {
            hooks.add(it)
            save()
        }
    }

    private fun editSelected() {
        val row = table.selectedRow
        if (row < 0) return
        editDialog(hooks[row])?.let {
            hooks[row] = it
            save()
        }
    }

    private fun deleteSelected() {
        val row = table.selectedRow
        if (row < 0) return
        val answer = Messages.showYesNoDialog(
            project,
            "Delete this hook?\n${hooks[row].event}: ${hooks[row].command}",
            "Delete Hook",
            Messages.getWarningIcon(),
        )
        if (answer == Messages.YES) {
            hooks.removeAt(row)
            save()
        }
    }

    private fun save() {
        runCatching { HookConfigStore.save(hooks) }
            .onFailure {
                Messages.showErrorDialog(project, "Failed to write config.toml: ${it.message}", "Hooks")
            }
        reload()
    }

    /** Shows the add/edit dialog; returns the edited hook, or null on cancel. */
    private fun editDialog(existing: HookConfigStore.Hook?): HookConfigStore.Hook? {
        val dialog = HookDialog(existing)
        return if (dialog.showAndGet()) dialog.result() else null
    }

    private inner class HookDialog(existing: HookConfigStore.Hook?) : DialogWrapper(project, true) {
        private val eventCombo = JComboBox(HookConfigStore.EVENTS.toTypedArray())
        private val matcherField = JBTextField()
        private val commandField = JBTextField()
        private val timeoutField = JBTextField()

        init {
            title = if (existing == null) "Add Hook" else "Edit Hook"
            existing?.let {
                eventCombo.selectedItem = it.event
                matcherField.text = it.matcher
                commandField.text = it.command
                timeoutField.text = it.timeout?.toString() ?: ""
            }
            init()
        }

        override fun createCenterPanel(): JComponent {
            val panel = JPanel(GridBagLayout()).apply { border = JBUI.Borders.empty(12) }
            val c = GridBagConstraints().apply {
                fill = GridBagConstraints.HORIZONTAL
                anchor = GridBagConstraints.WEST
                weightx = 1.0
                gridx = 0
                gridy = 0
                insets = JBUI.insets(4)
            }
            fun row(label: String, field: JComponent, hint: String? = null) {
                panel.add(JBLabel(label), c.apply { gridy++ })
                panel.add(field, c.apply { gridy++ })
                hint?.let { panel.add(JBLabel(it).apply { foreground = com.intellij.util.ui.UIUtil.getContextHelpForeground() }, c.apply { gridy++ }) }
            }
            matcherField.emptyText.text = "Regex filter; empty matches all"
            commandField.emptyText.text = "Shell command to run"
            timeoutField.emptyText.text = "Seconds (1-600, default 30)"
            row("Event", eventCombo)
            row("Matcher", matcherField)
            row("Command", commandField)
            row("Timeout", timeoutField)
            return panel
        }

        override fun doValidate(): com.intellij.openapi.ui.ValidationInfo? {
            if (commandField.text.isBlank()) return com.intellij.openapi.ui.ValidationInfo("Command is required", commandField)
            timeoutField.text.trim().takeIf { it.isNotEmpty() }?.let {
                val n = it.toIntOrNull()
                if (n == null || n !in 1..600) return com.intellij.openapi.ui.ValidationInfo("Timeout must be 1-600 seconds", timeoutField)
            }
            return null
        }

        fun result() = HookConfigStore.Hook(
            event = eventCombo.selectedItem as String,
            matcher = matcherField.text.trim(),
            command = commandField.text.trim(),
            timeout = timeoutField.text.trim().toIntOrNull(),
        )
    }
}
