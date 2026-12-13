//! Per-turn file checkpoints: snapshot a file before an agent writes it, then
//! restore the whole turn in one call.

use std::path::{Path, PathBuf};
use std::sync::Arc;

use rusqlite::params;
use serde::{Deserialize, Serialize};

use crate::db::Database;
use crate::error::Result;
use crate::models::{new_id, now_iso};
use crate::tools::relative_path;

/// Files larger than this are recorded as skipped, never stored.
const MAX_SNAPSHOT_BYTES: u64 = 1024 * 1024;

/// One stored file of a checkpoint.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct CheckpointFile {
    pub id: String,
    pub checkpoint_id: String,
    pub path: String,
    pub relative: String,
    pub existed: bool,
    pub content: Option<String>,
    pub skipped: bool,
}

/// Checkpoint storage bound to one project root.
#[derive(Clone)]
pub struct CheckpointStore {
    db: Arc<Database>,
    root: PathBuf,
}

impl CheckpointStore {
    pub fn new(db: Arc<Database>, root: impl Into<PathBuf>) -> Self {
        Self { db, root: root.into() }
    }

    /// Start a checkpoint for one agent turn.
    pub fn begin(&self, conversation_id: &str, label: &str) -> Result<String> {
        let id = new_id();
        self.db.lock().execute(
            "INSERT INTO checkpoints(id,conversation_id,label,created_at,reverted) VALUES(?1,?2,?3,?4,0)",
            params![id, conversation_id, label, now_iso()],
        )?;
        Ok(id)
    }

    /// Snapshot one absolute path if it was not already recorded.
    pub fn snapshot(&self, checkpoint_id: &str, path: &Path) -> Result<()> {
        let relative = relative_path(&self.root, path);
        {
            let conn = self.db.lock();
            let existing: Option<String> = conn
                .query_row(
                    "SELECT id FROM checkpoint_files WHERE checkpoint_id = ?1 AND relative = ?2",
                    params![checkpoint_id, relative],
                    |row| row.get(0),
                )
                .ok();
            if existing.is_some() {
                return Ok(());
            }
        }
        let mut existed = false;
        let mut content: Option<String> = None;
        let mut skipped = false;
        if path.exists() && path.is_file() {
            existed = true;
            let metadata = std::fs::metadata(path)?;
            if metadata.len() > MAX_SNAPSHOT_BYTES {
                skipped = true;
            } else {
                content = Some(String::from_utf8_lossy(&std::fs::read(path)?).to_string());
            }
        }
        self.db.lock().execute(
            "INSERT INTO checkpoint_files(id,checkpoint_id,path,relative,existed,content,skipped) VALUES(?1,?2,?3,?4,?5,?6,?7)",
            params![
                new_id(),
                checkpoint_id,
                path.to_string_lossy().to_string(),
                relative,
                i64::from(existed),
                content,
                i64::from(skipped)
            ],
        )?;
        Ok(())
    }

    /// Snapshot callback for `ProjectToolContext`.
    pub fn snapshotter(&self, checkpoint_id: &str) -> Arc<dyn Fn(&Path) + Send + Sync> {
        let store = self.clone();
        let id = checkpoint_id.to_string();
        Arc::new(move |path: &Path| {
            // A failed snapshot must not abort the user's write.
            let _ = store.snapshot(&id, path);
        })
    }

    /// Files recorded for one checkpoint.
    pub fn files(&self, checkpoint_id: &str) -> Result<Vec<CheckpointFile>> {
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,checkpoint_id,path,relative,existed,content,skipped
             FROM checkpoint_files WHERE checkpoint_id = ?1 ORDER BY rowid",
        )?;
        let rows = statement.query_map(params![checkpoint_id], |row| {
            Ok(CheckpointFile {
                id: row.get(0)?,
                checkpoint_id: row.get(1)?,
                path: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                relative: row.get::<_, Option<String>>(3)?.unwrap_or_default(),
                existed: row.get::<_, Option<i64>>(4)?.unwrap_or(0) != 0,
                content: row.get(5)?,
                skipped: row.get::<_, Option<i64>>(6)?.unwrap_or(0) != 0,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }

    /// Restore every file of the checkpoint, in reverse order.
    pub fn revert(&self, checkpoint_id: &str) -> Result<usize> {
        let files = self.files(checkpoint_id)?;
        let mut restored = 0usize;
        for file in files.iter().rev() {
            if file.skipped {
                continue;
            }
            let target = PathBuf::from(&file.path);
            if file.existed {
                if let Some(content) = &file.content {
                    if let Some(parent) = target.parent() {
                        std::fs::create_dir_all(parent)?;
                    }
                    std::fs::write(&target, content)?;
                    restored += 1;
                }
            } else if target.exists() {
                if target.is_dir() {
                    let _ = std::fs::remove_dir_all(&target);
                } else {
                    std::fs::remove_file(&target)?;
                }
                restored += 1;
            }
        }
        self.db
            .lock()
            .execute("UPDATE checkpoints SET reverted = 1 WHERE id = ?1", params![checkpoint_id])?;
        Ok(restored)
    }

    /// Checkpoints of one conversation, newest first.
    pub fn list(&self, conversation_id: &str) -> Result<Vec<CheckpointSummary>> {
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,label,created_at,reverted FROM checkpoints
             WHERE conversation_id = ?1 ORDER BY created_at DESC",
        )?;
        let rows = statement.query_map(params![conversation_id], |row| {
            Ok(CheckpointSummary {
                id: row.get(0)?,
                label: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                created_at: row.get::<_, Option<String>>(2)?.unwrap_or_default(),
                reverted: row.get::<_, Option<i64>>(3)?.unwrap_or(0) != 0,
            })
        })?;
        let mut out = Vec::new();
        for row in rows {
            out.push(row?);
        }
        Ok(out)
    }
}

/// Header row shown in the UI (camelCase keys).
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct CheckpointSummary {
    pub id: String,
    pub label: String,
    pub created_at: String,
    pub reverted: bool,
}
