package com.kimigui.ui

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.table.JBTable
import com.intellij.util.ui.JBUI
import com.kimigui.skill.SkillScanner
import java.awt.BorderLayout
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.table.AbstractTableModel

/** Skills tab: list, enable/disable, create, open in editor. */
class SkillsPanel(private val project: Project) {

    private var skills: List<SkillScanner.SkillInfo> = emptyList()

    private val model = object : AbstractTableModel() {
        private val columns = arrayOf("Enabled", "Name", "Description", "Scope", "Location")

        override fun getRowCount(): Int = skills.size
        override fun getColumnCount(): Int = columns.size
        override fun getColumnName(column: Int): String = columns[column]
        override fun getColumnClass(column: Int): Class<*> =
            if (column == 0) java.lang.Boolean::class.java else String::class.java

        override fun isCellEditable(rowIndex: Int, columnIndex: Int): Boolean = columnIndex == 0

        override fun getValueAt(rowIndex: Int, columnIndex: Int): Any {
            val s = skills[rowIndex]
            return when (columnIndex) {
                0 -> s.enabled
                1 -> s.name
                2 -> s.description
                3 -> s.scope
                else -> s.file.absolutePath
            }
        }

        override fun setValueAt(aValue: Any?, rowIndex: Int, columnIndex: Int) {
            if (columnIndex != 0) return
            val s = skills[rowIndex]
            val newFile = SkillScanner.toggle(s)
            skills = skills.toMutableList().also {
                it[rowIndex] = s.copy(file = newFile, enabled = !s.enabled)
            }
            fireTableRowsUpdated(rowIndex, rowIndex)
        }
    }

    private val table = JBTable(model).apply {
        setShowGrid(false)
        columnModel.getColumn(0).maxWidth = 60
        columnModel.getColumn(3).maxWidth = 70
    }

    val component: JComponent = JPanel(BorderLayout()).apply {
        border = JBUI.Borders.empty(4)
        add(JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
            add(JButton("Refresh", AllIcons.Actions.Refresh).apply { addActionListener { reload() } })
            add(JButton("New Skill", AllIcons.General.Add).apply { addActionListener { createSkill() } })
            add(JButton("Open", AllIcons.Actions.Edit).apply { addActionListener { openSelected() } })
        }, BorderLayout.NORTH)
        add(JBScrollPane(table), BorderLayout.CENTER)
    }

    init {
        reload()
    }

    private fun reload() {
        skills = SkillScanner.scan(project)
        model.fireTableDataChanged()
    }

    private fun createSkill() {
        val name = Messages.showInputDialog(
            project,
            "Skill name (directory under ~/.kimi-code/skills):",
            "New Kimi Skill",
            Messages.getQuestionIcon(),
        )?.trim()?.takeIf { it.matches(Regex("[A-Za-z0-9._-]+")) } ?: return
        val file = SkillScanner.createUserSkill(name)
        reload()
        openInEditor(file)
    }

    private fun openSelected() {
        val row = table.selectedRow
        if (row < 0) return
        openInEditor(skills[row].file)
    }

    private fun openInEditor(file: java.io.File) {
        LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)?.let {
            FileEditorManager.getInstance(project).openFile(it, true)
        }
    }
}
