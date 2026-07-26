package com.kimigui.acp

import com.agentclientprotocol.annotations.UnstableApi
import com.agentclientprotocol.client.Client
import com.agentclientprotocol.client.ClientInfo
import com.agentclientprotocol.client.ClientOperationsFactory
import com.agentclientprotocol.client.ClientSession
import com.agentclientprotocol.common.Event
import com.agentclientprotocol.common.SessionCreationParameters
import com.agentclientprotocol.model.ClientCapabilities
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.FileSystemCapability
import com.agentclientprotocol.model.Implementation
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.PermissionOptionId
import com.agentclientprotocol.model.SessionId
import com.agentclientprotocol.model.SessionInfo
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.StopReason
import com.agentclientprotocol.protocol.Protocol
import com.agentclientprotocol.transport.StdioTransport
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.kimigui.settings.KimiSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Project-level service owning the `kimi acp` subprocess and the ACP client connection.
 *
 * Threading: all ACP calls run on [scope] (IO). Session events are re-dispatched
 * to listeners on the EDT.
 */
@OptIn(UnstableApi::class)
@Service(Service.Level.PROJECT)
class KimiAcpService(private val project: Project) : Disposable {

    private val log = Logger.getInstance(KimiAcpService::class.java)

    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Receives session events. All callbacks fire on the EDT. */
    interface SessionEventListener {
        /** A streamed session update (message chunk, tool call, plan, ...). */
        fun onSessionUpdate(update: SessionUpdate) {}
        /** The current prompt turn ended. */
        fun onPromptFinished(stopReason: StopReason) {}
        /** Connection or protocol level failure. */
        fun onError(message: String) {}
    }

    private val listeners = CopyOnWriteArrayList<SessionEventListener>()

    fun addListener(listener: SessionEventListener) {
        listeners.add(listener)
    }

    fun removeListener(listener: SessionEventListener) {
        listeners.remove(listener)
    }

    /**
     * Set by the chat UI to resolve tool-permission requests.
     * Returns the chosen option id, or null to cancel.
     */
    @Volatile
    var permissionHandler: (suspend (SessionUpdate.ToolCallUpdate, List<PermissionOption>) -> PermissionOptionId?)? = null

    private val connectionMutex = Mutex()
    private var process: Process? = null
    private var client: Client? = null

    @Volatile
    var currentSession: ClientSession? = null
        private set

    private val projectDir: File
        get() = File(project.basePath ?: System.getProperty("user.home"))

    // ---------- connection ----------

    private suspend fun ensureClient(): Client = connectionMutex.withLock {
        client?.let { existing ->
            if (process?.isAlive == true) return existing
            // process died; drop stale state and respawn
            client = null
            currentSession = null
        }

        val kimiPath = KimiSettings.getInstance().resolveKimiPath()
        log.info("Starting kimi acp: $kimiPath (cwd=${projectDir})")
        val pb = ProcessBuilder(kimiPath, "acp").directory(projectDir)
        val proc = pb.start()
        process = proc

        // kimi writes logs to stderr; drain it so the pipe never fills up
        Thread({
            proc.errorStream.bufferedReader().forEachLine { line ->
                log.info("kimi[stderr] $line")
            }
        }, "kimi-acp-stderr").apply { isDaemon = true }.start()

        proc.onExit().thenAccept { exit ->
            log.warn("kimi acp exited with code ${exit.exitValue()}")
            client = null
            currentSession = null
            dispatchError("kimi acp process exited (code ${exit.exitValue()}); it will respawn on next request")
        }

        val transport = StdioTransport(
            parentScope = scope,
            ioDispatcher = Dispatchers.IO,
            input = proc.inputStream.asSource().buffered(),
            output = proc.outputStream.asSink().buffered(),
            name = "kimi-acp",
        )
        val protocol = Protocol(scope, transport)
        protocol.start()

        val newClient = Client(protocol)
        val agentInfo = newClient.initialize(
            ClientInfo(
                capabilities = ClientCapabilities(
                    fs = FileSystemCapability(readTextFile = true, writeTextFile = true),
                ),
                implementation = Implementation(name = "kimi-gui", version = "0.1.0", title = "Kimi Code GUI"),
            )
        )
        log.info("kimi acp initialized: ${agentInfo.implementation?.name} ${agentInfo.implementation?.version}")
        client = newClient
        newClient
    }

    // ---------- sessions ----------

    private fun operationsFactory(): ClientOperationsFactory =
        ClientOperationsFactory { _, _ -> KimiSessionOps(this, projectDir.toPath()) }

    suspend fun newSession(): ClientSession {
        val c = ensureClient()
        val session = c.newSession(
            SessionCreationParameters(cwd = projectDir.absolutePath, mcpServers = emptyList()),
            operationsFactory(),
        )
        currentSession = session
        return session
    }

    suspend fun loadSession(sessionId: String): ClientSession {
        val c = ensureClient()
        val session = c.loadSession(
            SessionId(sessionId),
            SessionCreationParameters(cwd = projectDir.absolutePath, mcpServers = emptyList()),
            operationsFactory(),
        )
        currentSession = session
        return session
    }

    suspend fun listSessions(): List<SessionInfo> {
        val c = ensureClient()
        return c.listSessions(cwd = projectDir.absolutePath).toList()
    }

    /** Ensures there is a current session, creating one if needed. */
    suspend fun ensureSession(): ClientSession = currentSession ?: newSession()

    // ---------- prompting ----------

    /**
     * Serializes prompts on the current session: a silent `/usage` probe and
     * a user prompt must never run concurrently on the same session.
     */
    private val promptMutex = Mutex()

    /**
     * Sends [content] to the current session and streams events to listeners.
     * Returns when the turn completes.
     */
    suspend fun sendPrompt(content: List<ContentBlock>) {
        val session = ensureSession()
        try {
            promptMutex.withLock {
                session.prompt(content).collect { event ->
                    when (event) {
                        is Event.SessionUpdateEvent -> dispatchUpdate(event.update)
                        is Event.PromptResponseEvent -> dispatchPromptFinished(event.response.stopReason)
                    }
                }
            }
        } catch (t: Throwable) {
            dispatchError(t.message ?: t.toString())
            throw t
        }
    }

    suspend fun cancel() {
        currentSession?.cancel()
    }

    /**
     * Sends [text] as a prompt and returns the agent's reply text without
     * dispatching anything to listeners. Used for silent slash-command
     * queries like `/usage`, which kimi does not expose as a structured
     * ACP event (verified: no `usage_update` is streamed).
     */
    suspend fun queryAgentText(text: String): String {
        val session = ensureSession()
        val reply = StringBuilder()
        promptMutex.withLock {
            session.prompt(listOf(ContentBlock.Text(text))).collect { event ->
                if (event is Event.SessionUpdateEvent) {
                    val update = event.update
                    if (update is SessionUpdate.AgentMessageChunk) {
                        (update.content as? ContentBlock.Text)?.let { reply.append(it.text) }
                    }
                }
            }
        }
        return reply.toString()
    }

    /**
     * Rewrites [draft] into an optimized prompt. Runs on a throwaway session
     * so the meta-conversation never pollutes the user's current session.
     * Returns the agent's reply text (the optimized prompt), trimmed.
     */
    suspend fun optimizePrompt(draft: String): String {
        val c = ensureClient()
        val session = c.newSession(
            SessionCreationParameters(cwd = projectDir.absolutePath, mcpServers = emptyList()),
            operationsFactory(),
        )
        val meta = """
            You are a prompt-optimization assistant for an AI coding agent. Rewrite the user's draft prompt below to be clearer, more specific, and more actionable, while preserving its intent. Reply in the same language as the draft. Output ONLY the rewritten prompt text — no explanations, no quotes, no markdown fences.

            Draft prompt:
            $draft
        """.trimIndent()
        val reply = StringBuilder()
        session.prompt(listOf(ContentBlock.Text(meta))).collect { event ->
            if (event is Event.SessionUpdateEvent) {
                val update = event.update
                if (update is SessionUpdate.AgentMessageChunk) {
                    (update.content as? ContentBlock.Text)?.let { reply.append(it.text) }
                }
            }
        }
        return reply.toString().trim()
    }


    // ---------- callbacks from KimiSessionOps (agent -> client) ----------

    internal fun dispatchUpdateFromAgent(update: SessionUpdate) = dispatchUpdate(update)

    internal suspend fun handlePermissionRequest(
        toolCall: SessionUpdate.ToolCallUpdate,
        permissions: List<PermissionOption>,
    ): PermissionOptionId? = permissionHandler?.invoke(toolCall, permissions)

    // ---------- EDT dispatch ----------

    private fun onEdt(block: (SessionEventListener) -> Unit) {
        ApplicationManager.getApplication().invokeLater {
            for (l in listeners) runCatching { block(l) }.onFailure { log.warn(it) }
        }
    }

    private fun dispatchUpdate(update: SessionUpdate) = onEdt { it.onSessionUpdate(update) }

    private fun dispatchPromptFinished(stopReason: StopReason) = onEdt { it.onPromptFinished(stopReason) }

    private fun dispatchError(message: String) = onEdt { it.onError(message) }

    override fun dispose() {
        runCatching { process?.destroy() }
        process = null
        client = null
        scope.cancel()
    }

    companion object {
        fun getInstance(project: Project): KimiAcpService = project.getService(KimiAcpService::class.java)
    }
}
