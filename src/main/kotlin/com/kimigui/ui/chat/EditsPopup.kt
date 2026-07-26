package com.kimigui.ui.chat

import com.intellij.icons.AllIcons
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.JBColor
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Point
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/** One AI-modified file tracked for review/revert. [oldText] is null for added files. */
data class FileEdit(
    val path: String,
    val oldText: String?,
    val newText: String,
    val added: Int,
    val removed: Int,
)

/** A row in a generic status list popup (icon + text + gray detail). */
data class StatusRow(val icon: javax.swing.Icon, val text: String, val detail: String? = null)

/** Generic scrollable list popup shown above a status-bar segment. */
object ListPopup {

    /**
     * Shows the popup above [anchor]. When [alignTo] is given, the popup is as
     * wide as that component and left-aligned with it (full panel width).
     */
    fun show(anchor: JComponent, rows: List<StatusRow>, emptyText: String, alignTo: JComponent? = null) {
        val listPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(6, 10)
        }
        if (rows.isEmpty()) {
            listPanel.add(JBLabel(emptyText).apply {
                foreground = com.intellij.util.ui.UIUtil.getContextHelpForeground()
            })
        }
        rows.forEach { row ->
            listPanel.add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
                alignmentX = JComponent.LEFT_ALIGNMENT
                maximumSize = Dimension(Int.MAX_VALUE, 28)
                add(JBLabel(row.icon))
                add(JBLabel(row.text))
                row.detail?.let {
                    add(JBLabel("— $it").apply {
                        foreground = com.intellij.util.ui.UIUtil.getContextHelpForeground()
                    })
                }
            })
        }

        val width = alignTo?.width?.takeIf { it > 0 } ?: 420
        val content = JBScrollPane(listPanel).apply {
            preferredSize = Dimension(width, (rows.size * 28 + 20).coerceIn(48, 320))
            horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
            border = JBUI.Borders.customLine(JBColor.border(), 1)
        }
        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, null)
            .setRequestFocus(false)
            .setCancelOnClickOutside(true)
            .createPopup()
        val size = content.preferredSize
        val x = alignTo?.let { -SwingUtilities.convertPoint(anchor, Point(0, 0), it).x }
            ?: (anchor.width - size.width)
        popup.show(RelativePoint(anchor, Point(x, -size.height - 8)))
    }
}

/**
 * Popup shown when the Edits segment of the status bar is clicked: lists all
 * AI-modified files (A = added, M = modified, +/- line counts), with per-file
 * open / diff / revert actions and Discard All / Keep All buttons on top.
 */
object EditsPopup {

    fun show(
        anchor: JComponent,
        edits: List<FileEdit>,
        onOpen: (FileEdit) -> Unit,
        onDiff: (FileEdit) -> Unit,
        onRevert: (FileEdit) -> Unit,
        onDiscardAll: () -> Unit,
        onKeepAll: () -> Unit,
        alignTo: JComponent? = null,
    ) {
        val popupHolder = arrayOfNulls<com.intellij.openapi.ui.popup.JBPopup>(1)
        fun close() = popupHolder[0]?.cancel()

        val listPanel = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(4, 8)
        }
        edits.forEach { edit ->
            listPanel.add(fileRow(edit, onOpen, onDiff, { e -> onRevert(e); close() }))
        }

        val header = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 4)).apply {
            border = JBUI.Borders.empty(2, 8)
            add(JButton("Discard All", AllIcons.General.Delete).apply {
                toolTipText = "Revert all listed changes on disk"
                addActionListener { onDiscardAll(); close() }
            })
            add(JButton("Keep All", AllIcons.Actions.Checked).apply {
                toolTipText = "Keep the changes and clear this list"
                addActionListener { onKeepAll(); close() }
            })
        }

        val width = alignTo?.width?.takeIf { it > 0 } ?: 440
        val content = JPanel(BorderLayout()).apply {
            border = JBUI.Borders.customLine(JBColor.border(), 1)
            add(header, BorderLayout.NORTH)
            add(JBScrollPane(listPanel).apply {
                preferredSize = Dimension(width, (edits.size * 28 + 16).coerceIn(60, 320))
                horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
                border = JBUI.Borders.empty()
            }, BorderLayout.CENTER)
        }

        val popup = JBPopupFactory.getInstance()
            .createComponentPopupBuilder(content, null)
            .setRequestFocus(false)
            .setCancelOnClickOutside(true)
            .createPopup()
        popupHolder[0] = popup
        val size = content.preferredSize
        val x = alignTo?.let { -SwingUtilities.convertPoint(anchor, Point(0, 0), it).x }
            ?: (anchor.width - size.width)
        popup.show(RelativePoint(anchor, Point(x, -size.height - 8)))
    }

    private fun fileRow(
        edit: FileEdit,
        onOpen: (FileEdit) -> Unit,
        onDiff: (FileEdit) -> Unit,
        onRevert: (FileEdit) -> Unit,
    ): JComponent {
        val isAdded = edit.oldText == null
        val letter = JBLabel(if (isAdded) "A" else "M").apply {
            foreground = if (isAdded) JBColor(0x59A869, 0x59A869) else JBColor(0x3574F0, 0x548AF7)
            border = JBUI.Borders.emptyRight(4)
        }
        val fileIcon = FileTypeManager.getInstance().getFileTypeByFileName(edit.path).icon
            ?: AllIcons.FileTypes.Any_type
        val name = JBLabel(edit.path.substringAfterLast('/'), fileIcon, JBLabel.LEFT).apply {
            toolTipText = edit.path
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = onOpen(edit)
            })
        }
        val counts = JBLabel(
            "<html><font color='#59A869'>+${edit.added}</font> <font color='#DB5C5C'>-${edit.removed}</font></html>"
        )
        val diff = iconButton(AllIcons.Actions.Diff, "Show diff") { onDiff(edit) }
        val revert = iconButton(AllIcons.Actions.Rollback, "Revert this file") { onRevert(edit) }

        return JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)).apply {
            alignmentX = JComponent.LEFT_ALIGNMENT
            maximumSize = Dimension(Int.MAX_VALUE, 28)
            add(letter)
            add(name)
            add(Box.createHorizontalStrut(8))
            add(counts)
            add(diff)
            add(revert)
        }
    }

    private fun iconButton(icon: javax.swing.Icon, tooltip: String, onClick: () -> Unit): JComponent =
        JBLabel(icon).apply {
            toolTipText = tooltip
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = onClick()
            })
        }
}
