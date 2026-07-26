package com.kimigui.ui

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PlanEntry
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.StopReason
import com.agentclientprotocol.model.ToolCallContent
import com.intellij.icons.AllIcons
import com.intellij.diff.DiffContentFactory
import com.intellij.diff.DiffManager
import com.intellij.diff.requests.SimpleDiffRequest
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.JBColor
import com.intellij.ui.JBSplitter
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.util.ui.JBUI
import com.kimigui.acp.KimiAcpService
import com.kimigui.ui.chat.ComposerPanel
import com.kimigui.ui.chat.EditsPopup
import com.kimigui.ui.chat.FileEdit
import com.kimigui.ui.chat.ImageAttachment
import com.kimigui.ui.chat.ListPopup
import com.kimigui.ui.chat.MessageStyle
import com.kimigui.ui.chat.StatusRow
import com.kimigui.ui.chat.StreamingMessageView
import com.kimigui.ui.chat.ThoughtView
import com.kimigui.ui.chat.ToolCallView
import com.kimigui.ui.chat.infoMessageView
import com.kimigui.ui.chat.userMessageView
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.Rectangle
import java.io.File
import javax.swing.Box
import javax.swing.BoxLayout
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.Scrollable
import javax.swing.ScrollPaneConstants
import javax.swing.SwingUtilities

/**
 * Chat tab: message list (user / assistant / thought / tool calls), the
 * composer (input, mode/model/thinking pickers, usage, undo) at the bottom,
 * and the session toolbar at the top.
 *
 * The message list tracks the viewport width so bubbles always match the
 * visible area, and each message's height hugs its own content.
 */
@OptIn(UnstableApi::class)
class ChatPanel(
    private val project: Project,
    private val acp: KimiAcpService,
) : Disposable, KimiAcpService.SessionEventListener {

    val component: JComponent

    private val messageList = object : JPanel(), Scrollable {
        init {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
        }

        override fun getScrollableTracksViewportWidth(): Boolean = true
        override fun getScrollableTracksViewportHeight(): Boolean = false
        override fun getPreferredScrollableViewportSize() = preferredSize
        override fun getScrollableUnitIncrement(visibleRect: Rectangle?, orientation: Int, direction: Int) = 16
        override fun getScrollableBlockIncrement(visibleRect: Rectangle?, orientation: Int, direction: Int) = 64
    }
    private val scrollPane = JBScrollPane(messageList).apply {
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        verticalScrollBar.unitIncrement = 16
    }

    /** Prompts typed while the agent is busy; sent when the current turn ends. */
    private data class PendingPrompt(val text: String, val images: List<ImageAttachment>)
    private val promptQueue = ArrayDeque<PendingPrompt>()

    /**
     * Auto-scroll follows the output only while the user stays at the bottom;
     * scrolling up pauses it until the user scrolls back down or the turn ends.
     */
    private var followOutput = true

    private val composer = ComposerPanel(
        project = project,
        acp = acp,
        onSend = ::send,
        onCancel = { acp.scope.launch { acp.cancel() } },
        onShowEdits = ::showEditsPopup,
        onShowTasks = ::showTasksPopup,
        onShowSubagents = ::showSubagentsPopup,
    )

    private var running = false
    private var assistantView: StreamingMessageView? = null
    private var thoughtView: ThoughtView? = null
    private var userReplayView: StreamingMessageView? = null
    private var lastSentText: String? = null
    private val toolCallViews = LinkedHashMap<String, ToolCallView>()

    // execution status-bar state
    private var runningTask: String? = null
    private var subagentCount = 0
    private val subagentIds = mutableSetOf<String>()
    private var lastModified: String? = null

    /** AI-modified files this turn, keyed by path; oldText is the ORIGINAL content (for revert). */
    private val editedFiles = LinkedHashMap<String, FileEdit>()

    /** Latest known title/kind/status per tool call this turn (for the Subagents popup). */
    private data class ToolCallRecord(val title: String?, val kind: String?, val status: String?)
    private val toolCallRecords = LinkedHashMap<String, ToolCallRecord>()

    /** The agent's current todo list (plan), shown by the Tasks popup. */
    private var planEntries: List<PlanEntry> = emptyList()

    /** True while a session is being loaded; replayed history must not feed the status bar. */
    private var loadingSession = false

    /** Animated "agent is working" row pinned to the bottom of the message list. */
    private class WorkingIndicator : JPanel(FlowLayout(FlowLayout.LEFT, 6, 2)) {
        private val label = JBLabel()
        private var idx = 0
        private var startedAt = 0L
        private val timer = javax.swing.Timer(150) {
            label.text = "${FRAMES[idx]} Kimi is working…  ${elapsed()}"
            idx = (idx + 1) % FRAMES.size
        }

        init {
            isOpaque = false
            alignmentX = JComponent.LEFT_ALIGNMENT
            label.foreground = com.intellij.util.ui.UIUtil.getContextHelpForeground()
            add(label)
        }

        private fun elapsed(): String {
            val seconds = ((System.currentTimeMillis() - startedAt) / 1000).coerceAtLeast(0)
            return if (seconds < 60) "${seconds}s" else "${seconds / 60}m ${seconds % 60}s"
        }

        fun start() {
            startedAt = System.currentTimeMillis()
            timer.start()
        }

        fun stop() = timer.stop()

        companion object {
            private val FRAMES = arrayOf("◐", "◓", "◑", "◒")
        }
    }
    private val workingIndicator = WorkingIndicator()

    private val toolbar: SessionToolbar

    private val log = Logger.getInstance(ChatPanel::class.java)

    init {
        toolbar = SessionToolbar(
            project = project,
            acp = acp,
            onBeforeSessionLoad = {
                clearMessages()
                loadingSession = true
                setRunning(true)
                composer.setExecutionStatus(0, 0, "Loading session…", 0, 0, 0, null)
            },
            onSessionBound = { session ->
                loadingSession = false
                composer.bindSession(session)
                setRunning(false)
                jumpToBottom()
                refreshUsage()
            },
            onNewSession = ::newSession,
        )

        component = JPanel(BorderLayout()).apply {
            add(toolbar.component, BorderLayout.NORTH)
            // transcript and composer are resizable by dragging the divider;
            // JBSplitter gives the IDE-native thin divider instead of Swing's
            // thick default one
            add(JBSplitter(true, 0.75f).apply {
                firstComponent = scrollPane
                secondComponent = composer.component
            }, BorderLayout.CENTER)
        }

        // Track whether the user is pinned to the bottom of the transcript.
        scrollPane.verticalScrollBar.addAdjustmentListener {
            val bar = scrollPane.verticalScrollBar
            followOutput = bar.value + bar.visibleAmount >= bar.maximum - 30
        }

        acp.addListener(this)
        acp.permissionHandler = ::requestPermission

        // Bind a session right away so the mode/model/thinking dropdowns are
        // visible without manually picking one: resume the most recent
        // session, or create a fresh one when none exists yet.
        val existing = acp.currentSession
        if (existing != null) {
            composer.bindSession(existing)
        } else {
            loadingSession = true
            setRunning(true)
            composer.setExecutionStatus(0, 0, "Loading session…", 0, 0, 0, null)
            acp.scope.launch {
                runCatching {
                    val latest = acp.listSessions().maxByOrNull { it.updatedAt ?: "" }
                    if (latest != null) acp.loadSession(latest.sessionId.value) else acp.newSession()
                }.onSuccess { session ->
                    ApplicationManager.getApplication().invokeLater {
                        loadingSession = false
                        composer.bindSession(session)
                        toolbar.reloadSessions()
                        toolbar.selectSession(session.sessionId.value)
                        setRunning(false)
                        jumpToBottom()
                        refreshUsage()
                    }
                }.onFailure {
                    ApplicationManager.getApplication().invokeLater {
                        loadingSession = false
                        setRunning(false)
                    }
                }
            }
        }
    }

    // ---------- actions ----------

    /** Fills the input box with pre-built context (used by editor actions). */
    fun fillInput(text: String) = composer.fillInput(text)

    private fun send(text: String, images: List<ImageAttachment> = emptyList()) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() && images.isEmpty()) return
        // kimi's ACP layer does not implement /new or /clear (verified: it
        // replies "Unknown ACP command"), so handle them locally.
        if (trimmed == "/clear" || trimmed == "/new") {
            if (!running) newSession()
            return
        }
        if (running) {
            // busy: park the prompt; it is sent when the current turn ends
            promptQueue.add(PendingPrompt(trimmed, images))
            composer.setQueuedCount(promptQueue.size)
            return
        }
        sendNow(trimmed, images)
    }

    private fun sendNow(text: String, images: List<ImageAttachment>) {
        lastSentText = text
        addMessage(userMessageView(text, images))
        resetExecutionStatus()
        setRunning(true)
        followOutput = true
        scrollToBottom()
        acp.scope.launch {
            runCatching {
                // Bind before prompting so the mode/model/thinking dropdowns
                // appear even for an implicitly created session.
                val session = acp.ensureSession()
                ApplicationManager.getApplication().invokeLater { composer.bindSession(session) }
                acp.sendPrompt(buildContent(text, images))
            }
        }
    }

    /** Sends the next queued prompt, if any, after a turn finished or was cancelled. */
    private fun sendNextQueued() {
        val next = promptQueue.removeFirstOrNull()
        composer.setQueuedCount(promptQueue.size)
        if (next != null) send(next.text, next.images)
    }

    /** Text plus image blocks plus `resource_link` blocks for `@path` and context chips. */
    private fun buildContent(text: String, images: List<ImageAttachment>): List<ContentBlock> {
        val content = mutableListOf<ContentBlock>()
        if (text.isNotEmpty()) content.add(ContentBlock.Text(text))
        images.forEach { content.add(ContentBlock.Image(data = it.toBase64Png(), mimeType = ImageAttachment.MIME_TYPE)) }

        // persistent context: files go as resource links, directories as a text hint
        val contextDirs = mutableListOf<String>()
        composer.contextPaths().forEach { path ->
            val file = File(path)
            when {
                file.isFile -> content.add(ContentBlock.ResourceLink(name = file.name, uri = file.toURI().toString()))
                file.isDirectory -> contextDirs.add(file.absolutePath)
            }
        }
        if (contextDirs.isNotEmpty()) {
            content.add(ContentBlock.Text("User-added context directories (you may read files from them): ${contextDirs.joinToString()}"))
        }

        val base = project.basePath ?: return content
        Regex("@([^\\s@]+)").findAll(text).forEach { match ->
            val file = File(base, match.groupValues[1])
            if (file.isFile) {
                content.add(ContentBlock.ResourceLink(name = file.name, uri = file.toURI().toString()))
            }
        }
        return content
    }

    private fun newSession() {
        if (running) return
        clearMessages()
        loadingSession = false
        setRunning(true)
        composer.setExecutionStatus(0, 0, "Creating session…", 0, 0, 0, null)
        acp.scope.launch {
            runCatching {
                acp.newSession()
            }.onSuccess { session ->
                ApplicationManager.getApplication().invokeLater {
                    composer.bindSession(session)
                    toolbar.reloadSessions()
                    toolbar.selectSession(session.sessionId.value)
                    setRunning(false)
                }
            }.onFailure {
                ApplicationManager.getApplication().invokeLater { setRunning(false) }
            }
        }
    }

    private fun clearMessages() {
        messageList.removeAll()
        toolCallViews.clear()
        assistantView = null
        thoughtView = null
        userReplayView = null
        lastSentText = null
        promptQueue.clear()
        composer.setQueuedCount(0)
        composer.clearUsage()
        followOutput = true
        resetExecutionStatus()
        refreshList()
    }

    private fun setRunning(value: Boolean) {
        running = value
        composer.setRunning(value)
        if (value) {
            messageList.add(workingIndicator)
            workingIndicator.start()
        } else {
            workingIndicator.stop()
            messageList.remove(workingIndicator)
        }
        refreshList()
    }

    private fun resetExecutionStatus() {
        runningTask = null
        subagentCount = 0
        subagentIds.clear()
        lastModified = null
        editedFiles.clear()
        toolCallRecords.clear()
        planEntries = emptyList()
        composer.setExecutionStatus(0, 0, null, 0, 0, 0, null)
    }

    private suspend fun requestPermission(
        toolCall: SessionUpdate.ToolCallUpdate,
        options: List<PermissionOption>,
    ) = PermissionPrompter.request(project, toolCall, options)

    // ---------- edits review / revert ----------

    private fun statusIcon(status: String?) = when (status) {
        "COMPLETED" -> AllIcons.RunConfigurations.TestState.Green2
        "FAILED" -> AllIcons.RunConfigurations.TestState.Red2
        "IN_PROGRESS" -> AllIcons.RunConfigurations.TestState.Run
        else -> AllIcons.Nodes.Toolbox
    }

    private fun toolCallRow(record: ToolCallRecord) = StatusRow(
        icon = statusIcon(record.status),
        text = buildString {
            if (!record.kind.isNullOrBlank()) append('[').append(record.kind.lowercase()).append("] ")
            append(record.title ?: "tool call")
        },
        detail = record.status?.lowercase(),
    )

    /** Shows the popup listing the agent's current todo list (plan). */
    private fun showTasksPopup() {
        val rows = planEntries.map { entry ->
            StatusRow(
                icon = when (entry.status.name) {
                    "COMPLETED" -> AllIcons.RunConfigurations.TestState.Green2
                    "IN_PROGRESS" -> AllIcons.RunConfigurations.TestState.Run
                    else -> AllIcons.Nodes.EmptyNode
                },
                text = entry.content,
                detail = entry.status.name.lowercase(),
            )
        }
        ListPopup.show(
            anchor = composer.tasksAnchor(),
            rows = rows,
            emptyText = "No todo list yet",
            alignTo = composer.component,
        )
    }

    /** Shows the popup listing this turn's sub-agent calls. */
    private fun showSubagentsPopup() {
        val rows = toolCallRecords.values
            .filter { isSubagentCall(it.title, it.kind) }
            .map(::toolCallRow)
        ListPopup.show(
            anchor = composer.subagentsAnchor(),
            rows = rows,
            emptyText = "No sub-agents in this turn",
            alignTo = composer.component,
        )
    }

    /** Shows the popup listing all AI-modified files with revert actions. */
    private fun showEditsPopup() {
        if (editedFiles.isEmpty()) {
            ListPopup.show(composer.editsAnchor(), emptyList(), "No edits yet", alignTo = composer.component)
            return
        }
        EditsPopup.show(
            anchor = composer.editsAnchor(),
            edits = editedFiles.values.toList(),
            alignTo = composer.component,
            onOpen = { edit ->
                LocalFileSystem.getInstance().findFileByPath(edit.path)?.let {
                    FileEditorManager.getInstance(project).openFile(it, true)
                }
            },
            onDiff = { edit -> showEditDiff(edit) },
            onRevert = { edit ->
                revertEdit(edit)
                editedFiles.remove(edit.path)
                pushEditsStatus()
            },
            onDiscardAll = {
                val answer = Messages.showYesNoDialog(
                    project,
                    "Revert all ${editedFiles.size} modified file(s) to their original content?",
                    "Discard All Changes",
                    "Discard",
                    "Cancel",
                    Messages.getWarningIcon(),
                )
                if (answer == Messages.YES) {
                    editedFiles.values.toList().forEach { revertEdit(it) }
                    editedFiles.clear()
                    pushEditsStatus()
                }
            },
            onKeepAll = {
                editedFiles.clear()
                pushEditsStatus()
            },
        )
    }

    private fun showEditDiff(edit: FileEdit) {
        val factory = DiffContentFactory.getInstance()
        val request = SimpleDiffRequest(
            "Kimi: ${edit.path}",
            factory.create(edit.oldText ?: ""),
            factory.create(edit.newText),
            "Original",
            "Current",
        )
        DiffManager.getInstance().showDiff(project, request)
    }

    /** Restores [edit]'s file to its original content (or deletes an added file). */
    private fun revertEdit(edit: FileEdit) {
        runCatching {
            val file = File(edit.path)
            if (edit.oldText == null) {
                file.delete()
                LocalFileSystem.getInstance().refreshAndFindFileByPath(file.parent)?.refresh(false, false)
            } else {
                file.writeText(edit.oldText)
                LocalFileSystem.getInstance().refreshAndFindFileByPath(edit.path)?.refresh(false, false)
            }
        }.onFailure { log.warn("revert failed for ${edit.path}: ${it.message}") }
    }

    // ---------- KimiAcpService.SessionEventListener (EDT) ----------

    override fun onSessionUpdate(update: SessionUpdate) {
        when (update) {
            is SessionUpdate.AgentMessageChunk -> {
                val text = (update.content as? ContentBlock.Text)?.text ?: return
                val view = assistantView ?: StreamingMessageView(MessageStyle.ASSISTANT).also {
                    assistantView = it
                    addMessage(it.component)
                }
                view.append(text)
                scrollToBottom()
            }

            is SessionUpdate.AgentThoughtChunk -> {
                val text = (update.content as? ContentBlock.Text)?.text ?: return
                val view = thoughtView ?: ThoughtView().also {
                    thoughtView = it
                    addMessage(it.component)
                }
                view.append(text)
                scrollToBottom()
            }

            is SessionUpdate.UserMessageChunk -> {
                // replayed history; our own just-sent message is already shown locally
                val text = (update.content as? ContentBlock.Text)?.text ?: return
                if (text == lastSentText) {
                    lastSentText = null
                    return
                }
                val view = userReplayView ?: StreamingMessageView(MessageStyle.USER).also {
                    userReplayView = it
                    addMessage(it.component)
                }
                view.append(text)
                scrollToBottom()
            }

            is SessionUpdate.ToolCall -> {
                onToolCall(
                    update.toolCallId.value, update.title, update.kind?.name, update.status?.name,
                    update.content, extractPath(update.rawInput), extractLineRange(update.rawInput),
                )
            }

            is SessionUpdate.ToolCallUpdate -> {
                onToolCall(
                    update.toolCallId.value, update.title, update.kind?.name, update.status?.name,
                    update.content, extractPath(update.rawInput), extractLineRange(update.rawInput),
                )
            }

            is SessionUpdate.PlanUpdate -> {
                planEntries = update.entries
                val plan = update.entries.joinToString("\n") { "- [${it.status}] ${it.content}" }
                addMessage(infoMessageView(plan))
                pushEditsStatus()
                scrollToBottom()
            }

            is SessionUpdate.AvailableCommandsUpdate -> {
                composer.setAvailableCommands(update.availableCommands)
            }

            is SessionUpdate.UsageUpdate -> {
                composer.setUsage(update.used, update.size)
            }

            else -> Unit // mode/config updates handled by the composer binding
        }
    }

    /** Extracts the target file path from a tool call's raw input, if any. */
    private fun extractPath(rawInput: JsonElement?): String? {
        val obj = rawInput as? JsonObject ?: return null
        for (key in listOf("path", "file_path", "filePath", "absolute_path", "target_file")) {
            (obj[key] as? JsonPrimitive)?.contentOrNull?.let { return it }
        }
        return null
    }

    /** Builds a "Lines a-b" hint from read-style raw input, if present. */
    private fun extractLineRange(rawInput: JsonElement?): String? {
        val obj = rawInput as? JsonObject ?: return null
        val line = (obj["line"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: return null
        val limit = (obj["limit"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        return if (limit != null) "Lines $line-${line + limit - 1}" else "Line $line"
    }

    private fun onToolCall(
        id: String,
        title: String?,
        kind: String?,
        status: String?,
        content: List<ToolCallContent>?,
        path: String?,
        lineRange: String?,
    ) {
        val view = toolCallViews.getOrPut(id) {
            ToolCallView(project).also { addMessage(it.component) }
        }
        view.update(title = title, kind = kind, status = status, content = content, path = path, lineRange = lineRange)
        assistantView = null
        thoughtView = null
        userReplayView = null

        // feed the composer's status bar (skip replayed history on session load)
        if (!loadingSession) {
            toolCallRecords[id] = ToolCallRecord(title, kind, status)
            if (status == "IN_PROGRESS") runningTask = title ?: runningTask
            if ((status == "COMPLETED" || status == "FAILED") && runningTask == title) runningTask = null
            if (isSubagentCall(title, kind) && subagentIds.add(id)) subagentCount++
            content?.filterIsInstance<ToolCallContent.Diff>()?.forEach { diff ->
                lastModified = diff.path
                val (added, removed) = lineDiff(diff.oldText, diff.newText)
                val existing = editedFiles[diff.path]
                editedFiles[diff.path] = FileEdit(
                    path = diff.path,
                    // keep the earliest oldText so revert restores the original file
                    oldText = existing?.oldText ?: diff.oldText,
                    newText = diff.newText,
                    added = added,
                    removed = removed,
                )
            }
            pushEditsStatus()
        }

        scrollToBottom()
    }

    private fun pushEditsStatus() {
        composer.setExecutionStatus(
            planEntries.count { it.status.name == "COMPLETED" },
            planEntries.size,
            runningTask,
            subagentCount,
            editedFiles.values.sumOf { it.added },
            editedFiles.values.sumOf { it.removed },
            lastModified,
        )
    }

    /** Approximate +added / -removed line counts via multiset line comparison. */
    private fun lineDiff(oldText: String?, newText: String): Pair<Int, Int> {
        val oldCounts = (oldText ?: "").lines().groupingBy { it }.eachCount()
        val newCounts = newText.lines().groupingBy { it }.eachCount()
        var added = 0
        var removed = 0
        for ((line, count) in newCounts) added += maxOf(0, count - (oldCounts[line] ?: 0))
        for ((line, count) in oldCounts) removed += maxOf(0, count - (newCounts[line] ?: 0))
        return added to removed
    }

    /**
     * Heuristic: kimi's sub-agent dispatches surface as tool calls titled
     * "Agent" / "AgentSwarm" (kind "other"), later renamed to
     * "Launching <type> agent: <task>" — verified against `kimi acp`.
     */
    private fun isSubagentCall(title: String?, kind: String?): Boolean {
        val t = title ?: return false
        return t == "Agent" || t == "AgentSwarm" ||
            t.startsWith("Agent(") ||
            t.startsWith("Task(") ||
            (t.startsWith("Launching ") && t.contains(" agent", ignoreCase = true)) ||
            t.contains("subagent", ignoreCase = true) ||
            t.contains("sub-agent", ignoreCase = true)
    }

    override fun onPromptFinished(stopReason: StopReason) {
        assistantView = null
        thoughtView = null
        userReplayView = null
        lastSentText = null
        setRunning(false)
        followOutput = true
        refreshUsage()
        sendNextQueued()
    }

    /**
     * kimi acp does not stream `usage_update`, so after each turn we silently
     * query `/usage` and parse "Context: used / size" out of the reply text.
     * (Verified: the probe exchange is not persisted into session history.)
     *
     * The probe never blocks the UI: prompts are serialized inside
     * [KimiAcpService] via a mutex, and a hard timeout bounds the wait.
     */
    private fun refreshUsage() {
        acp.scope.launch {
            val reply = runCatching {
                withTimeoutOrNull(10_000) { acp.queryAgentText("/usage") }
            }.onFailure { log.info("/usage probe failed: ${it.message}") }.getOrNull() ?: return@launch
            val match = Regex("Context:\\s*([\\d,]+)\\s*/\\s*([\\d,]+)").find(reply) ?: return@launch
            val used = match.groupValues[1].replace(",", "").toLongOrNull() ?: return@launch
            val size = match.groupValues[2].replace(",", "").toLongOrNull() ?: return@launch
            ApplicationManager.getApplication().invokeLater { composer.setUsage(used, size) }
        }
    }

    override fun onError(message: String) {
        addMessage(JBLabel("Error: $message", AllIcons.General.Error, JBLabel.LEFT).apply {
            foreground = JBColor.RED
            border = JBUI.Borders.empty(4)
        })
        setRunning(false)
        followOutput = true
        scrollToBottom()
        sendNextQueued()
    }

    // ---------- view helpers ----------

    private fun addMessage(view: JComponent) {
        view.alignmentX = JComponent.LEFT_ALIGNMENT
        // keep the working indicator pinned to the bottom
        messageList.remove(workingIndicator)
        messageList.add(view)
        messageList.add(Box.createVerticalStrut(6))
        if (running) messageList.add(workingIndicator)
        refreshList()
    }

    private fun refreshList() {
        messageList.revalidate()
        messageList.repaint()
    }

    private fun scrollToBottom() {
        if (!followOutput || loadingSession) return
        // double invokeLater: scroll only after the new content has been laid out
        SwingUtilities.invokeLater {
            SwingUtilities.invokeLater {
                val bar = scrollPane.verticalScrollBar
                bar.value = bar.maximum
            }
        }
    }

    /** Snaps straight to the bottom (used after session load replay finishes). */
    private fun jumpToBottom() {
        followOutput = true
        SwingUtilities.invokeLater {
            val bar = scrollPane.verticalScrollBar
            bar.value = bar.maximum
        }
    }

    override fun dispose() {
        workingIndicator.stop()
        acp.removeListener(this)
        if (acp.permissionHandler != null) acp.permissionHandler = null
        composer.dispose()
    }
}
