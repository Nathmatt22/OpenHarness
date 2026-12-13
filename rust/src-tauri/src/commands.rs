//! Tauri command surface: one Rust function per UI action.
//!
//! Everything privileged stays here: API keys never cross into the webview,
//! paths are resolved by the engine, and long turns (chat, mission, team chat,
//! automation) stream progress as events while the command runs.
//!
//! Reading guide:
//! - application, connections, agents, conversations, checkpoints, chat
//! - teams, missions, team chat
//! - virtual machines, MCP, skills
//! - web search, automations, approvals, project search

use std::collections::{BTreeMap, HashMap};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};
use std::time::Instant;

use openharness_core::agent::{run_turn, ChatBackend, TurnEvent, TurnOptions};
use openharness_core::agents::{builtin_agent, builtin_agents};
use openharness_core::approvals::{parse_allowed_tools, ApprovalRegistry, ApprovalRequest};
use openharness_core::automations::{Automation, AutomationInput, AutomationRun, AutomationStore};
use openharness_core::checkpoints::{CheckpointStore, CheckpointSummary};
use openharness_core::db::Database;
use openharness_core::mcp::{
    read_config_file, write_config_file, McpRegistry, McpServerConfig, McpServerStatus, McpState,
};
use openharness_core::mission::{
    cancel_mission, load_participants, mission as mission_header,
    mission_events as load_mission_events, run_mission, Mission, MissionEvent, MissionProgress,
    MissionRequest, DEFAULT_MISSION_ROUNDS,
};
use openharness_core::models::{
    new_id, now_iso, Agent, ChatMessage, Conversation, Message, ProviderConnection, ProviderInput,
    ProviderType, Role, TokenUsage,
};
use openharness_core::project_index::{IndexOptions, ProjectIndex, SearchHit, SearchOptions};
use openharness_core::providers::{CancelFlag, Providers};
use openharness_core::sandbox::SandboxMode;
use openharness_core::search::{
    save_search_config, search_config as load_search_config, test_search, SearchConfigView,
    SearchProvider,
};
use openharness_core::secrets::{FileSecretStore, SecretStore};
use openharness_core::skills::{list_skills, load_skill, SkillBody, SkillMeta};
use openharness_core::teamchat::{
    TeamChat, TeamChatEvent, TeamChatOptions, TeamThread, ThreadMessage,
};
use openharness_core::teams::{Team, TeamInput, TeamStore};
use openharness_core::tools::ProjectToolContext;
use openharness_core::vm::{create_vm, delete_vm, list_vms, vm_files, Machine, MachineEntry};
use serde::{Deserialize, Serialize};
use tauri::{AppHandle, Emitter, State};
use tauri_plugin_dialog::DialogExt;

/// Shared application state, created once in `main`.
pub struct AppState {
    pub db: Arc<Database>,
    pub db_path: String,
    pub secrets: FileSecretStore,
    pub providers: Providers,
    /// One cancellation flag per running conversation.
    pub cancels: Arc<Mutex<HashMap<String, CancelFlag>>>,
    /// One cancellation flag per running mission.
    pub mission_cancels: Arc<Mutex<HashMap<String, CancelFlag>>>,
    /// One cancellation flag per running team chat.
    pub thread_cancels: Arc<Mutex<HashMap<String, CancelFlag>>>,
    /// One cancellation flag per running automation.
    pub automation_cancels: Arc<Mutex<HashMap<String, CancelFlag>>>,
    /// Mission ids started in this session, grouped by team. The engine has no
    /// list query yet, so the shell keeps its own index (see README).
    pub mission_index: Arc<Mutex<HashMap<String, Vec<String>>>>,
    /// Pending destructive-action confirmations.
    pub approvals: Arc<ApprovalRegistry>,
    /// Connected MCP servers.
    pub mcp: Arc<tokio::sync::Mutex<McpRegistry>>,
    /// `mcp.json` path (servers are configured in a file, like Electron).
    pub mcp_config: PathBuf,
    /// Base directory of the virtual machines.
    pub vm_base: PathBuf,
    /// Home directory used to discover skills.
    pub home: PathBuf,
}

type CommandResult<T> = Result<T, String>;

fn fail(error: impl std::fmt::Display) -> String {
    error.to_string()
}

impl AppState {
    fn teams(&self) -> CommandResult<TeamStore> {
        TeamStore::new(self.db.clone()).map_err(fail)
    }

    fn automations(&self) -> AutomationStore {
        AutomationStore::new(self.db.clone())
    }

    /// Resolve the provider to use: the given connection, else the one stored
    /// in `chat.connectionId`, else the oldest configured connection.
    fn provider_for(&self, connection_id: Option<&str>) -> CommandResult<ProviderInput> {
        let stored = self.db.get_setting("chat.connectionId").map_err(fail)?;
        let id = match connection_id {
            Some(id) if !id.trim().is_empty() => id.trim().to_string(),
            _ => stored
                .filter(|value| !value.trim().is_empty())
                .or_else(|| {
                    self.db
                        .list_connections()
                        .ok()
                        .and_then(|rows| rows.into_iter().next().map(|row| row.id))
                })
                .ok_or_else(|| "Aucune connexion configurée.".to_string())?,
        };
        let connection = self
            .db
            .connection(&id)
            .map_err(fail)?
            .ok_or_else(|| format!("Connexion introuvable : {id}"))?;
        Ok(ProviderInput {
            kind: connection.kind,
            base_url: connection.base_url.clone(),
            api_key: self.secrets.get(&connection.id).map_err(fail)?,
            model: connection.model.clone(),
        })
    }

    fn provider_input(&self, input: &ConnectionInput) -> ProviderInput {
        let stored = input
            .id
            .as_ref()
            .and_then(|id| self.secrets.get(id).ok().flatten());
        let api_key = input.api_key.clone().or(stored);
        ProviderInput {
            kind: ProviderType::parse(&input.kind),
            base_url: input.base_url.clone(),
            api_key,
            model: input.model.clone(),
        }
    }

    fn connection_view(&self, row: &ProviderConnection) -> ConnectionView {
        ConnectionView {
            id: row.id.clone(),
            name: row.name.clone(),
            kind: row.kind.as_str().to_string(),
            base_url: row.base_url.clone(),
            model: row.model.clone(),
            has_key: self
                .secrets
                .get(&row.id)
                .ok()
                .flatten()
                .is_some_and(|key| !key.is_empty()),
        }
    }

    /// Settings that drive the coding tools.
    fn tool_settings(&self) -> (SandboxMode, std::collections::BTreeSet<String>) {
        let mode = self
            .db
            .get_setting("sandbox_mode")
            .ok()
            .flatten()
            .map(|value| SandboxMode::parse(&value))
            .unwrap_or(SandboxMode::Off);
        let allowed = parse_allowed_tools(
            &self
                .db
                .get_setting("allowed_tools")
                .ok()
                .flatten()
                .unwrap_or_default(),
        );
        (mode, allowed)
    }
}

/* -------------------------------- payloads -------------------------------- */

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct AppInfo {
    pub version: String,
    pub database: String,
    pub connections: usize,
}

impl AppInfo {
    fn new(version: &str, database: &str, connections: usize) -> Self {
        Self {
            version: version.to_string(),
            database: database.to_string(),
            connections,
        }
    }
}

/// A configured provider, without its secret.
#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectionView {
    pub id: String,
    pub name: String,
    #[serde(rename = "type")]
    pub kind: String,
    pub base_url: Option<String>,
    pub model: String,
    pub has_key: bool,
}

/// Create or update a provider. `apiKey` is stored in the secret file only.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ConnectionInput {
    #[serde(default)]
    pub id: Option<String>,
    pub name: String,
    #[serde(rename = "type")]
    pub kind: String,
    #[serde(default)]
    pub base_url: Option<String>,
    pub model: String,
    #[serde(default)]
    pub api_key: Option<String>,
}

#[derive(Debug, Deserialize)]
pub struct AgentInput {
    #[serde(default)]
    pub id: Option<String>,
    pub name: String,
    #[serde(default)]
    pub description: String,
    #[serde(default)]
    pub instructions: String,
    #[serde(default)]
    pub icon: Option<String>,
    #[serde(default)]
    pub tools: Vec<String>,
}

/// One MCP server coming from the settings form.
#[derive(Debug, Clone, Deserialize)]
pub struct McpServerInput {
    pub name: String,
    #[serde(flatten)]
    pub config: McpServerConfig,
}

/// Web search settings from the settings form.
#[derive(Debug, Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchConfigInput {
    #[serde(default)]
    pub provider: Option<String>,
    #[serde(default)]
    pub api_key: Option<String>,
    #[serde(default)]
    pub clear_key: bool,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct DeltaPayload {
    conversation_id: String,
    text: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct ToolPayload {
    conversation_id: String,
    name: String,
    state: &'static str,
    #[serde(skip_serializing_if = "Option::is_none")]
    output: Option<String>,
    #[serde(skip_serializing_if = "Option::is_none")]
    is_error: Option<bool>,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct DonePayload {
    conversation_id: String,
    text: String,
    usage: TokenUsage,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct ErrorPayload {
    conversation_id: String,
    message: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct MissionEventPayload {
    mission_id: String,
    agent_id: String,
    content: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct MissionDonePayload {
    mission_id: String,
    status: String,
}

#[derive(Debug, Clone, Serialize)]
#[serde(rename_all = "camelCase")]
struct TeamChatTurnPayload {
    thread_id: String,
    agent_id: String,
    text: String,
}

/* ------------------------------- application ------------------------------ */

#[tauri::command]
pub fn init_app(state: State<'_, AppState>) -> CommandResult<AppInfo> {
    // Create the tables of the newer modules on first launch.
    if let Ok(store) = TeamStore::new(state.db.clone()) {
        let _ = store.list();
    }
    let _ = state.automations().ensure_schema();
    let connections = state.db.list_connections().map_err(fail)?.len();
    Ok(AppInfo::new(
        env!("CARGO_PKG_VERSION"),
        &state.db_path,
        connections,
    ))
}

#[tauri::command]
pub fn get_setting(state: State<'_, AppState>, key: String) -> CommandResult<Option<String>> {
    state.db.get_setting(&key).map_err(fail)
}

#[tauri::command]
pub fn set_setting(state: State<'_, AppState>, key: String, value: String) -> CommandResult<()> {
    state.db.set_setting(&key, &value).map_err(fail)
}

/* ------------------------------- connections ------------------------------ */

#[tauri::command]
pub fn list_connections(state: State<'_, AppState>) -> CommandResult<Vec<ConnectionView>> {
    let rows = state.db.list_connections().map_err(fail)?;
    Ok(rows.iter().map(|row| state.connection_view(row)).collect())
}

#[tauri::command]
pub fn save_connection(
    state: State<'_, AppState>,
    connection: ConnectionInput,
) -> CommandResult<ConnectionView> {
    let id = connection.id.clone().unwrap_or_else(new_id);
    let created_at = state
        .db
        .connection(&id)
        .map_err(fail)?
        .map(|row| row.created_at)
        .unwrap_or_else(now_iso);
    let row = ProviderConnection {
        id: id.clone(),
        name: connection.name.clone(),
        kind: ProviderType::parse(&connection.kind),
        base_url: connection.base_url.clone(),
        model: connection.model.clone(),
        // The database row never holds the key.
        secret: None,
        created_at,
    };
    state.db.save_connection(&row).map_err(fail)?;
    if let Some(key) = &connection.api_key {
        if key.is_empty() {
            state.secrets.remove(&id).map_err(fail)?;
        } else {
            state.secrets.set(&id, key).map_err(fail)?;
        }
    }
    Ok(state.connection_view(&row))
}

#[tauri::command]
pub fn delete_connection(state: State<'_, AppState>, id: String) -> CommandResult<()> {
    state.db.delete_connection(&id).map_err(fail)?;
    state.secrets.remove(&id).map_err(fail)
}

#[tauri::command]
pub async fn test_connection(
    state: State<'_, AppState>,
    connection: ConnectionInput,
) -> CommandResult<()> {
    let provider = state.provider_input(&connection);
    state.providers.test(&provider).await.map_err(fail)
}

/* ---------------------------------- agents -------------------------------- */

#[tauri::command]
pub fn list_agents(state: State<'_, AppState>) -> CommandResult<Vec<Agent>> {
    let mut agents = builtin_agents();
    agents.extend(state.db.custom_agents().map_err(fail)?);
    Ok(agents)
}

#[tauri::command]
pub fn save_agent(state: State<'_, AppState>, agent: AgentInput) -> CommandResult<Agent> {
    let saved = Agent {
        id: agent.id.clone().unwrap_or_else(new_id),
        name: agent.name,
        description: agent.description,
        instructions: agent.instructions,
        icon: agent.icon.unwrap_or_else(|| "sparkles".to_string()),
        tools: agent.tools,
        custom: true,
    };
    state.db.save_agent(&saved).map_err(fail)?;
    Ok(saved)
}

#[tauri::command]
pub fn delete_agent(state: State<'_, AppState>, id: String) -> CommandResult<()> {
    state.db.delete_agent(&id).map_err(fail)
}

/* ------------------------------ conversations ----------------------------- */

#[tauri::command]
pub fn create_conversation(
    state: State<'_, AppState>,
    title: Option<String>,
    agent_id: Option<String>,
    connection_id: Option<String>,
) -> CommandResult<Conversation> {
    let title = title.unwrap_or_else(|| "Nouvelle conversation".to_string());
    state
        .db
        .create_conversation(&title, agent_id.as_deref(), connection_id.as_deref())
        .map_err(fail)
}

#[tauri::command]
pub fn list_conversations(state: State<'_, AppState>) -> CommandResult<Vec<Conversation>> {
    state.db.list_conversations().map_err(fail)
}

#[tauri::command]
pub fn conversation_messages(
    state: State<'_, AppState>,
    id: String,
) -> CommandResult<Vec<Message>> {
    state.db.messages(&id).map_err(fail)
}

#[tauri::command]
pub fn rename_conversation(
    state: State<'_, AppState>,
    id: String,
    title: String,
) -> CommandResult<()> {
    state.db.rename_conversation(&id, &title).map_err(fail)
}

#[tauri::command]
pub fn delete_conversation(state: State<'_, AppState>, id: String) -> CommandResult<()> {
    state.db.delete_conversation(&id).map_err(fail)
}

#[tauri::command]
pub fn set_conversation_project(
    state: State<'_, AppState>,
    id: String,
    path: Option<String>,
) -> CommandResult<()> {
    state
        .db
        .set_conversation_project(&id, path.as_deref())
        .map_err(fail)
}

#[tauri::command]
pub async fn pick_project_folder(app: AppHandle) -> CommandResult<Option<String>> {
    let chosen = app.dialog().file().blocking_pick_folder();
    Ok(chosen
        .and_then(|path| path.into_path().ok())
        .map(|path| path.to_string_lossy().to_string()))
}

/* ------------------------------- checkpoints ------------------------------ */

#[tauri::command]
pub fn list_checkpoints(
    state: State<'_, AppState>,
    conversation_id: String,
) -> CommandResult<Vec<CheckpointSummary>> {
    let root = state
        .db
        .conversation(&conversation_id)
        .map_err(fail)?
        .and_then(|conversation| conversation.project_path)
        .unwrap_or_else(|| ".".to_string());
    CheckpointStore::new(state.db.clone(), PathBuf::from(root))
        .list(&conversation_id)
        .map_err(fail)
}

#[tauri::command]
pub fn revert_checkpoint(state: State<'_, AppState>, id: String) -> CommandResult<usize> {
    CheckpointStore::new(state.db.clone(), PathBuf::from("."))
        .revert(&id)
        .map_err(fail)
}

/* ---------------------------------- chat ---------------------------------- */

#[tauri::command]
pub async fn send_chat(
    app: AppHandle,
    state: State<'_, AppState>,
    conversation_id: String,
    connection_id: Option<String>,
    content: String,
) -> CommandResult<TokenUsage> {
    let db = state.db.clone();
    let providers = state.providers.clone();
    let secrets = state.secrets.clone();
    let cancels = state.cancels.clone();

    let conversation = db
        .conversation(&conversation_id)
        .map_err(fail)?
        .ok_or_else(|| format!("Conversation introuvable : {conversation_id}"))?;
    let target = connection_id
        .or_else(|| conversation.connection_id.clone())
        .ok_or_else(|| "Aucune connexion sélectionnée.".to_string())?;
    let connection = db
        .connection(&target)
        .map_err(fail)?
        .ok_or_else(|| format!("Connexion introuvable : {target}"))?;
    let provider = ProviderInput {
        kind: connection.kind,
        base_url: connection.base_url.clone(),
        api_key: secrets.get(&connection.id).map_err(fail)?,
        model: connection.model.clone(),
    };

    // Persist the user turn before calling the provider, so a crash keeps it.
    let user_message = Message::new(&conversation_id, Role::User, content.clone());
    db.append_message(&user_message).map_err(fail)?;

    let system = system_prompt(&db, &conversation);
    let mut history: Vec<ChatMessage> = vec![ChatMessage::system(system)];
    for row in db.messages(&conversation_id).map_err(fail)? {
        if row.hidden || row.role == Role::System {
            continue;
        }
        history.push(row.to_chat());
    }
    let baseline = history.len();

    let cancel = CancelFlag::new();
    cancels
        .lock()
        .map_err(fail)?
        .insert(conversation_id.clone(), cancel.clone());

    let project_root = conversation
        .project_path
        .clone()
        .map(PathBuf::from)
        .filter(|root| root.is_dir());
    let mut tool_context: Option<ProjectToolContext> = None;
    if let Some(root) = project_root {
        let store = CheckpointStore::new(db.clone(), root.clone());
        if let Ok(checkpoint) = store.begin(&conversation_id, "tour agent") {
            let (sandbox, allowed) = state.tool_settings();
            let registry = state.approvals.clone();
            let handle = app.clone();
            // The engine has no emitter; the shell turns a request into an event.
            let notify = Arc::new(move |request: &ApprovalRequest| {
                let _ = handle.emit("approval:request", request.clone());
            });
            tool_context = Some(
                ProjectToolContext::new(root)
                    .with_writer_snapshot(store.snapshotter(&checkpoint))
                    .with_sandbox(sandbox)
                    .with_approvals(registry, allowed, notify),
            );
        }
    }

    let started = Instant::now();
    let outcome = {
        let mut on_event = |event: TurnEvent| emit_turn(&app, &conversation_id, event);
        run_turn(
            &providers as &dyn ChatBackend,
            &provider,
            &mut history,
            tool_context.as_ref(),
            &cancel,
            &TurnOptions::with_project_tools(),
            &mut on_event,
        )
        .await
    };
    let elapsed_ms = started.elapsed().as_millis() as u64;
    if let Ok(mut running) = cancels.lock() {
        running.remove(&conversation_id);
    }

    let outcome = match outcome {
        Ok(outcome) => outcome,
        Err(error) => {
            let message = error.to_string();
            let _ = app.emit(
                "chat:error",
                ErrorPayload {
                    conversation_id: conversation_id.clone(),
                    message: message.clone(),
                },
            );
            return Err(message);
        }
    };

    // Keep every new message of the turn (tool calls and results included).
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
        db.append_message(&row).map_err(fail)?;
    }

    let _ = app.emit(
        "chat:done",
        DonePayload {
            conversation_id: conversation_id.clone(),
            text: outcome.text.clone(),
            usage: outcome.usage,
        },
    );
    Ok(outcome.usage)
}

#[tauri::command]
pub fn stop_chat(state: State<'_, AppState>, conversation_id: String) -> CommandResult<bool> {
    let flag = state
        .cancels
        .lock()
        .map_err(fail)?
        .get(&conversation_id)
        .cloned();
    match flag {
        Some(flag) => {
            flag.cancel();
            Ok(true)
        }
        None => Ok(false),
    }
}

/* ---------------------------------- teams --------------------------------- */

#[tauri::command]
pub fn list_teams(state: State<'_, AppState>) -> CommandResult<Vec<Team>> {
    state.teams()?.list().map_err(fail)
}

#[tauri::command]
pub fn save_team(state: State<'_, AppState>, team: TeamInput) -> CommandResult<Team> {
    state.teams()?.save(&team).map_err(fail)
}

#[tauri::command]
pub fn delete_team(state: State<'_, AppState>, id: String) -> CommandResult<bool> {
    state.teams()?.delete(&id).map_err(fail)
}

/* --------------------------------- missions ------------------------------- */

/// Start a mission and return immediately. The mission id reaches the UI in the
/// first `mission:event`; `stop_mission` then aborts the running turn.
///
/// `title` is only shown in that first event: the engine titles the mission
/// with the task, as the Electron build does.
#[tauri::command]
pub fn start_mission(
    app: AppHandle,
    state: State<'_, AppState>,
    team_id: String,
    title: Option<String>,
    task: String,
) -> CommandResult<()> {
    let db = state.db.clone();
    let providers = state.providers.clone();
    let mission_cancels = state.mission_cancels.clone();
    let mission_index = state.mission_index.clone();
    let team = state
        .teams()?
        .get(&team_id)
        .map_err(fail)?
        .ok_or_else(|| format!("Équipe inconnue : {team_id}"))?;
    let participants = load_participants(&db, &team_id).map_err(fail)?;
    if participants.is_empty() {
        return Err("Cette équipe est vide.".to_string());
    }
    let extra_system = Some(commands_helpers::team_context(&team));
    let request = MissionRequest {
        team_id: team_id.clone(),
        task: task.trim().to_string(),
        participants,
        extra_system,
    };
    let provider = state.provider_for(None)?;
    let cancel = CancelFlag::new();
    let cancel_for_events = cancel.clone();
    let handle = app.clone();
    let label = title.unwrap_or_default();

    tauri::async_runtime::spawn(async move {
        let backend = providers.clone();
        let mut on_progress = |progress: MissionProgress| match progress {
            MissionProgress::Started { mission_id } => {
                if let Ok(mut running) = mission_cancels.lock() {
                    running.insert(mission_id.clone(), cancel_for_events.clone());
                }
                if let Ok(mut index) = mission_index.lock() {
                    index
                        .entry(team_id.clone())
                        .or_default()
                        .push(mission_id.clone());
                }
                let content = if label.trim().is_empty() {
                    "Mission démarrée.".to_string()
                } else {
                    format!("Mission démarrée : {}", label.trim())
                };
                let _ = handle.emit(
                    "mission:event",
                    MissionEventPayload {
                        mission_id,
                        agent_id: String::new(),
                        content,
                    },
                );
            }
            MissionProgress::Delta {
                mission_id,
                agent_id,
                text,
            } => {
                let _ = handle.emit(
                    "mission:event",
                    MissionEventPayload {
                        mission_id,
                        agent_id,
                        content: text,
                    },
                );
            }
            MissionProgress::Event { event } => {
                let _ = handle.emit(
                    "mission:event",
                    MissionEventPayload {
                        mission_id: event.mission_id,
                        agent_id: event.agent_id,
                        content: event.content,
                    },
                );
            }
            MissionProgress::Done {
                mission_id, status, ..
            } => {
                if let Ok(mut running) = mission_cancels.lock() {
                    running.remove(&mission_id);
                }
                let _ = handle.emit(
                    "mission:done",
                    MissionDonePayload {
                        mission_id,
                        status: status.as_str().to_string(),
                    },
                );
            }
        };

        match run_mission(
            db.as_ref(),
            &backend as &dyn ChatBackend,
            &provider,
            &request,
            &cancel,
            DEFAULT_MISSION_ROUNDS,
            &mut on_progress,
        )
        .await
        {
            // `MissionProgress::Done` already emitted the terminal event.
            Ok(_) => {}
            Err(error) => {
                let _ = handle.emit(
                    "mission:event",
                    MissionEventPayload {
                        mission_id: String::new(),
                        agent_id: String::new(),
                        content: format!("Mission interrompue : {error}"),
                    },
                );
                let _ = handle.emit(
                    "mission:done",
                    MissionDonePayload {
                        mission_id: String::new(),
                        status: "failed".to_string(),
                    },
                );
            }
        }
    });
    Ok(())
}

#[tauri::command]
pub fn stop_mission(state: State<'_, AppState>, mission_id: String) -> CommandResult<bool> {
    let flag = state
        .mission_cancels
        .lock()
        .map_err(fail)?
        .get(&mission_id)
        .cloned();
    let cancelled = match flag {
        Some(flag) => {
            flag.cancel();
            true
        }
        None => false,
    };
    // Record the cancellation now, so the stored status is right even if the
    // turn is between two provider calls.
    if cancelled {
        cancel_mission(&state.db, &mission_id).map_err(fail)?;
    }
    Ok(cancelled)
}

/// Missions started in this session. A full history needs a list query in the
/// engine (`mission` module), which does not exist yet.
#[tauri::command]
pub fn list_missions(state: State<'_, AppState>, team_id: String) -> CommandResult<Vec<Mission>> {
    let ids = state
        .mission_index
        .lock()
        .map_err(fail)?
        .get(&team_id)
        .cloned()
        .unwrap_or_default();
    let mut out = Vec::new();
    for id in ids {
        if let Some(mission) = mission_header(&state.db, &id).map_err(fail)? {
            out.push(mission);
        }
    }
    Ok(out)
}

#[tauri::command]
pub fn mission_events(
    state: State<'_, AppState>,
    mission_id: String,
) -> CommandResult<Vec<MissionEvent>> {
    load_mission_events(&state.db, &mission_id).map_err(fail)
}

/* -------------------------------- team chat -------------------------------- */

#[tauri::command]
pub fn teamchat_create(state: State<'_, AppState>, team_id: String) -> CommandResult<TeamThread> {
    TeamChat::new(state.db.as_ref())
        .create(&team_id, None)
        .map_err(fail)
}

#[tauri::command]
pub fn teamchat_list(
    state: State<'_, AppState>,
    team_id: String,
) -> CommandResult<Vec<TeamThread>> {
    let threads = TeamChat::new(state.db.as_ref()).list().map_err(fail)?;
    Ok(threads
        .into_iter()
        .filter(|thread| thread.team_id == team_id)
        .collect())
}

#[tauri::command]
pub fn teamchat_messages(
    state: State<'_, AppState>,
    thread_id: String,
) -> CommandResult<Vec<ThreadMessage>> {
    TeamChat::new(state.db.as_ref())
        .messages(&thread_id)
        .map_err(fail)
}

#[tauri::command]
pub async fn teamchat_send(
    app: AppHandle,
    state: State<'_, AppState>,
    thread_id: String,
    message: String,
) -> CommandResult<String> {
    let db = state.db.clone();
    let providers = state.providers.clone();
    let cancels = state.thread_cancels.clone();
    let provider = state.provider_for(None)?;
    let cancel = CancelFlag::new();
    {
        let mut running = cancels.lock().map_err(fail)?;
        running.insert(thread_id.clone(), cancel.clone());
    }

    let options = TeamChatOptions::default();
    let outcome = {
        let chat = TeamChat::new(db.as_ref());
        let mut on_event = |event: TeamChatEvent| {
            match event {
                // The speaker is announced by its first delta; nothing to emit.
                TeamChatEvent::Turn { .. } => {}
                TeamChatEvent::Delta {
                    conversation_id,
                    agent_id,
                    text,
                } => {
                    let _ = app.emit(
                        "teamchat:turn",
                        TeamChatTurnPayload {
                            thread_id: conversation_id,
                            agent_id,
                            text,
                        },
                    );
                }
                TeamChatEvent::Message {
                    conversation_id,
                    message,
                } => {
                    let _ = app.emit(
                        "teamchat:turn",
                        TeamChatTurnPayload {
                            thread_id: conversation_id,
                            agent_id: message.agent_id.unwrap_or_default(),
                            text: message.content,
                        },
                    );
                }
            }
        };
        chat.send(
            &providers as &dyn ChatBackend,
            &provider,
            &thread_id,
            &message,
            &options,
            &cancel,
            &mut on_event,
        )
        .await
    };
    if let Ok(mut running) = cancels.lock() {
        running.remove(&thread_id);
    }
    outcome.map(|outcome| outcome.content).map_err(fail)
}

#[tauri::command]
pub fn teamchat_stop(state: State<'_, AppState>, thread_id: String) -> CommandResult<bool> {
    let flag = state
        .thread_cancels
        .lock()
        .map_err(fail)?
        .get(&thread_id)
        .cloned();
    match flag {
        Some(flag) => {
            flag.cancel();
            Ok(true)
        }
        None => Ok(false),
    }
}

/* ---------------------------- virtual machines ---------------------------- */

#[tauri::command]
pub fn vme_create(
    state: State<'_, AppState>,
    name: String,
    team_id: Option<String>,
) -> CommandResult<Machine> {
    create_vm(&state.db, &state.vm_base, &name, team_id.as_deref()).map_err(fail)
}

#[tauri::command]
pub fn vme_list(state: State<'_, AppState>) -> CommandResult<Vec<Machine>> {
    list_vms(&state.db, &state.vm_base).map_err(fail)
}

#[tauri::command]
pub fn vme_delete(state: State<'_, AppState>, id: String) -> CommandResult<bool> {
    delete_vm(&state.db, &state.vm_base, &id).map_err(fail)
}

#[tauri::command]
pub fn vme_files(state: State<'_, AppState>, id: String) -> CommandResult<Vec<MachineEntry>> {
    vm_files(&state.vm_base, &id).map_err(fail)
}

/* ----------------------------------- MCP ---------------------------------- */

/// Configured servers with their live status, file order first.
async fn mcp_statuses(state: &AppState) -> CommandResult<Vec<McpServerStatus>> {
    let configured: BTreeMap<String, McpServerConfig> = read_config_file(&state.mcp_config)
        .map_err(fail)?
        .unwrap_or_default();
    let registry = state.mcp.lock().await;
    let mut out = Vec::new();
    for (name, config) in configured {
        let status = registry.status(&name).unwrap_or(McpServerStatus {
            name: name.clone(),
            config,
            state: McpState::Stopped,
            tools: Vec::new(),
            error: None,
        });
        out.push(status);
    }
    Ok(out)
}

#[tauri::command]
pub async fn mcp_list(state: State<'_, AppState>) -> CommandResult<Vec<McpServerStatus>> {
    mcp_statuses(state.inner()).await
}

#[tauri::command]
pub fn mcp_save(state: State<'_, AppState>, server: McpServerInput) -> CommandResult<()> {
    let name = server.name.trim().to_string();
    if name.is_empty() {
        return Err("Le nom du serveur est requis.".to_string());
    }
    let mut servers = read_config_file(&state.mcp_config)
        .map_err(fail)?
        .unwrap_or_default();
    servers.insert(name, server.config);
    write_config_file(&state.mcp_config, &servers).map_err(fail)
}

#[tauri::command]
pub async fn mcp_delete(state: State<'_, AppState>, name: String) -> CommandResult<()> {
    let mut servers = read_config_file(&state.mcp_config)
        .map_err(fail)?
        .unwrap_or_default();
    servers.remove(&name);
    write_config_file(&state.mcp_config, &servers).map_err(fail)?;
    state.mcp.lock().await.disconnect(&name).await;
    Ok(())
}

#[tauri::command]
pub async fn mcp_connect(state: State<'_, AppState>, name: String) -> CommandResult<()> {
    let servers = read_config_file(&state.mcp_config)
        .map_err(fail)?
        .unwrap_or_default();
    let config = servers
        .get(&name)
        .cloned()
        .ok_or_else(|| format!("Serveur MCP inconnu : {name}"))?;
    state
        .mcp
        .lock()
        .await
        .connect(&name, config)
        .await
        .map_err(fail)
}

#[tauri::command]
pub async fn mcp_disconnect(state: State<'_, AppState>, name: String) -> CommandResult<()> {
    state.mcp.lock().await.disconnect(&name).await;
    Ok(())
}

#[tauri::command]
pub async fn mcp_status(state: State<'_, AppState>) -> CommandResult<Vec<McpServerStatus>> {
    mcp_statuses(state.inner()).await
}

/* --------------------------------- skills --------------------------------- */

#[tauri::command]
pub fn skills_list(
    state: State<'_, AppState>,
    project: Option<String>,
) -> CommandResult<Vec<SkillMeta>> {
    let project_path = project.as_deref().map(Path::new);
    Ok(list_skills(&state.home, project_path))
}

#[tauri::command]
pub fn skills_read(
    state: State<'_, AppState>,
    name: String,
    project: Option<String>,
) -> CommandResult<SkillBody> {
    let project_path = project.as_deref().map(Path::new);
    load_skill(&state.home, &name, project_path).map_err(fail)
}

/// Skills are read from disk on every call: a reload is a plain list.
#[tauri::command]
pub fn skills_reload(
    state: State<'_, AppState>,
    project: Option<String>,
) -> CommandResult<Vec<SkillMeta>> {
    skills_list(state, project)
}

/* ------------------------------- web search ------------------------------- */

#[tauri::command]
pub fn search_config(state: State<'_, AppState>) -> CommandResult<SearchConfigView> {
    load_search_config(&state.db, &state.secrets).map_err(fail)
}

#[tauri::command]
pub fn search_save(
    state: State<'_, AppState>,
    config: SearchConfigInput,
) -> CommandResult<SearchConfigView> {
    let provider = match config.provider.as_deref() {
        Some(value) if !value.trim().is_empty() => Some(
            SearchProvider::parse(value)
                .ok_or_else(|| "Fournisseur de recherche inconnu.".to_string())?,
        ),
        _ => None,
    };
    save_search_config(
        &state.db,
        &state.secrets,
        provider,
        config.api_key.as_deref(),
        config.clear_key,
    )
    .map_err(fail)
}

#[tauri::command]
pub async fn search_test(
    state: State<'_, AppState>,
    provider: Option<String>,
) -> CommandResult<String> {
    let parsed = match provider.as_deref() {
        Some(value) if !value.trim().is_empty() => Some(
            SearchProvider::parse(value)
                .ok_or_else(|| "Fournisseur de recherche inconnu.".to_string())?,
        ),
        _ => None,
    };
    test_search(&state.db, &state.secrets, parsed, None)
        .await
        .map_err(fail)
}

/* -------------------------------- automations ------------------------------ */

#[tauri::command]
pub fn automations_list(state: State<'_, AppState>) -> CommandResult<Vec<Automation>> {
    state.automations().list().map_err(fail)
}

#[tauri::command]
pub fn automations_save(
    state: State<'_, AppState>,
    automation: AutomationInput,
) -> CommandResult<Automation> {
    state.automations().save(automation).map_err(fail)
}

#[tauri::command]
pub fn automations_delete(state: State<'_, AppState>, id: String) -> CommandResult<()> {
    state.automations().delete(&id).map_err(fail)
}

#[tauri::command]
pub fn automations_runs(
    state: State<'_, AppState>,
    id: String,
) -> CommandResult<Vec<AutomationRun>> {
    state.automations().runs(&id).map_err(fail)
}

#[tauri::command]
pub async fn automations_run(
    state: State<'_, AppState>,
    id: String,
) -> CommandResult<AutomationRun> {
    let store = state.automations();
    let automation = store
        .get(&id)
        .map_err(fail)?
        .ok_or_else(|| format!("Automatisation introuvable : {id}"))?;
    let provider = state.provider_for(automation.connection_id.as_deref())?;
    let cancel = CancelFlag::new();
    {
        let mut running = state.automation_cancels.lock().map_err(fail)?;
        running.insert(id.clone(), cancel.clone());
    }
    let mut notify = |_run: &AutomationRun| {};
    let result = store
        .run_now(
            &state.providers as &dyn ChatBackend,
            &automation,
            &provider,
            &cancel,
            &mut notify,
        )
        .await;
    if let Ok(mut running) = state.automation_cancels.lock() {
        running.remove(&id);
    }
    result.map_err(fail)
}

/* -------------------------------- approvals ------------------------------- */

#[tauri::command]
pub fn approval_respond(
    state: State<'_, AppState>,
    id: String,
    approved: bool,
) -> CommandResult<bool> {
    Ok(state.approvals.respond(&id, approved))
}

/* ------------------------------ project search ---------------------------- */

#[tauri::command]
pub fn search_project(
    query: String,
    project_path: Option<String>,
) -> CommandResult<Vec<SearchHit>> {
    let root = project_path
        .filter(|path| !path.trim().is_empty())
        .ok_or_else(|| "Aucun dossier de projet ouvert.".to_string())?;
    let index = ProjectIndex::build(&root, &IndexOptions::default()).map_err(fail)?;
    let hits = index.search(
        query.trim(),
        &SearchOptions {
            include_text: true,
            ..Default::default()
        },
    );
    Ok(hits)
}

/* --------------------------------- helpers -------------------------------- */

fn emit_turn(app: &AppHandle, conversation_id: &str, event: TurnEvent) {
    let id = conversation_id.to_string();
    match event {
        TurnEvent::Delta(text) => {
            let _ = app.emit(
                "chat:delta",
                DeltaPayload {
                    conversation_id: id,
                    text,
                },
            );
        }
        TurnEvent::Thinking(text) => {
            let _ = app.emit(
                "chat:thinking",
                DeltaPayload {
                    conversation_id: id,
                    text,
                },
            );
        }
        TurnEvent::ToolStarted { name, .. } => {
            let _ = app.emit(
                "chat:tool",
                ToolPayload {
                    conversation_id: id,
                    name,
                    state: "running",
                    output: None,
                    is_error: None,
                },
            );
        }
        TurnEvent::ToolFinished {
            name,
            output,
            is_error,
        } => {
            let _ = app.emit(
                "chat:tool",
                ToolPayload {
                    conversation_id: id,
                    name,
                    state: "done",
                    output: Some(output),
                    is_error: Some(is_error),
                },
            );
        }
        TurnEvent::Done { .. } => {}
    }
}

/// Agent instructions, plus the project path when the conversation has one.
fn system_prompt(db: &Database, conversation: &Conversation) -> String {
    let mut prompt = conversation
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
        });
    if let Some(path) = &conversation.project_path {
        prompt.push_str(&format!(
            "\n\nProjet ouvert : {path}\nUtilise les outils fournis pour lister, lire, modifier et exécuter dans ce dossier."
        ));
    }
    prompt
}

/// Context shared by the mission and team-chat prompts: assigned folders and
/// the action markers an agent may emit.
mod commands_helpers {
    use openharness_core::capabilities::workspace_context;
    use openharness_core::teams::Team;

    pub fn team_context(team: &Team) -> String {
        let capabilities = team.capabilities();
        let intro = workspace_context(&capabilities, None);
        let mut context = format!("Équipe : {}\n{intro}", team.name);
        if let Some(machine) = &capabilities.virtual_machine {
            context.push_str(&format!("\nPC virtuel assigné : {machine}"));
        }
        context
    }
}
