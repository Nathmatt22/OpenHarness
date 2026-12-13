# Android app and the Rust engine

The Android app in `mobile/` is Kotlin + Jetpack Compose. Its data layer
(`HarnessDb`, `Models`, `Providers`, `Agents`, `Automations`, `SecretStore`)
duplicates the desktop engine. `rust/crates/openharness-ffi` exposes the Rust
engine over a small C ABI so the app can call one implementation instead of two.

## What moves to Rust, and what does not

Moved (already implemented and tested):

- SQLite storage: connections, agents, conversations, messages, settings.
- Providers: Anthropic Messages and OpenAI-compatible Chat Completions, with
  streaming, native tool calling, token usage.
- The agent turn loop, cancellation, and the ten built-in agents.
- Automation records (name, agent, prompt, interval, enabled, last run).

Not moved, on purpose:

- **The screens.** A Jetpack Compose UI cannot be "ported" to Rust. Compose is a
  Kotlin UI toolkit; Rust has no Compose. Keeping the screens means calling Rust
  for data and logic, which is what this crate is for. Replacing Compose would
  be a redesign on another toolkit (Slint, Dioxus, egui), with Android
  accessibility, navigation and back-gesture work — a separate decision.
- WorkManager scheduling and notifications: they are Android APIs. Kotlin keeps
  `VeilleWorker` / `VeilleScheduler` and asks Rust to run the agent turn.
- The Android keystore (`SecretStore`): keep it. See the secrets note below.

## The ABI

One function, one JSON string in, one JSON string out. No bindgen, no generated
header, no C structs to keep in sync.

```c
const char *oh_version(void);              /* static, do not free */
char       *oh_call(const char *request);  /* owned, free with oh_free */
void        oh_free(char *reply);          /* accepts NULL */
```

- The request pointer is **borrowed**: Rust never frees it. It must be a
  NUL-terminated UTF-8 string.
- Every reply is an owned string and must be released with `oh_free`. A reply is
  never NULL: errors are JSON too.
- No panic crosses the boundary; the whole call runs inside `catch_unwind`.

Request: `{"command":"…","args":{…}}`
Reply: `{"ok":true,"data":…}` or `{"ok":false,"error":"…"}`

Commands:

| Command | Args | Returns |
| --- | --- | --- |
| `init` | `dbPath`, `secretsPath` | `{version, database, secrets}` |
| `list_agents` | — | built-in + custom agents |
| `list_connections` | — | `{id,name,type,baseUrl,model,hasKey}` |
| `save_connection` | `connection{id?,name,type,baseUrl?,model,apiKey?}` | the saved connection |
| `delete_connection` | `id` | `{deleted}` |
| `list_conversations` | — | conversations, newest first |
| `create_conversation` | `title?`, `agentId?`, `connectionId?` | the conversation |
| `conversation_messages` | `id` | stored messages |
| `send_chat` | `conversationId`, `connectionId?`, `content`, `apiKey?` | `{text,usage,durationMs,steps}` |
| `list_automations` | — | `{id,name,agentId,prompt,intervalMinutes,enabled,lastRun,lastResult}` |
| `save_automation` | `automation{id?,name,agentId,prompt,intervalMinutes,enabled}` | `{id}` |
| `delete_automation` | `id` | `{deleted}` |

`send_chat` blocks until the turn ends. Streaming deltas are not exposed yet:
the app shows its typing indicator while the call runs. Adding a callback
(`extern "C" fn(*const c_char)`) is the next step if live text is wanted; it
needs a stable callback pointer and a rule for lifetime across the boundary.

## Calling it from Kotlin

`oh_call` is a plain C symbol. Kotlin `external fun` does **not** map to it:
the JVM looks for `Java_<package>_<Class>_<method>` mangled names, so an
`external fun ohCall(...)` fails with `UnsatisfiedLinkError`. Two working
options.

### Option A — JNA (recommended, no glue code)

```kotlin
package io.openharness.mobile.engine

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer

interface EngineApi : Library {
    fun oh_version(): Pointer
    fun oh_call(request: String): Pointer
    fun oh_free(reply: Pointer)
}

object RustEngine {
    private val api: EngineApi = Native.load("openharness_ffi", EngineApi::class.java)

    fun version(): String = api.oh_version().getString(0, "UTF-8")

    /** One call, reply decoded and the native string released. */
    fun call(request: String): String {
        val reply = api.oh_call(request) ?: return """{"ok":false,"error":"réponse nulle"}"""
        return try {
            reply.getString(0, "UTF-8")
        } finally {
            api.oh_free(reply)
        }
    }

    fun init(dbPath: String, secretsPath: String): String =
        call("""{"command":"init","args":{"dbPath":"$dbPath","secretsPath":"$secretsPath"}}""")
}
```

Dependency: `implementation("net.java.dev.jna:jna:5.14.0@aar")`.

`Native.load` opens `libopenharness_ffi.so` from the APK's native library
directory, so `System.loadLibrary` is not needed.

### Option B — `System.loadLibrary` + `external fun` (needs a JNI shim)

If you prefer JNI, add a small Rust shim exporting the mangled names:

```kotlin
package io.openharness.mobile.engine

object RustEngine {
    init { System.loadLibrary("openharness_ffi") }

    external fun version(): String
    external fun call(request: String): String
}
```

and in Rust, matching `Java_io_openharness_mobile_engine_RustEngine_version`
and `..._call`, each forwarding to `oh_call`. That shim is **not written yet**;
it needs the `jni` crate and a device test. Option A avoids it.

## Building the library

The host build (`cargo test` in the crate) is enough to validate the logic. For
the phone, cross-compile with the Android NDK:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
cargo install cargo-ndk

cd rust/crates/openharness-ffi
cargo ndk -t arm64-v8a -t armeabi-v7a -t x86_64 \
  -o ../../../mobile/app/src/main/jniLibs \
  build --release
```

This writes `libopenharness_ffi.so` into
`mobile/app/src/main/jniLibs/{arm64-v8a,armeabi-v7a,x86_64}/`. Gradle packages
`jniLibs` automatically. Nothing else in `mobile/` changes.

## Secrets: read this before deleting the Kotlin layer

`SecretStore.kt` seals API keys with an AES/GCM key from the Android keystore.
The Rust engine, written for the desktop, keeps keys in a `0600` JSON file,
which is weaker on a phone.

Until a keystore-backed `SecretStore` exists in Rust:

- keep `SecretStore.kt` as the source of truth for keys;
- store connections without a key (`save_connection` with no `apiKey`);
- pass the decrypted key to each turn: `send_chat` accepts `apiKey` and uses it
  instead of the engine's own store.

## Migration order

1. Ship the `.so` and call `init` with the database the app already uses; the
   Rust schema is compatible, so existing conversations stay readable.
2. Move reads first: agents, connections, conversations, messages.
3. Move one write: `create_conversation`.
4. Move `send_chat`, keeping the Kotlin provider code behind a feature flag
   until a device test passes on a real network.
5. Only then delete `HarnessDb` tables and the Kotlin provider code. Until
   step 4 is verified on a device, keep both paths.

`VeilleWorker` calls `send_chat` with the automation prompt and stores the
returned text as `lastResult` — it no longer needs its own provider client.

## Known gaps

- Automations are read through a second SQLite connection (`rusqlite`) because
  `openharness_core::automations` does not expose a store yet. When it does,
  delete the `rusqlite` dependency and the block marked "temporary".
- Integrations (`Integrations.kt`, MCP catalogue on mobile) are not in the ABI.
- No streaming callback yet: one blocking call per turn.
- The `.so` has not been built for Android here: this container has no NDK, and
  the crate was only built and tested for the host target.
