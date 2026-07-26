package com.kimigui

import com.agentclientprotocol.client.Client
import com.agentclientprotocol.client.ClientInfo
import com.agentclientprotocol.common.ClientSessionOperations
import com.agentclientprotocol.common.Event
import com.agentclientprotocol.common.SessionCreationParameters
import com.agentclientprotocol.model.ClientCapabilities
import com.agentclientprotocol.model.ContentBlock
import com.agentclientprotocol.model.FileSystemCapability
import com.agentclientprotocol.model.PermissionOption
import com.agentclientprotocol.model.ReadTextFileResponse
import com.agentclientprotocol.model.RequestPermissionOutcome
import com.agentclientprotocol.model.RequestPermissionResponse
import com.agentclientprotocol.model.SessionUpdate
import com.agentclientprotocol.model.WriteTextFileResponse
import com.agentclientprotocol.protocol.Protocol
import com.agentclientprotocol.transport.StdioTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import kotlinx.serialization.json.JsonElement
import java.io.File
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * End-to-end smoke test: spawns the real `kimi acp` subprocess, performs
 * initialize → session/new → prompt and asserts streamed text comes back.
 * Requires a logged-in kimi CLI on this machine.
 */
class AcpSmokeTest {

    private val kimiPath = System.getProperty("kimi.path")
        ?: "${System.getProperty("user.home")}/.kimi-code/bin/kimi"

    @Test
    fun `initialize new session and prompt`() = runBlocking {
        // Dedicated scope for the ACP transport/protocol coroutines so that
        // withTimeout/runBlocking never wait on their long-lived read loops.
        val acpScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        withTimeout(180_000) {
            val workDir = File(System.getProperty("java.io.tmpdir"))
            val proc = ProcessBuilder(kimiPath, "acp").directory(workDir).start()
            val stderrJob = acpScope.launch(Dispatchers.IO) {
                proc.errorStream.bufferedReader().forEachLine { println("kimi[stderr] $it") }
            }
            try {
                val transport = StdioTransport(
                    parentScope = acpScope,
                    ioDispatcher = Dispatchers.IO,
                    input = proc.inputStream.asSource().buffered(),
                    output = proc.outputStream.asSink().buffered(),
                )
                val protocol = Protocol(acpScope, transport)
                protocol.start()

                val client = Client(protocol)
                val agentInfo = client.initialize(
                    ClientInfo(capabilities = ClientCapabilities(fs = FileSystemCapability(true, true)))
                )
                println("AGENT: ${agentInfo.implementation?.name} ${agentInfo.implementation?.version}")

                val ops = object : ClientSessionOperations {
                    override suspend fun requestPermissions(
                        toolCall: SessionUpdate.ToolCallUpdate,
                        permissions: List<PermissionOption>,
                        _meta: JsonElement?,
                    ): RequestPermissionResponse =
                        RequestPermissionResponse(RequestPermissionOutcome.Selected(permissions.first().optionId))

                    override suspend fun notify(notification: SessionUpdate, _meta: JsonElement?) {
                        println("NOTIFY: $notification")
                    }

                    override suspend fun fsReadTextFile(
                        path: String, line: UInt?, limit: UInt?, _meta: JsonElement?,
                    ) = ReadTextFileResponse(java.nio.file.Path.of(path).readText())

                    override suspend fun fsWriteTextFile(
                        path: String, content: String, _meta: JsonElement?,
                    ): WriteTextFileResponse {
                        java.nio.file.Path.of(path).writeText(content)
                        return WriteTextFileResponse()
                    }
                }

                val session = client.newSession(
                    SessionCreationParameters(cwd = workDir.absolutePath, mcpServers = emptyList())
                ) { _, _ -> ops }
                println("SESSION: ${session.sessionId.value}")

                var gotText = false
                session.prompt(listOf(ContentBlock.Text("Reply with exactly one word: OK"))).collect { event ->
                    when (event) {
                        is Event.SessionUpdateEvent -> {
                            println("UPDATE: ${event.update}")
                            val chunk = event.update as? SessionUpdate.AgentMessageChunk
                            if (chunk?.content is ContentBlock.Text) gotText = true
                        }

                        is Event.PromptResponseEvent -> println("DONE: ${event.response.stopReason}")
                    }
                }
                assertTrue(gotText, "expected streamed assistant text from kimi")
            } finally {
                proc.destroy()
                stderrJob.cancel()
                acpScope.cancel()
            }
        }
    }
}
