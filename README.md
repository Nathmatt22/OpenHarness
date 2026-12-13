# OpenHarness

**One Platform. Multiple AI Agents.** Open-source AI Agent Desktop Platform.

OpenHarness is an Electron desktop application for individual AI-agent conversations and persisted, sequential team missions. Provider calls run in the Electron main process; conversations and mission events are stored locally in SQLite.

The same product is also available as a **native Android app** ([mobile/](mobile/README.md)), built with
Kotlin and Jetpack Compose. It ships the same agents, providers, streaming chat, sequential team
missions and read-only assigned folders. `.github/workflows/android.yml` compiles its debug and
release APKs on every push under `mobile/`.

## Requirements

- Node.js 20 or later and npm.
- Windows, Linux, or macOS for development. Native installers should be built on their target OS.
- A provider API key (OpenAI API billing is separate from ChatGPT subscriptions). Custom OpenAI-compatible endpoints such as Ollama can omit a key.

## Development

```sh
npm install
npm run dev
```

Configure providers in Paramètres. The Claude and OpenAI connectors use their official endpoints (`api.anthropic.com`, `api.openai.com`) — you only enter the API key and model. Custom connections are OpenAI-compatible Chat Completions with a user-supplied Base URL, for example `http://localhost:11434/v1` or `https://api.deepseek.com/v1`.

## Build and tests

```sh
npm test
npm run typecheck
npm run build
npm run build:win
npm run build:linux
npm run build:android
```

Windows and Linux packaging should be run on their respective OS; the native Android edition builds anywhere (JDK 17 + Android SDK, `mobile/`). Release artifacts are placed in `release/` (desktop) and `mobile/app/build/outputs/apk/` (APKs). A successful source build does not establish that all installers have been produced; confirm artifacts on each target runner.

The Windows setup (`OpenHarness-Setup.exe`) is an assisted NSIS installer: it asks for the interface language (French/English, defaulting to the OS language), shows the license, lets the user pick per-user or per-machine installation with the installation directory, and can launch the app at the end. The application itself is bilingual with a language switch in Settings; the choice is stored locally and the OS language is used as the initial default.

## Current scope

Included: isolated Electron renderer, validated IPC allowlist, local SQLite, OS-protected API keys, Anthropic and OpenAI-compatible streaming, ten built-in agents, custom agent creation, conversation history, saved teams, sequential real-provider team missions, real-time shared team chats (every agent answers in one persisted thread), mission events, cancellation plumbing, per-team assigned folders with per-folder read/write capabilities during missions and team chats (`READ:`/`WRITE:`/`MKDIR:`/`DELETE:` request cycle with symlink-safe path confinement), optional application launching (`RUN:`/`RUN_WAIT:`) gated by a team-level switch, and **team virtual environments**: an isolated per-team virtual PC (`VM_LS:`/`VM_READ:`/`VM_WRITE:`/`VM_MKDIR:`/`VM_DELETE:` plus `VM_RUN:`/`VM_RUN_WAIT:` behind a team toggle) with an openable web desktop and a host-restricted machine browser window. The same product also ships as a native Android app (`mobile/`).

Desktop updates are checked from this repository's GitHub releases (Paramètres → Mises à jour): the app downloads the installer matching the platform and architecture (Windows setup, Linux AppImage, macOS dmg) and hands it to the system.

The desktop chat is a **coding agent**: open a project folder per conversation and the agent works in it with native tool calling (Claude and OpenAI) — `list_dir`, `read_file` with line ranges, `grep`, `glob`, `edit_file` (exact-snippet patch), `write_file`, `run_command`, `git_status`/`git_diff`/`git_commit`, `update_plan`, `remember` and `delegate_task` for a fresh-context sub-agent. Project `AGENTS.md`/`CLAUDE.md`/`.openharness/rules.md` and a memory file are part of the prompt, every modified file is snapshotted per turn (restore a whole turn from the chat), and an optional verification command is run after edits. Web search uses DuckDuckGo/Wikipedia by default, or Brave/Tavily/Exa/Serper with a key stored encrypted in Settings → Recherche web. A real **agent browser** (`browser_open`, `browser_click`, `browser_type`, `browser_scroll`, `browser_screenshot`) navigates live pages in an isolated Chromium session and sends screenshots to the model for vision; when a captcha or anti-bot check appears the window is shown and a banner asks the user to solve it, then the agent resumes. Commands can run inside an OS sandbox (bubblewrap/sandbox-exec) and sensitive actions (destructive shell, deletions, commits) can require chat approval. A bounded project index powers `search_project`, a headless CLI (`openharness "…" --project .`) reuses the tool loop without Electron, MCP supports HTTP/SSE as well as stdio, and Settings shows local token usage plus a one-click diagnostic export and an AI debug analysis. See [docs/AGENT.md](docs/AGENT.md).

Not yet implemented: MCP servers over HTTP/SSE (stdio only), a headless/CLI mode, an OS-level sandbox for commands, parallel sub-agent scheduling, per-agent model routing, human approval gates, macOS notarization, and comprehensive end-to-end provider tests. The team workflow is sequential delegation, not a fully autonomous task-planning graph. No provider calls are mocked in the application.

## UI

Three interface identities — OpenHarness, Claude and GPT — each in dark and light, plus an AMOLED switch (absolute black or pure white surfaces), with a shared token system (`src/ui/style.css`). The Android edition offers the same set. Papicons render through a single mapping component (`src/ui/icons.tsx`); the Electron application menu is removed for a clean desktop frame. App icons are generated by `build/make-icons.py` into `build/icon/` and referenced by electron-builder for Windows and Linux.

## Security notes

Renderer has `contextIsolation`, `sandbox`, and `nodeIntegration: false`; preload exposes an allowlisted IPC interface. API secrets use Electron `safeStorage` and are not returned to the renderer. Never load untrusted remote content into the privileged app. Network access is needed for remote providers. Review and configure operating-system protections before using production credentials.

## Rust port

The desktop product is rebuilt on Rust: a portable engine crate
(`rust/crates/openharness-core`), a Tauri 2 shell (`rust/src-tauri`), a new
React frontend (`ui/`) and a C ABI for the Android app
(`rust/crates/openharness-ffi`). The engine is tested with
`cd rust && cargo test`; the frontend builds with
`cd ui && npm install && npm run build`. See [docs/RUST.md](docs/RUST.md) for
what is ported and what is still missing, and [docs/MOBILE.md](docs/MOBILE.md)
for the Android side. The Electron app above keeps working until the port
replaces it.

## Project docs

- [CONTRIBUTING.md](CONTRIBUTING.md)
- [docs/RUST.md](docs/RUST.md) — port Rust (état, périmètre, commandes)
- [docs/MOBILE.md](docs/MOBILE.md) — moteur Rust dans l'app Android (ABI C)
- [CHANGELOG.md](CHANGELOG.md)
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)
- [docs/PROVIDERS.md](docs/PROVIDERS.md)
- [docs/AGENTS.md](docs/AGENTS.md)
- [docs/ORCHESTRATOR.md](docs/ORCHESTRATOR.md)
- [docs/VME.md](docs/VME.md) — environnements virtuels d'équipe (PC virtuel)
- [docs/AGENT.md](docs/AGENT.md) — agent de code : projet, outils, checkpoints, recherche web
- [mobile/README.md](mobile/README.md) — édition Android native (Kotlin + Compose)

## License

MIT. See [LICENSE](LICENSE).
