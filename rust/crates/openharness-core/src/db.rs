//! SQLite storage: settings, connections, agents, conversations, messages.
//!
//! Schema and columns mirror the Electron release so an existing
//! `openharness.sqlite` file opens without a migration step.

use std::path::Path;
use std::sync::{Mutex, MutexGuard};

use rusqlite::{params, Connection, OptionalExtension};

use crate::error::Result;
use crate::models::{
    new_id, now_iso, Agent, Conversation, Message, ProviderConnection, ProviderType, Role,
};

/// Thread-safe handle on the local database.
pub struct Database {
    conn: Mutex<Connection>,
}

const SCHEMA: &str = r#"
CREATE TABLE IF NOT EXISTS connections(id TEXT PRIMARY KEY,name TEXT,type TEXT,base_url TEXT,model TEXT,secret TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS agents(id TEXT PRIMARY KEY,name TEXT,description TEXT,instructions TEXT,icon TEXT,tools TEXT,custom INTEGER DEFAULT 0);
CREATE TABLE IF NOT EXISTS conversations(id TEXT PRIMARY KEY,title TEXT,agent_id TEXT,connection_id TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS folders(id TEXT PRIMARY KEY,name TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS file_edits(id TEXT PRIMARY KEY,conversation_id TEXT,path TEXT,before TEXT,after TEXT,kind TEXT,created_at TEXT,undone INTEGER DEFAULT 0);
CREATE TABLE IF NOT EXISTS messages(id TEXT PRIMARY KEY,conversation_id TEXT,role TEXT,content TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS teams(id TEXT PRIMARY KEY,name TEXT,agent_ids TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS virtual_machines(id TEXT PRIMARY KEY,name TEXT,team_id TEXT,pages TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS missions(id TEXT PRIMARY KEY,team_id TEXT,title TEXT,status TEXT,result TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS mission_events(id TEXT PRIMARY KEY,mission_id TEXT,agent_id TEXT,content TEXT,created_at TEXT);
CREATE TABLE IF NOT EXISTS settings(key TEXT PRIMARY KEY,value TEXT);
CREATE TABLE IF NOT EXISTS checkpoints(
  id TEXT PRIMARY KEY,
  conversation_id TEXT,
  label TEXT,
  created_at TEXT,
  reverted INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS checkpoint_files(
  id TEXT PRIMARY KEY,
  checkpoint_id TEXT,
  path TEXT,
  relative TEXT,
  existed INTEGER,
  content TEXT,
  skipped INTEGER DEFAULT 0
);
CREATE TABLE IF NOT EXISTS agent_runs(
  id TEXT PRIMARY KEY,
  conversation_id TEXT,
  started_at TEXT,
  updated_at TEXT,
  status TEXT
);
CREATE TABLE IF NOT EXISTS automations(
  id TEXT PRIMARY KEY,
  title TEXT,
  agent_id TEXT,
  connection_id TEXT,
  prompt TEXT,
  project_path TEXT,
  schedule_kind TEXT,
  schedule_value TEXT,
  enabled INTEGER DEFAULT 1,
  notify INTEGER DEFAULT 1,
  next_run_at TEXT,
  last_run_at TEXT,
  created_at TEXT
);
CREATE TABLE IF NOT EXISTS automation_runs(
  id TEXT PRIMARY KEY,
  automation_id TEXT,
  started_at TEXT,
  finished_at TEXT,
  status TEXT,
  message TEXT,
  conversation_id TEXT
);
"#;

impl Database {
    /// Open (or create) the database file.
    pub fn open(path: impl AsRef<Path>) -> Result<Self> {
        let conn = Connection::open(path)?;
        // WAL returns a row, so it is queried instead of used with pragma_update.
        let _ = conn.query_row("PRAGMA journal_mode=WAL", [], |row| row.get::<_, String>(0));
        Self::init(conn)
    }

    /// In-memory database, used by tests.
    pub fn open_in_memory() -> Result<Self> {
        Self::init(Connection::open_in_memory()?)
    }

    fn init(conn: Connection) -> Result<Self> {
        conn.execute_batch(SCHEMA)?;
        migrate(&conn)?;
        Ok(Self { conn: Mutex::new(conn) })
    }

    /// Borrow the connection. A poisoned lock is recovered: a failed statement
    /// must not take the whole application down.
    pub(crate) fn lock(&self) -> MutexGuard<'_, Connection> {
        self.conn.lock().unwrap_or_else(|poisoned| poisoned.into_inner())
    }

    /// Read one settings value.
    pub fn get_setting(&self, key: &str) -> Result<Option<String>> {
        let conn = self.lock();
        let value = conn
            .query_row("SELECT value FROM settings WHERE key = ?1", params![key], |row| row.get::<_, String>(0))
            .optional()?;
        Ok(value)
    }

    /// Write one settings value.
    pub fn set_setting(&self, key: &str, value: &str) -> Result<()> {
        self.lock()
            .execute("INSERT OR REPLACE INTO settings(key, value) VALUES(?1, ?2)", params![key, value])?;
        Ok(())
    }

    /// Insert or update a provider connection.
    pub fn save_connection(&self, connection: &ProviderConnection) -> Result<()> {
        self.lock().execute(
            "INSERT OR REPLACE INTO connections(id,name,type,base_url,model,secret,created_at) VALUES(?1,?2,?3,?4,?5,?6,?7)",
            params![
                connection.id,
                connection.name,
                connection.kind.as_str(),
                connection.base_url,
                connection.model,
                connection.secret,
                connection.created_at
            ],
        )?;
        Ok(())
    }

    /// List connections, oldest first. Secrets are included for the main
    /// process only; the renderer never receives this type.
    pub fn list_connections(&self) -> Result<Vec<ProviderConnection>> {
        let conn = self.lock();
        let mut statement = conn.prepare(
            "SELECT id,name,type,base_url,model,secret,created_at FROM connections ORDER BY created_at",
        )?;
        let rows = statement.query_map([], |row| {
            Ok(ProviderConnection {
                id: row.get(0)?,
                name: row.get(1)?,
                kind: ProviderType::parse(&row.get::<_, String>(2)?),
                base_url: row.get(3)?,
                model: row.get(4)?,
                secret: row.get(5)?,
                created_at: row.get::<_, Option<String>>(6)?.unwrap_or_default(),
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Find one connection by id.
    pub fn connection(&self, id: &str) -> Result<Option<ProviderConnection>> {
        Ok(self.list_connections()?.into_iter().find(|connection| connection.id == id))
    }

    /// Delete one connection.
    pub fn delete_connection(&self, id: &str) -> Result<()> {
        self.lock().execute("DELETE FROM connections WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// Insert or update an agent (built-in agents are kept in code).
    pub fn save_agent(&self, agent: &Agent) -> Result<()> {
        let tools = serde_json::to_string(&agent.tools)?;
        self.lock().execute(
            "INSERT OR REPLACE INTO agents(id,name,description,instructions,icon,tools,custom) VALUES(?1,?2,?3,?4,?5,?6,?7)",
            params![
                agent.id,
                agent.name,
                agent.description,
                agent.instructions,
                agent.icon,
                tools,
                i64::from(agent.custom)
            ],
        )?;
        Ok(())
    }

    /// Custom agents stored in the database.
    pub fn custom_agents(&self) -> Result<Vec<Agent>> {
        let conn = self.lock();
        let mut statement = conn.prepare(
            "SELECT id,name,description,instructions,icon,tools,custom FROM agents ORDER BY rowid",
        )?;
        let rows = statement.query_map([], |row| {
            let tools: String = row.get::<_, Option<String>>(5)?.unwrap_or_else(|| "[]".to_string());
            Ok(Agent {
                id: row.get(0)?,
                name: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                description: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                instructions: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
                icon: row.get::<_, Option<String>>(4)?.unwrap_or_else(|| "sparkles".to_string()),
                tools: serde_json::from_str(&tools).unwrap_or_default(),
                custom: row.get::<_, Option<i64>>(6)?.unwrap_or(0) != 0,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Delete a custom agent.
    pub fn delete_agent(&self, id: &str) -> Result<()> {
        self.lock().execute("DELETE FROM agents WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// Create a conversation and return it.
    pub fn create_conversation(
        &self,
        title: &str,
        agent_id: Option<&str>,
        connection_id: Option<&str>,
    ) -> Result<Conversation> {
        let conversation = Conversation {
            id: new_id(),
            title: title.to_string(),
            agent_id: agent_id.map(str::to_string),
            connection_id: connection_id.map(str::to_string),
            project_path: None,
            folder_id: None,
            team_id: None,
            incognito: false,
            created_at: now_iso(),
        };
        self.lock().execute(
            "INSERT INTO conversations(id,title,agent_id,connection_id,created_at) VALUES(?1,?2,?3,?4,?5)",
            params![
                conversation.id,
                conversation.title,
                conversation.agent_id,
                conversation.connection_id,
                conversation.created_at
            ],
        )?;
        Ok(conversation)
    }

    /// List visible conversations, newest first.
    pub fn list_conversations(&self) -> Result<Vec<Conversation>> {
        let conn = self.lock();
        let mut statement = conn.prepare(
            "SELECT id,title,agent_id,connection_id,project_path,folder_id,team_id,incognito,created_at
             FROM conversations WHERE COALESCE(incognito,0) = 0 ORDER BY created_at DESC",
        )?;
        let rows = statement.query_map([], |row| {
            Ok(Conversation {
                id: row.get(0)?,
                title: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                agent_id: row.get(2)?,
                connection_id: row.get(3)?,
                project_path: row.get(4)?,
                folder_id: row.get(5)?,
                team_id: row.get(6)?,
                incognito: row.get::<_, Option<i64>>(7)?.unwrap_or(0) != 0,
                created_at: row.get::<_, Option<String>>(8)?.unwrap_or_default(),
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Find one conversation.
    pub fn conversation(&self, id: &str) -> Result<Option<Conversation>> {
        Ok(self.list_conversations()?.into_iter().find(|conversation| conversation.id == id))
    }

    /// Rename a conversation.
    pub fn rename_conversation(&self, id: &str, title: &str) -> Result<()> {
        self.lock()
            .execute("UPDATE conversations SET title = ?2 WHERE id = ?1", params![id, title])?;
        Ok(())
    }

    /// Attach or detach the project folder a conversation works in.
    pub fn set_conversation_project(&self, id: &str, project_path: Option<&str>) -> Result<()> {
        self.lock().execute(
            "UPDATE conversations SET project_path = ?2 WHERE id = ?1",
            params![id, project_path],
        )?;
        Ok(())
    }

    /// Delete a conversation and its messages.
    pub fn delete_conversation(&self, id: &str) -> Result<()> {
        let conn = self.lock();
        conn.execute("DELETE FROM messages WHERE conversation_id = ?1", params![id])?;
        conn.execute("DELETE FROM conversations WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// Append one message row.
    pub fn append_message(&self, message: &Message) -> Result<()> {
        let tool_calls = serde_json::to_string(&message.tool_calls)?;
        let tool_results = serde_json::to_string(&message.tool_results)?;
        let attachments = serde_json::to_string(&message.attachments)?;
        self.lock().execute(
            "INSERT INTO messages(
                id,conversation_id,role,content,created_at,agent_id,
                input_tokens,output_tokens,duration_ms,tokens_estimated,
                attachments,tool_calls,tool_results,hidden
             ) VALUES(?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14)",
            params![
                message.id,
                message.conversation_id,
                message.role.as_str(),
                message.content,
                message.created_at,
                message.agent_id,
                message.input_tokens,
                message.output_tokens,
                message.duration_ms,
                i64::from(message.tokens_estimated),
                attachments,
                tool_calls,
                tool_results,
                i64::from(message.hidden)
            ],
        )?;
        Ok(())
    }

    /// Messages of one conversation, oldest first.
    pub fn messages(&self, conversation_id: &str) -> Result<Vec<Message>> {
        let conn = self.lock();
        let mut statement = conn.prepare(
            "SELECT id,conversation_id,role,content,created_at,agent_id,
                    input_tokens,output_tokens,duration_ms,tokens_estimated,
                    attachments,tool_calls,tool_results,hidden
             FROM messages WHERE conversation_id = ?1 ORDER BY created_at, rowid",
        )?;
        let rows = statement.query_map(params![conversation_id], |row| {
            let role: String = row.get::<_, Option<String>>(2)?.unwrap_or_default();
            let attachments: String = row.get::<_, Option<String>>(10)?.unwrap_or_default();
            let tool_calls: String = row.get::<_, Option<String>>(11)?.unwrap_or_default();
            let tool_results: String = row.get::<_, Option<String>>(12)?.unwrap_or_default();
            Ok(Message {
                id: row.get(0)?,
                conversation_id: row.get(1)?,
                role: Role::parse(&role),
                content: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
                created_at: row.get::<_, Option<String>>(4)?.unwrap_or_default(),
                agent_id: row.get(5)?,
                input_tokens: row.get::<_, Option<i64>>(6)?.map(|value| value as u32),
                output_tokens: row.get::<_, Option<i64>>(7)?.map(|value| value as u32),
                duration_ms: row.get::<_, Option<i64>>(8)?.map(|value| value as u64),
                tokens_estimated: row.get::<_, Option<i64>>(9)?.unwrap_or(0) != 0,
                attachments: serde_json::from_str(&attachments).unwrap_or_default(),
                tool_calls: serde_json::from_str(&tool_calls).unwrap_or_default(),
                tool_results: serde_json::from_str(&tool_results).unwrap_or_default(),
                hidden: row.get::<_, Option<i64>>(13)?.unwrap_or(0) != 0,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }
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

/// Bring an older database up to the current shape, like the Electron release.
fn migrate(conn: &Connection) -> Result<()> {
    add_column(conn, "conversations", "connection_id", "TEXT")?;
    add_column(conn, "conversations", "team_id", "TEXT")?;
    add_column(conn, "conversations", "folder_id", "TEXT")?;
    add_column(conn, "conversations", "incognito", "INTEGER DEFAULT 0")?;
    add_column(conn, "conversations", "project_path", "TEXT")?;
    add_column(conn, "teams", "folders", "TEXT")?;
    add_column(conn, "teams", "allow_run", "INTEGER DEFAULT 0")?;
    add_column(conn, "teams", "virtual_machine", "TEXT")?;
    add_column(conn, "teams", "vm_allow_run", "INTEGER DEFAULT 0")?;
    add_column(conn, "messages", "agent_id", "TEXT")?;
    add_column(conn, "messages", "input_tokens", "INTEGER")?;
    add_column(conn, "messages", "output_tokens", "INTEGER")?;
    add_column(conn, "messages", "duration_ms", "INTEGER")?;
    add_column(conn, "messages", "tokens_estimated", "INTEGER DEFAULT 0")?;
    add_column(conn, "messages", "attachments", "TEXT")?;
    add_column(conn, "messages", "tool_calls", "TEXT")?;
    add_column(conn, "messages", "tool_results", "TEXT")?;
    add_column(conn, "messages", "hidden", "INTEGER DEFAULT 0")?;
    Ok(())
}
