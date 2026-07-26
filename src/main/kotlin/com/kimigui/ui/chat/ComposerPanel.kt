package com.kimigui.ui.chat

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.client.ClientSession
import com.agentclientprotocol.model.AvailableCommand
import com.agentclientprotocol.model.SessionConfigOption
import com.agentclientprotocol.model.SessionConfigOptionValue
import com.agentclientprotocol.model.SessionConfigSelectOptions
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CustomShortcutSet
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileChooser.FileChooser
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.ui.JBColor
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import com.kimigui.acp.KimiAcpService
import com.kimigui.settings.KimiSettingsConfigurable
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.awt.BasicStroke
import java.awt.BorderLayout
import java.awt.Cursor
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Image
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.event.FocusAdapter
import java.awt.event.FocusEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import javax.imageio.ImageIO
import javax.swing.Box
import javax.swing.ImageIcon
import javax.swing.JButton
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ScrollPaneConstants
import javax.swing.TransferHandler
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener

/**
 * The chat composer, modeled after modern agent GUIs:
 *  - a rounded status bar on top (Tasks / Subagents / Edits +-),
 *  - a rounded card holding the input: a top row (usage ring, File Context
 *    pill, expand chevron, undo), the borderless text area, and a bottom row
 *    (settings, mode / model / thinking dropdowns, send / stop).
 */
@OptIn(UnstableApi::class)
class ComposerPanel(
    private val project: Project,
    private val acp: KimiAcpService,
    private val onSend: (String, List<ImageAttachment>) -> Unit,
    private val onCancel: () -> Unit,
    private val onShowEdits: () -> Unit,
    private val onShowTasks: () -> Unit,
    private val onShowSubagents: () -> Unit,
) : Disposable {

    private val log = Logger.getInstance(ComposerPanel::class.java)

    val component: JComponent

    val input = JBTextArea(3, 40).apply {
        lineWrap = true
        wrapStyleWord = true
        isOpaque = false
        border = JBUI.Borders.empty(4, 2)
        emptyText.text = "@ reference files, / commands, Enter to send, Shift+Enter for newline"
    }
    private val completion = CompletionPopup(project, input, onSend = { fireSend() })

    // pasted / dropped images, shown as thumbnails above the input
    private val attachmentsPanel = AttachmentsPanel(onPreview = { attachment ->
        ImagePreviewDialog(component, attachment.image).show()
    })

    // status bar (top)
    private val tasksLabel = JBLabel("Tasks", AllIcons.Actions.ListFiles, JBLabel.LEFT)
    private val subagentLabel = JBLabel("Subagents", AllIcons.Nodes.PpLib, JBLabel.LEFT)
    private val editsLabel = JBLabel("Edits", AllIcons.Actions.Edit, JBLabel.LEFT)
    private var lastModifiedPath: String? = null

    // running state (drives the stop button and the tasks label text)
    private var running = false
    private var taskDone = 0
    private var taskTotal = 0
    private var taskText: String? = null

    // status bar values that persist after a turn ends (until the next turn resets them)
    private var subagentCount = 0
    private var editsAdded = 0
    private var editsRemoved = 0

    // card top row
    private val usageRing = UsageIndicator()
    private val fileContextPill: JPanel
    private val fileContextLabel = JBLabel("File Context", AllIcons.FileTypes.Text, JBLabel.LEFT)

    /** Persistent context paths (files/dirs) attached to every prompt until removed. */
    private val contextPaths = mutableListOf<String>()
    private val chipsPanel = JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply { isOpaque = false }
    private val queuedLabel = JBLabel().apply {
        isVisible = false
        foreground = UIUtil.getContextHelpForeground()
    }

    // card bottom row
    private val configRow = JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply { isOpaque = false }
    private val sendButton = JButton(AllIcons.Actions.Execute).apply { toolTipText = "Send (Enter)" }
    private val stopButton = JButton(AllIcons.Actions.Suspend).apply { toolTipText = "Stop" }
    private var configCollectJob: Job? = null
    private var suppressConfigEvents = false

    private val inputScroll = JBScrollPane(input).apply {
        border = JBUI.Borders.empty()
        viewportBorder = JBUI.Borders.empty()
        isOpaque = false
        viewport.isOpaque = false
        horizontalScrollBarPolicy = ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER
        preferredSize = Dimension(0, 72)
    }

    init {
        input.addFocusListener(object : FocusAdapter() {
            override fun focusGained(e: FocusEvent) = component.repaint()
            override fun focusLost(e: FocusEvent) = component.repaint()
        })
        installImageTransferHandler()
        installPasteShortcut()

        // ---- status bar ----
        editsLabel.apply {
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = onShowEdits()
            })
        }
        tasksLabel.apply {
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = onShowTasks()
            })
        }
        subagentLabel.apply {
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = onShowSubagents()
            })
        }
        val statusBar = StatusBar().apply {
            add(tasksLabel)
            add(separator())
            add(subagentLabel)
            add(separator())
            add(editsLabel)
        }

        // ---- card top row ----
        val openChooser = object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) = openFileChooser()
        }
        fileContextLabel.cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
        fileContextLabel.addMouseListener(openChooser)
        fileContextPill = RoundedPanel(JBColor(0xE9E9E9, 0x3C3F41), arc = 7).apply {
            border = JBUI.Borders.empty(3, 8)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            add(fileContextLabel, BorderLayout.CENTER)
            addMouseListener(openChooser)
        }
        fileContextLabel.toolTipText = "Add files or directories as persistent context"

        // prompt optimizer pill, next to File Context
        val optimizeLabel = JBLabel("Optimize", AllIcons.Actions.SuggestedRefactoringBulb, JBLabel.LEFT)
        val optimizePill = RoundedPanel(JBColor(0xE9E9E9, 0x3C3F41), arc = 7).apply {
            border = JBUI.Borders.empty(3, 8)
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            toolTipText = "Rewrite the current input into an optimized prompt"
            add(optimizeLabel, BorderLayout.CENTER)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) = optimizePrompt()
            })
        }

        val cardTop = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(0, 0, 2, 0)
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(usageRing)
                add(fileContextPill)
                add(optimizePill)
                add(chipsPanel)
                add(queuedLabel)
            }, BorderLayout.WEST)
        }

        // ---- card bottom row ----
        stopButton.isVisible = false
        sendButton.addActionListener { fireSend() }
        stopButton.addActionListener { onCancel() }
        val settingsLabel = JBLabel(AllIcons.General.Settings).apply {
            toolTipText = "Kimi settings"
            cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    ShowSettingsUtil.getInstance().showSettingsDialog(project, KimiSettingsConfigurable::class.java)
                }
            })
        }

        val cardBottom = JPanel(BorderLayout()).apply {
            isOpaque = false
            border = JBUI.Borders.empty(2, 0, 0, 0)
            add(JPanel(FlowLayout(FlowLayout.LEFT, 8, 0)).apply {
                isOpaque = false
                add(settingsLabel)
                add(configRow)
            }, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT, 4, 0)).apply {
                isOpaque = false
                add(sendButton)
                add(stopButton)
            }, BorderLayout.EAST)
        }

        // ---- assemble ----
        val card = ComposerCard().apply {
            add(cardTop, BorderLayout.NORTH)
            add(JPanel(BorderLayout()).apply {
                isOpaque = false
                add(attachmentsPanel, BorderLayout.NORTH)
                add(inputScroll, BorderLayout.CENTER)
            }, BorderLayout.CENTER)
            add(cardBottom, BorderLayout.SOUTH)
        }

        component = JPanel(BorderLayout(0, 6)).apply {
            border = JBUI.Borders.empty(2, 8, 8, 8)
            isOpaque = false
            add(statusBar, BorderLayout.NORTH)
            add(card, BorderLayout.CENTER)
        }
    }

    private fun separator(): JComponent = JBLabel("|").apply {
        foreground = JBColor.border()
    }

    /** Rounded container for the whole status bar. */
    private class StatusBar : JPanel(FlowLayout(FlowLayout.CENTER, 14, 5)) {
        init {
            isOpaque = false
            border = JBUI.Borders.empty(0, 12)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = JBColor(0xF2F2F2, 0x2B2D30)
            g2.fillRoundRect(0, 0, width, height, 14, 14)
            g2.dispose()
            super.paintComponent(g)
        }
    }

    /** Rounded card around the input; accent border while the input is focused. */
    private inner class ComposerCard : JPanel(BorderLayout(0, 2)) {
        init {
            isOpaque = false
            border = JBUI.Borders.empty(8, 12)
        }

        override fun paintComponent(g: Graphics) {
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g2.color = JBColor.namedColor("TextField.background", UIUtil.getPanelBackground())
            g2.fillRoundRect(0, 0, width, height, 16, 16)
            val focused = input.hasFocus()
            g2.stroke = BasicStroke(if (focused) 2f else 1f)
            g2.color = if (focused) JBColor(0x3574F0, 0x548AF7) else JBColor.border()
            g2.drawRoundRect(1, 1, width - 3, height - 3, 16, 16)
            g2.dispose()
            super.paintComponent(g)
        }
    }

    /** Small ring showing context usage as a percentage. */
    private class UsageIndicator : JComponent() {
        var fraction: Double = -1.0
        var label: String = ""

        init {
            isOpaque = false
            isVisible = false
            preferredSize = Dimension(52, 20)
            toolTipText = "Context usage"
        }

        override fun paintComponent(g: Graphics) {
            if (fraction < 0) return
            val g2 = g.create() as Graphics2D
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            val d = 14
            val y = (height - d) / 2
            g2.stroke = BasicStroke(2.5f)
            g2.color = JBColor.border()
            g2.drawArc(1, y, d, d, 0, 360)
            g2.color = JBColor(0x3574F0, 0x548AF7)
            g2.drawArc(1, y, d, d, 90, -(fraction * 360).toInt())
            g2.color = UIUtil.getLabelForeground()
            g2.font = UIUtil.getLabelFont()
            g2.drawString(label, d + 6, height / 2 + 4)
            g2.dispose()
        }
    }

    // ---------- input ----------

    private fun fireSend() {
        val text = input.text.trim()
        val images = attachmentsPanel.drain()
        if (text.isEmpty() && images.isEmpty()) return
        input.text = ""
        onSend(text, images)
    }

    /**
     * Paste (and drag & drop) of images into the input: image data and image
     * files become attachments; everything else falls back to plain text paste.
     */
    private fun installImageTransferHandler() {
        val delegate = input.transferHandler
        input.transferHandler = object : TransferHandler() {
            override fun canImport(support: TransferSupport): Boolean =
                support.isDataFlavorSupported(DataFlavor.imageFlavor) ||
                    support.isDataFlavorSupported(DataFlavor.javaFileListFlavor) ||
                    support.dataFlavors.any { it.mimeType.startsWith("image/") } ||
                    delegate.canImport(support)

            override fun importData(support: TransferSupport): Boolean {
                val attachments = extractImageAttachments(support.transferable)
                if (attachments.isNotEmpty()) {
                    attachments.forEach { attachmentsPanel.add(it) }
                    return true
                }
                return delegate.importData(support)
            }
        }
    }

    /**
     * Pulls images out of a clipboard/drop transferable. Real files win over
     * raw image flavors: on macOS, copying a file in Finder puts the file's
     * generic *icon* (not its content) into the image flavors, so decoding
     * the file itself must be tried first.
     */
    private fun extractImageAttachments(t: Transferable): List<ImageAttachment> {
        val flavors = runCatching { t.transferDataFlavors }.getOrDefault(emptyArray())

        // 1. a file list pointing at image files (Finder / Explorer copies)
        val fileList = runCatching {
            @Suppress("UNCHECKED_CAST")
            t.getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
        }.getOrNull()
        if (fileList != null) {
            return fileList
                .filter { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }
                .mapNotNull { file -> runCatching { ImageIO.read(file) }.getOrNull() }
                .map(::ImageAttachment)
            // empty -> fall back to text paste; never attach a generic file icon
        }

        // 2. plain text that is a path to an existing image file
        runCatching { t.getTransferData(DataFlavor.stringFlavor) as? String }.getOrNull()
            ?.trim()?.trim('"')
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }
            ?.let { file -> runCatching { ImageIO.read(file) }.getOrNull() }
            ?.let { return listOf(ImageAttachment(it)) }

        // 3. the standard AWT image flavor (screenshots, browser copy-image)
        runCatching { t.getTransferData(DataFlavor.imageFlavor) as? Image }.getOrNull()
            ?.let { toBuffered(it) }
            ?.let { return listOf(ImageAttachment(it)) }

        // 4. any image/* flavor (Image / InputStream / byte[] representations)
        for (flavor in flavors) {
            if (!flavor.mimeType.startsWith("image/")) continue
            val image = runCatching {
                when {
                    Image::class.java.isAssignableFrom(flavor.representationClass) ->
                        (t.getTransferData(flavor) as? Image)?.let { toBuffered(it) }

                    InputStream::class.java.isAssignableFrom(flavor.representationClass) ->
                        (t.getTransferData(flavor) as? InputStream)?.use(ImageIO::read)

                    flavor.representationClass == ByteArray::class.java ->
                        (t.getTransferData(flavor) as? ByteArray)?.let { ImageIO.read(ByteArrayInputStream(it)) }

                    else -> null
                }
            }.getOrNull()
            if (image != null) return listOf(ImageAttachment(image))
        }

        log.info("paste contained no decodable image; flavors: ${flavors.joinToString { it.mimeType }}")
        return emptyList()
    }

    /**
     * Explicit Cmd/Ctrl+V binding, registered on the input through the IDE
     * action system: the platform's global $Paste action otherwise consumes
     * the keystroke before any Swing key binding runs (verified via logs) and
     * pastes the clipboard's string flavor (the file name) instead of the
     * image. Component-local shortcut sets win over the global keymap.
     */
    private fun installPasteShortcut() {
        val action = object : DumbAwareAction() {
            override fun actionPerformed(e: AnActionEvent) {
                val contents = Toolkit.getDefaultToolkit().systemClipboard.getContents(input) ?: return
                input.transferHandler.importData(TransferHandler.TransferSupport(input, contents))
            }

            override fun update(e: AnActionEvent) {
                e.presentation.isEnabled = input.isEnabled
            }

            override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.EDT
        }
        action.registerCustomShortcutSet(
            CustomShortcutSet(
                KeyboardShortcut(KeyStroke.getKeyStroke("meta V"), null),
                KeyboardShortcut(KeyStroke.getKeyStroke("ctrl V"), null),
            ),
            input,
        )
    }

    private fun toBuffered(image: Image): BufferedImage? {
        if (image is BufferedImage) return image
        // Clipboard images on macOS are lazy Toolkit images: drawImage with a
        // null observer returns before the pixels arrive, producing a blank
        // copy. ImageIcon forces synchronous loading via MediaTracker.
        val loaded = ImageIcon(image).image
        val w = loaded.getWidth(null)
        val h = loaded.getHeight(null)
        if (w <= 0 || h <= 0) {
            log.info("clipboard image failed to load (w=$w, h=$h)")
            return null
        }
        val buffered = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = buffered.createGraphics()
        g.drawImage(loaded, 0, 0, null)
        g.dispose()
        return buffered
    }

    /** Fills the input box with pre-built context (used by editor actions). */
    fun fillInput(text: String) {
        input.text = if (input.text.isBlank()) text else input.text + "\n" + text
        input.requestFocusInWindow()
        input.caretPosition = input.document.length
    }

    /**
     * Opens the prompt-optimizer dialog for the current input text. The
     * rewrite runs on a throwaway session; "Use" replaces the input.
     */
    private fun optimizePrompt() {
        val draft = input.text.trim()
        if (draft.isEmpty()) return
        val dialog = PromptOptimizeDialog(project, draft) { optimized ->
            input.text = optimized
            input.requestFocusInWindow()
            input.caretPosition = input.document.length
        }
        // launch BEFORE show(): show() is modal and blocks the EDT until closed
        acp.scope.launch {
            val result = runCatching { acp.optimizePrompt(draft) }
                .onFailure { log.warn("prompt optimization failed", it) }
                .getOrNull()
            ApplicationManager.getApplication().invokeLater {
                if (!dialog.isDisposed) dialog.showResult(result)
            }
        }
        dialog.show()
    }

    private fun openFileChooser() {
        val descriptor = FileChooserDescriptor(true, true, false, false, false, true)
            .withTitle("Add Context Files or Directories")
        project.baseDir?.let { descriptor.withRoots(it) }
        FileChooser.chooseFiles(descriptor, project, project.baseDir).forEach { vf ->
            if (vf.path !in contextPaths) {
                contextPaths.add(vf.path)
            }
        }
        rebuildChips()
        input.requestFocusInWindow()
    }

    /** The persistent context paths attached to every prompt. */
    fun contextPaths(): List<String> = contextPaths.toList()

    private fun rebuildChips() {
        chipsPanel.removeAll()
        contextPaths.forEach { path ->
            chipsPanel.add(RoundedPanel(JBColor(0xE9E9E9, 0x3C3F41), arc = 7).apply {
                border = JBUI.Borders.empty(2, 6)
                toolTipText = path
                add(JBLabel(path.substringAfterLast('/')), BorderLayout.CENTER)
                add(JBLabel(AllIcons.Actions.Close).apply {
                    cursor = Cursor.getPredefinedCursor(Cursor.HAND_CURSOR)
                    toolTipText = "Remove from context"
                    addMouseListener(object : MouseAdapter() {
                        override fun mouseClicked(e: MouseEvent) {
                            contextPaths.remove(path)
                            rebuildChips()
                        }
                    })
                }, BorderLayout.EAST)
            })
        }
        updateFileContextPill()
        chipsPanel.revalidate()
        chipsPanel.repaint()
    }

    private fun updateFileContextPill() {
        fileContextLabel.text = if (contextPaths.isNotEmpty()) "File Context (${contextPaths.size})" else "File Context"
    }

    fun setRunning(value: Boolean) {
        running = value
        stopButton.isVisible = value
        // input and send stay enabled while running: messages go into a queue
        if (!value) {
            // Only clear the running-task display; edits / subagent counts
            // stay visible until the next turn (or Keep/Discard) resets them.
            taskDone = 0
            taskTotal = 0
            taskText = null
            tasksLabel.toolTipText = "Todo list progress"
        }
        renderTasksLabel()
    }

    /** Shows how many prompts are waiting in the send queue (0 hides it). */
    fun setQueuedCount(count: Int) {
        queuedLabel.isVisible = count > 0
        if (count > 0) queuedLabel.text = "Queued: $count"
    }

    // ---------- status bar ----------

    fun setExecutionStatus(
        tasksDone: Int,
        tasksTotal: Int,
        runningTask: String?,
        subagents: Int,
        added: Int,
        removed: Int,
        modified: String?,
    ) {
        taskDone = tasksDone
        taskTotal = tasksTotal
        taskText = runningTask
        renderTasksLabel()
        tasksLabel.toolTipText = runningTask ?: "Todo list progress"
        subagentCount = subagents
        subagentLabel.text = if (subagents > 0) "Subagents: $subagents" else "Subagents"
        editsAdded = added
        editsRemoved = removed
        renderEditsLabel()
        lastModifiedPath = modified ?: lastModifiedPath
        editsLabel.toolTipText = lastModifiedPath?.let { "Last modified: $it (click to review edits)" }
            ?: "No edits yet"
    }

    /** Edits segment: accumulated +/- line counts of the current edit set. */
    private fun renderEditsLabel() {
        editsLabel.text = buildString {
            append("<html>Edits")
            if (editsAdded > 0 || editsRemoved > 0) {
                append(" <font color='#59A869'>+").append(editsAdded).append("</font>")
                append(" <font color='#DB5C5C'>-").append(editsRemoved).append("</font>")
            }
            append("</html>")
        }
    }

    /** Tasks segment: todo list progress only. */
    private fun renderTasksLabel() {
        tasksLabel.text = buildString {
            append("Tasks")
            if (taskTotal > 0) append(": ").append(taskDone).append('/').append(taskTotal)
        }
    }

    /** Anchor for the edits-review popup. */
    fun editsAnchor(): JComponent = editsLabel

    /** Anchor for the tasks popup. */
    fun tasksAnchor(): JComponent = tasksLabel

    /** Anchor for the subagents popup. */
    fun subagentsAnchor(): JComponent = subagentLabel

    // ---------- usage / commands ----------

    fun setUsage(used: Long, size: Long) {
        if (size <= 0) return
        usageRing.fraction = used.toDouble() / size
        usageRing.label = "${(usageRing.fraction * 100).toInt()}%"
        usageRing.toolTipText = "Context usage: $used / $size tokens"
        usageRing.isVisible = true
        usageRing.repaint()
    }

    fun clearUsage() {
        usageRing.fraction = -1.0
        usageRing.label = ""
        usageRing.isVisible = false
        usageRing.repaint()
    }

    fun setAvailableCommands(cmds: List<AvailableCommand>) = completion.setCommands(cmds)

    // ---------- mode / model / thinking dropdowns ----------

    /** Session currently bound to the dropdown row; re-binding the same one is a no-op. */
    private var boundSessionId: String? = null

    fun bindSession(session: ClientSession) {
        if (session.sessionId.value == boundSessionId) return
        boundSessionId = session.sessionId.value
        configCollectJob?.cancel()
        rebuildConfigRow(session)
        if (session.configOptionsSupported) {
            configCollectJob = acp.scope.launch {
                session.configOptions.collect {
                    ApplicationManager.getApplication().invokeLater { rebuildConfigRow(session) }
                }
            }
        }
    }

    override fun dispose() {
        configCollectJob?.cancel()
        boundSessionId = null
    }

    private fun rebuildConfigRow(session: ClientSession) {
        suppressConfigEvents = true
        try {
            configRow.removeAll()
            if (!session.configOptionsSupported) {
                log.info("config options not supported by this session")
                configRow.revalidate()
                configRow.repaint()
                return
            }
            val options = session.configOptions.value
            log.info("rebuilding config row: ${options.size} options")
            for (option in options) {
                when (option) {
                    is SessionConfigOption.Select -> configRow.add(buildSelectCombo(session, option))
                    is SessionConfigOption.BooleanOption -> Unit // not used by kimi today
                }
            }
            configRow.revalidate()
            configRow.repaint()
        } finally {
            suppressConfigEvents = false
        }
    }

    private fun buildSelectCombo(session: ClientSession, option: SessionConfigOption.Select): JComponent {
        data class Item(val value: String, val label: String) {
            override fun toString(): String = label
        }

        val items: List<Item> = when (val opts = option.options) {
            is SessionConfigSelectOptions.Flat ->
                opts.options.map { Item(it.value.value, it.name) }

            is SessionConfigSelectOptions.Grouped ->
                opts.groups.flatMap { g -> g.options.map { Item(it.value.value, "${g.name ?: g.group}: ${it.name}") } }
        }

        val combo = JComboBox(items.toTypedArray())
        val current = option.currentValue.value
        val idx = items.indexOfFirst { it.value == current }
        if (idx >= 0) combo.selectedIndex = idx
        combo.toolTipText = option.name
        combo.addActionListener {
            if (suppressConfigEvents) return@addActionListener
            val item = combo.selectedItem as? Item ?: return@addActionListener
            if (item.value == current) return@addActionListener
            acp.scope.launch {
                runCatching {
                    session.setConfigOption(option.id, SessionConfigOptionValue.StringValue(item.value))
                }
            }
        }

        val name = option.name.lowercase()
        // distinct icons per dropdown: model = class glyph, think = bulb, mode = lightning.
        // "model" must be checked before "mode" — "model" contains "mode" as a substring.
        val icon = when {
            "think" in name -> AllIcons.Actions.IntentionBulb
            "model" in name -> AllIcons.Nodes.Class
            "mode" in name -> AllIcons.Actions.Lightning
            else -> null
        }

        return JPanel(FlowLayout(FlowLayout.LEFT, 2, 0)).apply {
            isOpaque = false
            if (icon != null) add(JBLabel(icon)) else add(JBLabel("${option.name}:"))
            add(combo)
            add(Box.createHorizontalStrut(2))
        }
    }

    companion object {
        private val IMAGE_EXTENSIONS = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp")
    }
}
