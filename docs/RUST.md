# Rust port

The desktop product is rebuilt on Rust. The Electron app in `electron/` and
`src/` keeps working until the port replaces it. This document records what is
ported, what behaves differently and what is still missing.

## Layout

```
rust/
  Cargo.toml                    workspace (portable engine only)
  crates/openharness-core/      the engine: no windowing, no IPC
  crates/openharness-ffi/       C ABI for the Android app (detached crate)
  src-tauri/                    Tauri 2 shell (56 commands, 13 events)
ui/                             new React frontend (Vite)
```

`src-tauri` and `openharness-ffi` are detached from the workspace on purpose:
the shell links WebKitGTK on Linux, so `cargo test` at `rust/` builds only the
portable engine.

## Ported

| Area | Module |
| --- | --- |
| Anthropic Messages + OpenAI-compatible streaming, tools, thinking, usage | `providers`, `sse` |
| SQLite schema, migrations, settings, connections, conversations, messages | `db` |
| Ten built-in agents, custom agents | `agents` |
| Coding tools + path confinement + checkpoints | `tools`, `checkpoints` |
| Agent loop with native tool calls and cancellation | `agent` |
| Teams, folder flags, capability rules | `teams`, `capabilities` |
| Missions (sequential participants), team chat, delegation | `mission`, `teamchat`, `delegation` |
| Marker-driven team workspace (`READ:`/`WRITE:`/`RUN:` …) | `workspace` |
| Team virtual machines (provisioning, confined files, web desktop) | `vm` |
| MCP over stdio and HTTP/SSE | `mcp`, `mcp_http` |
| Web page fetch, web search providers, skills | `web`, `search`, `skills` |
| Automations: schedules, next run, run history | `automations` |
| Project index (`search_project`) and history compaction | `project_index`, `compaction` |
| Approval gate for destructive calls | `approvals` |
| OS sandbox plans (bubblewrap, sandbox-exec) | `sandbox` |
| Artifacts extraction/validation, update checks and download | `artifacts`, `updater` |
| Agent browser session (tabs, snapshots, challenge detection) | `browser`, `browser_utils` |
| Android engine boundary (JSON over a C ABI) | `openharness-ffi` |

Approvals and the OS sandbox are wired into `run_command`, `delete_path` and
`git_commit`: a destructive call waits for the user, and `run_command` runs
through the sandbox plan of the `sandbox_mode` setting.

## Design decisions

- **One engine crate, no framework inside.** Tauri only translates commands to
  calls, which keeps the engine testable and lets the mobile FFI layer reuse it.
- **Tool results stay in the provider history.** The loop appends assistant tool
  calls plus one user message holding the results, like the Electron build.
- **Policy refusals are values, not panics.** A refused path or capability comes
  back as a tool error with a French message; the turn continues.
- **Checkpoints are snapshots, not diffs.** A file is copied before its first
  write in a turn; reverting rewrites it, so no patch can fail to apply.
- **Each module owns its schema additions** through `CREATE TABLE IF NOT EXISTS`
  and guarded `ALTER TABLE`, so a module can be added without touching `db.rs`.

## Known gaps

- **The Tauri shell compiles, but has never been run.** This container has no
  GTK/WebKit, so the build happens in CI: the `rust` job of
  `.github/workflows/ci.yml` compiles it on `windows-latest` and uploads
  `OpenHarness-rust-desktop` (the `.exe` with the frontend embedded). No window
  has opened yet, no provider has been called: the first launch is the Windows
  test below.
- **Browser automation cannot read a page.** The CDP transport only speaks the
  DevTools HTTP API (tab lifecycle). `Runtime.evaluate`, `Input.*` and
  screenshots need a WebSocket client that is not a dependency; those calls
  return a clear "Transport CDP non câblé" error.
- **No automation timer in the shell.** The engine computes due runs; nothing
  schedules them yet.
- **Mission listing is session-scoped in the shell.** The engine has no
  `missions_by_team` query yet.
- **API keys live in `secrets.json` (0600)**, weaker than Electron
  `safeStorage`. The `SecretStore` trait keeps a keychain swap local.
- **No Android build here.** `openharness-ffi` is tested and built for the host
  only; the `.so` per ABI needs the NDK (`cargo ndk`, see `docs/MOBILE.md`).

## Mobile

The Kotlin app in `mobile/` keeps its Compose UI. A Compose screen cannot be
"ported" to Rust without replacing the UI toolkit, which is a redesign, not a
port. What moves is the duplicated engine: `openharness-ffi` exposes init,
agents, connections, conversations, messages, chat turns and automations over a
JSON C ABI. See [MOBILE.md](MOBILE.md) for the Kotlin side, the library loading
and the NDK build.

## Commands

```sh
cd rust && cargo test                                   # engine (231 tests)
cd rust/crates/openharness-ffi && cargo test            # mobile boundary (7 tests)
cd rust/src-tauri && cargo run                          # needs WebKitGTK + GTK
cd ui && npm install && npm run build                   # frontend
cd ui && npm run dev                                    # frontend alone, mock backend
```

### Windows

Install these first:

1. Rust with the MSVC toolchain (`rustup default stable-msvc`).
2. Visual Studio Build Tools with the workload "Desktop development with C++"
   (it provides `link.exe`). WebView2 is already on Windows 10 and 11.
3. NASM: `winget install --id NASM.NASM`, then open a new terminal. The TLS
   crate (`ring`) needs it; without it the build says `failed to find tool
   nasm`.
4. Node 20 or newer for the interface.

Then, in `rust/src-tauri`:

```powershell
.\run-windows.ps1
```

That script installs the front dependencies, builds `ui/dist`, then runs
`cargo run`. The same steps by hand:

```powershell
npm --prefix ..\..\ui install
npm --prefix ..\..\ui run build
cargo run
```

`cargo tauri dev` (after `cargo install tauri-cli`) builds the frontend and
serves it on port 5174 for live reload.

You can also skip the compile: CI builds the same binary on every push. Open
Actions → CI → the newest run → Artifacts → `OpenHarness-rust-desktop`, and
unzip `openharness-desktop.exe`.

State on Windows lives in `%APPDATA%\io.openharness.desktop\`:
`openharness.sqlite`, `secrets.json` (API keys), `mcp.json`, `vm\`.

Two Windows differences:

- **No OS sandbox.** `sandbox_mode` = `strict` is refused. `auto` and `off` run
  the command through `cmd /C` and say so in the tool result.
- **Shell commands are `cmd` commands.** `dir`, `type` and
  `powershell -Command ...` work; `ls` and `cat` only if they are on `PATH`.

## Frontend

`ui/` is the new React frontend: conversations and streaming chat, settings
(connections, language, checkpoints), agents, teams and missions, automations,
MCP servers and skills. Without Tauri it runs on `ui/src/mock.ts`, which fakes
the backend so the interface can be reviewed in a browser.
