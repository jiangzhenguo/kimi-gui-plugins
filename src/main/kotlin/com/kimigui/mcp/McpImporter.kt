package com.kimigui.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * Imports MCP server definitions from other AI coding tools (Claude Code,
 * Cursor, Trae, VS Code, Windsurf) and normalizes them into kimi-code's
 * `mcp.json` shape: stdio -> {command, args, env}, sse -> {transport: "sse",
 * url}, http -> {url, headers}.
 */
object McpImporter {

    data class Source(
        val id: String,
        val label: String,
        val file: File,
        /** JSON key holding the server map: "mcpServers" (most) or "servers" (VS Code). */
        val serversKey: String,
    )

    data class ImportedServer(
        val name: String,
        val json: JsonObject,
        val alreadyExists: Boolean,
    )

    fun detectSources(): List<Source> {
        val home = System.getProperty("user.home")
        return listOf(
            Source("claude", "Claude Code", File(home, ".claude.json"), "mcpServers"),
            Source("cursor", "Cursor", File(home, ".cursor/mcp.json"), "mcpServers"),
            Source("trae", "Trae", File(home, ".trae/mcp.json"), "mcpServers"),
            Source(
                "vscode", "VS Code",
                File(home, "Library/Application Support/Code/User/mcp.json"), "servers",
            ),
            Source("windsurf", "Windsurf", File(home, ".codeium/windsurf/mcp_config.json"), "mcpServers"),
        ).filter { it.file.isFile }
    }

    /** Reads and normalizes all servers from [source]; marks names already in kimi config. */
    fun readServers(source: Source, existingNames: Set<String>): List<ImportedServer> {
        val root = runCatching { JsonParser.parseString(source.file.readText()).asJsonObject }
            .getOrNull() ?: return emptyList()
        val servers = root.getAsJsonObject(source.serversKey) ?: return emptyList()
        return servers.entrySet().mapNotNull { (name, value) ->
            (value as? JsonObject)?.let { raw ->
                normalize(raw)?.let { ImportedServer(name, it, name in existingNames) }
            }
        }.sortedBy { it.name }
    }

    /** Converts a foreign server definition into kimi's mcp.json shape (null = unsupported). */
    private fun normalize(raw: JsonObject): JsonObject? {
        val result = JsonObject()
        val command = raw.get("command")?.takeIf { it.isJsonPrimitive }?.asString
        val url = raw.get("url")?.takeIf { it.isJsonPrimitive }?.asString
        when {
            command != null -> {
                result.addProperty("command", command)
                raw.getAsJsonArray("args")?.let { result.add("args", it) }
                raw.getAsJsonObject("env")?.let { result.add("env", it) }
            }

            url != null -> {
                val type = raw.get("type")?.asString ?: raw.get("transport")?.asString
                if (type == "sse") result.addProperty("transport", "sse")
                result.addProperty("url", url)
                raw.getAsJsonObject("headers")?.let { result.add("headers", it) }
            }

            else -> return null
        }
        return result
    }
}
