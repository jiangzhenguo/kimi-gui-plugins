package com.kimigui.ui.chat

import com.intellij.icons.AllIcons
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.kimigui.ui.MarkdownRenderer
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.Timer

/** Visual style of a chat message. */
enum class MessageStyle { USER, ASSISTANT, INFO }

/** Creates a read-only HTML pane for rendered markdown. */
internal fun markdownPane(): JEditorPane = JEditorPane("text/html", "").apply {
    isEditable = false
    isOpaque = false
    putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, true)
    font = UIUtil.getLabelFont()
    border = JBUI.Borders.empty(2)
}

/** Small icon button that copies the supplied text to the clipboard. */
class CopyButton(private val textProvider: () -> String) : JButton(AllIcons.Actions.Copy) {
    private val resetTimer = Timer(1200) { icon = AllIcons.Actions.Copy }.apply { isRepeats = false }

    init {
        toolTipText = "Copy"
        isBorderPainted = false
        isContentAreaFilled = false
        isFocusable = false
        preferredSize = Dimension(20, 20)
        cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        addActionListener {
            CopyPasteManager.getInstance().setContents(StringSelection(textProvider()))
            icon = AllIcons.Actions.Checked
            resetTimer.restart()
        }
    }
}

/** Panel with a rounded, theme-aware background. */
internal open class RoundedPanel(private val bg: JBColor, arc: Int = 10) : JPanel(BorderLayout()) {
    private val arcDiameter = arc * 2

    init {
        isOpaque = false
    }

    override fun paintComponent(g: Graphics) {
        val g2 = g.create() as Graphics2D
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g2.color = bg
        g2.fillRoundRect(0, 0, width, height, arcDiameter, arcDiameter)
        g2.dispose()
        super.paintComponent(g)
    }
}

/** Header row holding the copy button at the top-left of a message. */
internal fun headerRow(textProvider: () -> String): JComponent =
    JPanel(FlowLayout(FlowLayout.LEFT, 0, 0)).apply {
        isOpaque = false
        add(CopyButton(textProvider))
    }

/** A message whose width tracks the viewport and whose height hugs its content. */
internal fun fullWidth(panel: JPanel): JPanel = object : JPanel(BorderLayout()) {
    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
}.apply {
    isOpaque = false
    add(panel, BorderLayout.CENTER)
}

private val userBg = JBColor(0xE7F0FA, 0x2D3A4A)
private val infoBg = JBColor(0xFFF7E0, 0x3A3527)

/** Caps the width of an HTML pane so long text wraps instead of stretching. */
private const val USER_BUBBLE_MAX_WIDTH = 560

private fun capWidth(pane: JEditorPane) {
    // measure against the live viewport when available so the bubble never
    // exceeds the visible width either
    val viewport = SwingUtilities.getAncestorOfClass(javax.swing.JViewport::class.java, pane)
    val maxW = ((viewport?.width ?: (USER_BUBBLE_MAX_WIDTH + 60)) - 60)
        .coerceIn(200, USER_BUBBLE_MAX_WIDTH)
    // reset any previously forced size before re-measuring
    pane.preferredSize = null
    val natural = pane.preferredSize
    if (natural.width > maxW) {
        pane.setSize(maxW, Int.MAX_VALUE)
        val wrappedHeight = pane.preferredSize.height
        // force the preferred size explicitly: JEditorPane otherwise keeps
        // reporting the unwrapped width and the bubble overflows the window
        pane.preferredSize = Dimension(maxW, wrappedHeight)
    }
}

/** Wraps a bubble so it hugs its content width instead of stretching across the viewport. */
private fun hugWidth(bubble: JPanel, align: Int = FlowLayout.LEFT): JComponent =
    JPanel(FlowLayout(align, 0, 0)).apply {
        isOpaque = false
        add(bubble)
    }

/** A static user message bubble with a copy button and optional image attachments. */
fun userMessageView(text: String, images: List<ImageAttachment> = emptyList()): JComponent {
    val pane = markdownPane()
    pane.text = MarkdownRenderer.render(text)
    capWidth(pane)
    val bubble = RoundedPanel(userBg).apply {
        border = JBUI.Borders.empty(2, 10, 6, 10)
        add(headerRow { text }, BorderLayout.NORTH)
        if (text.isNotBlank()) add(pane, BorderLayout.CENTER)
        if (images.isNotEmpty()) {
            add(JPanel(FlowLayout(FlowLayout.LEFT, 6, 4)).apply {
                isOpaque = false
                images.forEach { add(ThumbnailView(it, onDelete = null)) }
            }, BorderLayout.SOUTH)
        }
    }
    return hugWidth(bubble, FlowLayout.RIGHT)
}

/** A static informational message (plans, notices) with a tinted background. */
fun infoMessageView(text: String): JComponent {
    val pane = markdownPane()
    pane.text = MarkdownRenderer.render(text)
    val bubble = RoundedPanel(infoBg).apply {
        border = JBUI.Borders.empty(2, 10, 6, 10)
        add(pane, BorderLayout.CENTER)
    }
    return fullWidth(bubble)
}

/** A chat message whose markdown content grows over time (streaming). */
class StreamingMessageView(private val style: MessageStyle) {
    private val buffer = StringBuilder()
    private val pane = markdownPane()

    val component: JComponent = when (style) {
        MessageStyle.USER -> {
            val bubble = RoundedPanel(userBg).apply {
                border = JBUI.Borders.empty(2, 10, 6, 10)
                add(headerRow { buffer.toString() }, BorderLayout.NORTH)
                add(pane, BorderLayout.CENTER)
            }
            hugWidth(bubble, FlowLayout.RIGHT)
        }

        MessageStyle.ASSISTANT -> fullWidth(JPanel(BorderLayout()).apply {
            isOpaque = false
            add(headerRow { buffer.toString() }, BorderLayout.NORTH)
            add(pane, BorderLayout.CENTER)
        })

        MessageStyle.INFO -> {
            val bubble = RoundedPanel(infoBg).apply {
                border = JBUI.Borders.empty(2, 10, 6, 10)
                add(pane, BorderLayout.CENTER)
            }
            fullWidth(bubble)
        }
    }

    fun append(text: String) {
        buffer.append(text)
        pane.text = MarkdownRenderer.render(buffer.toString())
        if (style == MessageStyle.USER) capWidth(pane)
        pane.caretPosition = 0
    }
}

/** A panel with a clickable title row that shows/hides its content. */
class CollapsibleSection(
    title: String,
    private val content: JComponent,
    expanded: Boolean = false,
) : JPanel(BorderLayout()) {

    private val arrow = JBLabel()
    var isExpanded: Boolean = expanded
        private set

    init {
        isOpaque = false
        val titleLabel = JBLabel(title).apply {
            foreground = UIUtil.getContextHelpForeground()
        }
        val header = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
            isOpaque = false
            add(arrow)
            add(titleLabel)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = toggle()
            })
        }
        add(header, BorderLayout.NORTH)
        add(content, BorderLayout.CENTER)
        content.isVisible = expanded
        updateArrow()
    }

    fun toggle() = setExpanded(!isExpanded)

    fun setExpanded(value: Boolean) {
        isExpanded = value
        content.isVisible = value
        updateArrow()
        revalidate()
        repaint()
    }

    private fun updateArrow() {
        arrow.icon = if (isExpanded) AllIcons.General.ChevronDown else AllIcons.General.ChevronRight
    }

    override fun getMaximumSize(): Dimension = Dimension(Int.MAX_VALUE, preferredSize.height)
}

/**
 * Agent thinking content, collapsed by default; only the final answer
 * (assistant message) is shown expanded.
 */
class ThoughtView {
    private val buffer = StringBuilder()
    private val pane = markdownPane().apply {
        font = font.deriveFont(Font.ITALIC)
        foreground = UIUtil.getContextHelpForeground()
    }
    private val section = CollapsibleSection(
        title = "Thinking…",
        content = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.emptyLeft(18)
            add(pane, BorderLayout.CENTER)
        },
        expanded = false,
    )

    val component: JComponent = section

    fun append(text: String) {
        buffer.append(text)
        pane.text = MarkdownRenderer.render(buffer.toString())
        pane.caretPosition = 0
    }
}
