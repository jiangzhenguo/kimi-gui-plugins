package com.kimigui.ui.chat

import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.Font
import java.awt.GridLayout
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Prompt-optimizer dialog: the user's draft on top (read-only), the
 * AI-optimized rewrite below (editable). OK ("Use") replaces the composer
 * input with the (possibly edited) result; Cancel ("Discard") closes the
 * dialog without changes.
 */
class PromptOptimizeDialog(
    project: Project,
    private val original: String,
    private val onUse: (String) -> Unit,
) : DialogWrapper(project, true) {

    private val optimizedArea = JBTextArea().apply {
        lineWrap = true
        wrapStyleWord = true
        isEditable = false
        text = "Optimizing…"
    }

    init {
        title = "Optimize Prompt"
        setOKButtonText("Use")
        setCancelButtonText("Discard")
        init()
        isOKActionEnabled = false
    }

    override fun createCenterPanel(): JComponent {
        val originalArea = JBTextArea(original).apply {
            lineWrap = true
            wrapStyleWord = true
            isEditable = false
            foreground = JBColor.GRAY
        }
        return JPanel(GridLayout(2, 1, 0, 8)).apply {
            border = JBUI.Borders.empty(8)
            preferredSize = Dimension(560, 420)
            add(section("Original prompt", originalArea))
            add(section("Optimized prompt (editable)", optimizedArea))
        }
    }

    private fun section(label: String, area: JBTextArea): JComponent =
        JPanel(BorderLayout()).apply {
            add(JBLabel(label).apply {
                font = font.deriveFont(Font.BOLD)
                border = JBUI.Borders.emptyBottom(4)
            }, BorderLayout.NORTH)
            add(JBScrollPane(area), BorderLayout.CENTER)
        }

    /**
     * Delivers the optimization result (called on the EDT). On failure the
     * original draft is placed in the editable area so the user can still
     * polish it manually.
     */
    fun showResult(text: String?) {
        optimizedArea.text = text?.takeIf { it.isNotBlank() } ?: original
        optimizedArea.isEditable = true
        optimizedArea.caretPosition = 0
        isOKActionEnabled = true
    }

    override fun doOKAction() {
        val text = optimizedArea.text.trim()
        if (text.isNotEmpty()) onUse(text)
        super.doOKAction()
    }
}
