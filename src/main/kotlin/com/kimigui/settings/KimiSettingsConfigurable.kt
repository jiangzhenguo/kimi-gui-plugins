package com.kimigui.settings

import com.intellij.openapi.options.Configurable
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.FormBuilder
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

class KimiSettingsConfigurable : Configurable {

    private val pathField = JBTextField()
    private var panel: JPanel? = null

    override fun getDisplayName(): String = "Kimi Code"

    override fun createComponent(): JComponent {
        val detected = KimiSettings.getInstance().resolveKimiPath()
        pathField.emptyText.text = "Auto-detected: $detected"

        val form = FormBuilder.createFormBuilder()
            .addLabeledComponent("kimi executable path:", pathField)
            .addTooltip("Leave empty to auto-detect (~/.kimi-code/bin/kimi or PATH)")
            .panel
        val wrapper = JPanel(BorderLayout())
        wrapper.border = JBUI.Borders.empty(8)
        wrapper.add(form, BorderLayout.NORTH)
        panel = wrapper
        reset()
        return wrapper
    }

    override fun isModified(): Boolean =
        pathField.text.trim() != KimiSettings.getInstance().state.kimiPath

    override fun apply() {
        KimiSettings.getInstance().state.kimiPath = pathField.text.trim()
    }

    override fun reset() {
        pathField.text = KimiSettings.getInstance().state.kimiPath
    }

    override fun disposeUIResources() {
        panel = null
    }
}
