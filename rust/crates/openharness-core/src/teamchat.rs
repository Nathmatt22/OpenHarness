//! Team chat: one persistent thread where every roster agent answers in turn.
//!
//! Ported from the `teamchat:*` handlers in `electron/main.ts`. The user writes
//! once, then each participant runs against the same history; every answer is
//! stored with its `agent_id` so the UI can attribute the bubble.

use rusqlite::{params, OptionalExtension};

use crate::agent::{run_turn, ChatBackend, TurnEvent, TurnOptions};
use crate::db::Database;
use crate::error::{Error, Result};
use crate::models::{new_id, now_iso, ChatMessage, ProviderInput, Role, ToolCall, ToolResult};
use crate::providers::CancelFlag;

/// Hard cap on one team message (characters), as in the Electron build.
pub const MAX_MESSAGE_CHARS: usize = 50_000;
/// Turns allowed per participant in a team chat.
pub const TEAMCHAT_ROUNDS: usize = 3;

/// Rules appended to every participant's system prompt.
pub const TEAM_CHAT_RULES: &str = "Tchat d’équipe : réponds directement à l’utilisateur en tant que participant, en une seule réponse courte et naturelle. Les autres messages du fil font partie de la conversation : ne répète pas ce qu’un autre agent vient de dire, apporte seulement ce qui manque. Si la réponse a déjà été donnée, abstiens-toi de reformuler.";

/// One shared conversation attached to a team.
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TeamThread {
    pub id: String,
    pub team_id: String,
    pub title: String,
    pub created_at: String,
}

/// One visible message of the thread.
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ThreadMessage {
    pub id: String,
    pub role: String,
    pub content: String,
    pub agent_id: Option<String>,
    pub created_at: String,
}

/// Progress reported while a team turn runs.
#[derive(Debug, Clone)]
pub enum TeamChatEvent {
    /// One participant takes the floor.
    Turn { conversation_id: String, agent_id: String, name: String },
    /// A finished answer, ready to append to the thread.
    Message { conversation_id: String, message: ThreadMessage },
    /// Streamed text, attributed to the speaking participant.
    Delta { conversation_id: String, agent_id: String, text: String },
}

/// Result of one team turn.
#[derive(Debug, Clone)]
pub struct SendOutcome {
    /// Last answer of the roster, as the Electron handler returns.
    pub content: String,
    pub answered: Vec<String>,
}

/// Options of one team turn.
#[derive(Debug, Clone)]
pub struct TeamChatOptions {
    /// Participant answering first (`@mention`).
    pub mention: Option<String>,
    /// Harness context (MCP, skills, web) appended to the system prompt.
    pub extra_system: Option<String>,
    /// Workspace / VM intro appended to the very first user message.
    pub intro: Option<String>,
    pub rounds: usize,
}

impl Default for TeamChatOptions {
    fn default() -> Self {
        Self { mention: None, extra_system: None, intro: None, rounds: TEAMCHAT_ROUNDS }
    }
}

/// Storage and turn engine for team chats.
pub struct TeamChat<'a> {
    db: &'a Database,
}

impl<'a> TeamChat<'a> {
    pub fn new(db: &'a Database) -> Self {
        Self { db }
    }

    /// Create a thread; the title defaults to the team name.
    pub fn create(&self, team_id: &str, title: Option<&str>) -> Result<TeamThread> {
        let name: Option<String> = {
            let conn = self.db.lock();
            conn.query_row("SELECT name FROM teams WHERE id = ?1", params![team_id], |row| row.get(0))
                .optional()?
        };
        let name = name.ok_or_else(|| Error::NotFound("Équipe inconnue.".to_string()))?;
        let title = title
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .unwrap_or(&name)
            .to_string();
        let thread = TeamThread {
            id: new_id(),
            team_id: team_id.to_string(),
            title,
            created_at: now_iso(),
        };
        self.db.lock().execute(
            "INSERT INTO conversations(id,title,agent_id,connection_id,team_id,created_at) VALUES(?1,?2,NULL,NULL,?3,?4)",
            params![thread.id, thread.title, thread.team_id, thread.created_at],
        )?;
        Ok(thread)
    }

    /// Every team thread, newest first.
    pub fn list(&self) -> Result<Vec<TeamThread>> {
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,team_id,title,created_at FROM conversations
             WHERE team_id IS NOT NULL ORDER BY created_at DESC",
        )?;
        let rows = statement.query_map([], |row| {
            Ok(TeamThread {
                id: row.get(0)?,
                team_id: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                title: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                created_at: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// One thread, refusing a solo conversation.
    pub fn thread(&self, conversation_id: &str) -> Result<TeamThread> {
        let conn = self.db.lock();
        let thread = conn
            .query_row(
                "SELECT id,team_id,title,created_at FROM conversations WHERE id = ?1",
                params![conversation_id],
                |row| {
                    Ok(TeamThread {
                        id: row.get(0)?,
                        team_id: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                        title: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                        created_at: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
                    })
                },
            )
            .optional()?;
        match thread {
            Some(thread) if !thread.team_id.is_empty() => Ok(thread),
            _ => Err(Error::NotFound("Conversation d’équipe introuvable.".to_string())),
        }
    }

    /// Visible messages of a thread: tool plumbing stays in the database.
    pub fn messages(&self, conversation_id: &str) -> Result<Vec<ThreadMessage>> {
        self.thread(conversation_id)?;
        let rows = self.load_rows(conversation_id)?;
        Ok(visible_messages(rows))
    }

    /// Send one user message; every participant answers in roster order.
    #[allow(clippy::too_many_arguments)]
    pub async fn send(
        &self,
        backend: &dyn ChatBackend,
        provider: &ProviderInput,
        conversation_id: &str,
        content: &str,
        opts: &TeamChatOptions,
        cancel: &CancelFlag,
        on_event: &mut (dyn FnMut(TeamChatEvent) + Send),
    ) -> Result<SendOutcome> {
        let text = content.trim();
        if text.is_empty() || text.chars().count() > MAX_MESSAGE_CHARS {
            return Err(Error::invalid("Message invalide."));
        }
        let thread = self.thread(conversation_id)?;
        let mut participants = crate::mission::load_participants(self.db, &thread.team_id)?;
        if participants.is_empty() {
            return Err(Error::invalid("Cette équipe est vide."));
        }

        // The intro rides with the very first message of the thread only.
        let fresh = self.load_rows(conversation_id)?.is_empty();
        let first = match (&opts.intro, fresh) {
            (Some(intro), true) if !intro.trim().is_empty() => format!("{text}{intro}"),
            _ => text.to_string(),
        };
        self.save_message(conversation_id, Role::User, &first, None, None, None)?;

        if let Some(mention) = &opts.mention {
            if let Some(index) = participants.iter().position(|participant| &participant.agent_id == mention) {
                let first_up = participants.remove(index);
                participants.insert(0, first_up);
            }
        }

        let mut answered = Vec::new();
        let mut last = String::new();

        for participant in &participants {
            let agent_id = participant.agent_id.clone();
            on_event(TeamChatEvent::Turn {
                conversation_id: conversation_id.to_string(),
                agent_id: agent_id.clone(),
                name: participant.name.clone(),
            });

            let system = match &opts.extra_system {
                Some(extra) if !extra.trim().is_empty() => {
                    format!("{}\n\n{extra}\n\n{TEAM_CHAT_RULES}", participant.instructions)
                }
                _ => format!("{}\n\n{TEAM_CHAT_RULES}", participant.instructions),
            };
            let mut messages = vec![ChatMessage::system(system)];
            messages.extend(crate::mission::load_history(self.db, conversation_id, None)?);
            let baseline = messages.len();

            let turn_options = TurnOptions { max_steps: opts.rounds.max(1), ..Default::default() };
            let conversation_for_events = conversation_id.to_string();
            let agent_for_events = agent_id.clone();
            let mut on_turn = |event: TurnEvent| {
                if let TurnEvent::Delta(delta) = event {
                    on_event(TeamChatEvent::Delta {
                        conversation_id: conversation_for_events.clone(),
                        agent_id: agent_for_events.clone(),
                        text: delta,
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
                &mut on_turn,
            )
            .await?;

            for message in &messages[baseline..] {
                self.save_message(
                    conversation_id,
                    message.role,
                    &message.content,
                    Some(&agent_id),
                    Some(&message.tool_calls),
                    Some(&message.tool_results),
                )?;
            }

            last = outcome.text;
            answered.push(agent_id.clone());

            // Push the finished bubble as soon as it is written.
            if let Some(saved) = self.last_message(conversation_id, "assistant")? {
                on_event(TeamChatEvent::Message { conversation_id: conversation_id.to_string(), message: saved });
            }
        }

        Ok(SendOutcome { content: last, answered })
    }

    fn load_rows(&self, conversation_id: &str) -> Result<Vec<StoredRow>> {
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,role,content,agent_id,created_at,tool_calls,tool_results,hidden
             FROM messages WHERE conversation_id = ?1 ORDER BY created_at, rowid",
        )?;
        let rows = statement.query_map(params![conversation_id], |row| {
            Ok(StoredRow {
                message: ThreadMessage {
                    id: row.get(0)?,
                    role: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                    content: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                    agent_id: row.get(3)?,
                    created_at: row.get::<_, Option<String>>(4)?.unwrap_or_default(),
                },
                tool_calls: row.get::<_, Option<String>>(5)?,
                tool_results: row.get::<_, Option<String>>(6)?,
                hidden: row.get::<_, Option<i64>>(7)?.unwrap_or(0) != 0,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    fn last_message(&self, conversation_id: &str, role: &str) -> Result<Option<ThreadMessage>> {
        let conn = self.db.lock();
        Ok(conn
            .query_row(
                "SELECT id,role,content,agent_id,created_at FROM messages
                 WHERE conversation_id = ?1 AND role = ?2 ORDER BY rowid DESC LIMIT 1",
                params![conversation_id, role],
                |row| {
                    Ok(ThreadMessage {
                        id: row.get(0)?,
                        role: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                        content: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                        agent_id: row.get(3)?,
                        created_at: row.get::<_, Option<String>>(4)?.unwrap_or_default(),
                    })
                },
            )
            .optional()?)
    }

    #[allow(clippy::too_many_arguments)]
    fn save_message(
        &self,
        conversation_id: &str,
        role: Role,
        content: &str,
        agent_id: Option<&str>,
        tool_calls: Option<&[ToolCall]>,
        tool_results: Option<&[ToolResult]>,
    ) -> Result<String> {
        let id = new_id();
        let calls = tool_calls.filter(|calls| !calls.is_empty()).map(serde_json::to_string).transpose()?;
        let results = tool_results.filter(|results| !results.is_empty()).map(serde_json::to_string).transpose()?;
        self.db.lock().execute(
            "INSERT INTO messages(id,conversation_id,role,content,created_at,agent_id,tool_calls,tool_results)
             VALUES(?1,?2,?3,?4,?5,?6,?7,?8)",
            params![id, conversation_id, role.as_str(), content, now_iso(), agent_id, calls, results],
        )?;
        Ok(id)
    }
}

/// One stored row, with the plumbing fields the filter needs.
#[derive(Debug, Clone)]
struct StoredRow {
    message: ThreadMessage,
    tool_calls: Option<String>,
    tool_results: Option<String>,
    hidden: bool,
}

/// Full-line action markers, as written by the marker-driven agents.
const ACTION_NAMES: &[&str] = &[
    "WEB_SEARCH", "WEB_READ", "MTOOL", "MSKILL", "VM_RUN_WAIT", "VM_RUN", "VM_DELETE", "VM_MKDIR",
    "VM_WRITE", "VM_READ", "VM_LS", "READ", "WRITE", "DELETE", "MKDIR", "RUN_WAIT", "RUN",
];

fn has_action_marker(content: &str) -> bool {
    content.lines().any(|line| {
        let trimmed = line.trim_start();
        ACTION_NAMES.iter().any(|name| {
            trimmed
                .strip_prefix(name)
                .map(|rest| {
                    let rest = rest.trim_start_matches(['*', '_', '`', '"', '\'']);
                    rest.starts_with(':') || rest.starts_with('：')
                })
                .unwrap_or(false)
        })
    })
}

/// What the thread shows: intermediate beats and tool results are plumbing.
fn visible_messages(rows: Vec<StoredRow>) -> Vec<ThreadMessage> {
    let mut out = Vec::new();
    for (index, row) in rows.iter().enumerate() {
        if row.tool_results.is_some() || row.hidden {
            continue;
        }
        if row.message.role != "assistant" {
            out.push(row.message.clone());
            continue;
        }
        if row.message.content.trim().is_empty() {
            continue;
        }
        let has_marker = has_action_marker(&row.message.content);
        let has_tool_calls = row.tool_calls.as_deref().is_some_and(|raw| raw != "[]" && !raw.is_empty());
        let followed_by_results = rows[index + 1..].iter().any(|next| {
            next.tool_results.as_deref().is_some_and(|raw| !raw.is_empty() && raw != "[]")
                || (next.message.role == "user" && next.message.content.starts_with(crate::models::TOOL_RESULTS_PREFIX))
        });
        if (has_marker || has_tool_calls) && followed_by_results {
            continue;
        }
        out.push(row.message.clone());
    }
    out
}

#[cfg(test)]
mod tests {
    use async_trait::async_trait;
    use std::sync::atomic::{AtomicUsize, Ordering};

    use super::*;
    use crate::models::ChatEvent;
    use crate::providers::StreamOptions;

    struct ScriptedBackend {
        answers: Vec<String>,
        seen: std::sync::Mutex<Vec<String>>,
        round: AtomicUsize,
    }

    impl ScriptedBackend {
        fn new(answers: Vec<&str>) -> Self {
            Self {
                answers: answers.into_iter().map(str::to_string).collect(),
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
            messages: &[ChatMessage],
            _opts: &StreamOptions,
            _cancel: &CancelFlag,
            on_event: &mut (dyn FnMut(ChatEvent) -> bool + Send),
        ) -> crate::Result<crate::models::TokenUsage> {
            // Record the whole prompt so the shared-history assertions are real.
            let prompt = messages
                .iter()
                .map(|message| format!("{:?}: {}", message.role, message.content))
                .collect::<Vec<String>>()
                .join("\n---\n");
            self.seen.lock().unwrap().push(prompt);
            let index = self.round.fetch_add(1, Ordering::SeqCst);
            let answer = self.answers.get(index).cloned().unwrap_or_else(|| "FIN".to_string());
            on_event(ChatEvent::Text(answer));
            Ok(crate::models::TokenUsage { input: 1, output: 1, total: 2, estimated: false })
        }
    }

    fn seed_team(db: &Database, agent_ids: &[&str]) -> String {
        let team_id = "team-1";
        db.lock()
            .execute(
                "INSERT INTO teams(id,name,agent_ids,created_at) VALUES(?1,?2,?3,?4)",
                params![team_id, "Tchat", serde_json::to_string(agent_ids).unwrap(), now_iso()],
            )
            .unwrap();
        team_id.to_string()
    }

    fn seed_agent(db: &Database, name: &str, instructions: &str) -> String {
        let id = new_id();
        db.lock()
            .execute(
                "INSERT INTO agents(id,name,description,instructions,icon,tools,custom) VALUES(?1,?2,'',?3,'sparkles','[]',1)",
                params![id, name, instructions],
            )
            .unwrap();
        id
    }

    fn provider() -> ProviderInput {
        ProviderInput {
            kind: crate::models::ProviderType::Custom,
            base_url: Some("http://local".into()),
            api_key: None,
            model: "local".into(),
        }
    }

    #[tokio::test]
    async fn every_participant_answers_in_one_persisted_thread() {
        let db = Database::open_in_memory().unwrap();
        let alpha = seed_agent(&db, "Alpha", "Tu es Alpha.");
        let beta = seed_agent(&db, "Beta", "Tu es Beta.");
        seed_team(&db, &[&alpha, &beta]);

        let chat = TeamChat::new(&db);
        let thread = chat.create("team-1", None).unwrap();
        assert_eq!(thread.title, "Tchat");

        let backend = ScriptedBackend::new(vec!["Réponse d’Alpha.", "Réponse de Beta."]);
        let mut events = Vec::new();
        let outcome = chat
            .send(
                &backend,
                &provider(),
                &thread.id,
                "Bonjour l’équipe",
                &TeamChatOptions::default(),
                &CancelFlag::new(),
                &mut |event| events.push(event),
            )
            .await
            .unwrap();

        assert_eq!(outcome.content, "Réponse de Beta.");
        assert_eq!(outcome.answered, vec![alpha.clone(), beta.clone()]);

        // Roster order, and Beta sees Alpha's answer in the shared history.
        let seen = backend.seen.lock().unwrap();
        assert_eq!(seen.len(), 2);
        assert!(seen[0].contains("Tu es Alpha."));
        assert!(seen[0].contains("Bonjour l’équipe"));
        assert!(seen[1].contains("Tu es Beta."));
        assert!(seen[1].contains("Réponse d’Alpha."));

        // Persisted: user, assistant(Alpha), assistant(Beta) — attributed.
        let messages = chat.messages(&thread.id).unwrap();
        assert_eq!(messages.len(), 3);
        assert_eq!(messages[0].role, "user");
        assert_eq!(messages[0].content, "Bonjour l’équipe");
        assert_eq!(messages[1].agent_id.as_deref(), Some(alpha.as_str()));
        assert_eq!(messages[2].agent_id.as_deref(), Some(beta.as_str()));

        let turns: Vec<String> = events
            .iter()
            .filter_map(|event| match event {
                TeamChatEvent::Turn { agent_id, .. } => Some(agent_id.clone()),
                _ => None,
            })
            .collect();
        assert_eq!(turns, vec![alpha.clone(), beta.clone()]);
        let bubbles = events
            .iter()
            .filter(|event| matches!(event, TeamChatEvent::Message { .. }))
            .count();
        assert_eq!(bubbles, 2);

        // The thread is listed and readable again.
        assert!(chat.list().unwrap().iter().any(|row| row.id == thread.id));
    }

    #[tokio::test]
    async fn mention_moves_a_participant_first_and_intro_rides_once() {
        let db = Database::open_in_memory().unwrap();
        let alpha = seed_agent(&db, "Alpha", "Tu es Alpha.");
        let beta = seed_agent(&db, "Beta", "Tu es Beta.");
        seed_team(&db, &[&alpha, &beta]);
        let chat = TeamChat::new(&db);
        let thread = chat.create("team-1", Some("Sujet")).unwrap();
        assert_eq!(chat.thread(&thread.id).unwrap().title, "Sujet");

        let backend = ScriptedBackend::new(vec!["B", "A"]);
        let options = TeamChatOptions { mention: Some(beta.clone()), intro: Some("INTRO".into()), ..Default::default() };
        chat.send(&backend, &provider(), &thread.id, "salut", &options, &CancelFlag::new(), &mut |_| {})
            .await
            .unwrap();

        let turns = chat.messages(&thread.id).unwrap();
        assert_eq!(turns[1].agent_id.as_deref(), Some(beta.as_str()));
        assert_eq!(turns[2].agent_id.as_deref(), Some(alpha.as_str()));
        assert!(turns[0].content.contains("INTRO"));

        // Second message: no intro again.
        let backend = ScriptedBackend::new(vec!["B2", "A2"]);
        chat.send(&backend, &provider(), &thread.id, "encore", &TeamChatOptions::default(), &CancelFlag::new(), &mut |_| {})
            .await
            .unwrap();
        let all = chat.messages(&thread.id).unwrap();
        let last_user = all.iter().rev().find(|message| message.role == "user").unwrap();
        assert_eq!(last_user.content, "encore");
    }

    #[tokio::test]
    async fn refuses_a_solo_conversation_and_a_bad_message() {
        let db = Database::open_in_memory().unwrap();
        let chat = TeamChat::new(&db);
        let solo = db.create_conversation("Solo", None, None).unwrap();

        let backend = ScriptedBackend::new(vec![]);
        let error = chat
            .send(&backend, &provider(), &solo.id, "salut", &TeamChatOptions::default(), &CancelFlag::new(), &mut |_| {})
            .await
            .unwrap_err();
        assert!(error.to_string().contains("Conversation d’équipe introuvable"));

        seed_team(&db, &[]);
        let thread = chat.create("team-1", None).unwrap();
        let empty = chat
            .send(&backend, &provider(), &thread.id, "salut", &TeamChatOptions::default(), &CancelFlag::new(), &mut |_| {})
            .await
            .unwrap_err();
        assert!(empty.to_string().contains("vide"));

        let blank = chat
            .send(&backend, &provider(), &thread.id, "   ", &TeamChatOptions::default(), &CancelFlag::new(), &mut |_| {})
            .await
            .unwrap_err();
        assert!(blank.to_string().contains("Message invalide"));
    }

    #[test]
    fn hides_tool_plumbing_from_the_thread() {
        let rows = vec![
            StoredRow {
                message: ThreadMessage {
                    id: "1".into(),
                    role: "user".into(),
                    content: "lis brief.md".into(),
                    agent_id: None,
                    created_at: now_iso(),
                },
                tool_calls: None,
                tool_results: None,
                hidden: false,
            },
            StoredRow {
                message: ThreadMessage {
                    id: "2".into(),
                    role: "assistant".into(),
                    content: "READ: brief.md".into(),
                    agent_id: Some("a".into()),
                    created_at: now_iso(),
                },
                tool_calls: None,
                tool_results: None,
                hidden: false,
            },
            StoredRow {
                message: ThreadMessage {
                    id: "3".into(),
                    role: "user".into(),
                    content: format!("{} FILE_CONTENT brief.md", crate::models::TOOL_RESULTS_PREFIX),
                    agent_id: None,
                    created_at: now_iso(),
                },
                tool_calls: None,
                tool_results: Some("[{\"id\":\"c\"}]".into()),
                hidden: false,
            },
            StoredRow {
                message: ThreadMessage {
                    id: "4".into(),
                    role: "assistant".into(),
                    content: "Le fichier contient v1.".into(),
                    agent_id: Some("a".into()),
                    created_at: now_iso(),
                },
                tool_calls: None,
                tool_results: None,
                hidden: false,
            },
        ];
        let visible = visible_messages(rows);
        assert_eq!(visible.len(), 2);
        assert_eq!(visible[0].content, "lis brief.md");
        assert_eq!(visible[1].content, "Le fichier contient v1.");
    }
}
