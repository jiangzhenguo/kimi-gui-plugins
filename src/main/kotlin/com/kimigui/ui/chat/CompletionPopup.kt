package com.kimigui.ui.chat

import com.agentclientprotocol.model.AvailableCommand
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import java.awt.Component
import java.awt.Dimension
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.AbstractAction
import javax.swing.DefaultListCellRenderer
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPopupMenu
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * Input completion popup for the chat composer:
 * typing `/` offers the agent's available slash commands, typing `@` offers
 * project files. Enter applies the selection; Esc dismisses.
 */
class CompletionPopup(
    private val project: Project,
    private val input: JBTextArea,
    private val onSend: () -> Unit,
) {

    private data class Entry(val label: String, val detail: String, val insert: String)

    private val listModel = DefaultListModel<Entry>()
    private val list = JList(listModel)
    // Focus must stay in the input so the user can keep typing to filter and
    // use Up/Down/Enter; a focusable popup would steal all key events.
    private val popup = JPopupMenu().apply { isFocusable = false }

    /** Document offset of the active trigger char, or -1 when the popup is off. */
    private var triggerOffset = -1
    private var triggerChar = ' '
    private var commands: List<AvailableCommand> = emptyList()

    @Volatile
    private var fileCache: List<String> = emptyList()
    @Volatile
    private var fileCacheLoadedAt = 0L

    init {
        list.cellRenderer = object : DefaultListCellRenderer() {
            override fun getListCellRendererComponent(
                list: JList<*>?, value: Any?, index: Int, isSelected: Boolean, cellHasFocus: Boolean,
            ): Component {
                val c = super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus) as JLabel
                val e = value as Entry
                c.text = if (e.detail.isBlank()) e.label else "${e.label}  —  ${e.detail.take(60)}"
                return c
            }
        }
        list.isFocusable = false
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = applySelected()
        })
        // Hover selects an entry (focus stays in the input).
        list.addMouseMotionListener(object : MouseAdapter() {
            override fun mouseMoved(e: MouseEvent) {
                val idx = list.locationToIndex(e.point)
                if (idx >= 0 && idx != list.selectedIndex) list.selectedIndex = idx
            }
        })
        popup.add(JBScrollPane(list).apply {
            preferredSize = Dimension(380, 200)
        })

        installKeys()
        input.document.addDocumentListener(object : DocumentListener {
            override fun insertUpdate(e: DocumentEvent) = scheduleRefresh()
            override fun removeUpdate(e: DocumentEvent) = scheduleRefresh()
            override fun changedUpdate(e: DocumentEvent) = Unit
        })
    }

    fun setCommands(cmds: List<AvailableCommand>) {
        commands = cmds
    }

    // ---------- keys ----------

    private fun installKeys() {
        val im = input.getInputMap(JComponent.WHEN_FOCUSED)
        val am = input.actionMap
        val defaultUp = am.get("caret-up")
        val defaultDown = am.get("caret-down")

        im.put(KeyStroke.getKeyStroke("ENTER"), "kimi-enter")
        im.put(KeyStroke.getKeyStroke("shift ENTER"), "insert-break")
        im.put(KeyStroke.getKeyStroke("UP"), "kimi-up")
        im.put(KeyStroke.getKeyStroke("DOWN"), "kimi-down")
        im.put(KeyStroke.getKeyStroke("ESCAPE"), "kimi-escape")

        am.put("kimi-enter", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                if (popup.isVisible) applySelected() else onSend()
            }
        })
        am.put("kimi-up", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                if (popup.isVisible) moveSelection(-1)
                else defaultUp?.actionPerformed(e)
            }
        })
        am.put("kimi-down", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) {
                if (popup.isVisible) moveSelection(1)
                else defaultDown?.actionPerformed(e)
            }
        })
        am.put("kimi-escape", object : AbstractAction() {
            override fun actionPerformed(e: java.awt.event.ActionEvent?) = hide()
        })
    }

    private fun moveSelection(delta: Int) {
        if (listModel.isEmpty) return
        val next = (list.selectedIndex + delta).coerceIn(0, listModel.size - 1)
        list.selectedIndex = next
        list.ensureIndexIsVisible(next)
    }

    // ---------- trigger detection ----------

    private fun scheduleRefresh() {
        SwingUtilities.invokeLater { refresh() }
    }

    private fun refresh() {
        val text = input.text
        val caret = input.caretPosition.coerceAtMost(text.length)
        val lineStart = text.lastIndexOf('\n', (caret - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val beforeCaret = text.substring(lineStart, caret)

        // '/' trigger: only at the very start of a line, no space typed yet
        if (beforeCaret.startsWith("/") && !beforeCaret.substring(1).contains(' ')) {
            triggerChar = '/'
            triggerOffset = lineStart
            showEntries(slashEntries(beforeCaret.substring(1)))
            return
        }

        // '@' trigger: last '@' in the current line, preceded by whitespace/start
        val at = beforeCaret.lastIndexOf('@')
        if (at >= 0) {
            val token = beforeCaret.substring(at + 1)
            val precededOk = at == 0 || beforeCaret[at - 1].isWhitespace()
            if (precededOk && !token.any { it.isWhitespace() }) {
                triggerChar = '@'
                triggerOffset = lineStart + at
                ensureFileCache()
                showEntries(fileEntries(token))
                return
            }
        }

        hide()
    }

    private fun slashEntries(prefix: String): List<Entry> {
        // Handled locally by ChatPanel; kimi's ACP layer does not implement them.
        val local = LOCAL_COMMANDS.map { Entry("/$it", "local: clear the chat", "/$it ") }
        val agent = if (commands.isNotEmpty()) {
            commands.map { Entry("/${it.name}", it.description, "/${it.name} ") }
        } else {
            FALLBACK_COMMANDS.map { Entry("/$it", "", "/$it ") }
        }
        return (local + agent)
            .filter { it.label.substring(1).startsWith(prefix, ignoreCase = true) }
            .take(20)
    }

    private fun fileEntries(prefix: String): List<Entry> =
        fileCache.asSequence()
            .filter { it.contains(prefix, ignoreCase = true) }
            .sortedBy { it.length }
            .take(50)
            .map { Entry("@$it", "", "@$it ") }
            .toList()

    // ---------- popup ----------

    private fun showEntries(entries: List<Entry>) {
        if (entries.isEmpty()) {
            hide()
            return
        }
        listModel.clear()
        entries.forEach { listModel.addElement(it) }
        list.selectedIndex = 0
        if (!popup.isVisible) {
            popup.show(input, 8, -popup.preferredSize.height)
        }
        input.requestFocusInWindow()
    }

    private fun hide() {
        if (popup.isVisible) popup.isVisible = false
        triggerOffset = -1
    }

    private fun applySelected() {
        val entry = list.selectedValue as? Entry ?: return
        val caret = input.caretPosition
        if (triggerOffset >= 0 && triggerOffset <= caret) {
            input.document.remove(triggerOffset, caret - triggerOffset)
            input.document.insertString(triggerOffset, entry.insert, null)
        }
        hide()
        input.requestFocusInWindow()
    }

    // ---------- project file cache ----------

    private fun ensureFileCache() {
        val now = System.currentTimeMillis()
        if (fileCache.isNotEmpty() && now - fileCacheLoadedAt < 30_000) return
        val basePath = project.basePath ?: return
        ApplicationManager.getApplication().executeOnPooledThread {
            val files = collectFiles(File(basePath))
            fileCache = files
            fileCacheLoadedAt = System.currentTimeMillis()
            if (popup.isVisible && triggerChar == '@') {
                ApplicationManager.getApplication().invokeLater { refresh() }
            }
        }
    }

    private fun collectFiles(base: File): List<String> {
        val excluded = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", ".kotlin", ".intellijPlatform")
        val result = ArrayList<String>(2000)
        base.walkTopDown()
            .onEnter { it == base || it.name !in excluded }
            .filter { it.isFile }
            .take(2000)
            .forEach { result.add(it.relativeTo(base).path) }
        return result
    }

    companion object {
        /** Local commands intercepted by the plugin itself (never sent to the agent). */
        private val LOCAL_COMMANDS = listOf("clear", "new")

        /** Shown until the agent pushes its real command list (verified against kimi 0.28.1). */
        private val FALLBACK_COMMANDS = listOf("compact", "status", "usage", "mcp", "tasks", "help")
    }
}
