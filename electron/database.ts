import Database from 'better-sqlite3';
import { app } from 'electron';
import path from 'node:path';
let db: Database.Database;
export function initDatabase() {
  db = new Database(path.join(app.getPath('userData'), 'openharness.sqlite'));
  db.pragma('journal_mode = WAL');
  db.exec(`CREATE TABLE IF NOT EXISTS connections(id TEXT PRIMARY KEY,name TEXT,type TEXT,base_url TEXT,model TEXT,secret TEXT,created_at TEXT);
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
    CREATE TABLE IF NOT EXISTS site_accounts(id TEXT PRIMARY KEY,name TEXT,site TEXT,login_url TEXT,username TEXT,secret TEXT,notes TEXT,created_at TEXT);`);
  migrate(db);
  return db;
}

function migrate(database: Database.Database) {
  const columns = (table: string) => database.prepare(`pragma table_info(${table})`).all() as { name: string }[];
  if (!columns('conversations').some((c) => c.name === 'connection_id')) {
    database.exec('ALTER TABLE conversations ADD COLUMN connection_id TEXT');
  }
  if (!columns('teams').some((c) => c.name === 'folders')) {
    database.exec('ALTER TABLE teams ADD COLUMN folders TEXT');
  }
  if (!columns('teams').some((c) => c.name === 'allow_run')) {
    database.exec('ALTER TABLE teams ADD COLUMN allow_run INTEGER DEFAULT 0');
  }
  if (!columns('conversations').some((c) => c.name === 'team_id')) {
    database.exec('ALTER TABLE conversations ADD COLUMN team_id TEXT');
  }
  if (!columns('messages').some((c) => c.name === 'agent_id')) {
    database.exec('ALTER TABLE messages ADD COLUMN agent_id TEXT');
  }
  if (!columns('teams').some((c) => c.name === 'virtual_machine')) {
    database.exec('ALTER TABLE teams ADD COLUMN virtual_machine TEXT');
  }
  if (!columns('teams').some((c) => c.name === 'vm_allow_run')) {
    database.exec('ALTER TABLE teams ADD COLUMN vm_allow_run INTEGER DEFAULT 0');
  }
  // Token usage and generation time of one assistant answer (nullable: old
  // messages and providers that report nothing stay empty).
  const messageColumns = columns('messages');
  if (!messageColumns.some((c) => c.name === 'input_tokens')) {
    database.exec('ALTER TABLE messages ADD COLUMN input_tokens INTEGER');
  }
  if (!messageColumns.some((c) => c.name === 'output_tokens')) {
    database.exec('ALTER TABLE messages ADD COLUMN output_tokens INTEGER');
  }
  if (!messageColumns.some((c) => c.name === 'duration_ms')) {
    database.exec('ALTER TABLE messages ADD COLUMN duration_ms INTEGER');
  }
  if (!messageColumns.some((c) => c.name === 'tokens_estimated')) {
    database.exec('ALTER TABLE messages ADD COLUMN tokens_estimated INTEGER DEFAULT 0');
  }
  // Attachments ride with the user message (name, mime, inline payload).
  if (!messageColumns.some((c) => c.name === 'attachments')) {
    database.exec('ALTER TABLE messages ADD COLUMN attachments TEXT');
  }
  // Discussion folders: a conversation lives in at most one folder.
  if (!columns('conversations').some((c) => c.name === 'folder_id')) {
    database.exec('ALTER TABLE conversations ADD COLUMN folder_id TEXT');
  }
  // Incognito threads are never listed and are wiped at every launch.
  if (!columns('conversations').some((c) => c.name === 'incognito')) {
    database.exec('ALTER TABLE conversations ADD COLUMN incognito INTEGER DEFAULT 0');
  }
  // Coding agent: a conversation can be attached to a project folder, and the
  // provider history keeps native tool calls/results next to the text.
  const conversationColumns = columns('conversations');
  if (!conversationColumns.some((c) => c.name === 'project_path')) {
    database.exec('ALTER TABLE conversations ADD COLUMN project_path TEXT');
  }
  const messageColumns2 = columns('messages');
  if (!messageColumns2.some((c) => c.name === 'tool_calls')) {
    database.exec('ALTER TABLE messages ADD COLUMN tool_calls TEXT');
  }
  if (!messageColumns2.some((c) => c.name === 'tool_results')) {
    database.exec('ALTER TABLE messages ADD COLUMN tool_results TEXT');
  }
  // Intermediate assistant text superseded by an automatic verification pass.
  if (!messageColumns2.some((c) => c.name === 'hidden')) {
    database.exec('ALTER TABLE messages ADD COLUMN hidden INTEGER DEFAULT 0');
  }
  // One provider, several models (JSON string array); `model` keeps the default.
  if (!columns('connections').some((c) => c.name === 'models')) {
    database.exec('ALTER TABLE connections ADD COLUMN models TEXT');
  }
  // Per-conversation model picked in the chat composer (null = provider default).
  if (!columns('conversations').some((c) => c.name === 'model')) {
    database.exec('ALTER TABLE conversations ADD COLUMN model TEXT');
  }
  // Per-turn file checkpoints (revert an agent turn as a whole).
  database.exec(`CREATE TABLE IF NOT EXISTS checkpoints(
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
    );`);
}
export function database() { if (!db) throw new Error('Database not initialized'); return db; }
