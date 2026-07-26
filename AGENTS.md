# Kimi Code GUI — Agent Guide

## Project overview

Kimi Code GUI is an IntelliJ Platform / Android Studio plugin (id `com.kimigui`, version `0.1.0`)
that embeds the [Kimi Code](https://www.kimi.com/code) CLI in a native IDE tool window.

It spawns `kimi acp` as a background subprocess and talks to it over the Agent Client Protocol
(ACP) via the `com.agentclientprotocol:acp:0.25.0` Kotlin library (marked `@UnstableApi` in
places). Features: streaming chat with Markdown rendering, tool-call status and permission
prompts, session list / new / load / switch, mode & model dropdowns, "Send to Kimi" editor
action, a Skills tab (list / enable / disable / create / open `SKILL.md`), and an MCP tab that
edits `~/.kimi-code/mcp.json` and `.kimi-code/mcp.json`.

## Tech stack

- Kotlin (JVM toolchain 21), single Gradle module, Gradle 9.2.1 wrapper.
- `org.jetbrains.intellij.platform` Gradle plugin 2.18.1; `sinceBuild = "253"`
  (IDEA / Android Studio 2025.3+).
- Dependencies:
  - `com.agentclientprotocol:acp:0.25.0` — ACP client (kotlinx-coroutines + kotlinx-serialization + kotlinx-io based).
  - `com.vladsch.flexmark:flexmark` (+ tables, GFM strikethrough) 0.64.8 — Markdown → HTML for the chat view.
  - Gson (used by `McpConfigStore`/`McpPanel`) comes from the IntelliJ Platform.
- The IDE is referenced locally: `intellijPlatform { local("/Applications/Android Studio.app") }`
  in `build.gradle.kts`. On a different machine, change this path (or use a downloaded
  `intellijIdeaCommunity(...)` dependency).
- `buildSearchableOptions` is disabled.

## Build, run, test commands

- Build plugin zip: `./gradlew buildPlugin` → `build/distributions/kimi-gui-0.1.0.zip`.
- Run in a development IDE: `./gradlew runIde` (launches the local Android Studio with the plugin loaded).
- Compile only: `./gradlew compileKotlin`.
- Full test run: `./gradlew test`.
- Smoke test (spawns the real `kimi acp` process; requires the kimi CLI installed and logged in,
  and takes up to 180 s):
  `./gradlew test --tests 'com.kimigui.AcpSmokeTest'`
  Override the executable with `-Dkimi.path=/path/to/kimi` (default `~/.kimi-code/bin/kimi`).

## Code organization

All sources are under `src/main/kotlin/com/kimigui/` (~1,700 LOC total):

- `acp/KimiAcpService.kt` — **core**. Project-level service (`@Service(Service.Level.PROJECT)`)
  that owns the `kimi acp` subprocess and the ACP `Client`/`Protocol`/`StdioTransport` connection.
  Handles respawn when the process dies, session new/load/list, prompt streaming, cancellation,
  and fan-out of session events to listeners. `plugin.xml` registers it plus the app-level
  settings service, the tool window, the settings page, and the editor action.
- `acp/KimiSessionOps.kt` — `ClientSessionOperations` implementation: serves the agent's
  `fs/read_text_file` / `fs/write_text_file` requests (with VFS refresh after writes), session
  notifications outside active prompts, and permission requests (delegated to the UI).
- `settings/KimiSettings.kt` + `KimiSettingsConfigurable.kt` — persisted app-level setting for
  the `kimi` executable path (`kimi-gui.xml`); auto-detection checks `~/.kimi-code/bin/kimi`,
  `/usr/local/bin/kimi`, `/opt/homebrew/bin/kimi`, then `which kimi`.
- `ui/KimiToolWindowFactory.kt` — "kc-gui" tool window (right anchor) with five tabs: Chat, Skills, MCP, Rules, Hooks.
- `ui/ChatPanel.kt` — chat tab orchestration: message list (a `Scrollable` panel that tracks
  the viewport width; each message hugs its own content height), streaming events, tool-call
  fan-out, `@file` mentions sent as `resource_link` blocks, permission prompts. The transcript
  and the composer sit in a vertical `JBSplitter` (thin IDE-native divider), so their sizes
  are adjustable by dragging.
- `ui/SessionToolbar.kt` — top bar: session picker, reload, "New Session" only.
- `ui/chat/MessageViews.kt` — message bubbles: user (rounded, tinted), assistant (flat,
  full-width), both with a copy button; `ThoughtView` renders thinking inside a collapsed
  `CollapsibleSection`; `StreamingMessageView` for growing markdown.
- `ui/chat/ToolCallView.kt` — one row per tool call: status icon + kind + title at normal
  font size, expandable detail, inline diff buttons.
- `ui/chat/CompletionPopup.kt` — input completion: `/` offers the agent's
  `available_commands_update` list (static fallback until it arrives), `@` offers project
  files (cached walk, excludes build/VCS dirs).
- `ui/chat/EditsPopup.kt` — edits-review popup opened from the status bar's Edits segment:
  lists every AI-modified file (A/M badge, +/- counts, open / diff / revert per file) with
  "Discard All" (restores original content, deletes added files) and "Keep All" (clears the
  list, keeps changes). `ChatPanel` tracks `FileEdit` per path and keeps the earliest
  `oldText` so revert restores the original file even after multiple edits. The same file
  also hosts `ListPopup`, the generic status-list popup used for the Tasks / Subagents
  segments and the "no edits yet" hint.
- `ui/chat/ImageAttachments.kt` — image attachments: `AttachmentsPanel` shows pasted/dropped
  images as thumbnails above the input (click for a large preview dialog, × to remove);
  sending encodes them as base64 PNG `image` content blocks (kimi acp advertises
  `promptCapabilities.image`). Paste/drop is handled by a `TransferHandler` on the input
  that falls back to plain-text paste for non-image data.
- `ui/chat/ComposerPanel.kt` — bottom composer: status strip (running task / subagent count /
  last modified file), text input, and a bottom bar with the model/thinking/mode dropdowns
  (driven by the agent's `configOptions`, each with a distinct icon; note "model" contains
  "mode" as a substring, so icon matching checks "model" first), persistent File Context
  chips (files/dirs attached to every
  prompt until removed), context-usage ring, and send/stop.
  The Optimize pill (next to File Context) opens `PromptOptimizeDialog`: the draft on top,
  the AI rewrite (editable) below; "Use" replaces the input. The rewrite runs on a
  throwaway session via `KimiAcpService.optimizePrompt`, so it never pollutes the
  current conversation (launch the coroutine BEFORE `dialog.show()` — the dialog is modal).
  kimi acp does not stream `usage_update`, so the ring is fed by silently querying `/usage`
  after each turn (`KimiAcpService.queryAgentText`) and parsing "Context: used / size" from
  the reply. `/clear` and `/new` are intercepted locally in `ChatPanel.send` (kimi's ACP layer
  replies "Unknown ACP command" to them — verified by probing the CLI).
- `ui/MarkdownRenderer.kt` — flexmark → small HTML for Swing `JEditorPane`, with IDE-aware colors.
- `ui/PermissionPrompter.kt` — modal approval dialog for `session/request_permission`.
- `ui/SkillsPanel.kt` + `skill/SkillScanner.kt` — scans skill directories
  (project: `.kimi-code/skills`, `.agents/skills`; user: `$KIMI_CODE_HOME/skills` or
  `~/.kimi-code/skills`, `~/.agents/skills`). Skills are disabled by renaming
  `SKILL.md` ↔ `SKILL.md.disabled`.
- `ui/McpPanel.kt` + `mcp/McpConfigStore.kt` — edits user/project `mcp.json`; unknown JSON
  fields are preserved by mutating the raw tree. Changes take effect on the next session only.
  `mcp/McpImporter.kt` + the panel's Import button one-click import servers from other tools'
  configs (Claude Code `~/.claude.json`, Cursor `~/.cursor/mcp.json`, Trae `~/.trae/mcp.json`,
  VS Code `~/Library/Application Support/Code/User/mcp.json`, Windsurf
  `~/.codeium/windsurf/mcp_config.json`), normalized into kimi's `mcpServers` shape.
- `ui/RulePanel.kt` + `rule/RuleScanner.kt` — manages AGENTS.md rule files at user and project
  levels as a card list (scope filter tabs with counts, search, expandable cards with
  open-in-editor / delete actions). User-level: `~/.kimi-code/AGENTS.md`, `~/.agents/AGENTS.md`.
  Project-level: `.kimi-code/AGENTS.md`, `AGENTS.md`.
- `ui/HooksPanel.kt` + `hook/HookConfigStore.kt` — manages the `[[hooks]]` array in
  `$KIMI_CODE_HOME/config.toml` (table + add/edit/delete dialog; event combo lists the 16
  documented events, matcher/timeout optional). The store parses only `[[hooks]]` blocks and
  re-serializes them at the end of the file, preserving all other config lines verbatim.
  Changes take effect in new sessions.
- `actions/SendSelectionToKimiAction.kt` — editor popup action that quotes the selection into
  the chat input.
- `src/test/kotlin/com/kimigui/AcpSmokeTest.kt` — the only test (see above).

## Conventions and threading rules

- **Threading is the main correctness concern** (documented in `KimiAcpService`'s KDoc):
  all ACP calls run on the service's `CoroutineScope(SupervisorJob() + Dispatchers.IO)`;
  UI callbacks are re-dispatched to the EDT via `ApplicationManager.getApplication().invokeLater`.
  Keep this split when adding features — never call ACP suspend functions on the EDT, and never
  touch Swing components off the EDT.
- Swing (not Compose) UI built with IntelliJ UI helpers (`JBTextArea`, `JBColor`, `JBUI`, `FormBuilder`).
- Services follow the IntelliJ pattern: `@Service` + companion `getInstance()`.
- Kimi-related paths respect the `KIMI_CODE_HOME` environment variable, defaulting to `~/.kimi-code`.
- Code comments and documentation are in English; keep new comments in English.
- Style: plain Kotlin, small focused classes, doc comment at the top of each class.

## Testing strategy

There is no unit-test suite. The single `AcpSmokeTest` is an end-to-end integration test against
the real CLI, so it is environment-dependent — don't treat its failure in CI-like environments
without a logged-in kimi CLI as a regression. For day-to-day verification, `./gradlew compileKotlin`
plus `runIde` is the practical loop.

## Security considerations

- The plugin runs `kimi acp` with the IDE user's privileges and grants the agent
  `readTextFile`/`writeTextFile` file-system capability — the agent can read and write files
  under the project directory through `KimiSessionOps`. Writes refresh the IDE VFS afterwards.
- Tool-call approval is interactive: `PermissionPrompter` blocks the agent on a modal dialog;
  dismissing the dialog cancels the operation.
- Do not log secrets: the kimi process's stderr is drained into the IDE log.
