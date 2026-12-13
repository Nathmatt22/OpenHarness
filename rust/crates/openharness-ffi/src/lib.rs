//! C ABI around `openharness-core`, for the Android app.
//!
//! The Compose UI cannot call Rust directly, so every call crosses one JSON
//! string: `{"command":"…","args":{…}}` in, `{"ok":true,"data":…}` or
//! `{"ok":false,"error":"…"}` out. This keeps the boundary free of bindgen and
//! of a generated header, and it keeps the ABI small enough to audit.
//!
//! Rules of the boundary:
//! - The request pointer is **borrowed**: it is never freed here, the caller
//!   owns it. It must point to a NUL-terminated UTF-8 string.
//! - Every returned pointer comes from `CString::into_raw` and **must** be
//!   released with [`oh_free`]. A null reply never happens: errors are JSON too.
//! - No panic ever crosses the boundary: the whole call is wrapped in
//!   `catch_unwind`.

use std::ffi::{c_char, CStr, CString};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::time::Instant;

use openharness_core::agent::{run_turn, ChatBackend, TurnEvent, TurnOptions};
use openharness_core::agents::{builtin_agent, builtin_agents};
use openharness_core::db::Database;
use openharness_core::error::{Error, Result};
use openharness_core::models::{
    new_id, now_iso, Agent, ChatMessage, Conversation, Message, ProviderConnection, ProviderInput,
    ProviderType, Role,
};
use openharness_core::providers::{CancelFlag, Providers};
use openharness_core::secrets::{FileSecretStore, SecretStore};
use rusqlite::{params, Connection as SqliteConnection};
use serde::{Deserialize, Serialize};
use serde_json::{json, Value};

/* ------------------------------ process state ----------------------------- */

/// Everything the engine owns once `init` succeeded.
struct Engine {
    db: Arc<Database>,
    secrets: FileSecretStore,
    providers: Providers,
    runtime: tokio::runtime::Runtime,
    database_path: PathBuf,
    /// Second SQLite handle for the automations tables (see Cargo.toml note).
    automations: Mutex<Option<SqliteConnection>>,
}

/// The engine is process-wide: one app process, one database.
static ENGINE: Mutex<Option<Arc<Engine>>> = Mutex::new(None);

fn engine() -> Result<Arc<Engine>> {
    let guard = ENGINE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    guard
        .clone()
        .ok_or_else(|| Error::invalid("moteur non initialisé : appelez init d’abord."))
}

fn install(engine: Engine) {
    let mut guard = ENGINE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    *guard = Some(Arc::new(engine));
}

/// Drop the engine. Only used by tests; the app never calls it.
#[cfg(test)]
fn reset_engine() {
    let mut guard = ENGINE.lock().unwrap_or_else(|poisoned| poisoned.into_inner());
    *guard = None;
}

/* --------------------------------- C ABI ---------------------------------- */

static VERSION: &CStr = c"OpenHarness Rust engine 0.1.0";

/// Library version, as a static NUL-terminated string. Do not free it.
#[no_mangle]
pub extern "C" fn oh_version() -> *const c_char {
    VERSION.as_ptr()
}

/// Run one command. Returns an owned JSON string; release it with [`oh_free`].
///
/// # Safety
/// `request` must be null or point to a NUL-terminated string that stays valid
/// for the duration of the call.
#[no_mangle]
pub extern "C" fn oh_call(request: *const c_char) -> *mut c_char {
    let reply = std::panic::catch_unwind(|| {
        if request.is_null() {
            return error("requête nulle");
        }
        // SAFETY: the caller guarantees a NUL-terminated string (see above).
        let text = match unsafe { CStr::from_ptr(request) }.to_str() {
            Ok(text) => text,
            Err(_) => return error("requête non UTF-8"),
        };
        handle(text)
    })
    .unwrap_or_else(|_| error("panique interne du moteur"));

    match CString::new(reply) {
        Ok(value) => value.into_raw(),
        Err(_) => {
            // Cannot happen for JSON built by serde, but the boundary must
            // always return a valid pointer.
            let fallback = CString::new("{\"ok\":false,\"error\":\"réponse invalide\"}")
                .expect("static JSON is NUL-free");
            fallback.into_raw()
        }
    }
}

/// Free a string returned by [`oh_call`]. A null pointer is accepted.
///
/// # Safety
/// `ptr` must come from [`oh_call`] and must not be freed twice.
#[no_mangle]
pub unsafe extern "C" fn oh_free(ptr: *mut c_char) {
    if ptr.is_null() {
        return;
    }
    // SAFETY: `ptr` came from CString::into_raw (see `oh_call`).
    drop(unsafe { CString::from_raw(ptr) });
}

fn error(message: impl std::fmt::Display) -> String {
    json!({ "ok": false, "error": message.to_string() }).to_string()
}

fn handle(request: &str) -> String {
    let value: Value = match serde_json::from_str(request) {
        Ok(value) => value,
        Err(failure) => return error(format!("JSON invalide : {failure}")),
    };
    let command = value.get("command").and_then(Value::as_str).unwrap_or_default();
    let args = value.get("args").cloned().unwrap_or(Value::Null);
    match dispatch(command, &args) {
        Ok(data) => json!({ "ok": true, "data": data }).to_string(),
        Err(failure) => error(failure),
    }
}

fn dispatch(command: &str, args: &Value) -> Result<Value> {
    match command {
        "init" => init(args),
        "list_agents" => list_agents(),
        "list_connections" => list_connections(),
        "save_connection" => save_connection(args),
        "delete_connection" => delete_connection(args),
        "list_conversations" => list_conversations(),
        "conversation_messages" => conversation_messages(args),
        "create_conversation" => create_conversation(args),
        "send_chat" => send_chat(args),
        "list_automations" => list_automations(),
        "save_automation" => save_automation(args),
        "delete_automation" => delete_automation(args),
        other => Err(Error::invalid(format!("commande inconnue : {other}"))),
    }
}

/* --------------------------------- helpers -------------------------------- */

fn string_arg(args: &Value, key: &str) -> Result<String> {
    args.get(key)
        .and_then(Value::as_str)
        .map(str::to_string)
        .ok_or_else(|| Error::invalid(format!("argument manquant : {key}")))
}

fn optional_string(args: &Value, key: &str) -> Option<String> {
    args.get(key)
        .and_then(Value::as_str)
        .map(str::to_string)
        .filter(|value| !value.is_empty())
}

/* -------------------------------------------------------------------------- */
/*                                  commands                                  */
/* -------------------------------------------------------------------------- */

fn init(args: &Value) -> Result<Value> {
    let db_path = PathBuf::from(string_arg(args, "dbPath")?);
    let secrets_path = PathBuf::from(string_arg(args, "secretsPath")?);
    if let Some(parent) = db_path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    if let Some(parent) = secrets_path.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let db = Arc::new(Database::open(&db_path)?);
    let secrets = FileSecretStore::new(&secrets_path);
    let providers = Providers::new()?;
    let runtime = tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
        .map_err(|error| Error::invalid(format!("moteur asynchrone indisponible : {error}")))?;

    install(Engine {
        db,
        secrets,
        providers,
        runtime,
        database_path: db_path.clone(),
        automations: Mutex::new(None),
    });

    Ok(json!({
        "version": env!("CARGO_PKG_VERSION"),
        "database": db_path.to_string_lossy(),
        "secrets": secrets_path.to_string_lossy()
    }))
}

fn list_agents() -> Result<Value> {
    let engine = engine()?;
    let mut agents: Vec<Agent> = builtin_agents();
    agents.extend(engine.db.custom_agents()?);
    Ok(serde_json::to_value(agents)?)
}

/// A configured provider, without its secret.
#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct ConnectionView {
    id: String,
    name: String,
    #[serde(rename = "type")]
    kind: String,
    base_url: Option<String>,
    model: String,
    has_key: bool,
}

#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ConnectionDraft {
    #[serde(default)]
    id: Option<String>,
    name: String,
    #[serde(rename = "type")]
    kind: String,
    #[serde(default)]
    base_url: Option<String>,
    model: String,
    #[serde(default)]
    api_key: Option<String>,
}

fn connection_view(engine: &Engine, row: &ProviderConnection) -> ConnectionView {
    ConnectionView {
        id: row.id.clone(),
        name: row.name.clone(),
        kind: row.kind.as_str().to_string(),
        base_url: row.base_url.clone(),
        model: row.model.clone(),
        has_key: engine
            .secrets
            .get(&row.id)
            .ok()
            .flatten()
            .is_some_and(|key| !key.is_empty()),
    }
}

fn list_connections() -> Result<Value> {
    let engine = engine()?;
    let rows = engine.db.list_connections()?;
    let views: Vec<ConnectionView> = rows.iter().map(|row| connection_view(&engine, row)).collect();
    Ok(serde_json::to_value(views)?)
}

fn save_connection(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let draft: ConnectionDraft = serde_json::from_value(
        args.get("connection")
            .cloned()
            .ok_or_else(|| Error::invalid("argument manquant : connection"))?,
    )?;
    if draft.name.trim().is_empty() {
        return Err(Error::invalid("Le nom de la connexion est requis."));
    }
    if draft.model.trim().is_empty() {
        return Err(Error::invalid("Le modèle est requis."));
    }
    let id = draft.id.clone().unwrap_or_else(new_id);
    let created_at = engine
        .db
        .connection(&id)?
        .map(|row| row.created_at)
        .unwrap_or_else(now_iso);
    let row = ProviderConnection {
        id: id.clone(),
        name: draft.name.trim().to_string(),
        kind: ProviderType::parse(&draft.kind),
        base_url: draft.base_url.clone().filter(|value| !value.trim().is_empty()),
        model: draft.model.trim().to_string(),
        // The database row never holds the key.
        secret: None,
        created_at,
    };
    engine.db.save_connection(&row)?;
    if let Some(key) = &draft.api_key {
        if key.is_empty() {
            engine.secrets.remove(&id)?;
        } else {
            engine.secrets.set(&id, key)?;
        }
    }
    Ok(serde_json::to_value(connection_view(&engine, &row))?)
}

fn delete_connection(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let id = string_arg(args, "id")?;
    engine.db.delete_connection(&id)?;
    engine.secrets.remove(&id)?;
    Ok(json!({ "deleted": id }))
}

fn list_conversations() -> Result<Value> {
    let engine = engine()?;
    Ok(serde_json::to_value(engine.db.list_conversations()?)?)
}

fn conversation_messages(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let id = string_arg(args, "id")?;
    Ok(serde_json::to_value(engine.db.messages(&id)?)?)
}

fn create_conversation(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let title = optional_string(args, "title").unwrap_or_else(|| "Nouvelle conversation".to_string());
    let agent_id = optional_string(args, "agentId");
    let connection_id = optional_string(args, "connectionId");
    let conversation = engine
        .db
        .create_conversation(&title, agent_id.as_deref(), connection_id.as_deref())?;
    Ok(serde_json::to_value(conversation)?)
}

/// Agent instructions for one conversation.
fn system_prompt(db: &Database, conversation: &Conversation) -> String {
    conversation
        .agent_id
        .as_ref()
        .and_then(|id| {
            builtin_agent(id).or_else(|| {
                db.custom_agents()
                    .ok()?
                    .into_iter()
                    .find(|agent| &agent.id == id)
            })
        })
        .map(|agent| agent.instructions)
        .unwrap_or_else(|| {
            "Tu es un assistant utile et précis. Réponds dans la langue de la demande.".to_string()
        })
}

fn send_chat(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let conversation_id = string_arg(args, "conversationId")?;
    let content = string_arg(args, "content")?;
    if content.trim().is_empty() {
        return Err(Error::invalid("Message vide."));
    }

    let conversation = engine
        .db
        .conversation(&conversation_id)?
        .ok_or_else(|| Error::NotFound(format!("conversation {conversation_id}")))?;
    let target = optional_string(args, "connectionId")
        .or_else(|| conversation.connection_id.clone())
        .ok_or_else(|| Error::invalid("Aucune connexion sélectionnée."))?;
    let connection = engine
        .db
        .connection(&target)?
        .ok_or_else(|| Error::NotFound(format!("connexion {target}")))?;
    // The caller may pass a key decrypted from the Android keystore; otherwise
    // the engine uses the one it stores itself (weaker file store).
    let api_key = optional_string(args, "apiKey").or(engine.secrets.get(&connection.id)?);
    let provider = ProviderInput {
        kind: connection.kind,
        base_url: connection.base_url.clone(),
        api_key,
        model: connection.model.clone(),
    };

    // Persist the user turn before the network call, so a crash keeps it.
    engine.db.append_message(&Message::new(&conversation_id, Role::User, content))?;

    let mut history: Vec<ChatMessage> = vec![ChatMessage::system(system_prompt(&engine.db, &conversation))];
    for row in engine.db.messages(&conversation_id)? {
        if row.hidden || row.role == Role::System {
            continue;
        }
        history.push(row.to_chat());
    }
    let baseline = history.len();

    let cancel = CancelFlag::new();
    let started = Instant::now();
    let mut on_event = |_event: TurnEvent| {};
    let backend: &dyn ChatBackend = &engine.providers;
    let outcome = engine.runtime.block_on(run_turn(
        backend,
        &provider,
        &mut history,
        None,
        &cancel,
        &TurnOptions::default(),
        &mut on_event,
    ))?;
    let elapsed_ms = started.elapsed().as_millis() as u64;

    let added: &[ChatMessage] = &history[baseline..];
    let last = added.len().saturating_sub(1);
    for (index, chat) in added.iter().enumerate() {
        let mut row = Message::new(&conversation_id, chat.role, chat.content.clone());
        row.tool_calls = chat.tool_calls.clone();
        row.tool_results = chat.tool_results.clone();
        row.attachments = chat.attachments.clone();
        if chat.role == Role::Assistant && index == last {
            row.agent_id = conversation.agent_id.clone();
            row.input_tokens = Some(outcome.usage.input);
            row.output_tokens = Some(outcome.usage.output);
            row.tokens_estimated = outcome.usage.estimated;
            row.duration_ms = Some(elapsed_ms);
        }
        engine.db.append_message(&row)?;
    }

    Ok(json!({
        "text": outcome.text,
        "usage": outcome.usage,
        "durationMs": elapsed_ms,
        "steps": outcome.steps
    }))
}

/* ------------------------------- automations ------------------------------ */
// The mobile app uses a name/interval shape. It is stored in the desktop
// `automations` table (schedule_kind = "interval") so one database stays
// readable by both builds. Replace this block with `openharness_core::automations`
// once that module exposes its store.

/// A recurring task, as the Compose UI shows it.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AutomationView {
    pub id: String,
    pub name: String,
    pub agent_id: String,
    pub prompt: String,
    pub interval_minutes: u32,
    pub enabled: bool,
    pub last_run: String,
    pub last_result: String,
}

/// What the UI sends when it saves one: no run history yet.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
struct AutomationDraft {
    #[serde(default)]
    id: String,
    name: String,
    #[serde(default)]
    agent_id: String,
    #[serde(default)]
    prompt: String,
    #[serde(default = "default_interval")]
    interval_minutes: u32,
    #[serde(default)]
    enabled: bool,
}

fn default_interval() -> u32 {
    15
}

fn automations_connection(engine: &Engine) -> Result<std::sync::MutexGuard<'_, Option<SqliteConnection>>> {
    let mut guard = engine
        .automations
        .lock()
        .unwrap_or_else(|poisoned| poisoned.into_inner());
    if guard.is_none() {
        *guard = Some(SqliteConnection::open(&engine.database_path)?);
    }
    Ok(guard)
}

fn list_automations() -> Result<Value> {
    let engine = engine()?;
    let guard = automations_connection(&engine)?;
    let connection = guard.as_ref().ok_or_else(|| Error::invalid("base indisponible."))?;
    let mut statement = connection.prepare(
        "SELECT a.id, COALESCE(a.title,''), COALESCE(a.agent_id,''), COALESCE(a.prompt,''),
                COALESCE(CAST(a.schedule_value AS INTEGER),15), COALESCE(a.enabled,1),
                COALESCE(a.last_run_at,''),
                COALESCE((SELECT r.message FROM automation_runs r
                          WHERE r.automation_id = a.id
                          ORDER BY r.started_at DESC LIMIT 1),'')
         FROM automations a ORDER BY a.created_at DESC",
    )?;
    let rows = statement.query_map([], |row| {
        Ok(AutomationView {
            id: row.get(0)?,
            name: row.get(1)?,
            agent_id: row.get(2)?,
            prompt: row.get(3)?,
            interval_minutes: row.get::<_, i64>(4)?.clamp(1, 10_080) as u32,
            enabled: row.get::<_, i64>(5)? != 0,
            last_run: row.get(6)?,
            last_result: row.get(7)?,
        })
    })?;
    let mut out = Vec::new();
    for row in rows {
        out.push(row?);
    }
    Ok(serde_json::to_value(out)?)
}

fn save_automation(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let draft: AutomationDraft = serde_json::from_value(
        args.get("automation")
            .cloned()
            .ok_or_else(|| Error::invalid("argument manquant : automation"))?,
    )?;
    if draft.name.trim().is_empty() {
        return Err(Error::invalid("Le nom de la veille est requis."));
    }
    if draft.prompt.trim().is_empty() {
        return Err(Error::invalid("La consigne de la veille est requise."));
    }
    if draft.agent_id.trim().is_empty() {
        return Err(Error::invalid("Choisissez un agent."));
    }
    let id = if draft.id.trim().is_empty() { new_id() } else { draft.id.clone() };
    let guard = automations_connection(&engine)?;
    let connection = guard.as_ref().ok_or_else(|| Error::invalid("base indisponible."))?;
    let exists: bool = connection
        .query_row("SELECT 1 FROM automations WHERE id = ?1", params![id], |_| Ok(true))
        .unwrap_or(false);
    let minutes = draft.interval_minutes.clamp(1, 10_080) as i64;
    if exists {
        connection.execute(
            "UPDATE automations SET title=?2, agent_id=?3, prompt=?4, schedule_kind='interval',
                    schedule_value=?5, enabled=?6 WHERE id=?1",
            params![
                id,
                draft.name.trim(),
                draft.agent_id,
                draft.prompt,
                minutes.to_string(),
                i64::from(draft.enabled)
            ],
        )?;
    } else {
        connection.execute(
            "INSERT INTO automations(id,title,agent_id,prompt,schedule_kind,schedule_value,
                    enabled,notify,created_at)
             VALUES(?1,?2,?3,?4,'interval',?5,?6,1,?7)",
            params![
                id,
                draft.name.trim(),
                draft.agent_id,
                draft.prompt,
                minutes.to_string(),
                i64::from(draft.enabled),
                now_iso()
            ],
        )?;
    }
    Ok(json!({ "id": id }))
}

fn delete_automation(args: &Value) -> Result<Value> {
    let engine = engine()?;
    let id = string_arg(args, "id")?;
    let guard = automations_connection(&engine)?;
    let connection = guard.as_ref().ok_or_else(|| Error::invalid("base indisponible."))?;
    connection.execute("DELETE FROM automation_runs WHERE automation_id = ?1", params![id])?;
    connection.execute("DELETE FROM automations WHERE id = ?1", params![id])?;
    Ok(json!({ "deleted": id }))
}

/* ---------------------------------- tests --------------------------------- */

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::MutexGuard;
    use std::time::{SystemTime, UNIX_EPOCH};

    /// Tests share one process-wide engine, so they run one at a time.
    static LOCK: Mutex<()> = Mutex::new(());
    type TestGuard = MutexGuard<'static, ()>;

    fn lock() -> TestGuard {
        LOCK.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    fn temp_dir(name: &str) -> PathBuf {
        let nanos = SystemTime::now().duration_since(UNIX_EPOCH).unwrap().as_nanos();
        let mut dir = std::env::temp_dir();
        dir.push(format!("oh-ffi-{name}-{}-{nanos}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn call(request: &str) -> Value {
        let c_request = CString::new(request).unwrap();
        let reply = oh_call(c_request.as_ptr());
        assert!(!reply.is_null(), "the boundary always returns a string");
        let text = unsafe { CStr::from_ptr(reply) }.to_str().unwrap().to_string();
        unsafe { oh_free(reply) };
        serde_json::from_str(&text).unwrap_or_else(|error| panic!("reply is not JSON ({error}): {text}"))
    }

    fn init_engine(dir: &std::path::Path) -> Value {
        reset_engine();
        call(&json!({
            "command": "init",
            "args": {
                "dbPath": dir.join("openharness.sqlite").to_string_lossy(),
                "secretsPath": dir.join("secrets.json").to_string_lossy()
            }
        })
        .to_string())
    }

    #[test]
    fn version_is_a_static_string() {
        let pointer = oh_version();
        assert!(!pointer.is_null());
        let version = unsafe { CStr::from_ptr(pointer) }.to_str().unwrap();
        assert!(version.contains("OpenHarness"));
    }

    #[test]
    fn free_accepts_null() {
        unsafe { oh_free(std::ptr::null_mut()) };
        assert!(call(r#"{"command":"list_agents"}"#).get("ok").is_some());
    }

    #[test]
    fn call_before_init_reports_a_clear_error() {
        let _guard = lock();
        reset_engine();
        let reply = call(r#"{"command":"list_conversations"}"#);
        assert_eq!(reply["ok"], false);
        assert!(reply["error"].as_str().unwrap().contains("non initialisé"));
    }

    #[test]
    fn malformed_and_unknown_requests_are_refused() {
        let _guard = lock();
        let dir = temp_dir("malformed");
        assert_eq!(init_engine(&dir)["ok"], true);

        let malformed = call("{not json");
        assert_eq!(malformed["ok"], false);
        assert!(malformed["error"].as_str().unwrap().contains("JSON invalide"));

        let unknown = call(r#"{"command":"nope"}"#);
        assert_eq!(unknown["ok"], false);
        assert!(unknown["error"].as_str().unwrap().contains("commande inconnue"));

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn agents_connections_and_conversations_round_trip() {
        let _guard = lock();
        let dir = temp_dir("flow");
        let init = init_engine(&dir);
        assert_eq!(init["ok"], true, "{init}");

        let agents = call(r#"{"command":"list_agents"}"#);
        assert_eq!(agents["ok"], true);
        assert_eq!(agents["data"].as_array().unwrap().len(), 10);

        let saved = call(&json!({
            "command": "save_connection",
            "args": { "connection": {
                "name": "Claude", "type": "claude", "model": "claude-sonnet-4-5",
                "apiKey": "sk-test"
            }}
        })
        .to_string());
        assert_eq!(saved["ok"], true, "{saved}");
        let connection_id = saved["data"]["id"].as_str().unwrap().to_string();
        assert_eq!(saved["data"]["hasKey"], true);
        // The secret never sits in the database row.
        assert!(saved["data"].get("secret").is_none());

        let listed = call(r#"{"command":"list_connections"}"#);
        assert_eq!(listed["data"].as_array().unwrap().len(), 1);

        let created = call(&json!({
            "command": "create_conversation",
            "args": { "title": "Test mobile", "agentId": "assistant", "connectionId": connection_id }
        })
        .to_string());
        assert_eq!(created["ok"], true, "{created}");
        let conversation_id = created["data"]["id"].as_str().unwrap().to_string();
        assert_eq!(created["data"]["title"], "Test mobile");

        let conversations = call(r#"{"command":"list_conversations"}"#);
        assert_eq!(conversations["data"].as_array().unwrap().len(), 1);
        assert_eq!(conversations["data"][0]["agentId"], "assistant");

        let messages = call(&json!({
            "command": "conversation_messages",
            "args": { "id": conversation_id }
        })
        .to_string());
        assert_eq!(messages["ok"], true);
        assert!(messages["data"].as_array().unwrap().is_empty());

        let deleted = call(&json!({ "command": "delete_connection", "args": { "id": connection_id } }).to_string());
        assert_eq!(deleted["ok"], true);
        assert!(call(r#"{"command":"list_connections"}"#)["data"].as_array().unwrap().is_empty());

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn automations_round_trip() {
        let _guard = lock();
        let dir = temp_dir("automations");
        assert_eq!(init_engine(&dir)["ok"], true);

        let saved = call(&json!({
            "command": "save_automation",
            "args": { "automation": {
                "name": "Veille quotidienne", "agentId": "researcher",
                "prompt": "Résume l’actualité du projet", "intervalMinutes": 1440,
                "enabled": true
            }}
        })
        .to_string());
        assert_eq!(saved["ok"], true, "{saved}");
        let id = saved["data"]["id"].as_str().unwrap().to_string();

        let listed = call(r#"{"command":"list_automations"}"#);
        assert_eq!(listed["ok"], true, "{listed}");
        let rows = listed["data"].as_array().unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0]["name"], "Veille quotidienne");
        assert_eq!(rows[0]["agentId"], "researcher");
        assert_eq!(rows[0]["intervalMinutes"], 1440);
        assert_eq!(rows[0]["enabled"], true);

        // Saving again updates instead of duplicating.
        let updated = call(&json!({
            "command": "save_automation",
            "args": { "automation": {
                "id": id, "name": "Veille hebdo", "agentId": "researcher",
                "prompt": "Résume", "intervalMinutes": 60, "enabled": false
            }}
        })
        .to_string());
        assert_eq!(updated["ok"], true, "{updated}");
        let rows = call(r#"{"command":"list_automations"}"#)["data"].clone();
        assert_eq!(rows.as_array().unwrap().len(), 1);
        assert_eq!(rows[0]["name"], "Veille hebdo");
        assert_eq!(rows[0]["intervalMinutes"], 60);
        assert_eq!(rows[0]["enabled"], false);

        let deleted = call(&json!({ "command": "delete_automation", "args": { "id": id } }).to_string());
        assert_eq!(deleted["ok"], true);
        assert!(call(r#"{"command":"list_automations"}"#)["data"].as_array().unwrap().is_empty());

        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn chat_without_a_connection_fails_cleanly() {
        let _guard = lock();
        let dir = temp_dir("chat");
        assert_eq!(init_engine(&dir)["ok"], true);
        let created = call(&json!({
            "command": "create_conversation",
            "args": { "title": "Sans connexion", "agentId": "assistant" }
        })
        .to_string());
        let id = created["data"]["id"].as_str().unwrap().to_string();
        let reply = call(&json!({
            "command": "send_chat",
            "args": { "conversationId": id, "content": "bonjour" }
        })
        .to_string());
        assert_eq!(reply["ok"], false);
        assert!(reply["error"].as_str().unwrap().contains("connexion"));
        let _ = std::fs::remove_dir_all(dir);
    }
}
