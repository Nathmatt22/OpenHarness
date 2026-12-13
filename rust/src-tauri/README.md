# OpenHarness desktop shell (Tauri 2)

Rust window around `openharness-core`; the interface is the Vite app in
`../../ui/`.

## State on disk

- `openharness.sqlite` in the OS app-data directory (same schema as the
  Electron release).
- `secrets.json` next to it: API keys only, owner-only permissions, never sent
  to the webview and never written in the database.
- `mcp.json` next to it: MCP servers (name → command/args/env or url/headers).
- `vm/vm-environments/<id>/`: one folder per team virtual machine.

## Run

```sh
# Linux system packages (needed to build WebKitGTK):
#   libwebkit2gtk-4.1-dev libgtk-3-dev librsvg2-dev patchelf
# macOS: Xcode command line tools.
# Windows: WebView2 (already installed on 10/11), Visual Studio Build Tools with
#   "Desktop development with C++", and NASM (`winget install --id NASM.NASM`)
#   for the TLS crate. Then run `.\run-windows.ps1` in this folder.

npm --prefix ../../ui install
cd rust/src-tauri && cargo run          # uses ../../ui/dist
cd rust/src-tauri && cargo tauri dev    # live Vite dev server on :5174
```

`icons/icon.ico` is required by the Windows build (executable icon); it is also
listed in `bundle.icon`.

`cargo run` compiles `../../ui/dist` into the binary, so run
`npm --prefix ../../ui run build` first. `cargo tauri dev` runs
`beforeDevCommand` for you.

## Commands

Arguments use camelCase keys in the webview; the Rust parameters are snake_case.
`→` shows the payload returned to the caller.

| Command | Arguments | Returns |
| --- | --- | --- |
| `init_app` | — | `{version, database, connections}` |
| `get_setting` | `key` | `string \| null` |
| `set_setting` | `key`, `value` | — |
| `list_connections` | — | `Connection[]` (never the key) |
| `save_connection` | `connection` (`id?`, `name`, `type`, `baseUrl?`, `model`, `apiKey?`) | `Connection` |
| `delete_connection` | `id` | — |
| `test_connection` | `connection` | — |
| `list_agents` | — | `Agent[]` |
| `save_agent` | `agent` | `Agent` |
| `delete_agent` | `id` | — |
| `create_conversation` | `title?`, `agentId?`, `connectionId?` | `Conversation` |
| `list_conversations` | — | `Conversation[]` |
| `conversation_messages` | `id` | `Message[]` |
| `rename_conversation` | `id`, `title` | — |
| `delete_conversation` | `id` | — |
| `set_conversation_project` | `id`, `path` | — |
| `pick_project_folder` | — | `string \| null` |
| `list_checkpoints` | `conversationId` | `Checkpoint[]` |
| `revert_checkpoint` | `id` | number of restored files |
| `send_chat` | `conversationId`, `connectionId?`, `content` | `TokenUsage` |
| `stop_chat` | `conversationId` | `boolean` |
| `list_teams` | — | `Team[]` |
| `save_team` | `team` (`name`, `agentIds`, `folders`, `allowRun`, `virtualMachineId?`, `vmAllowRun`) | `Team` |
| `delete_team` | `id` | `boolean` |
| `start_mission` | `teamId`, `title?`, `task` | — (id arrives in `mission:event`) |
| `stop_mission` | `missionId` | `boolean` |
| `list_missions` | `teamId` | `Mission[]` (this session, see gaps) |
| `mission_events` | `missionId` | `MissionEvent[]` |
| `teamchat_create` | `teamId` | `TeamThread` |
| `teamchat_list` | `teamId` | `TeamThread[]` |
| `teamchat_messages` | `threadId` | `ThreadMessage[]` |
| `teamchat_send` | `threadId`, `message` | last answer |
| `teamchat_stop` | `threadId` | `boolean` |
| `vme_create` | `name`, `teamId?` | `Machine` |
| `vme_list` | — | `Machine[]` |
| `vme_delete` | `id` | `boolean` |
| `vme_files` | `id` | `MachineEntry[]` |
| `mcp_list` | — | `McpServerStatus[]` |
| `mcp_save` | `server` (`name` + command/args/env/cwd or url/headers) | — |
| `mcp_delete` | `name` | — |
| `mcp_connect` | `name` | — |
| `mcp_disconnect` | `name` | — |
| `mcp_status` | — | `McpServerStatus[]` |
| `skills_list` | `project?` | `SkillMeta[]` |
| `skills_read` | `name`, `project?` | `SkillBody` |
| `skills_reload` | `project?` | `SkillMeta[]` |
| `search_config` | — | `{providers, provider, hasKey}` |
| `search_save` | `config` (`provider?`, `apiKey?`, `clearKey`) | `{providers, provider, hasKey}` |
| `search_test` | `provider?` | rendered results |
| `automations_list` | — | `Automation[]` |
| `automations_save` | `automation` | `Automation` |
| `automations_delete` | `id` | — |
| `automations_runs` | `id` | `AutomationRun[]` |
| `automations_run` | `id` | `AutomationRun` |
| `approval_respond` | `id`, `approved` | `boolean` |
| `search_project` | `query`, `projectPath?` | `SearchHit[]` |

## Events

| Event | Payload | When |
| --- | --- | --- |
| `chat:delta` | `{conversationId, text}` | streamed answer text |
| `chat:thinking` | `{conversationId, text}` | reasoning text |
| `chat:tool` | `{conversationId, name, state: "running" \| "done" \| "failed", output?, isError?}` | one tool call |
| `chat:done` | `{conversationId, text, usage}` | turn finished |
| `chat:error` | `{conversationId, message}` | provider or turn failure |
| `mission:event` | `{missionId, agentId, content}` | mission step, streamed text, or error |
| `mission:done` | `{missionId, status}` | `completed`, `failed`, `cancelled` |
| `teamchat:turn` | `{threadId, agentId, text}` | one participant's streamed or final answer |
| `approval:request` | `{id, tool, detail, reason}` | a destructive call waits for the user |

## Settings used by the engine

| Key | Values | Effect |
| --- | --- | --- |
| `sandbox_mode` | `off` (default), `auto`, `strict` | OS confinement of `run_command` |
| `allowed_tools` | comma list (`delete_path,git_commit,run_command`) | destructive calls that never ask |
| `chat.connectionId` | connection id | provider used by missions, team chat and automations |

## Gaps

- **Compiled, never launched.** CI builds this shell on `windows-latest` (job
  `rust` in `../../.github/workflows/ci.yml`) and uploads
  `OpenHarness-rust-desktop`. No window has opened yet, so the first launch is
  still a test.
- `list_missions` only returns missions started in the current session: the
  engine has no list query per team yet (only `mission(id)`).
- The automation scheduler (a timer calling `automations_run` for due rows) and
  the artifact preview are not wired to the UI yet.
- The agent browser needs a WebSocket CDP client; the engine exposes the tab
  lifecycle over HTTP and reports the rest as not wired.
