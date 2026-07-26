package com.kimigui.ui

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.client.ClientSession
import com.intellij.icons.AllIcons
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBLabel
import com.intellij.util.ui.JBUI
import com.kimigui.acp.KimiAcpService
import kotlinx.coroutines.launch
import java.awt.FlowLayout
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel

/**
 * Top bar of the chat tab: session picker (list/switch), reload, and the
 * "New Session" button. Mode / model / thinking dropdowns live in the
 * composer at the bottom (see [com.kimigui.ui.chat.ComposerPanel]).
 */
@OptIn(UnstableApi::class)
class SessionToolbar(
    private val project: Project,
    private val acp: KimiAcpService,
    private val onBeforeSessionLoad: () -> Unit,
    private val onSessionBound: (ClientSession) -> Unit,
    private val onNewSession: () -> Unit,
) {

    private data class SessionEntry(val id: String, val label: String) {
        override fun toString(): String = label
    }

    private val sessionCombo = ComboBox<SessionEntry>().apply {
        renderer = SimpleListCellRenderer.create("") { it?.label }
        isEditable = false
    }
    private var updatingCombo = false

    val component: JComponent = JPanel(FlowLayout(FlowLayout.LEFT, 4, 2)).apply {
        add(JBLabel("Session:"))
        add(sessionCombo)
        add(JButton(AllIcons.Actions.Refresh).apply {
            toolTipText = "Reload session list"
            addActionListener { reloadSessions() }
        })
        add(JButton("New Session", AllIcons.General.Add).apply {
            addActionListener { onNewSession() }
        })
        border = JBUI.Borders.empty(2, 4)
    }

    init {
        sessionCombo.addActionListener {
            if (!updatingCombo) {
                (sessionCombo.selectedItem as? SessionEntry)?.let { switchTo(it.id) }
            }
        }
        reloadSessions()
    }

    // ---------- session list ----------

    fun reloadSessions() {
        acp.scope.launch {
            val sessions = runCatching { acp.listSessions() }.getOrElse { emptyList() }
            ApplicationManager.getApplication().invokeLater {
                updatingCombo = true
                try {
                    val currentId = acp.currentSession?.sessionId?.value
                    sessionCombo.removeAllItems()
                    sessions
                        .sortedByDescending { it.updatedAt ?: "" }
                        .forEach { info ->
                            sessionCombo.addItem(
                                SessionEntry(
                                    info.sessionId.value,
                                    info.title?.take(40) ?: info.sessionId.value.take(16),
                                )
                            )
                        }
                    if (currentId != null) selectSession(currentId)
                } finally {
                    updatingCombo = false
                }
            }
        }
    }

    fun selectSession(sessionId: String) {
        updatingCombo = true
        try {
            for (i in 0 until sessionCombo.itemCount) {
                if (sessionCombo.getItemAt(i).id == sessionId) {
                    sessionCombo.selectedIndex = i
                    return
                }
            }
        } finally {
            updatingCombo = false
        }
    }

    private fun switchTo(sessionId: String) {
        if (acp.currentSession?.sessionId?.value == sessionId) return
        onBeforeSessionLoad()
        acp.scope.launch {
            runCatching { acp.loadSession(sessionId) }
                .onSuccess { session ->
                    ApplicationManager.getApplication().invokeLater { onSessionBound(session) }
                }
                .onFailure { reloadSessions() }
        }
    }
}
