package com.kimigui.ui

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import com.kimigui.mcp.McpConfigStore
import com.kimigui.mcp.McpImporter
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.table.AbstractTableModel

/** MCP tab: view / add / edit / remove / toggle servers in mcp.json files. */
class McpPanel(project: Project) {

    private val store = McpConfigStore(project)
    private var servers: List<McpConfigStore.McpServerEntry> = emptyList()

    private val model = object : AbstractTableModel() {
        private val columns = arrayOf("Enabled", "Name", "Type", "Scope", "Command / URL")

        override fun getRowCount(): Int = servers.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getColumnClass(column: Int): Class<*> =
            if (column == 0) java.lang.Boolean::class.java else String::class.java

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = columnIndex == 0

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val s = servers[rowIndex]
            return when (columnIndex) {
                0 -> s.enabled
                1 -> s.name
                2 -> s.transport
                3 -> s.scope
                else -> s.summary
            }
        }

        override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
            if (columnIndex != 0) return
            val s = servers[rowIndex]
            store.setEnabled(s, aValue as? Boolean ?: !s.enabled)
            reload()
        }
    }

    private val table = JBTable(model).apply {
        setShowGrid(false)
        columnModel.getColumn(0).maxWidth = 60
        columnModel.getColumn(2).maxWidth = 60
        columnModel.getColumn(3).maxWidth = 70
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4)
        add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(JButton("Refresh", AllIcons.Actions.Refresh).apply { addActionListener { reload() } })
            add(JButton("Add", AllIcons.General.Add).apply { addActionListener { editServer(null) } })
            add(JButton("Edit", AllIcons.Actions.Edit).apply {
                addActionListener { selected()?.let { editServer(it) } }
            })
            add(JButton("Remove", AllIcons.General.Remove).apply {
                addActionListener { removeSelected() }
            })
            add(JButton("Import", AllIcons.Actions.Download).apply {
                toolTipText = "Import MCP servers from Claude Code / Cursor / Trae / VS Code / Windsurf"
                addActionListener { importFromOtherTools() }
            })
            add(com.intellij.ui.components.JBLabel("  Changes take effect in new sessions"))
        }, BorderLayout.NORTH)
        add(JBScrollPane(table), BorderLayout.CENTER)
    }

    init {
        reload()
    }

    private fun reload() {
        servers = store.load()
        model.fireTableDataChanged()
    }

    private fun selected(): McpConfigStore.McpServerEntry? =
        servers.getOrNull(table.selectedRow)

    private fun removeSelected() {
        val s = selected() ?: return
        val answer = Messages.showYesNoDialog(
            "Remove MCP server '${s.name}' from ${s.scope} mcp.json?",
            "Remove MCP Server",
            Messages.getQuestionIcon(),
        )
        if (answer == Messages.YES) {
            store.remove(s)
            reload()
        }
    }

    private fun editServer(existing: McpConfigStore.McpServerEntry?) {
        val dialog = McpServerDialog(existing?.let { store.rawServer(it) }, existing?.scope ?: "user", existing?.name)
        if (dialog.showAndGet()) {
            store.upsert(dialog.scope, dialog.serverName, dialog.buildServerJson())
            reload()
        }
    }

    // ---------- import from other tools ----------

    private fun importFromOtherTools() {
        val sources = McpImporter.detectSources()
        if (sources.isEmpty()) {
            Messages.showInfoMessage(
                "No MCP configuration files found for Claude Code, Cursor, Trae, VS Code or Windsurf.",
                "Import MCP Servers",
            )
            return
        }
        val dialog = ImportDialog(sources)
        if (dialog.showAndGet()) {
            val picked = dialog.selectedServers()
            picked.forEach { store.upsert(dialog.scope, it.name, it.json) }
            reload()
            Messages.showInfoMessage(
                "Imported ${picked.size} MCP server(s) into ${dialog.scope} mcp.json. Changes take effect in new sessions.",
                "Import MCP Servers",
            )
        }
    }

    /** Dialog: pick a source tool, tick servers, choose a target scope. */
    private inner class ImportDialog(
        private val sources: List<McpImporter.Source>,
    ) : DialogWrapper(true) {

        private var rows: List<McpImporter.ImportedServer> = emptyList()
        private val checked = mutableMapOf<String, Boolean>()

        private val sourceCombo = ComboBox(sources.map { it.label }.toTypedArray())
        private val scopeCombo = ComboBox(arrayOf("user", "project"))

        private val importModel = object : AbstractTableModel() {
            private val columns = arrayOf("Import", "Name", "Command / URL", "Note")
            override fun getRowCount() = rows.size
            override fun getColumnCount() = columns.size
            override fun getColumnName(column: Int) = columns[column]
            override fun getColumnClass(column: Int) =
                if (column == 0) java.lang.Boolean::class.java else String::class.java
            override fun isCellEditable(rowIndex: Int, columnIndex: Int) = columnIndex == 0
            override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
                val s = rows[rowIndex]
                return when (columnIndex) {
                    0 -> checked[s.name] ?: true
                    1 -> s.name
                    2 -> summaryOf(s.json)
                    else -> if (s.alreadyExists) "exists — will overwrite" else ""
                }
            }

            override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
                if (columnIndex == 0) checked[rows[rowIndex].name] = aValue as? Boolean ?: false
            }
        }

        val scope: String get() = scopeCombo.selectedItem as String

        init {
            title = "Import MCP Servers"
            sourceCombo.addActionListener { loadRows() }
            loadRows()
            init()
        }

        private fun loadRows() {
            val source = sources[sourceCombo.selectedIndex]
            rows = McpImporter.readServers(source, store.load().map { it.name }.toSet())
            checked.clear()
            rows.forEach { checked[it.name] = !it.alreadyExists }
            importModel.fireTableDataChanged()
        }

        fun selectedServers(): List<McpImporter.ImportedServer> =
            rows.filter { checked[it.name] == true }

        override fun createCenterPanel(): JComponent {
            val table = JBTable(importModel).apply {
                setShowGrid(false)
                columnModel.getColumn(0).maxWidth = 50
                columnModel.getColumn(3).maxWidth = 140
            }
            return JPanel(BorderLayout(0, 6)).apply {
                border = JBUI.Borders.empty(8)
                preferredSize = java.awt.Dimension(560, 320)
                add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
                    add(com.intellij.ui.components.JBLabel("From:"))
                    add(sourceCombo)
                    add(com.intellij.ui.components.JBLabel("To:"))
                    add(scopeCombo)
                    add(com.intellij.ui.components.JBLabel("mcp.json"))
                }, BorderLayout.NORTH)
                add(JBScrollPane(table), BorderLayout.CENTER)
            }
        }

        private fun summaryOf(json: JsonObject): String {
            val command = json.get("command")?.asString
            if (command != null) {
                return buildString {
                    append(command)
                    json.getAsJsonArray("args")?.joinToString(" ") { it.asString }?.let { append(' ').append(it) }
                }
            }
            return json.get("url")?.asString ?: ""
        }
    }

    /** Add/edit dialog for one MCP server entry. */
    private class McpServerDialog(
        existing: JsonObject?,
        defaultScope: String,
        private val originalName: String?,
    ) : DialogWrapper(true) {

        private val nameField = JBTextField(originalName ?: "")
        private val scopeCombo = ComboBox(arrayOf("user", "project")).apply { selectedItem = defaultScope }
        private val typeCombo = ComboBox(arrayOf("stdio", "http", "sse")).apply {
            selectedItem = when {
                existing?.has("command") == true -> "stdio"
                existing?.get("transport")?.asString == "sse" -> "sse"
                else -> if (existing == null) "stdio" else "http"
            }
        }
        private val commandField = JBTextField(existing?.get("command")?.asString ?: "")
        private val argsField = JBTextField(
            existing?.getAsJsonArray("args")?.joinToString(" ") { it.asString } ?: ""
        )
        private val urlField = JBTextField(existing?.get("url")?.asString ?: "")
        private val enabledBox = JBCheckBox("Enabled", existing?.get("enabled")?.asBoolean ?: true)

        val serverName: String get() = nameField.text.trim()
        val scope: String get() = scopeCombo.selectedItem as String

        init {
            title = if (originalName == null) "Add MCP Server" else "Edit MCP Server"
            init()
        }

        override fun createCenterPanel(): JComponent = FormBuilder.createFormBuilder()
            .addLabeledComponent("Name:", nameField)
            .addLabeledComponent("Scope:", scopeCombo)
            .addLabeledComponent("Type:", typeCombo)
            .addLabeledComponent("Command (stdio):", commandField)
            .addLabeledComponent("Args (space separated):", argsField)
            .addLabeledComponent("URL (http/sse):", urlField)
            .addComponent(enabledBox)
            .panel
            .apply { border = JBUI.Borders.empty(8) }

        override fun doValidate(): com.intellij.openapi.ui.ValidationInfo? {
            if (serverName.isEmpty()) return com.intellij.openapi.ui.ValidationInfo("Name is required", nameField)
            when (typeCombo.selectedItem as String) {
                "stdio" -> if (commandField.text.isBlank())
                    return com.intellij.openapi.ui.ValidationInfo("Command is required for stdio", commandField)

                else -> if (urlField.text.isBlank())
                    return com.intellij.openapi.ui.ValidationInfo("URL is required for http/sse", urlField)
            }
            return null
        }

        fun buildServerJson(): JsonObject {
            val obj = JsonObject()
            when (typeCombo.selectedItem as String) {
                "stdio" -> {
                    obj.addProperty("command", commandField.text.trim())
                    val args = argsField.text.trim()
                    if (args.isNotEmpty()) {
                        obj.add("args", JsonArray().apply {
                            args.split(Regex("\\s+")).forEach { add(it) }
                        })
                    }
                }

                "sse" -> {
                    obj.addProperty("transport", "sse")
                    obj.addProperty("url", urlField.text.trim())
                }

                else -> obj.addProperty("url", urlField.text.trim())
            }
            if (!enabledBox.isSelected) obj.addProperty("enabled", false)
            return obj
        }
    }
}
