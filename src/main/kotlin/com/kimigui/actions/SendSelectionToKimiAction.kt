package com.kimigui.actions

import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.wm.ToolWindowManager
import com.kimigui.ui.KimiToolWindowFactory

/**
 * Puts the current editor selection into the Kimi chat input as quoted context,
 * so the user can add a question and send it.
 */
class SendSelectionToKimiAction : AnAction() {

    override fun update(e: AnActionEvent) {
        val editor = e.getData(CommonDataKeys.EDITOR)
        e.presentation.isEnabledAndVisible =
            e.project != null && editor?.selectionModel?.hasSelection() == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val editor = e.getData(CommonDataKeys.EDITOR) ?: return
        val file = e.getData(CommonDataKeys.VIRTUAL_FILE)
        val selection = editor.selectionModel.selectedText ?: return

        val path = file?.path ?: "unknown file"
        val startLine = editor.document.getLineNumber(editor.selectionModel.selectionStart) + 1
        val endLine = editor.document.getLineNumber(editor.selectionModel.selectionEnd) + 1
        val lang = file?.extension ?: ""

        val contextText = buildString {
            append(path).append(" (lines ").append(startLine).append('-').append(endLine).append("):\n")
            append("```").append(lang).append('\n')
            append(selection).append('\n')
            append("```\n")
        }

        val toolWindow = ToolWindowManager.getInstance(project)
            .getToolWindow(KimiToolWindowFactory.TOOL_WINDOW_ID) ?: return
        toolWindow.activate {
            val panel = toolWindow.contentManager.contents
                .firstNotNullOfOrNull { it.getUserData(KimiToolWindowFactory.CHAT_PANEL_KEY) }
            panel?.fillInput(contextText)
        }
    }
}
