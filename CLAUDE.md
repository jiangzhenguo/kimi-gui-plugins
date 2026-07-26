# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project Overview

Kimi Code GUI is an IntelliJ Platform / Android Studio plugin (id `com.kimigui`) that embeds the [Kimi Code](https://www.kimi.com/code) CLI in a native IDE tool window. It spawns `kimi acp` as a background subprocess and communicates via the Agent Client Protocol (ACP).

## Build & Run Commands

```bash
# Build plugin zip → build/distributions/kimi-gui-0.1.0.zip
./gradlew buildPlugin

# Run in development IDE (launches local Android Studio with plugin loaded)
./gradlew runIde

# Compile only
./gradlew compileKotlin

# Run all tests
./gradlew test

# Run smoke test (requires kimi CLI installed and logged in, ~180s)
./gradlew test --tests 'com.kimigui.AcpSmokeTest'
# Override kimi executable path:
./gradlew test --tests 'com.kimigui.AcpSmokeTest' -Dkimi.path=/path/to/kimi
```

## Architecture

Single Gradle module, Kotlin (JVM toolchain 21), Gradle 9.2.1 wrapper. All sources under `src/main/kotlin/com/kimigui/` (~1,700 LOC).

### Core Layer (`acp/`)

- **`KimiAcpService.kt`** — Project-level service owning the `kimi acp` subprocess and ACP connection. Handles respawn, session management (new/load/list), prompt streaming, cancellation, and event fan-out.
- **`KimiSessionOps.kt`** — `ClientSessionOperations` implementation: serves agent's file read/write requests (with VFS refresh), session notifications, and permission requests.

### UI Layer (`ui/`)

- **`KimiToolWindowFactory.kt`** — Tool window with four tabs: Chat, Skills, MCP, Rules.
- **`ChatPanel.kt`** — Chat tab orchestration: message list, streaming events, tool-call fan-out, `@file` mentions, permission prompts.
- **`chat/ComposerPanel.kt`** — Bottom composer with mode/model dropdowns, file context chips, context-usage ring, send/stop buttons.
- **`chat/MessageViews.kt`** — Message bubbles: user (rounded, tinted), assistant (flat, full-width), both with copy button.
- **`chat/ToolCallView.kt`** — Tool call rows with status icons, expandable detail, inline diff buttons.
- **`chat/CompletionPopup.kt`** — Input completion: `/` for commands, `@` for project files.
- **`chat/EditsPopup.kt`** — Edits-review popup: lists AI-modified files with open/diff/revert actions.
- **`chat/ImageAttachments.kt`** — Image attachments as base64 PNG content blocks.
- **`MarkdownRenderer.kt`** — flexmark → HTML for Swing `JEditorPane` with IDE-aware colors.
- **`PermissionPrompter.kt`** — Modal approval dialog for tool-call permissions.

### Configuration (`settings/`, `mcp/`, `skill/`, `rule/`)

- **`KimiSettings.kt`** — App-level setting for `kimi` executable path. Auto-detection order: `~/.kimi-code/bin/kimi`, `/usr/local/bin/kimi`, `/opt/homebrew/bin/kimi`, `which kimi`.
- **`McpConfigStore.kt`** — Edits user/project `mcp.json`; preserves unknown JSON fields.
- **`McpImporter.kt`** — Imports MCP servers from Claude Code, Cursor, Trae, VS Code, Windsurf configs.
- **`SkillScanner.kt`** — Scans skill directories (project: `.kimi-code/skills`, `.agents/skills`; user: `$KIMI_CODE_HOME/skills` or `~/.kimi-code/skills`, `~/.agents/skills`). Skills disabled by renaming `SKILL.md` ↔ `SKILL.md.disabled`.
- **`RuleScanner.kt`** — Scans AGENTS.md rule files (user: `~/.kimi-code/AGENTS.md`, `~/.agents/AGENTS.md`; project: `.kimi-code/AGENTS.md`, `AGENTS.md`).

## Key Conventions

- **Threading**: All ACP calls run on `CoroutineScope(SupervisorJob() + Dispatchers.IO)`. UI callbacks re-dispatched to EDT via `invokeLater`. Never call ACP suspend functions on EDT, never touch Swing components off EDT.
- **UI**: Swing (not Compose) with IntelliJ UI helpers (`JBTextArea`, `JBColor`, `JBUI`, `FormBuilder`).
- **Services**: IntelliJ pattern — `@Service` + companion `getInstance()`.
- **Paths**: Kimi-related paths respect `KIMI_CODE_HOME` env var, defaulting to `~/.kimi-code`.
- **Code style**: Plain Kotlin, small focused classes, doc comment at top of each class. Comments in English.

## Testing

Only one test: `AcpSmokeTest` — end-to-end integration test against the real CLI. Environment-dependent (requires logged-in kimi CLI). For daily development, use `./gradlew compileKotlin` + `runIde`.

## IDE Configuration

Plugin targets Android Studio / IntelliJ IDEA 2025.3+ (`sinceBuild = "253"`). IDE referenced locally as `/Applications/Android Studio.app` in `build.gradle.kts` — change this path on different machines.
