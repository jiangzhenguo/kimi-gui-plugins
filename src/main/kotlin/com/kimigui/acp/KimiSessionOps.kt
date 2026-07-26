package com.kimigui.acp

import com.agentclientprotocol.common.ClientSessionOperations
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.ReadTextFileResponse
import com.agentclientprotocol.model.RequestPermissionOutcome
import com.agentclientprotocol.model.RequestPermissionResponse
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.WriteTextFileResponse
import com.intellij.openapi.vfs.LocalFileSystem
import kotlinx.serialization.json.JsonElement
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Client-side session operations served back to the kimi agent:
 * file I/O through the IDE, session-update fan-out, and tool permission prompts.
 */
class KimiSessionOps(
    private val service: KimiAcpService,
    private val projectDir: Path,
) : ClientSessionOperations {

    override suspend fun notify(notification: SessionUpdate, _meta: JsonElement?) {
        // Outside an active prompt (e.g. history replay during session/load)
        service.dispatchUpdateFromAgent(notification)
    }

    override suspend fun requestPermissions(
        toolCall: SessionUpdate.ToolCallUpdate,
        permissions: List<PermissionOption>,
        _meta: JsonElement?,
    ): RequestPermissionResponse {
        val selected = service.handlePermissionRequest(toolCall, permissions)
        return RequestPermissionResponse(
            if (selected != null) RequestPermissionOutcome.Selected(selected)
            else RequestPermissionOutcome.Cancelled,
        )
    }

    override suspend fun fsReadTextFile(
        path: String,
        line: UInt?,
        limit: UInt?,
        _meta: JsonElement?,
    ): ReadTextFileResponse {
        val p = resolve(path)
        val content = if (line == null && limit == null) {
            p.readText()
        } else {
            val lines = p.readText().lines()
            val start = ((line?.toInt() ?: 1) - 1).coerceIn(0, lines.size)
            val end = if (limit != null) (start + limit.toInt()).coerceAtMost(lines.size) else lines.size
            lines.subList(start, end).joinToString("\n")
        }
        return ReadTextFileResponse(content)
    }

    override suspend fun fsWriteTextFile(
        path: String,
        content: String,
        _meta: JsonElement?,
    ): WriteTextFileResponse {
        val p = resolve(path)
        p.parent?.createDirectories()
        p.writeText(content)
        // keep the IDE VFS in sync so editors see the change
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(p)?.refresh(false, false)
        return WriteTextFileResponse()
    }

    private fun resolve(path: String): Path {
        val p = Path.of(path)
        return if (p.isAbsolute) p else projectDir.resolve(p).normalize()
    }
}
