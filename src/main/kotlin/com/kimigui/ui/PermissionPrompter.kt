package com.kimigui.ui

import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.SessionUpdate
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Shows a modal approval dialog for an ACP `session/request_permission` call. */
object PermissionPrompter {

    suspend fun request(
        project: Project,
        toolCall: SessionUpdate.ToolCallUpdate,
        options: List<PermissionOption>,
    ): PermissionOptionId? = suspendCancellableCoroutine { cont ->
        ApplicationManager.getApplication().invokeLater({
            val title = toolCall.title ?: "Tool call"
            val detail = toolCall.rawInput?.toString()?.take(500)
            val message = buildString {
                append("Kimi wants to run:\n\n").append(title)
                if (!detail.isNullOrBlank()) append("\n\n").append(detail)
            }
            val labels = options.map { it.name }.toTypedArray()
            val defaultIdx = options.indexOfFirst {
                it.kind == com.agentclientprotocol.model.PermissionOptionKind.ALLOW_ONCE
            }.coerceAtLeast(0)
            val idx = Messages.showDialog(
                project,
                message,
                "Kimi Permission Request",
                labels,
                defaultIdx,
                Messages.getQuestionIcon(),
            )
            cont.resume(if (idx >= 0) options[idx].optionId else null)
        }, ModalityState.any())
    }
}
