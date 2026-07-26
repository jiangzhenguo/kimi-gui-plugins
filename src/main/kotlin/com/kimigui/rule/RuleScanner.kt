package com.kimigui.rule

import com.intellij.openapi.project.Project
import java.io.File

/**
 * Scans for AGENTS.md rule files at user and project levels.
 *
 * User-level (checked in order):
 * - `$KIMI_CODE_HOME/AGENTS.md` (default: `~/.kimi-code/AGENTS.md`)
 * - `~/.agents/AGENTS.md`
 *
 * Project-level:
 * - `<project>/.kimi-code/AGENTS.md`
 * - `<project>/AGENTS.md`
 */
object RuleScanner {

    data class RuleInfo(
        val name: String,
        val scope: String,  // "User" or "Project"
        val file: File,
    )

    fun scan(project: Project): List<RuleInfo> {
        val rules = mutableListOf<RuleInfo>()

        // User-level rules
        val kimiHome = System.getenv("KIMI_CODE_HOME")
            ?: "${System.getProperty("user.home")}/.kimi-code"

        listOf(
            File(kimiHome, "AGENTS.md") to "User (kimi-code)",
            File("${System.getProperty("user.home")}/.agents/AGENTS.md") to "User (shared)",
        ).forEach { (file, scope) ->
            if (file.isFile) {
                rules.add(RuleInfo(file.name, scope, file))
            }
        }

        // Project-level rules
        val basePath = project.basePath ?: return rules

        listOf(
            File(basePath, ".kimi-code/AGENTS.md") to "Project (kimi-code)",
            File(basePath, "AGENTS.md") to "Project",
        ).forEach { (file, scope) ->
            if (file.isFile) {
                rules.add(RuleInfo(file.name, scope, file))
            }
        }

        return rules
    }
}
