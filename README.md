# Kimi Code GUI

An IntelliJ Platform / Android Studio plugin that gives [Kimi Code](https://www.kimi.com/code) a native GUI panel.

It launches `kimi acp` in the background and speaks the Agent Client Protocol (ACP), so you can chat, approve tool calls, manage sessions, skills and MCP servers without leaving the IDE.

## Features

- Chat tool window on the right side with streaming Markdown output
- Tool call status, inline file diffs and permission prompts
- Session list with new / load / switch support and mode/model dropdowns
- Editor actions to send the current selection or file as context
- Skills tab: list, enable/disable, create and open `SKILL.md`
- MCP tab: manage `~/.kimi-code/mcp.json` and `.kimi-code/mcp.json`

## Requirements

- Android Studio 2025.3+ or IntelliJ IDEA 2025.3+
- JDK 21 (the JBR bundled with the IDE is fine)
- [kimi-code CLI](https://www.kimi.com/code) installed and logged in

## Build

```bash
./gradlew buildPlugin
```

The plugin zip is written to `build/distributions/kimi-gui-0.1.0.zip`.

## Run in a development IDE

```bash
./gradlew runIde
```

This starts the local Android Studio installation (`/Applications/Android Studio.app`) with the plugin loaded.

## Run the smoke test

The smoke test spawns the real `kimi acp` process and verifies initialize / session / prompt flow:

```bash
./gradlew test --tests 'com.kimigui.AcpSmokeTest'
```

## Install

1. In Android Studio, open **Settings → Plugins → ⚙️ → Install Plugin from Disk…**
2. Select `build/distributions/kimi-gui-0.1.0.zip`
3. Restart the IDE
4. Open the **Kimi** tool window (right side), ensure the `kimi` executable is found under **Settings → Tools → Kimi Code**, and start chatting.

## Usage notes

- The plugin looks for `kimi` in `~/.kimi-code/bin/kimi`, Homebrew paths, and `$PATH`. You can override it in the settings page.
- The first message in a project creates a new session automatically.
- Right-click selected code and choose **Send to Kimi** to quote it in the chat input.
- Changes in the MCP tab only take effect for the next session.
