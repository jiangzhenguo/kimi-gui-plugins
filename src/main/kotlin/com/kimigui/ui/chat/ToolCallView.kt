package com.kimigui.ui.chat

import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.ToolCallContent
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.icons.AllIcons
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.Box
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JTextArea

/**
 * One row per tool call, keyed by toolCallId: status icon + kind + title at a
 * readable font size, an expandable detail area, and inline diff buttons.
 */
class ToolCallView(private val project: Project) {

    private val statusLabel = JBLabel()
    private val titleLabel = JBLabel()
    private val arrow = JBLabel(AllIcons.General.ChevronRight)
    private val detailArea = JTextArea().apply {
        isEditable = false
        lineWrap = true
        wrapStyleWord = true
        font = Font(Font.MONOSPACED, Font.PLAIN, UIUtil.getLabelFont().size)
        foreground = UIUtil.getContextHelpForeground()
        border = JBUI.Borders.empty(4, 6)
    }
    private val detailScroll = JBScrollPane(detailArea).apply {
        preferredSize = Dimension(0, 120)
        border = JBUI.Borders.customLine(JBColor.border(), 1)
        isVisible = false
    }
    private val diffsPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply { isOpaque = false }
    private val seenDiffs = mutableSetOf<String>()
    private var hasDetail = false
    private var detailExpanded = false

    /**
     * kimi's first `tool_call` carries the bare tool name ("Read", "Write",
     * "Bash") as the title; later updates replace it with a descriptive title.
     * Keep the first one so the header can show both.
     */
    private var toolName: String? = null

    /** Target file from the tool call's rawInput, if this is a file tool. */
    private var filePath: String? = null
    private val nameLabel = JBLabel()
    private val lineLabel = JBLabel().apply {
        foreground = UIUtil.getContextHelpForeground()
    }

    val component: JComponent

    init {
        titleLabel.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val path = filePath ?: return
                e.consume()
                // kimi may report paths relative to the project directory
                val absolute = if (File(path).isAbsolute) path else "${project.basePath}/$path"
                com.intellij.openapi.vfs.LocalFileSystem.getInstance().findFileByPath(absolute)?.let {
                    com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).openFile(it, true)
                }
            }
        })

        val header = JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            isOpaque = false
            border = JBUI.Borders.emptyLeft(4)
            add(arrow)
            add(statusLabel)
            add(nameLabel)
            add(titleLabel)
            add(lineLabel)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (hasDetail) toggleDetail()
                }
            })
        }

        component = object : JPanel(BorderLayout()) {
            override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
        }.apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 8)
            add(header, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                border = JBUI.Borders.emptyLeft(24)
                add(detailScroll, BorderLayout.NORTH)
                add(diffsPanel, BorderLayout.SOUTH)
            }, BorderLayout.CENTER)
        }
    }

    private fun toggleDetail() {
        detailExpanded = !detailExpanded
        detailScroll.isVisible = detailExpanded
        arrow.icon = if (detailExpanded) AllIcons.General.ChevronDown else AllIcons.General.ChevronRight
        component.revalidate()
        component.repaint()
    }

    fun update(
        title: String?,
        kind: String?,
        status: String?,
        content: List<ToolCallContent>?,
        path: String?,
        lineRange: String?,
    ) {
        statusLabel.icon = when (status) {
            "COMPLETED" -> AllIcons.RunConfigurations.TestState.Green2
            "FAILED" -> AllIcons.RunConfigurations.TestState.Red2
            "IN_PROGRESS" -> AllIcons.RunConfigurations.TestState.Run
            else -> AllIcons.Nodes.Toolbox
        }
        if (toolName == null && !title.isNullOrBlank()) toolName = title
        if (path != null) filePath = path

        val fp = filePath
        if (fp != null) {
            // file tool: tool name in plain color, file name as a blue link
            nameLabel.text = buildString {
                if (!kind.isNullOrBlank()) append('[').append(kind.lowercase()).append("] ")
                toolName?.let { append(it).append(" · ") }
            }
            titleLabel.text = fp.substringAfterLast('/')
            titleLabel.foreground = JBColor(0x2470B3, 0x589DF6)
            titleLabel.toolTipText = fp
            titleLabel.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            lineLabel.text = lineRange ?: ""
        } else {
            nameLabel.text = ""
            titleLabel.foreground = UIUtil.getLabelForeground()
            titleLabel.toolTipText = null
            titleLabel.cursor = Cursor.getDefaultCursor()
            titleLabel.text = buildString {
                if (!kind.isNullOrBlank()) append('[').append(kind.lowercase()).append("] ")
                val name = toolName
                when {
                    name != null && !title.isNullOrBlank() && title != name -> append(name).append(" · ").append(title)
                    !title.isNullOrBlank() -> append(title)
                    name != null -> append(name)
                    else -> append("tool call")
                }
            }
        }

        content?.forEach { item ->
            when (item) {
                is ToolCallContent.Content -> {
                    val text = (item.content as? ContentBlock.Text)?.text
                    if (!text.isNullOrBlank()) {
                        hasDetail = true
                        detailArea.text = text
                        detailArea.caretPosition = 0
                    }
                }

                is ToolCallContent.Diff -> if (seenDiffs.add(item.path)) {
                    diffsPanel.add(JButton("Diff: ${item.path.substringAfterLast('/')}", AllIcons.Actions.Diff).apply {
                        toolTipText = item.path
                        addActionListener { showDiff(item) }
                    })
                    diffsPanel.add(Box.createHorizontalStrut(4))
                    diffsPanel.revalidate()
                }

                else -> Unit
            }
        }
    }

    private fun showDiff(diff: ToolCallContent.Diff) {
        val factory = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(
            "Kimi: ${diff.path}",
            factory.create(diff.oldText ?: ""),
            factory.create(diff.newText),
            "Before",
            "After",
        )
        DiffManager.getInstance().showDiff(project, request)
    }
}
