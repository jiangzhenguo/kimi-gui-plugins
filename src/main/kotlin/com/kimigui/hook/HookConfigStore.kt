package com.kimigui.hook

import java.io.File

/**
 * Reads and writes the `[[hooks]]` array in `$KIMI_CODE_HOME/config.toml`
 * (default `~/.kimi-code/config.toml`).
 *
 * Parsing is deliberately lightweight: only `[[hooks]]` blocks are read, and
 * only their four documented fields (event / matcher / command / timeout).
 * On save, existing `[[hooks]]` blocks are stripped and re-serialized at the
 * end of the file; every other line of the config is preserved verbatim.
 */
object HookConfigStore {

    data class Hook(
        var event: String = "",
        var matcher: String = "",
        var command: String = "",
        var timeout: Int? = null,
    )

    /** Events supported by kimi (docs: customization/hooks). */
    val EVENTS = listOf(
        "UserPromptSubmit", "PreToolUse", "Stop",
        "PostToolUse", "PostToolUseFailure",
        "PermissionRequest", "PermissionResult",
        "SessionStart", "SessionEnd",
        "SubagentStart", "SubagentStop",
        "StopFailure", "Interrupt",
        "PreCompact", "PostCompact",
        "Notification",
    )

    private fun configFile(): File {
        val home = System.getenv("KIMI_CODE_HOME")
            ?: "${System.getProperty("user.home")}/.kimi-code"
        return File(home, "config.toml")
    }

    fun load(): List<Hook> {
        val file = configFile()
        if (!file.isFile) return emptyList()
        val hooks = mutableListOf<Hook>()
        var current: Hook? = null
        file.readLines().forEach { raw ->
            val line = raw.trim()
            when {
                line == "[[hooks]]" -> current = Hook().also { hooks.add(it) }
                line.startsWith("[") -> current = null
                else -> current?.let { parseField(line, it) }
            }
        }
        return hooks
    }

    fun save(hooks: List<Hook>) {
        val file = configFile()
        val lines = if (file.isFile) file.readLines() else emptyList()

        // strip existing [[hooks]] blocks, keep everything else verbatim
        val kept = mutableListOf<String>()
        var inHooks = false
        lines.forEach { raw ->
            val t = raw.trim()
            when {
                t == "[[hooks]]" -> inHooks = true
                t.startsWith("[") -> { inHooks = false; kept.add(raw) }
                !inHooks -> kept.add(raw)
            }
        }
        while (kept.lastOrNull()?.isBlank() == true) kept.removeAt(kept.size - 1)

        val out = StringBuilder()
        if (kept.isNotEmpty()) out.append(kept.joinToString("\n")).append("\n")
        hooks.forEach { h ->
            if (out.isNotEmpty()) out.append("\n")
            out.append("[[hooks]]\n")
            out.append("event = ${quote(h.event)}\n")
            if (h.matcher.isNotBlank()) out.append("matcher = ${quote(h.matcher)}\n")
            out.append("command = ${quote(h.command)}\n")
            h.timeout?.let { out.append("timeout = $it\n") }
        }

        file.parentFile?.mkdirs()
        file.writeText(out.toString())
    }

    private fun parseField(line: String, hook: Hook) {
        val eq = line.indexOf('=')
        if (eq < 0) return
        val key = line.substring(0, eq).trim()
        val value = line.substring(eq + 1).trim()
        when (key) {
            "event" -> hook.event = unquote(value)
            "matcher" -> hook.matcher = unquote(value)
            "command" -> hook.command = unquote(value)
            "timeout" -> hook.timeout = value.toIntOrNull()
        }
    }

    private fun quote(s: String): String =
        "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun unquote(s: String): String {
        val t = s.trim()
        if (t.length >= 2 && t.startsWith("'") && t.endsWith("'")) {
            return t.substring(1, t.length - 1) // TOML literal string: no escapes
        }
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            val body = t.substring(1, t.length - 1)
            val sb = StringBuilder()
            var i = 0
            while (i < body.length) {
                val c = body[i]
                if (c == '\\' && i + 1 < body.length) {
                    when (body[i + 1]) {
                        'n' -> sb.append('\n')
                        't' -> sb.append('\t')
                        'r' -> sb.append('\r')
                        '"' -> sb.append('"')
                        '\\' -> sb.append('\\')
                        else -> sb.append(body[i + 1])
                    }
                    i += 2
                } else {
                    sb.append(c)
                    i++
                }
            }
            return sb.toString()
        }
        return t
    }
}
