package com.kimigui.ui

import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.ui.content.ContentFactory
import com.kimigui.acp.KimiAcpService

class KimiToolWindowFactory : ToolWindowFactory {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val contentFactory = ContentFactory.getInstance()

        val chatPanel = ChatPanel(project, KimiAcpService.getInstance(project))
        val chatContent = contentFactory.createContent(chatPanel.component, "Chat", false)
        chatContent.putUserData(CHAT_PANEL_KEY, chatPanel)
        Disposer.register(chatContent, chatPanel)
        toolWindow.contentManager.addContent(chatContent)

        toolWindow.contentManager.addContent(
            contentFactory.createContent(SkillsPanel(project).component, "Skills", false)
        )
        toolWindow.contentManager.addContent(
            contentFactory.createContent(McpPanel(project).component, "MCP", false)
        )
        toolWindow.contentManager.addContent(
            contentFactory.createContent(RulePanel(project).component, "Rules", false)
        )
        toolWindow.contentManager.addContent(
            contentFactory.createContent(HooksPanel(project).component, "Hooks", false)
        )
    }

    companion object {
        const val TOOL_WINDOW_ID = "kc-gui"
        val CHAT_PANEL_KEY: Key<ChatPanel> = Key.create("kimi.chat.panel")
    }
}
