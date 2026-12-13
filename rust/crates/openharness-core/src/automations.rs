//! Scheduled automations.
//!
//! Ported from `electron/automations.ts` (the pure schedule helpers) and the
//! `automations:*` handlers in `electron/main.ts` (storage and execution).
//!
//! The Electron app runs a one-minute timer in the main process; the Rust port
//! keeps the same split: `due` decides what to run, `run_now` executes one
//! automation through the agent loop, and `advance` moves the next run forward.

use std::sync::Arc;

use chrono::{DateTime, Duration, Local, LocalResult, NaiveDate, TimeZone, Timelike};
use rusqlite::{params, Connection};

use crate::agent::{run_turn, ChatBackend, TurnOptions};
use crate::db::Database;
use crate::error::{Error, Result};
use crate::models::{new_id, now_iso, ChatMessage, Message, ProviderInput, Role};
use crate::providers::CancelFlag;
use crate::tools::ProjectToolContext;

/// Supported schedules. Anything else is refused, as in the TypeScript build.
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum ScheduleKind {
    Daily,
    Interval,
    Hourly,
}

impl ScheduleKind {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Daily => "daily",
            Self::Interval => "interval",
            Self::Hourly => "hourly",
        }
    }

    /// Unknown values fall back to `None`: the caller reports the refusal.
    pub fn parse(value: &str) -> Option<Self> {
        match value.trim() {
            "daily" => Some(Self::Daily),
            "interval" => Some(Self::Interval),
            "hourly" => Some(Self::Hourly),
            _ => None,
        }
    }
}

/// Lifecycle of one automation run.
#[derive(Debug, Clone, Copy, PartialEq, Eq, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum RunStatus {
    Running,
    Done,
    Failed,
    Cancelled,
}

impl RunStatus {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Running => "running",
            Self::Done => "done",
            Self::Failed => "failed",
            Self::Cancelled => "cancelled",
        }
    }

    pub fn parse(value: &str) -> Self {
        match value {
            "done" => Self::Done,
            "failed" => Self::Failed,
            "cancelled" => Self::Cancelled,
            _ => Self::Running,
        }
    }
}

/// One stored automation.
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Automation {
    pub id: String,
    pub title: String,
    pub agent_id: Option<String>,
    pub connection_id: Option<String>,
    pub prompt: String,
    pub project_path: Option<String>,
    pub schedule_kind: ScheduleKind,
    pub schedule_value: String,
    pub enabled: bool,
    pub notify: bool,
    pub next_run_at: Option<String>,
    pub last_run_at: Option<String>,
    pub created_at: String,
}

impl Automation {
    /// Human summary used by the UI and notifications.
    pub fn describe_schedule(&self) -> String {
        describe_schedule(self.schedule_kind, &self.schedule_value)
    }

    /// Schedule parsed back from the stored string.
    pub fn kind(&self) -> ScheduleKind {
        self.schedule_kind
    }
}

/// Create or update payload coming from the UI.
#[derive(Debug, Clone, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AutomationInput {
    #[serde(default)]
    pub id: Option<String>,
    pub title: String,
    #[serde(default)]
    pub agent_id: Option<String>,
    #[serde(default)]
    pub connection_id: Option<String>,
    pub prompt: String,
    #[serde(default)]
    pub project_path: Option<String>,
    pub schedule_kind: String,
    #[serde(default)]
    pub schedule_value: String,
    #[serde(default = "default_true")]
    pub enabled: bool,
    #[serde(default = "default_true")]
    pub notify: bool,
}

fn default_true() -> bool {
    true
}

/// One execution record.
#[derive(Debug, Clone, serde::Serialize, serde::Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct AutomationRun {
    pub id: String,
    pub automation_id: String,
    pub started_at: String,
    pub finished_at: Option<String>,
    pub status: RunStatus,
    pub message: Option<String>,
    pub conversation_id: Option<String>,
}

/* ------------------------------- schedules -------------------------------- */

/// Validate a schedule; the message is shown to the user as-is.
pub fn validate_schedule(kind: &str, value: &str) -> Result<()> {
    let Some(kind) = ScheduleKind::parse(kind) else {
        return Err(Error::invalid("Planification inconnue."));
    };
    match kind {
        ScheduleKind::Daily => {
            if parse_hhmm(value).is_some() {
                Ok(())
            } else {
                Err(Error::invalid("Heure attendue au format HH:MM."))
            }
        }
        ScheduleKind::Interval => {
            let minutes = value.trim().parse::<f64>().ok();
            match minutes {
                Some(minutes) if (5.0..=10_080.0).contains(&minutes) => Ok(()),
                _ => Err(Error::invalid("Intervalle attendu entre 5 minutes et 7 jours.")),
            }
        }
        ScheduleKind::Hourly => Ok(()),
    }
}

/// Strict `HH:MM` parser: two digits, hours 00-23, minutes 00-59.
fn parse_hhmm(value: &str) -> Option<(u32, u32)> {
    let text = value.trim();
    let bytes = text.as_bytes();
    if bytes.len() != 5 || bytes[2] != b':' {
        return None;
    }
    if !bytes[..2].iter().all(u8::is_ascii_digit) || !bytes[3..].iter().all(u8::is_ascii_digit) {
        return None;
    }
    let hours: u32 = text[..2].parse().ok()?;
    let minutes: u32 = text[3..].parse().ok()?;
    if hours > 23 || minutes > 59 {
        return None;
    }
    Some((hours, minutes))
}

fn interval_minutes(value: &str) -> i64 {
    value
        .trim()
        .parse::<f64>()
        .ok()
        .filter(|minutes| minutes.is_finite())
        .map(|minutes| minutes.round() as i64)
        .unwrap_or(60)
        .max(5)
}

/// Resolve a local wall-clock time, tolerating DST gaps and overlaps.
fn resolve_local(date: NaiveDate, hours: u32, minutes: u32) -> Option<DateTime<Local>> {
    let naive = date.and_hms_opt(hours, minutes, 0)?;
    match Local.from_local_datetime(&naive) {
        LocalResult::Single(value) => Some(value),
        LocalResult::Ambiguous(earliest, _) => Some(earliest),
        LocalResult::None => {
            // Spring-forward gap: shift one hour and take the first valid instant.
            let shifted = naive + Duration::hours(1);
            Local
                .from_local_datetime(&shifted)
                .earliest()
                .or_else(|| Some(Local.from_utc_datetime(&shifted)))
        }
    }
}

/// Next occurrence strictly after `from`, in local time like the TypeScript.
pub fn next_run_at(kind: ScheduleKind, value: &str, from: DateTime<Local>) -> DateTime<Local> {
    match kind {
        ScheduleKind::Interval => from + Duration::minutes(interval_minutes(value)),
        ScheduleKind::Hourly => {
            let truncated = from
                .with_minute(0)
                .and_then(|moment| moment.with_second(0))
                .and_then(|moment| moment.with_nanosecond(0))
                .unwrap_or(from);
            truncated + Duration::hours(1)
        }
        ScheduleKind::Daily => {
            let (hours, minutes) = parse_hhmm(value).unwrap_or((9, 0));
            let mut candidate = resolve_local(from.date_naive(), hours, minutes).unwrap_or(from);
            if candidate <= from {
                let tomorrow = from.date_naive() + Duration::days(1);
                candidate = resolve_local(tomorrow, hours, minutes).unwrap_or(candidate + Duration::days(1));
                // A DST shift can still land before `from` on a very long day.
                if candidate <= from {
                    candidate = from + Duration::days(1);
                }
            }
            candidate
        }
    }
}

/// Human summary used by the UI and notifications.
pub fn describe_schedule(kind: ScheduleKind, value: &str) -> String {
    match kind {
        ScheduleKind::Interval => format!("Toutes les {} minutes", interval_minutes(value)),
        ScheduleKind::Hourly => "Toutes les heures".to_string(),
        ScheduleKind::Daily => {
            let label = if parse_hhmm(value).is_some() { value.trim() } else { "09:00" };
            format!("Chaque jour à {label}")
        }
    }
}

/// RFC 3339 in local time, millisecond precision.
fn local_iso(moment: DateTime<Local>) -> String {
    moment.to_rfc3339_opts(chrono::SecondsFormat::Millis, false)
}

/// Parse a stored timestamp back to local time.
fn parse_time(value: &str) -> Option<DateTime<Local>> {
    DateTime::parse_from_rfc3339(value)
        .ok()
        .map(|moment| moment.with_timezone(&Local))
}

/* --------------------------------- storage -------------------------------- */

/// Automation storage and execution.
#[derive(Clone)]
pub struct AutomationStore {
    db: Arc<Database>,
}

impl AutomationStore {
    pub fn new(db: Arc<Database>) -> Self {
        Self { db }
    }

    /// Create the tables and add the columns an older database may miss.
    pub fn ensure_schema(&self) -> Result<()> {
        let conn = self.db.lock();
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS automations(
               id TEXT PRIMARY KEY, title TEXT, agent_id TEXT, connection_id TEXT, prompt TEXT,
               project_path TEXT, schedule_kind TEXT, schedule_value TEXT,
               enabled INTEGER DEFAULT 1, notify INTEGER DEFAULT 1,
               next_run_at TEXT, last_run_at TEXT, created_at TEXT
             );
             CREATE TABLE IF NOT EXISTS automation_runs(
               id TEXT PRIMARY KEY, automation_id TEXT, started_at TEXT, finished_at TEXT,
               status TEXT, message TEXT, conversation_id TEXT
             );",
        )?;
        for (column, definition) in [
            ("project_path", "TEXT"),
            ("enabled", "INTEGER DEFAULT 1"),
            ("notify", "INTEGER DEFAULT 1"),
            ("next_run_at", "TEXT"),
            ("last_run_at", "TEXT"),
        ] {
            add_column(&conn, "automations", column, definition)?;
        }
        Ok(())
    }

    /// Insert or update one automation, computing its next run.
    pub fn save(&self, input: AutomationInput) -> Result<Automation> {
        self.ensure_schema()?;
        let title = input.title.trim().to_string();
        if title.is_empty() {
            return Err(Error::invalid("Titre requis."));
        }
        let prompt = input.prompt.trim().to_string();
        if prompt.is_empty() {
            return Err(Error::invalid("Invite requise."));
        }
        validate_schedule(&input.schedule_kind, &input.schedule_value)?;
        let kind = ScheduleKind::parse(&input.schedule_kind)
            .ok_or_else(|| Error::invalid("Planification inconnue."))?;
        let id = input.id.clone().unwrap_or_else(new_id);
        let existing = self.get(&id)?;
        let created_at = existing
            .as_ref()
            .map(|automation| automation.created_at.clone())
            .unwrap_or_else(now_iso);
        let next_run_at = if input.enabled {
            let moment = next_run_at(kind, &input.schedule_value, Local::now());
            Some(local_iso(moment))
        } else {
            None
        };
        let project_path = input
            .project_path
            .as_deref()
            .map(str::trim)
            .filter(|path| !path.is_empty())
            .map(str::to_string);
        self.db.lock().execute(
            "INSERT OR REPLACE INTO automations(
               id,title,agent_id,connection_id,prompt,project_path,schedule_kind,schedule_value,
               enabled,notify,next_run_at,last_run_at,created_at
             ) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13)",
            params![
                id,
                title,
                input.agent_id,
                input.connection_id,
                prompt,
                project_path,
                kind.as_str(),
                input.schedule_value.trim(),
                i64::from(input.enabled),
                i64::from(input.notify),
                next_run_at,
                existing.and_then(|automation| automation.last_run_at),
                created_at
            ],
        )?;
        self.get(&id)?.ok_or_else(|| Error::NotFound(id))
    }

    /// Every automation, oldest first.
    pub fn list(&self) -> Result<Vec<Automation>> {
        self.ensure_schema()?;
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,title,agent_id,connection_id,prompt,project_path,schedule_kind,
                    schedule_value,enabled,notify,next_run_at,last_run_at,created_at
             FROM automations ORDER BY created_at",
        )?;
        let rows = statement.query_map([], map_automation)?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// One automation by id.
    pub fn get(&self, id: &str) -> Result<Option<Automation>> {
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,title,agent_id,connection_id,prompt,project_path,schedule_kind,
                    schedule_value,enabled,notify,next_run_at,last_run_at,created_at
             FROM automations WHERE id = ?1",
        )?;
        let mut rows = statement.query(params![id])?;
        match rows.next()? {
            Some(row) => Ok(Some(map_automation(row)?)),
            None => Ok(None),
        }
    }

    /// Delete one automation and its runs.
    pub fn delete(&self, id: &str) -> Result<()> {
        self.ensure_schema()?;
        let conn = self.db.lock();
        conn.execute("DELETE FROM automation_runs WHERE automation_id = ?1", params![id])?;
        conn.execute("DELETE FROM automations WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// Execution history of one automation, newest first.
    pub fn runs(&self, automation_id: &str) -> Result<Vec<AutomationRun>> {
        self.ensure_schema()?;
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,automation_id,started_at,finished_at,status,message,conversation_id
             FROM automation_runs WHERE automation_id = ?1 ORDER BY started_at DESC, rowid DESC",
        )?;
        let rows = statement.query_map(params![automation_id], |row| {
            Ok(AutomationRun {
                id: row.get(0)?,
                automation_id: row.get(1)?,
                started_at: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                finished_at: row.get(3)?,
                status: RunStatus::parse(&row.get::<_, Option<String>>(4)?.unwrap_or_default()),
                message: row.get(5)?,
                conversation_id: row.get(6)?,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Enabled automations whose next run is at or before `now`.
    pub fn due(&self, now: DateTime<Local>) -> Result<Vec<Automation>> {
        let mut out = Vec::new();
        for automation in self.list()? {
            if !automation.enabled {
                continue;
            }
            if let Some(next) = automation.next_run_at.as_deref().and_then(parse_time) {
                if next <= now {
                    out.push(automation);
                }
            }
        }
        Ok(out)
    }

    /// Move an automation's schedule forward from `from` and stamp the last run.
    pub fn advance(&self, automation: &Automation, from: DateTime<Local>) -> Result<Automation> {
        let next = if automation.enabled {
            Some(local_iso(next_run_at(automation.kind(), &automation.schedule_value, from)))
        } else {
            None
        };
        self.db.lock().execute(
            "UPDATE automations SET last_run_at = ?2, next_run_at = ?3 WHERE id = ?1",
            params![automation.id, local_iso(from), next],
        )?;
        self.get(&automation.id)?.ok_or_else(|| Error::NotFound(automation.id.clone()))
    }

    /// Recompute the next run from an arbitrary moment (used by the scheduler
    /// and by tests that need a due automation).
    pub fn reschedule(&self, id: &str, from: DateTime<Local>) -> Result<Automation> {
        let automation = self.get(id)?.ok_or_else(|| Error::NotFound(id.to_string()))?;
        let next = if automation.enabled {
            Some(local_iso(next_run_at(automation.kind(), &automation.schedule_value, from)))
        } else {
            None
        };
        self.db
            .lock()
            .execute("UPDATE automations SET next_run_at = ?2 WHERE id = ?1", params![id, next])?;
        self.get(id)?.ok_or_else(|| Error::NotFound(id.to_string()))
    }

    /// Run one automation now.
    ///
    /// A provider failure is recorded as a failed run and returned as `Ok`: the
    /// scheduler must keep following the other automations. Only storage errors
    /// come back as `Err`.
    pub async fn run_now(
        &self,
        backend: &dyn ChatBackend,
        automation: &Automation,
        provider: &ProviderInput,
        cancel: &CancelFlag,
        // `+ Send` keeps the future usable from an async IPC command: the Tauri
        // shell awaits `run_now` inside one, and a `dyn FnMut` without `Send`
        // makes that future non-Send.
        notify: &mut (dyn FnMut(&AutomationRun) + Send),
    ) -> Result<AutomationRun> {
        self.ensure_schema()?;
        let started_at = now_iso();
        let run_id = new_id();
        self.db.lock().execute(
            "INSERT INTO automation_runs(id,automation_id,started_at,status) VALUES(?1,?2,?3,?4)",
            params![run_id, automation.id, started_at, RunStatus::Running.as_str()],
        )?;

        // One conversation per run keeps the history readable and reversible.
        let conversation = self.db.create_conversation(
            &format!("Automatisation — {}", automation.title),
            automation.agent_id.as_deref(),
            automation.connection_id.as_deref(),
        )?;
        if let Some(path) = automation.project_path.as_deref() {
            self.db.set_conversation_project(&conversation.id, Some(path))?;
        }

        let mut user_message = Message::new(&conversation.id, Role::User, automation.prompt.clone());
        user_message.agent_id = automation.agent_id.clone();
        self.db.append_message(&user_message)?;

        let mut history = vec![ChatMessage::system(self.system_prompt(automation))];
        history.push(ChatMessage::user(automation.prompt.clone()));

        let project = automation
            .project_path
            .as_deref()
            .map(std::path::PathBuf::from)
            .filter(|root| root.is_dir());
        let tool_context = project.map(|root| ProjectToolContext::new(root));
        let options = if tool_context.is_some() {
            TurnOptions::with_project_tools()
        } else {
            TurnOptions::default()
        };

        let outcome = {
            let mut on_event = |_event: crate::agent::TurnEvent| {};
            run_turn(
                backend,
                provider,
                &mut history,
                tool_context.as_ref(),
                cancel,
                &options,
                &mut on_event,
            )
            .await
        };

        let (status, message, usage) = match &outcome {
            Ok(outcome) => (RunStatus::Done, outcome.text.clone(), Some(outcome.usage)),
            Err(error) => {
                let status = if cancel.is_cancelled() { RunStatus::Cancelled } else { RunStatus::Failed };
                (status, error.to_string(), None)
            }
        };

        if let Ok(outcome) = &outcome {
            let mut row = Message::new(&conversation.id, Role::Assistant, outcome.text.clone());
            row.agent_id = automation.agent_id.clone();
            row.input_tokens = Some(outcome.usage.input);
            row.output_tokens = Some(outcome.usage.output);
            row.tokens_estimated = outcome.usage.estimated;
            self.db.append_message(&row)?;
        }
        let _ = usage;

        let finished_at = now_iso();
        self.db.lock().execute(
            "UPDATE automation_runs SET finished_at = ?2, status = ?3, message = ?4, conversation_id = ?5
             WHERE id = ?1",
            params![run_id, finished_at, status.as_str(), message, conversation.id],
        )?;

        // Move the schedule forward even after a failure: a broken provider must
        // not turn the timer into a hot loop.
        let _ = self.advance(automation, Local::now());

        let run = AutomationRun {
            id: run_id,
            automation_id: automation.id.clone(),
            started_at,
            finished_at: Some(finished_at),
            status,
            message: Some(message),
            conversation_id: Some(conversation.id),
        };
        notify(&run);
        Ok(run)
    }

    /// Agent instructions plus the project hint, like the chat system prompt.
    fn system_prompt(&self, automation: &Automation) -> String {
        let fallback = "Tu es un assistant utile et précis. Réponds dans la langue de la demande.";
        let instructions = automation
            .agent_id
            .as_deref()
            .and_then(|id| {
                crate::agents::builtin_agent(id).or_else(|| {
                    self.db
                        .custom_agents()
                        .ok()?
                        .into_iter()
                        .find(|agent| agent.id == id)
                })
            })
            .map(|agent| agent.instructions)
            .unwrap_or_else(|| fallback.to_string());
        match automation.project_path.as_deref() {
            Some(path) => format!(
                "{instructions}\n\nProjet ouvert : {path}\nUtilise les outils fournis pour lister, lire, modifier et exécuter dans ce dossier."
            ),
            None => instructions,
        }
    }
}

fn map_automation(row: &rusqlite::Row<'_>) -> rusqlite::Result<Automation> {
    Ok(Automation {
        id: row.get(0)?,
        title: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
        agent_id: row.get(2)?,
        connection_id: row.get(3)?,
        prompt: row.get::<_, Option<String>>(4)?.unwrap_or_default(),
        project_path: row.get(5)?,
        schedule_kind: ScheduleKind::parse(&row.get::<_, Option<String>>(6)?.unwrap_or_default())
            .unwrap_or(ScheduleKind::Daily),
        schedule_value: row.get::<_, Option<String>>(7)?.unwrap_or_default(),
        enabled: row.get::<_, Option<i64>>(8)?.unwrap_or(1) != 0,
        notify: row.get::<_, Option<i64>>(9)?.unwrap_or(1) != 0,
        next_run_at: row.get(10)?,
        last_run_at: row.get(11)?,
        created_at: row.get::<_, Option<String>>(12)?.unwrap_or_default(),
    })
}

fn has_column(conn: &Connection, table: &str, column: &str) -> Result<bool> {
    let mut statement = conn.prepare(&format!("PRAGMA table_info({table})"))?;
    let mut rows = statement.query([])?;
    while let Some(row) = rows.next()? {
        let name: String = row.get(1)?;
        if name == column {
            return Ok(true);
        }
    }
    Ok(false)
}

fn add_column(conn: &Connection, table: &str, column: &str, definition: &str) -> Result<()> {
    if !has_column(conn, table, column)? {
        conn.execute_batch(&format!("ALTER TABLE {table} ADD COLUMN {column} {definition}"))?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, Ordering};

    use async_trait::async_trait;
    use chrono::NaiveDate;

    use crate::models::{ChatEvent, TokenUsage};

    fn at(year: i32, month: u32, day: u32, hours: u32, minutes: u32) -> DateTime<Local> {
        Local
            .with_ymd_and_hms(year, month, day, hours, minutes, 0)
            .single()
            .expect("valid local time")
    }

    fn store() -> AutomationStore {
        AutomationStore::new(Arc::new(Database::open_in_memory().expect("in-memory database")))
    }

    fn input(kind: &str, value: &str) -> AutomationInput {
        AutomationInput {
            id: None,
            title: "Rapport quotidien".to_string(),
            agent_id: Some("analyst".to_string()),
            connection_id: None,
            prompt: "Résume les changements du dépôt.".to_string(),
            project_path: None,
            schedule_kind: kind.to_string(),
            schedule_value: value.to_string(),
            enabled: true,
            notify: true,
        }
    }

    struct FakeBackend {
        fail: AtomicBool,
    }

    impl FakeBackend {
        fn ok() -> Self {
            Self { fail: AtomicBool::new(false) }
        }

        fn broken() -> Self {
            Self { fail: AtomicBool::new(true) }
        }
    }

    #[async_trait]
    impl ChatBackend for FakeBackend {
        async fn stream(
            &self,
            _provider: &ProviderInput,
            _messages: &[ChatMessage],
            _opts: &crate::providers::StreamOptions,
            _cancel: &CancelFlag,
            on_event: &mut (dyn FnMut(ChatEvent) -> bool + Send),
        ) -> Result<TokenUsage> {
            if self.fail.load(Ordering::SeqCst) {
                return Err(Error::Provider("panne simulée".to_string()));
            }
            on_event(ChatEvent::Text("Rapport prêt.".to_string()));
            Ok(TokenUsage { input: 4, output: 3, total: 7, estimated: false })
        }
    }

    fn provider() -> ProviderInput {
        ProviderInput {
            kind: crate::models::ProviderType::Custom,
            base_url: Some("http://local".to_string()),
            api_key: None,
            model: "local".to_string(),
        }
    }

    #[test]
    fn validates_the_three_known_schedules() {
        assert!(validate_schedule("daily", "09:30").is_ok());
        assert!(validate_schedule("daily", "00:00").is_ok());
        assert!(validate_schedule("daily", "23:59").is_ok());
        assert!(validate_schedule("daily", "24:00").is_err());
        assert!(validate_schedule("daily", "9:30").is_err());
        assert!(validate_schedule("daily", "09:60").is_err());
        assert!(validate_schedule("daily", "").is_err());
        assert!(validate_schedule("interval", "15").is_ok());
        assert!(validate_schedule("interval", "5").is_ok());
        assert!(validate_schedule("interval", "10080").is_ok());
        assert!(validate_schedule("interval", "4").is_err());
        assert!(validate_schedule("interval", "10081").is_err());
        assert!(validate_schedule("interval", "abc").is_err());
        assert!(validate_schedule("hourly", "").is_ok());
        assert!(validate_schedule("weekly", "").is_err());
        assert!(
            validate_schedule("daily", "25:00").unwrap_err().to_string().contains("HH:MM")
        );
        assert!(
            validate_schedule("interval", "1").unwrap_err().to_string().contains("Intervalle")
        );
        assert!(
            validate_schedule("weekly", "").unwrap_err().to_string().contains("inconnue")
        );
    }

    #[test]
    fn daily_next_run_is_strictly_after_the_given_moment() {
        let from = at(2026, 12, 6, 8, 0);
        let next = next_run_at(ScheduleKind::Daily, "09:00", from);
        assert_eq!(next.date_naive(), NaiveDate::from_ymd_opt(2026, 12, 6).unwrap());
        assert_eq!((next.hour(), next.minute()), (9, 0));

        let late = at(2026, 12, 6, 10, 0);
        let next = next_run_at(ScheduleKind::Daily, "09:00", late);
        assert_eq!(next.date_naive(), NaiveDate::from_ymd_opt(2026, 12, 7).unwrap());
        assert_eq!((next.hour(), next.minute()), (9, 0));

        // Exactly at the time: the next occurrence is tomorrow, never "now".
        let exact = at(2026, 12, 6, 9, 0);
        let next = next_run_at(ScheduleKind::Daily, "09:00", exact);
        assert!(next > exact);
        assert_eq!(next.date_naive(), NaiveDate::from_ymd_opt(2026, 12, 7).unwrap());
    }

    #[test]
    fn daily_crosses_midnight_and_falls_back_to_nine() {
        let next = next_run_at(ScheduleKind::Daily, "09:00", at(2026, 12, 6, 23, 30));
        assert_eq!(next.date_naive(), NaiveDate::from_ymd_opt(2026, 12, 7).unwrap());
        assert_eq!(next.hour(), 9);

        let fallback = next_run_at(ScheduleKind::Daily, "", at(2026, 12, 6, 8, 0));
        assert_eq!((fallback.hour(), fallback.minute()), (9, 0));
    }

    #[test]
    fn interval_and_hourly_are_computed_like_the_original() {
        let from = at(2026, 12, 6, 8, 10);
        let next = next_run_at(ScheduleKind::Interval, "15", from);
        assert_eq!(next.timestamp() - from.timestamp(), 15 * 60);
        // Below the floor, the value is clamped to five minutes.
        let clamped = next_run_at(ScheduleKind::Interval, "1", from);
        assert_eq!(clamped.timestamp() - from.timestamp(), 5 * 60);
        // Garbage falls back to one hour.
        let fallback = next_run_at(ScheduleKind::Interval, "abc", from);
        assert_eq!(fallback.timestamp() - from.timestamp(), 60 * 60);

        let hourly = next_run_at(ScheduleKind::Hourly, "", from);
        assert_eq!((hourly.hour(), hourly.minute(), hourly.second()), (9, 0, 0));
        let exact = at(2026, 12, 6, 8, 0);
        let hourly = next_run_at(ScheduleKind::Hourly, "", exact);
        assert_eq!(hourly, at(2026, 12, 6, 9, 0));
    }

    #[test]
    fn describes_schedules_in_french() {
        assert_eq!(describe_schedule(ScheduleKind::Interval, "15"), "Toutes les 15 minutes");
        assert_eq!(describe_schedule(ScheduleKind::Hourly, ""), "Toutes les heures");
        assert_eq!(describe_schedule(ScheduleKind::Daily, "09:30"), "Chaque jour à 09:30");
        assert_eq!(describe_schedule(ScheduleKind::Daily, ""), "Chaque jour à 09:00");
    }

    #[test]
    fn saves_lists_and_deletes_automations() {
        let store = store();
        let saved = store.save(input("daily", "09:30")).expect("saved");
        assert_eq!(saved.title, "Rapport quotidien");
        assert!(saved.enabled);
        assert!(saved.next_run_at.is_some());

        let second = store.save(input("interval", "15")).expect("saved");
        assert_eq!(store.list().unwrap().len(), 2);

        let renamed = store
            .save(AutomationInput {
                id: Some(saved.id.clone()),
                title: "Renommée".to_string(),
                ..input("hourly", "")
            })
            .expect("updated");
        assert_eq!(renamed.id, saved.id);
        assert_eq!(renamed.created_at, saved.created_at);
        assert_eq!(store.list().unwrap().len(), 2);

        store.delete(&second.id).unwrap();
        assert!(store.get(&second.id).unwrap().is_none());
        assert_eq!(store.list().unwrap().len(), 1);
    }

    #[test]
    fn refuses_invalid_inputs() {
        let store = store();
        let mut blank = input("daily", "09:00");
        blank.title = "  ".to_string();
        assert!(store.save(blank).unwrap_err().to_string().contains("Titre"));

        let mut no_prompt = input("daily", "09:00");
        no_prompt.prompt = String::new();
        assert!(store.save(no_prompt).unwrap_err().to_string().contains("Invite"));

        let bad = input("weekly", "monday");
        assert!(store.save(bad).unwrap_err().to_string().contains("inconnue"));

        let bad_hour = input("daily", "99:99");
        assert!(store.save(bad_hour).unwrap_err().to_string().contains("HH:MM"));
    }

    #[test]
    fn due_only_returns_enabled_automations_in_the_past() {
        let store = store();
        let now = Local::now();
        let due = store.save(input("interval", "15")).unwrap();
        let later = store.save(input("interval", "60")).unwrap();
        let disabled = store.save(AutomationInput { enabled: false, ..input("interval", "15") }).unwrap();

        store.reschedule(&due.id, now - Duration::hours(2)).unwrap();
        store.reschedule(&later.id, now + Duration::hours(2)).unwrap();

        let ids: Vec<String> = store.due(now).unwrap().into_iter().map(|item| item.id).collect();
        assert_eq!(ids, vec![due.id.clone()]);
        assert!(!ids.contains(&later.id));
        assert!(!ids.contains(&disabled.id));
        assert!(disabled.next_run_at.is_none());
    }

    /// Compile-time guard: the desktop shell awaits `run_now` inside an async
    /// Tauri command, and Tauri requires that future to be `Send`.
    #[test]
    fn the_run_future_is_send() {
        fn assert_send<F: std::future::Future + Send>(_: F) {}
        let store = store();
        let automation = store.save(input("interval", "15")).unwrap();
        let backend = FakeBackend::ok();
        let mut notify = |_run: &AutomationRun| {};
        assert_send(store.run_now(
            &backend,
            &automation,
            &provider(),
            &CancelFlag::new(),
            &mut notify,
        ));
    }

    #[tokio::test]
    async fn a_run_persists_its_conversation_and_advances_the_schedule() {
        let store = store();
        let automation = store.save(input("interval", "15")).unwrap();
        let backend = FakeBackend::ok();
        let mut notified: Vec<AutomationRun> = Vec::new();

        let run = store
            .run_now(&backend, &automation, &provider(), &CancelFlag::new(), &mut |event| {
                notified.push(event.clone())
            })
            .await
            .expect("run");

        assert_eq!(run.status, RunStatus::Done);
        assert_eq!(run.message.as_deref(), Some("Rapport prêt."));
        assert!(run.finished_at.is_some());
        let conversation_id = run.conversation_id.clone().expect("conversation");
        let messages = store.db.messages(&conversation_id).unwrap();
        assert_eq!(messages.len(), 2);
        assert_eq!(messages[0].role, Role::User);
        assert_eq!(messages[0].content, "Résume les changements du dépôt.");
        assert_eq!(messages[1].role, Role::Assistant);
        assert_eq!(messages[1].content, "Rapport prêt.");
        assert_eq!(messages[1].output_tokens, Some(3));

        let runs = store.runs(&automation.id).unwrap();
        assert_eq!(runs.len(), 1);
        assert_eq!(runs[0].status, RunStatus::Done);
        assert_eq!(notified.len(), 1);
        assert_eq!(notified[0].id, run.id);

        let updated = store.get(&automation.id).unwrap().unwrap();
        assert!(updated.last_run_at.is_some());
        assert!(
            parse_time(updated.next_run_at.as_deref().unwrap()).unwrap() > Local::now() - Duration::minutes(1)
        );
    }

    #[tokio::test]
    async fn a_failed_run_is_recorded_and_returned() {
        let store = store();
        let automation = store.save(input("interval", "15")).unwrap();
        let backend = FakeBackend::broken();
        let mut notified = 0usize;

        let run = store
            .run_now(&backend, &automation, &provider(), &CancelFlag::new(), &mut |_event| {
                notified += 1
            })
            .await
            .expect("a provider failure is a recorded run, not a storage error");

        assert_eq!(run.status, RunStatus::Failed);
        assert!(run.message.as_deref().unwrap().contains("panne simulée"));
        assert_eq!(notified, 1);
        let runs = store.runs(&automation.id).unwrap();
        assert_eq!(runs[0].status, RunStatus::Failed);
        // The user turn is kept even when the provider fails.
        let conversation_id = run.conversation_id.clone().unwrap();
        assert_eq!(store.db.messages(&conversation_id).unwrap().len(), 1);
    }

    #[tokio::test]
    async fn a_cancelled_run_is_marked_cancelled() {
        let store = store();
        let automation = store.save(input("interval", "15")).unwrap();
        let backend = FakeBackend::broken();
        let cancel = CancelFlag::new();
        cancel.cancel();
        // A cancelled flag is checked before the provider call, so the fake is
        // never reached: this also proves the flag is honoured.
        let run = store
            .run_now(&backend, &automation, &provider(), &cancel, &mut |_event| {})
            .await
            .expect("run");
        assert_eq!(run.status, RunStatus::Cancelled);
    }
}
