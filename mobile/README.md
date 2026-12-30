# OpenHarness for Android

The native mobile edition of [OpenHarness](../README.md) — **One Platform. Multiple AI Agents.**
Same product, rebuilt in Kotlin + Jetpack Compose, with the desktop application kept intact in the
repository root.

## What it does

- **Ten built-in agents** plus custom agents with their own system instructions.
- **Provider connections** for Claude (Anthropic), OpenAI and any OpenAI-compatible endpoint
  (Ollama, DeepSeek, LocalAI…).
- **Real streaming** chat over Server-Sent Events, with a working Stop button.
- **Sequential team missions**: every agent on the team is actually invoked, in order, with the
  previous results folded into the next prompt.
- **Read-only assigned folders** using the Storage Access Framework, with the `READ: <file>` request
  cycle, exactly like the desktop orchestrator.
- **Remote mode**: another device on the same Wi‑Fi drives the conversation — send messages, stop a
  generation, switch conversations — after pairing with the 6-digit code shown on the phone. The app
  carries the client itself (address + code, then the peer's chat opens in-app); a small web client
  stays available for a computer.
- **Automatic model mode**: asks the configured API for its model list and picks the strongest
  general-purpose chat model, falling back to the configured Model ID when the list is unavailable.
- **AI vector designs**: ask for a logo or an illustration and the agent answers with a structured
  `.ohdesign.json` document (```` ```ohdesign ```` block). In-app editor: select and drag elements,
  change colour or text, delete, then export the project file, SVG or transparent PNG through the
  Android share sheet. Same format as the desktop edition — see [docs/DESIGN.md](../docs/DESIGN.md).
- **Material You by default**: Material 3 surfaces, pills, tonal cards and 28 dp dialogs across every
  screen, with dynamic wallpaper colours on Android 12+ and a Material 3 baseline palette otherwise.
  Three more interface themes come with dark and light variants: OpenHarness, **Claude**
  (charcoal/oat, terracotta accent, serif titles) and **GPT** (ChatGPT neutrals and green), plus an
  **AMOLED switch** (absolute black or pure white surfaces) and animated thinking dots with rotating
  status lines while a model is working — the same theme set as the desktop edition.
- **Editable connections and teams**: reopen an existing API connection or team in its form and
  update it in place; a blank API key keeps the stored one.
- **Native mobile integrations (no MCP)**: Google Calendar and Gmail connect directly with OAuth 2.0
  + PKCE from Settings, with a loopback redirect handled on the phone and tokens sealed by Android
  Keystore. The agent gets dedicated tools (`list_events`, `search_events`, `create_event` for the
  calendar; `inbox`, `search`, `read`, `send` for Gmail), and sending mail requires an explicit
  confirmation. The provider registry (`net/NativeIntegrations.kt`) makes new services easy to add;
  see [docs/ANDROID-INTEGRATIONS.md](../docs/ANDROID-INTEGRATIONS.md) for the Google Cloud setup.
  GitHub (personal access token), Stack Overflow, legacy Gmail (IMAP/SMTP app password) and HTTP
  **MCP** servers remain available. Enabled tools are advertised to the agents, which call them with
  `MTOOL: <integration>.<tool> | {json}` and get the real result back (up to three rounds per message).
- **24/7 agents**: recurring tasks run in the background through WorkManager (even with the app
  closed), store their last result and notify when allowed. Android gives no permanent process: the
  cadence is 15 minutes at best and Doze may delay it.
- **In-app updates**: Settings asks this repository's latest release, compares it with the running
  build, downloads `OpenHarness-release.apk` and hands it to the Android installer — no store, no
  browser. The APK is signed with the key committed in `mobile/keystore`, so it installs over the
  existing app and keeps every setting.
- Dark and light themes, French and English interface.

Nothing is mocked: every response comes from a real provider call.

## Build

Requires JDK 17 and the Android SDK.

```bash
cd mobile
./gradlew assembleDebug        # debug APK
./gradlew assembleRelease      # release APK, signed with mobile/keystore
```

APKs land in `app/build/outputs/apk/`.

## Signing and updates

`mobile/keystore/openharness-release.jks` (alias, store and key password `openharness`) is committed
on purpose. Android only installs an APK over an existing app when both are signed with the same
key, so the in-app updater is only possible with a stable key: a keystore generated per CI run — the
old behaviour — would force a manual uninstall for every update.

The trade-off is explicit: anyone with this repository can build an APK Android accepts as an
update. That is the price of distributing outside a store without secrets in CI; rotate the keystore
here if that ever matters more than automatic updates. If the file is missing, `assembleRelease`
falls back to the debug key so a checkout still builds.

Version bumps go through `package.json` (desktop) and `app/build.gradle.kts` (Android); the release
workflow publishes `v<version>` with the APKs and the desktop installers.

## Continuous integration

`.github/workflows/android.yml` runs on every push to `mobile/**`, on pull requests and by hand.
It compiles **both** the debug and the release APK, uploads them as artifacts, and attaches them to
the GitHub release when a `v*` tag is pushed.

## Architecture

| Desktop (Electron)              | Android                                  |
| ------------------------------- | ---------------------------------------- |
| `electron/main.ts` IPC handlers | `ui/AppViewModel.kt`                     |
| `electron/database.ts` SQLite   | `data/HarnessDb.kt`                      |
| `electron/providers.ts` SSE     | `net/Providers.kt` (OkHttp)              |
| `electron/agents.ts`            | `data/Agents.kt`                         |
| `electron/workspace.ts`         | `util/Workspace.kt` (SAF)                |
| `safeStorage`                   | `data/SecretStore.kt` (Android Keystore) |
| `src/ui/*` React                | `ui/*.kt` Compose                        |

The database schema is identical, so a desktop database can be read by the mobile app.

## Security

API keys are sealed with an AES/GCM key in the Android Keystore and never returned to the UI layer.
Folder access is confined to the SAF tree grants the user explicitly hands over; the app can never
see outside them. The app requests `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS` (optional,
for background agents) and `REQUEST_INSTALL_PACKAGES` (only used when you ask for an update).

Remote mode (port 8787) listens on local addresses only, requires the 6-digit pairing code on every
API call, never ships the code inside the served page, and never exposes provider keys to the
browser. It stops with the app and can be stopped or re-keyed from the Remote screen at any time.

Integration credentials (Google OAuth client secret and tokens, GitHub token, Gmail app password,
MCP token) use the same Keystore encryption and never enter the prompt or the UI state. Google OAuth
uses a loopback server bound to 127.0.0.1 with PKCE and a random state value; no secret is hard-coded
in the app. Sending mail is the only destructive tool and requires an explicit `confirm: true` after
the user agreed in the conversation. Background agents
run under WorkManager with the `POST_NOTIFICATIONS` permission, which the user can refuse — results
are still stored in the app.

## License

MIT. See [LICENSE](../LICENSE).
