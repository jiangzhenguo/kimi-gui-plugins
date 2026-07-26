package com.kimigui.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.DocumentAdapter
import com.intellij.ui.JBColor
import com.intellij.ui.RoundedLineBorder
import com.intellij.ui.SearchTextField
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.kimigui.rule.RuleScanner
import java.awt.BorderLayout
import java.awt.Color
import java.awt.Cursor
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.ButtonGroup
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JToggleButton
import javax.swing.event.DocumentEvent

/**
 * Rules tab: card-style management panel for user/project AGENTS.md files,
 * modeled after CC GUI's management panels — filter tabs with counts, a search
 * box, and expandable cards with inline actions (no side preview pane).
 */
class RulePanel(private val project: Project) {

    private enum class ScopeFilter(val label: String) {
        ALL("All"), USER("User"), PROJECT("Project")
    }

    private var rules: List<RuleScanner.RuleInfo> = emptyList()
    private var filter = ScopeFilter.ALL
    private val expandedPaths = mutableSetOf<String>()

    private val listPanel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        border = JBUI.Borders.empty(4)
    }
    private val searchField = SearchTextField().apply {
        textEditor.emptyText.text = "Search rules…"
        addDocumentListener(object : DocumentAdapter() {
            override fun textChanged(e: DocumentEvent) = rebuildList()
        })
    }
    private val tabsPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0))

    val component: JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4)
        add(buildToolbar(), BorderLayout.NORTH)
        add(JBScrollPane(listPanel).apply { border = JBUI.Borders.empty() }, BorderLayout.CENTER)
    }

    init {
        reload()
    }

    // ---------- toolbar ----------

    private fun buildToolbar(): JComponent {
        val refresh = JButton(AllIcons.Actions.Refresh).apply {
            toolTipText = "Refresh"
            addActionListener { reload() }
        }
        val right = JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
            add(searchField)
            add(refresh)
        }
        return JPanel(BorderLayout()).apply {
            border = JBUI.Borders.emptyBottom(4)
            add(tabsPanel, BorderLayout.CENTER)
            add(right, BorderLayout.EAST)
        }
    }

    private fun rebuildTabs() {
        tabsPanel.removeAll()
        val group = ButtonGroup()
        ScopeFilter.entries.forEach { scope ->
            val count = when (scope) {
                ScopeFilter.ALL -> rules.size
                ScopeFilter.USER -> rules.count { it.scope.startsWith("User") }
                ScopeFilter.PROJECT -> rules.count { it.scope.startsWith("Project") }
            }
            val tab = JToggleButton("${scope.label} $count").apply {
                isSelected = scope == filter
                isFocusable = false
                addActionListener {
                    filter = scope
                    rebuildList()
                }
            }
            group.add(tab)
            tabsPanel.add(tab)
        }
        tabsPanel.revalidate()
        tabsPanel.repaint()
    }

    // ---------- data ----------

    private fun reload() {
        rules = RuleScanner.scan(project)
        rebuildTabs()
        rebuildList()
    }

    private fun visibleRules(): List<RuleScanner.RuleInfo> {
        val query = searchField.text.trim().lowercase()
        return rules.filter { rule ->
            val scopeOk = when (filter) {
                ScopeFilter.ALL -> true
                ScopeFilter.USER -> rule.scope.startsWith("User")
                ScopeFilter.PROJECT -> rule.scope.startsWith("Project")
            }
            val queryOk = query.isEmpty() ||
                rule.name.lowercase().contains(query) ||
                rule.file.absolutePath.lowercase().contains(query) ||
                rule.scope.lowercase().contains(query)
            scopeOk && queryOk
        }
    }

    // ---------- list ----------

    private fun rebuildList() {
        listPanel.removeAll()
        val visible = visibleRules()
        if (visible.isEmpty()) {
            listPanel.add(JBLabel("No rule files found", AllIcons.General.Information, JBLabel.CENTER).apply {
                border = JBUI.Borders.empty(16)
                horizontalAlignment = JBLabel.CENTER
                alignmentX = JComponent.CENTER_ALIGNMENT
            })
        } else {
            visible.forEach { rule ->
                listPanel.add(ruleCard(rule))
                listPanel.add(Box.createVerticalStrut(6))
            }
        }
        listPanel.revalidate()
        listPanel.repaint()
    }

    private fun ruleCard(rule: RuleScanner.RuleInfo): JComponent {
        val expanded = rule.file.absolutePath in expandedPaths
        val card = JPanel(BorderLayout()).apply {
            border = RoundedLineBorder(JBColor.border(), 12)
            maximumSize = java.awt.Dimension(Int.MAX_VALUE, if (expanded) 160 else 52)
            alignmentX = JComponent.LEFT_ALIGNMENT
        }

        val chevron = JBLabel(if (expanded) AllIcons.General.ChevronDown else AllIcons.General.ChevronRight).apply {
            border = JBUI.Borders.empty(0, 4, 0, 8)
        }
        val header = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(8)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(JBLabel(AllIcons.FileTypes.Text))
                add(JBLabel(rule.name).apply { font = font.deriveFont(Font.BOLD) })
                add(scopeBadge(rule))
            }, BorderLayout.CENTER)
            add(chevron, BorderLayout.EAST)
        }
        header.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (!expandedPaths.remove(rule.file.absolutePath)) {
                    expandedPaths.add(rule.file.absolutePath)
                }
                rebuildList()
            }
        })
        card.add(header, BorderLayout.NORTH)

        if (expanded) {
            card.add(buildCardContent(rule), BorderLayout.CENTER)
        }
        return card
    }

    private fun scopeBadge(rule: RuleScanner.RuleInfo): JComponent {
        val isUser = rule.scope.startsWith("User")
        return JBLabel(" ${rule.scope} ", if (isUser) AllIcons.Nodes.HomeFolder else AllIcons.Nodes.Module, JBLabel.LEFT).apply {
            isOpaque = true
            background = if (isUser) JBColor(Color(0xE8F0FE), Color(0x2D3B55)) else JBColor(Color(0xE6F4EA), Color(0x2E4A38))
            foreground = if (isUser) JBColor(Color(0x3574F0), Color(0x8FB4F9)) else JBColor(Color(0x1E7E34), Color(0x7BC796))
            font = font.deriveFont(Font.PLAIN, 11f)
            border = JBUI.Borders.empty(1, 4)
        }
    }

    private fun buildCardContent(rule: RuleScanner.RuleInfo): JComponent {
        val pathLabel = JBLabel(rule.file.absolutePath).apply {
            foreground = JBColor.GRAY
            font = font.deriveFont(Font.PLAIN, 11f)
            border = JBUI.Borders.empty(0, 8, 4, 8)
        }
        val actions = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 4, 8, 4)
            add(JButton("Open in Editor", AllIcons.Actions.Edit).apply {
                addActionListener { openInEditor(rule) }
            })
            add(JButton("Delete", AllIcons.Actions.GC).apply {
                addActionListener { deleteRule(rule) }
            })
        }
        return JPanel(BorderLayout()).apply {
            isOpaque = false
            add(pathLabel, BorderLayout.NORTH)
            add(actions, BorderLayout.CENTER)
        }
    }

    // ---------- actions ----------

    private fun openInEditor(rule: RuleScanner.RuleInfo) {
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(rule.file)?.let {
            FileEditorManager.getInstance(project).openFile(it, true)
        }
    }

    private fun deleteRule(rule: RuleScanner.RuleInfo) {
        val answer = Messages.showYesNoDialog(
            project,
            "Delete ${rule.file.absolutePath}?",
            "Delete Rule File",
            Messages.getWarningIcon(),
        )
        if (answer == Messages.YES && rule.file.delete()) {
            expandedPaths.remove(rule.file.absolutePath)
            reload()
        }
    }
}
