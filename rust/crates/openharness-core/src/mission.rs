//! Team missions: a saved roster runs sequentially against a real provider.
//!
//! Ported from `mission:start` / `mission:stop` in `electron/main.ts` and
//! `docs/ORCHESTRATOR.md`. Each participant gets the original task plus every
//! previous answer, and its own conversation row holds that exchange. Results
//! are persisted as mission events and streamed to the caller while the
//! mission runs.

use rusqlite::{params, OptionalExtension};

use crate::agent::{run_turn, ChatBackend, TurnEvent, TurnOptions};
use crate::db::Database;
use crate::error::{Error, Result};
use crate::models::{
    new_id, now_iso, ChatMessage, ProviderInput, Role, TokenUsage, ToolCall, ToolResult,
};

/// Turns allowed per participant (the marker path, as in the Electron build).
pub const DEFAULT_MISSION_ROUNDS: usize = 3;

/// Mission lifecycle, persisted as a lowercase string.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum MissionStatus {
    Running,
    Completed,
    Failed,
    Cancelled,
}

impl MissionStatus {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Running => "running",
            Self::Completed => "completed",
            Self::Failed => "failed",
            Self::Cancelled => "cancelled",
        }
    }

    pub fn parse(value: &str) -> Self {
        match value {
            "completed" => Self::Completed,
            "failed" => Self::Failed,
            "cancelled" => Self::Cancelled,
            _ => Self::Running,
        }
    }
}

/// One durable mission record.
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Mission {
    pub id: String,
    pub team_id: String,
    pub title: String,
    pub status: String,
    pub result: String,
    pub created_at: String,
}

/// One persisted step of a mission.
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MissionEvent {
    pub id: String,
    pub mission_id: String,
    pub agent_id: String,
    pub content: String,
    pub created_at: String,
}

/// One agent taking part in a mission.
#[derive(Debug, Clone)]
pub struct Participant {
    pub agent_id: String,
    pub name: String,
    pub instructions: String,
}

/// What to run.
#[derive(Debug, Clone)]
pub struct MissionRequest {
    pub team_id: String,
    pub task: String,
    pub participants: Vec<Participant>,
    /// Workspace / virtual-machine intros built by the caller, appended to the
    /// participant's first message.
    pub extra_system: Option<String>,
}

/// Progress reported while the mission runs.
#[derive(Debug, Clone)]
pub enum MissionProgress {
    Started { mission_id: String },
    Delta { mission_id: String, agent_id: String, text: String },
    Event { event: MissionEvent },
    Done { mission_id: String, status: MissionStatus, result: String },
}

/// Result of one mission run.
#[derive(Debug, Clone)]
pub struct MissionOutcome {
    pub id: String,
    pub status: MissionStatus,
    pub result: String,
    pub usage: TokenUsage,
}

/// Read the roster of a team (`teams.agent_ids`, a JSON array).
///
/// Built-in agents come from code, custom ones from the `agents` table; an id
/// that resolves to neither is skipped, like the Electron build.
pub fn load_participants(db: &Database, team_id: &str) -> Result<Vec<Participant>> {
    let ids: Vec<String> = {
        let conn = db.lock();
        let raw: Option<String> = conn
            .query_row("SELECT agent_ids FROM teams WHERE id = ?1", params![team_id], |row| row.get(0))
            .optional()?;
        let raw = raw.ok_or_else(|| Error::NotFound(format!("Équipe inconnue : {team_id}")))?;
        serde_json::from_str(&raw).unwrap_or_default()
    };
    let mut participants = Vec::new();
    for id in ids {
        if let Some(agent) = crate::agents::builtin_agent(&id) {
            participants.push(Participant {
                agent_id: agent.id,
                name: agent.name,
                instructions: agent.instructions,
            });
            continue;
        }
        let custom = {
            let conn = db.lock();
            conn.query_row(
                "SELECT id,name,instructions FROM agents WHERE id = ?1",
                params![id],
                |row| {
                    Ok(Participant {
                        agent_id: row.get(0)?,
                        name: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                        instructions: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                    })
                },
            )
            .optional()?
        };
        if let Some(custom) = custom {
            participants.push(custom);
        }
    }
    Ok(participants)
}

/// Insert the mission row and return its id.
pub fn create_mission(db: &Database, team_id: &str, task: &str) -> Result<String> {
    let id = new_id();
    db.lock().execute(
        "INSERT INTO missions(id,team_id,title,status,result,created_at) VALUES(?1,?2,?3,?4,?5,?6)",
        params![id, team_id, task, MissionStatus::Running.as_str(), "", now_iso()],
    )?;
    Ok(id)
}

/// Mission header, for a UI list.
pub fn mission(db: &Database, id: &str) -> Result<Option<Mission>> {
    let conn = db.lock();
    Ok(conn
        .query_row(
            "SELECT id,team_id,title,status,result,created_at FROM missions WHERE id = ?1",
            params![id],
            |row| {
                Ok(Mission {
                    id: row.get(0)?,
                    team_id: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                    title: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                    status: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
                    result: row.get::<_, Option<String>>(4)?.unwrap_or_default(),
                    created_at: row.get::<_, Option<String>>(5)?.unwrap_or_default(),
                })
            },
        )
        .optional()?)
}

/// Events of one mission, oldest first.
pub fn mission_events(db: &Database, mission_id: &str) -> Result<Vec<MissionEvent>> {
    let conn = db.lock();
    let mut statement = conn.prepare(
        "SELECT id,mission_id,agent_id,content,created_at FROM mission_events
         WHERE mission_id = ?1 ORDER BY created_at, rowid",
    )?;
    let rows = statement.query_map(params![mission_id], |row| {
        Ok(MissionEvent {
            id: row.get(0)?,
            mission_id: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
            agent_id: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
            content: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
            created_at: row.get::<_, Option<String>>(4)?.unwrap_or_default(),
        })
    })?;
    let mut out = Vec::new();
    for row in rows {
        out.push(row?);
    }
    Ok(out)
}

/// Stop a mission: the flag aborts the running turn, the status is written now.
pub fn cancel_mission(db: &Database, mission_id: &str) -> Result<()> {
    db.lock().execute(
        "UPDATE missions SET status = ?2 WHERE id = ?1",
        params![mission_id, MissionStatus::Cancelled.as_str()],
    )?;
    Ok(())
}

/// Append one mission event and return it.
pub fn record_event(db: &Database, mission_id: &str, agent_id: &str, content: &str) -> Result<MissionEvent> {
    let event = MissionEvent {
        id: new_id(),
        mission_id: mission_id.to_string(),
        agent_id: agent_id.to_string(),
        content: content.to_string(),
        created_at: now_iso(),
    };
    db.lock().execute(
        "INSERT INTO mission_events(id,mission_id,agent_id,content,created_at) VALUES(?1,?2,?3,?4,?5)",
        params![event.id, event.mission_id, event.agent_id, event.content, event.created_at],
    )?;
    Ok(event)
}

/// Run a mission: every participant in roster order, each one seeing the task
/// and the previous answers.
#[allow(clippy::too_many_arguments)]
pub async fn run_mission(
    db: &Database,
    backend: &dyn ChatBackend,
    provider: &ProviderInput,
    request: &MissionRequest,
    cancel: &crate::providers::CancelFlag,
    rounds: usize,
    on_progress: &mut (dyn FnMut(MissionProgress) + Send),
) -> Result<MissionOutcome> {
    let task = request.task.trim();
    if task.is_empty() {
        return Err(Error::invalid("Équipe ou mission manquante."));
    }
    if request.participants.is_empty() {
        return Err(Error::invalid("L’équipe est vide."));
    }

    let mission_id = create_mission(db, &request.team_id, task)?;
    on_progress(MissionProgress::Started { mission_id: mission_id.clone() });

    let mut context = format!("Mission: {task}");
    let mut usage = TokenUsage::default();
    let mut cancelled = false;

    for participant in &request.participants {
        if cancel.is_cancelled() {
            cancelled = true;
            break;
        }
        let start = record_event(
            db,
            &mission_id,
            &participant.agent_id,
            &format!("{} démarre son analyse.", participant.name),
        )?;
        on_progress(MissionProgress::Event { event: start });

        // One conversation per participant keeps every mission step readable.
        let conversation_id = new_id();
        db.lock().execute(
            "INSERT INTO conversations(id,title,agent_id,connection_id,created_at) VALUES(?1,?2,?3,NULL,?4)",
            params![
                conversation_id,
                format!("Mission — {}", truncate_chars(task, 40)),
                participant.agent_id,
                now_iso()
            ],
        )?;

        let mut first = format!(
            "Mission globale: {task}\n\nContexte et résultats des agents précédents:\n{context}"
        );
        if let Some(extra) = &request.extra_system {
            if !extra.trim().is_empty() {
                first.push_str(&format!(
                    "\n{extra}\n\nPour obtenir le contenu d'un fichier ou exécuter une action, utilise les lignes actions décrites ci-dessus dans ta réponse."
                ));
            }
        }
        save_message(db, &conversation_id, Role::User, &first, None)?;

        let mut messages = vec![ChatMessage::system(system_prompt(participant, request))];
        messages.extend(load_history(db, &conversation_id, None)?);
        let baseline = messages.len();

        let turn_options = TurnOptions { max_steps: rounds.max(1), ..Default::default() };
        let agent_id = participant.agent_id.clone();
        let mission_for_events = mission_id.clone();
        let mut on_event = |event: TurnEvent| {
            if let TurnEvent::Delta(text) = event {
                on_progress(MissionProgress::Delta {
                    mission_id: mission_for_events.clone(),
                    agent_id: agent_id.clone(),
                    text,
                });
            }
        };
        let outcome = run_turn(
            backend,
            provider,
            &mut messages,
            None,
            cancel,
            &turn_options,
            &mut on_event,
        )
        .await;

        let outcome = match outcome {
            Ok(outcome) => outcome,
            Err(error) => {
                if cancel.is_cancelled() {
                    cancelled = true;
                    break;
                }
                db.lock().execute(
                    "UPDATE missions SET status = ?2 WHERE id = ?1",
                    params![mission_id, MissionStatus::Failed.as_str()],
                )?;
                return Err(error);
            }
        };
        usage = usage.merge(outcome.usage);

        // Persist everything the turn produced (tool calls and results included).
        for message in &messages[baseline..] {
            save_message(db, &conversation_id, message.role, &message.content, Some(message))?;
        }

        context.push_str(&format!("\n\n{}: {}", participant.name, outcome.text));
        let event = record_event(db, &mission_id, &participant.agent_id, &outcome.text)?;
        on_progress(MissionProgress::Event { event });
    }

    let status = if cancelled { MissionStatus::Cancelled } else { MissionStatus::Completed };
    db.lock().execute(
        "UPDATE missions SET status = ?2, result = ?3 WHERE id = ?1",
        params![mission_id, status.as_str(), context],
    )?;
    on_progress(MissionProgress::Done {
        mission_id: mission_id.clone(),
        status,
        result: context.clone(),
    });

    Ok(MissionOutcome { id: mission_id, status, result: context, usage })
}

/// Agent instructions plus the workspace intro, as the system prompt.
fn system_prompt(participant: &Participant, request: &MissionRequest) -> String {
    match &request.extra_system {
        Some(extra) if !extra.trim().is_empty() => {
            format!("{}\n\n{}", participant.instructions, extra)
        }
        _ => participant.instructions.clone(),
    }
}

fn truncate_chars(text: &str, max: usize) -> String {
    if text.chars().count() <= max {
        return text.to_string();
    }
    text.chars().take(max).collect()
}

/// Insert one message row, keeping tool plumbing for the model.
fn save_message(
    db: &Database,
    conversation_id: &str,
    role: Role,
    content: &str,
    source: Option<&ChatMessage>,
) -> Result<()> {
    let tool_calls = source.map(|message| message.tool_calls.clone()).unwrap_or_default();
    let tool_results = source.map(|message| message.tool_results.clone()).unwrap_or_default();
    let tool_calls_json = if tool_calls.is_empty() { None } else { Some(serde_json::to_string(&tool_calls)?) };
    let tool_results_json = if tool_results.is_empty() { None } else { Some(serde_json::to_string(&tool_results)?) };
    db.lock().execute(
        "INSERT INTO messages(id,conversation_id,role,content,created_at,agent_id,tool_calls,tool_results)
         VALUES(?1,?2,?3,?4,?5,NULL,?6,?7)",
        params![
            new_id(),
            conversation_id,
            role.as_str(),
            content,
            now_iso(),
            tool_calls_json,
            tool_results_json
        ],
    )?;
    Ok(())
}

/// Stored history of one conversation, ready for a provider call.
pub(crate) fn load_history(
    db: &Database,
    conversation_id: &str,
    only_agent: Option<&str>,
) -> Result<Vec<ChatMessage>> {
    let conn = db.lock();
    let mut statement = conn.prepare(
        "SELECT role,content,agent_id,tool_calls,tool_results,hidden FROM messages
         WHERE conversation_id = ?1 ORDER BY created_at, rowid",
    )?;
    let rows = statement.query_map(params![conversation_id], |row| {
        Ok((
            row.get::<_, Option<String>>(0)?.unwrap_or_default(),
            row.get::<_, Option<String>>(1)?.unwrap_or_default(),
            row.get::<_, Option<String>>(2)?,
            row.get::<_, Option<String>>(3)?,
            row.get::<_, Option<String>>(4)?,
            row.get::<_, Option<i64>>(5)?.unwrap_or(0) != 0,
        ))
    })?;
    let mut messages = Vec::new();
    for row in rows {
        let (role, content, agent_id, tool_calls, tool_results, hidden) = row?;
        if hidden {
            continue;
        }
        if let Some(agent) = only_agent {
            if agent_id.as_deref() != Some(agent) {
                continue;
            }
        }
        messages.push(ChatMessage {
            role: Role::parse(&role),
            content,
            attachments: Vec::new(),
            tool_calls: tool_calls
                .and_then(|raw| serde_json::from_str::<Vec<ToolCall>>(&raw).ok())
                .unwrap_or_default(),
            tool_results: tool_results
                .and_then(|raw| serde_json::from_str::<Vec<ToolResult>>(&raw).ok())
                .unwrap_or_default(),
        });
    }
    Ok(messages)
}

/// Workspace intro helper used by the shell before a mission starts.
///
/// Kept here so callers do not have to know the marker catalogue; the actual
/// folder listing is built by the teams/workspace modules.
pub fn mission_context(task: &str, workspace_intro: Option<&str>) -> String {
    match workspace_intro {
        Some(intro) if !intro.trim().is_empty() => format!("{task}\n{intro}"),
        _ => task.to_string(),
    }
}

/// Unused path helper kept for symmetry with the Electron build.
#[cfg(test)]
fn _project_root_hint(root: std::path::PathBuf) -> String {
    root.to_string_lossy().to_string()
}

#[cfg(test)]
mod tests {
    use async_trait::async_trait;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;
    use crate::models::{ChatEvent, ChatMessage as ProviderMessage};
    use crate::providers::{CancelFlag, StreamOptions};

    struct ScriptedBackend {
        turns: Vec<String>,
        seen: std::sync::Mutex<Vec<String>>,
        round: AtomicUsize,
    }

    impl ScriptedBackend {
        fn new(turns: Vec<&str>) -> Self {
            Self {
                turns: turns.into_iter().map(str::to_string).collect(),
                seen: std::sync::Mutex::new(Vec::new()),
                round: AtomicUsize::new(0),
            }
        }
    }

    #[async_trait]
    impl ChatBackend for ScriptedBackend {
        async fn stream(
            &self,
            _provider: &ProviderInput,
            messages: &[ProviderMessage],
            _opts: &StreamOptions,
            _cancel: &CancelFlag,
            on_event: &mut (dyn FnMut(ChatEvent) -> bool + Send),
        ) -> crate::Result<TokenUsage> {
            let last = messages.last().map(|message| message.content.clone()).unwrap_or_default();
            self.seen.lock().unwrap().push(last);
            let index = self.round.fetch_add(1, Ordering::SeqCst);
            let answer = self.turns.get(index).cloned().unwrap_or_else(|| "FIN".to_string());
            on_event(ChatEvent::Text(answer));
            Ok(TokenUsage { input: 1, output: 1, total: 2, estimated: false })
        }
    }

    fn participant(id: &str, name: &str, instructions: &str) -> Participant {
        Participant { agent_id: id.into(), name: name.into(), instructions: instructions.into() }
    }

    fn request() -> MissionRequest {
        MissionRequest {
            team_id: "team-1".into(),
            task: "Analyse le dépôt".into(),
            participants: vec![
                participant("alpha", "Alpha", "Tu es Alpha."),
                participant("beta", "Beta", "Tu es Beta."),
            ],
            extra_system: None,
        }
    }

    #[tokio::test]
    async fn runs_participants_in_order_and_feeds_previous_output() {
        let db = Database::open_in_memory().unwrap();
        let backend = ScriptedBackend::new(vec!["Résultat A", "Résultat B"]);
        let provider = ProviderInput {
            kind: crate::models::ProviderType::Custom,
            base_url: Some("http://local".into()),
            api_key: None,
            model: "local".into(),
        };
        let mut events = Vec::new();
        let outcome = run_mission(
            &db,
            &backend,
            &provider,
            &request(),
            &CancelFlag::new(),
            DEFAULT_MISSION_ROUNDS,
            &mut |event| events.push(event),
        )
        .await
        .unwrap();

        assert_eq!(outcome.status, MissionStatus::Completed);
        assert!(outcome.result.contains("Alpha: Résultat A"));
        assert!(outcome.result.contains("Beta: Résultat B"));
        assert!(outcome.result.starts_with("Mission: Analyse le dépôt"));
        assert_eq!(outcome.usage.total, 4);

        // Beta's first message carries the mission and Alpha's answer.
        let seen = backend.seen.lock().unwrap();
        assert_eq!(seen.len(), 2);
        assert!(seen[0].contains("Mission globale: Analyse le dépôt"));
        assert!(seen[1].contains("Alpha: Résultat A"));

        // Events: two "starts" plus two results, in roster order.
        let stored = mission_events(&db, &outcome.id).unwrap();
        assert_eq!(stored.len(), 4);
        assert!(stored[0].content.contains("Alpha démarre"));
        assert_eq!(stored[1].content, "Résultat A");
        assert_eq!(stored[3].content, "Résultat B");
        assert!(events.iter().any(|event| matches!(event, MissionProgress::Done { .. })));
    }

    #[tokio::test]
    async fn persists_the_mission_row_and_one_conversation_per_participant() {
        let db = Database::open_in_memory().unwrap();
        let backend = ScriptedBackend::new(vec!["A", "B"]);
        let provider = ProviderInput {
            kind: crate::models::ProviderType::Custom,
            base_url: None,
            api_key: None,
            model: "local".into(),
        };
        let outcome = run_mission(
            &db,
            &backend,
            &provider,
            &request(),
            &CancelFlag::new(),
            DEFAULT_MISSION_ROUNDS,
            &mut |_| {},
        )
        .await
        .unwrap();

        let row = mission(&db, &outcome.id).unwrap().unwrap();
        assert_eq!(row.status, "completed");
        assert_eq!(row.title, "Analyse le dépôt");
        assert!(row.result.contains("Beta: B"), "{}", row.result);

        let conversations = db.list_conversations().unwrap();
        assert_eq!(conversations.len(), 2);
        assert!(conversations.iter().all(|c| c.title.starts_with("Mission — ")));
        let alpha_conversation = conversations
            .iter()
            .find(|conversation| conversation.agent_id.as_deref() == Some("alpha"))
            .expect("Alpha has its own conversation");
        let first = db.messages(&alpha_conversation.id).unwrap();
        assert_eq!(first.first().map(|message| message.role), Some(Role::User));
        assert!(first[0].content.contains("Mission globale"));
        assert_eq!(first.last().map(|message| message.content.as_str()), Some("A"));
    }

    #[tokio::test]
    async fn cancellation_before_the_next_participant_marks_the_mission_cancelled() {
        let db = Database::open_in_memory().unwrap();
        let backend = ScriptedBackend::new(vec!["A", "B"]);
        let provider = ProviderInput {
            kind: crate::models::ProviderType::Custom,
            base_url: None,
            api_key: None,
            model: "local".into(),
        };
        let cancel = CancelFlag::new();
        let mut seen = 0;
        let outcome = run_mission(
            &db,
            &backend,
            &provider,
            &request(),
            &cancel,
            DEFAULT_MISSION_ROUNDS,
            &mut |event| {
                if let MissionProgress::Event { .. } = event {
                    seen += 1;
                    // After Alpha's result, stop the mission.
                    if seen == 2 {
                        cancel.cancel();
                    }
                }
            },
        )
        .await
        .unwrap();
        assert_eq!(outcome.status, MissionStatus::Cancelled);
        assert!(!outcome.result.contains("Beta:"));
        assert_eq!(mission(&db, &outcome.id).unwrap().unwrap().status, "cancelled");
    }

    #[tokio::test]
    async fn empty_task_or_roster_is_refused() {
        let db = Database::open_in_memory().unwrap();
        let backend = ScriptedBackend::new(vec![]);
        let provider = ProviderInput {
            kind: crate::models::ProviderType::Custom,
            base_url: None,
            api_key: None,
            model: "local".into(),
        };
        let mut bad = request();
        bad.task = "   ".into();
        let error = run_mission(&db, &backend, &provider, &bad, &CancelFlag::new(), 3, &mut |_| {})
            .await
            .unwrap_err();
        assert!(error.to_string().contains("mission manquante"));

        let mut empty = request();
        empty.participants.clear();
        let error = run_mission(&db, &backend, &provider, &empty, &CancelFlag::new(), 3, &mut |_| {})
            .await
            .unwrap_err();
        assert!(error.to_string().contains("vide"));
    }

    #[test]
    fn mission_stop_writes_the_cancelled_status() {
        let db = Database::open_in_memory().unwrap();
        let id = create_mission(&db, "team-1", "Tâche").unwrap();
        cancel_mission(&db, &id).unwrap();
        assert_eq!(mission(&db, &id).unwrap().unwrap().status, "cancelled");
    }
}
