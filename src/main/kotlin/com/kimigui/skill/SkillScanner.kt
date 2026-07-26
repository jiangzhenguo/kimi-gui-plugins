package com.kimigui.skill

import com.intellij.openapi.project.Project
import java.io.File

/**
 * Scans the kimi-code skill directories (user level, project level) and
 * toggles skills by renaming SKILL.md <-> SKILL.md.disabled
 * (kimi-code has no built-in disable flag; an unknown filename is not scanned).
 */
object SkillScanner {

    data class SkillInfo(
        val name: String,
        val description: String,
        /** The SKILL.md (or <name>.md) file, including its .disabled variant. */
        val file: File,
        /** "user" or "project" plus the scan root for display. */
        val scope: String,
        val enabled: Boolean,
    )

    /** Directories scanned by kimi-code, in priority order (project first). */
    fun scanRoots(project: Project): List<Pair<File, String>> {
        val home = File(System.getProperty("user.home"))
        val kimiHome = File(System.getenv("KIMI_CODE_HOME") ?: "$home/.kimi-code")
        val roots = mutableListOf<Pair<File, String>>()

        projectRoot(project)?.let { root ->
            roots += File(root, ".kimi-code/skills") to "project"
            roots += File(root, ".agents/skills") to "project"
        }
        roots += File(kimiHome, "skills") to "user"
        roots += File(home, ".agents/skills") to "user"
        return roots
    }

    /** Nearest ancestor containing .git, falling back to the project base dir. */
    private fun projectRoot(project: Project): File? {
        var dir = project.basePath?.let { File(it) } ?: return null
        while (true) {
            if (File(dir, ".git").exists()) return dir
            dir = dir.parentFile ?: return project.basePath?.let { File(it) }
        }
    }

    fun scan(project: Project): List<SkillInfo> {
        val result = mutableListOf<SkillInfo>()
        for ((root, scope) in scanRoots(project)) {
            if (!root.isDirectory) continue
            root.listFiles()?.forEach { child ->
                when {
                    // directory form: <name>/SKILL.md[.disabled]
                    child.isDirectory -> {
                        val enabled = File(child, "SKILL.md")
                        val disabled = File(child, "SKILL.md.disabled")
                        when {
                            enabled.isFile -> result += parse(enabled, child.name, scope, true)
                            disabled.isFile -> result += parse(disabled, child.name, scope, false)
                        }
                    }
                    // flat form: <name>.md / <name>.md.disabled
                    child.isFile && child.extension == "md" ->
                        result += parse(child, child.nameWithoutExtension, scope, true)

                    child.isFile && child.name.endsWith(".md.disabled") ->
                        result += parse(child, child.name.removeSuffix(".md.disabled"), scope, false)
                }
            }
        }
        return result.distinctBy { it.file.absolutePath }
    }

    private fun parse(file: File, fallbackName: String, scope: String, enabled: Boolean): SkillInfo {
        var name = fallbackName
        var description = ""
        runCatching {
            val text = file.readText()
            if (text.startsWith("---")) {
                val fm = text.substringAfter("---").substringBefore("---", "")
                Regex("""^name:\s*(.+)$""", RegexOption.MULTILINE).find(fm)
                    ?.let { name = it.groupValues[1].trim() }
                Regex("""^description:\s*(.+)$""", RegexOption.MULTILINE).find(fm)
                    ?.let { description = it.groupValues[1].trim() }
            }
            if (description.isEmpty()) {
                description = text.lineSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && !it.startsWith("---") && !it.contains(":") }
                    ?.take(80) ?: ""
            }
        }
        return SkillInfo(name, description, file, scope, enabled)
    }

    /** Toggles a skill; returns the new file after renaming. */
    fun toggle(skill: SkillInfo): File {
        val target = if (skill.enabled) {
            File(skill.file.absolutePath + ".disabled")
        } else {
            File(skill.file.absolutePath.removeSuffix(".disabled"))
        }
        skill.file.renameTo(target)
        return target
    }

    /** Creates a new directory-form skill under the user-level kimi skills dir. */
    fun createUserSkill(name: String): File {
        val home = File(System.getProperty("user.home"))
        val kimiHome = File(System.getenv("KIMI_CODE_HOME") ?: "$home/.kimi-code")
        val dir = File(kimiHome, "skills/$name")
        dir.mkdirs()
        val file = File(dir, "SKILL.md")
        file.writeText(
            """
            ---
            name: $name
            description: TODO — one-line summary used by the model to decide when to use this skill
            whenToUse: TODO — when should this skill trigger
            ---

            TODO: skill instructions here.
            """.trimIndent() + "\n"
        )
        return file
    }
}
