package com.kimigui.mcp

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.intellij.openapi.project.Project
import java.io.File

/**
 * Reads and writes kimi-code MCP configuration (`mcp.json`, user level and
 * project level). Unknown fields are preserved by editing the raw JSON tree.
 */
class McpConfigStore(private val project: Project) {

    data class McpServerEntry(
        val name: String,
        /** "user" or "project" — which file this entry lives in. */
        val scope: String,
        val enabled: Boolean,
        /** stdio / http / sse */
        val transport: String,
        /** Command (stdio) or URL (http/sse) summary. */
        val summary: String,
    )

    private val gson = GsonBuilder().setPrettyPrinting().create()

    val userFile: File
        get() {
            val home = System.getProperty("user.home")
            return File(System.getenv("KIMI_CODE_HOME") ?: "$home/.kimi-code", "mcp.json")
        }

    val projectFile: File
        get() = File(project.basePath ?: ".", ".kimi-code/mcp.json")

    fun load(): List<McpServerEntry> {
        val result = mutableListOf<McpServerEntry>()
        readServers(userFile).forEach { (name, obj) -> result += toEntry(name, obj, "user") }
        readServers(projectFile).forEach { (name, obj) ->
            // project level overrides a user-level entry with the same name
            result.removeAll { it.name == name }
            result += toEntry(name, obj, "project")
        }
        return result.sortedBy { it.name }
    }

    fun setEnabled(entry: McpServerEntry, enabled: Boolean) {
        edit(entry) { obj -> obj.addProperty("enabled", enabled) }
    }

    fun remove(entry: McpServerEntry) {
        val file = fileFor(entry.scope)
        val root = readRoot(file)
        root.getAsJsonObject("mcpServers")?.remove(entry.name)
        writeRoot(file, root)
    }

    fun upsert(scope: String, name: String, server: JsonObject) {
        val file = fileFor(scope)
        val root = readRoot(file)
        val servers = root.getAsJsonObject("mcpServers") ?: JsonObject().also {
            root.add("mcpServers", it)
        }
        servers.add(name, server)
        writeRoot(file, root)
    }

    /** Raw JSON of one server, for the edit dialog. */
    fun rawServer(entry: McpServerEntry): JsonObject? =
        readServers(fileFor(entry.scope))[entry.name]

    // ---------- helpers ----------

    private fun edit(entry: McpServerEntry, block: (JsonObject) -> Unit) {
        val file = fileFor(entry.scope)
        val root = readRoot(file)
        val obj = root.getAsJsonObject("mcpServers")?.getAsJsonObject(entry.name) ?: return
        block(obj)
        writeRoot(file, root)
    }

    private fun fileFor(scope: String): File = if (scope == "project") projectFile else userFile

    private fun readServers(file: File): Map<String, JsonObject> {
        val root = readRoot(file)
        val servers = root.getAsJsonObject("mcpServers") ?: return emptyMap()
        return servers.entrySet().mapNotNull { (k, v) ->
            (v as? JsonObject)?.let { k to it }
        }.toMap()
    }

    private fun readRoot(file: File): JsonObject {
        if (!file.isFile) return JsonObject()
        return runCatching { JsonParser.parseString(file.readText()).asJsonObject }
            .getOrElse { JsonObject() }
    }

    private fun writeRoot(file: File, root: JsonObject) {
        file.parentFile?.mkdirs()
        file.writeText(gson.toJson(root) + "\n")
    }

    private fun toEntry(name: String, obj: JsonObject, scope: String): McpServerEntry {
        val enabled = obj.get("enabled")?.takeIf { it.isJsonPrimitive }?.asBoolean ?: true
        val command = obj.get("command")?.asString
        val url = obj.get("url")?.asString
        val transport = when {
            command != null -> "stdio"
            obj.get("transport")?.asString == "sse" -> "sse"
            url != null -> "http"
            else -> "unknown"
        }
        val summary = when {
            command != null -> buildString {
                append(command)
                obj.getAsJsonArray("args")?.joinToString(" ") { it.asString }?.let { append(' ').append(it) }
            }

            url != null -> url
            else -> ""
        }
        return McpServerEntry(name, scope, enabled, transport, summary)
    }
}
