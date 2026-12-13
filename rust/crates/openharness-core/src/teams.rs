//! Teams: persisted identity, agent selection, assigned folders, run switches
//! and the optional team virtual machine.
//!
//! Ported from the `team:save` / `team:delete` handlers of `electron/main.ts`.
//! The table and its extra columns are the ones the Electron release already
//! writes, so an existing database keeps working.

use std::sync::Arc;

use rusqlite::{params, OptionalExtension};
use serde::{Deserialize, Serialize};

use crate::capabilities::TeamCapabilities;
use crate::db::Database;
use crate::error::{Error, Result};
use crate::models::{new_id, now_iso};

/// One stored team. Serialized camelCase for the UI.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Team {
    pub id: String,
    pub name: String,
    pub agent_ids: Vec<String>,
    /// Raw stored entries, which may carry a `[WRITABLE]` flag.
    pub folders: Vec<String>,
    pub allow_run: bool,
    pub virtual_machine: Option<String>,
    pub vm_allow_run: bool,
    pub created_at: String,
}

impl Team {
    /// Decoded capabilities of this team.
    pub fn capabilities(&self) -> TeamCapabilities {
        TeamCapabilities::from_entries(
            &self.folders,
            self.allow_run,
            self.virtual_machine.clone(),
            self.vm_allow_run,
        )
    }
}

/// Payload of `team:save`. `id` empty means "create a new team".
#[derive(Debug, Clone, Default, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct TeamInput {
    #[serde(default)]
    pub id: Option<String>,
    pub name: String,
    #[serde(default)]
    pub agent_ids: Vec<String>,
    #[serde(default)]
    pub folders: Vec<String>,
    #[serde(default)]
    pub allow_run: bool,
    #[serde(default)]
    pub virtual_machine_id: Option<String>,
    #[serde(default)]
    pub vm_allow_run: bool,
}

/// Team persistence bound to one database.
#[derive(Clone)]
pub struct TeamStore {
    db: Arc<Database>,
}

impl TeamStore {
    /// Open the store, creating the team tables when the database is older.
    pub fn new(db: Arc<Database>) -> Result<Self> {
        ensure_schema(&db)?;
        Ok(Self { db })
    }

    /// Create or update a team, binding or unbinding its virtual machine.
    pub fn save(&self, input: &TeamInput) -> Result<Team> {
        let name = input.name.trim();
        if name.is_empty() {
            return Err(Error::invalid("Le nom de l’équipe est requis."));
        }
        let agent_ids: Vec<String> = input
            .agent_ids
            .iter()
            .map(|value| value.trim().to_string())
            .filter(|value| !value.is_empty())
            .collect();
        if agent_ids.is_empty() {
            return Err(Error::invalid("Sélectionnez au moins un agent."));
        }
        let mut folders: Vec<String> = Vec::new();
        for folder in &input.folders {
            let value = folder.trim();
            if !value.is_empty() && !folders.iter().any(|known| known == value) {
                folders.push(value.to_string());
            }
        }
        let id = input
            .id
            .as_deref()
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(str::to_string)
            .unwrap_or_else(new_id);
        let machine = input
            .virtual_machine_id
            .as_deref()
            .map(str::trim)
            .filter(|value| !value.is_empty())
            .map(str::to_string);
        if let Some(machine_id) = &machine {
            let owner: Option<Option<String>> = self
                .db
                .lock()
                .query_row(
                    "SELECT team_id FROM virtual_machines WHERE id = ?1",
                    params![machine_id],
                    |row| row.get::<_, Option<String>>(0),
                )
                .optional()?;
            let Some(owner) = owner else {
                return Err(Error::invalid("Environnement virtuel inconnu."));
            };
            // An empty `team_id` means "unassigned", like the Electron check.
            if let Some(owner) = owner {
                if !owner.is_empty() && owner != id {
                    return Err(Error::invalid(
                        "Cet environnement virtuel est déjà assigné à une autre équipe.",
                    ));
                }
            }
        }
        let created_at = self
            .get(&id)?
            .map(|team| team.created_at)
            .unwrap_or_else(now_iso);
        let agent_ids_json = serde_json::to_string(&agent_ids)?;
        let folders_json = serde_json::to_string(&folders)?;
        {
            let conn = self.db.lock();
            conn.execute(
                "INSERT INTO teams(id,name,agent_ids,folders,allow_run,virtual_machine,vm_allow_run,created_at)
                 VALUES(?1,?2,?3,?4,?5,?6,?7,?8)
                 ON CONFLICT(id) DO UPDATE SET name=excluded.name,agent_ids=excluded.agent_ids,
                 folders=excluded.folders,allow_run=excluded.allow_run,
                 virtual_machine=excluded.virtual_machine,vm_allow_run=excluded.vm_allow_run",
                params![
                    id,
                    name,
                    agent_ids_json,
                    folders_json,
                    i64::from(input.allow_run),
                    machine,
                    i64::from(input.vm_allow_run),
                    created_at
                ],
            )?;
            // Bind or unbind the machine to this team.
            match &machine {
                Some(machine_id) => {
                    conn.execute(
                        "UPDATE virtual_machines SET team_id = ?1 WHERE id = ?2",
                        params![id, machine_id],
                    )?;
                }
                None => {
                    conn.execute(
                        "UPDATE virtual_machines SET team_id = NULL WHERE team_id = ?1",
                        params![id],
                    )?;
                }
            }
        }
        self.get(&id)?
            .ok_or_else(|| Error::NotFound(format!("équipe {id}")))
    }

    /// Delete a team, its missions and mission events. The machine survives.
    pub fn delete(&self, id: &str) -> Result<bool> {
        let conn = self.db.lock();
        conn.execute(
            "DELETE FROM mission_events WHERE mission_id IN (SELECT id FROM missions WHERE team_id = ?1)",
            params![id],
        )?;
        conn.execute("DELETE FROM missions WHERE team_id = ?1", params![id])?;
        conn.execute("UPDATE virtual_machines SET team_id = NULL WHERE team_id = ?1", params![id])?;
        let removed = conn.execute("DELETE FROM teams WHERE id = ?1", params![id])?;
        Ok(removed > 0)
    }

    /// Every team, newest first.
    pub fn list(&self) -> Result<Vec<Team>> {
        let conn = self.db.lock();
        let mut statement = conn.prepare(
            "SELECT id,name,agent_ids,folders,allow_run,virtual_machine,vm_allow_run,created_at
             FROM teams ORDER BY created_at DESC",
        )?;
        let rows = statement.query_map([], |row| Ok(row_to_team(row)))?;
        let mut teams = Vec::new();
        for row in rows {
            teams.push(row??);
        }
        Ok(teams)
    }

    /// One team by id.
    pub fn get(&self, id: &str) -> Result<Option<Team>> {
        let conn = self.db.lock();
        let row = conn
            .query_row(
                "SELECT id,name,agent_ids,folders,allow_run,virtual_machine,vm_allow_run,created_at
                 FROM teams WHERE id = ?1",
                params![id],
                |row| Ok(row_to_team(row)),
            )
            .optional()?;
        match row {
            Some(team) => Ok(Some(team?)),
            None => Ok(None),
        }
    }

    /// Decoded capabilities of one team; empty capabilities when unknown.
    pub fn capabilities(&self, id: &str) -> Result<TeamCapabilities> {
        Ok(self.get(id)?.map(|team| team.capabilities()).unwrap_or_default())
    }

    /// Assign (`Some`) or clear (`None`) the virtual machine of a team.
    pub fn set_machine(&self, team_id: &str, machine_id: Option<&str>) -> Result<()> {
        if self.get(team_id)?.is_none() {
            return Err(Error::NotFound(format!("équipe {team_id}")));
        }
        let conn = self.db.lock();
        conn.execute(
            "UPDATE teams SET virtual_machine = ?2 WHERE id = ?1",
            params![team_id, machine_id],
        )?;
        conn.execute(
            "UPDATE virtual_machines SET team_id = NULL WHERE team_id = ?1",
            params![team_id],
        )?;
        if let Some(machine_id) = machine_id {
            conn.execute(
                "UPDATE virtual_machines SET team_id = ?1 WHERE id = ?2",
                params![team_id, machine_id],
            )?;
        }
        Ok(())
    }
}

/// One row as a `Team`, decoding the JSON columns defensively.
fn row_to_team(row: &rusqlite::Row<'_>) -> Result<Team> {
    let agent_ids: Option<String> = row.get(2)?;
    let folders: Option<String> = row.get(3)?;
    Ok(Team {
        id: row.get(0)?,
        name: row.get::<_, Option<String>>(1)?.unwrap_or_default(),
        agent_ids: agent_ids
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default(),
        folders: folders
            .and_then(|text| serde_json::from_str(&text).ok())
            .unwrap_or_default(),
        allow_run: row.get::<_, Option<i64>>(4)?.unwrap_or(0) != 0,
        virtual_machine: row.get(5)?,
        vm_allow_run: row.get::<_, Option<i64>>(6)?.unwrap_or(0) != 0,
        created_at: row.get::<_, Option<String>>(7)?.unwrap_or_default(),
    })
}

fn has_column(conn: &rusqlite::Connection, table: &str, column: &str) -> Result<bool> {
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

fn add_column(conn: &rusqlite::Connection, table: &str, column: &str, definition: &str) -> Result<()> {
    if !has_column(conn, table, column)? {
        conn.execute_batch(&format!("ALTER TABLE {table} ADD COLUMN {column} {definition}"))?;
    }
    Ok(())
}

/// Create the team tables when missing and add the optional columns.
pub fn ensure_schema(db: &Database) -> Result<()> {
    let conn = db.lock();
    conn.execute_batch(
        "CREATE TABLE IF NOT EXISTS teams(id TEXT PRIMARY KEY,name TEXT,agent_ids TEXT,created_at TEXT);
         CREATE TABLE IF NOT EXISTS virtual_machines(id TEXT PRIMARY KEY,name TEXT,team_id TEXT,pages TEXT,created_at TEXT);
         CREATE TABLE IF NOT EXISTS missions(id TEXT PRIMARY KEY,team_id TEXT,title TEXT,status TEXT,result TEXT,created_at TEXT);
         CREATE TABLE IF NOT EXISTS mission_events(id TEXT PRIMARY KEY,mission_id TEXT,agent_id TEXT,content TEXT,created_at TEXT);",
    )?;
    add_column(&conn, "teams", "folders", "TEXT")?;
    add_column(&conn, "teams", "allow_run", "INTEGER DEFAULT 0")?;
    add_column(&conn, "teams", "virtual_machine", "TEXT")?;
    add_column(&conn, "teams", "vm_allow_run", "INTEGER DEFAULT 0")?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn store() -> (Arc<Database>, TeamStore) {
        let db = Arc::new(Database::open_in_memory().unwrap());
        let store = TeamStore::new(db.clone()).unwrap();
        (db, store)
    }

    fn input(name: &str, agents: &[&str], folders: &[&str]) -> TeamInput {
        TeamInput {
            name: name.to_string(),
            agent_ids: agents.iter().map(|id| id.to_string()).collect(),
            folders: folders.iter().map(|folder| folder.to_string()).collect(),
            ..Default::default()
        }
    }

    #[test]
    fn saves_and_reads_a_team() {
        let (_db, store) = store();
        let team = store
            .save(&input("Équipe", &["developer", "tester"], &["/tmp/a", "/tmp/b [WRITABLE]"]))
            .unwrap();
        assert_eq!(team.name, "Équipe");
        assert_eq!(team.agent_ids, vec!["developer", "tester"]);
        assert_eq!(team.folders, vec!["/tmp/a", "/tmp/b [WRITABLE]"]);
        assert!(!team.allow_run);
        assert!(team.virtual_machine.is_none());
        assert!(!team.created_at.is_empty());

        let loaded = store.get(&team.id).unwrap().unwrap();
        assert_eq!(loaded, team);
        assert_eq!(store.list().unwrap().len(), 1);
    }

    #[test]
    fn rejects_a_team_without_name_or_agent() {
        let (_db, store) = store();
        let error = store.save(&input("   ", &["developer"], &[])).unwrap_err();
        assert!(error.to_string().contains("nom de l’équipe"));
        let error = store.save(&input("Équipe", &[], &[])).unwrap_err();
        assert!(error.to_string().contains("au moins un agent"));
    }

    #[test]
    fn trims_and_deduplicates_folders_and_agents() {
        let (_db, store) = store();
        let team = store
            .save(&TeamInput {
                name: "  Équipe  ".into(),
                agent_ids: vec!["developer".into(), " developer ".into()],
                folders: vec![" /tmp/a ".into(), "/tmp/a".into(), "   ".into()],
                ..Default::default()
            })
            .unwrap();
        assert_eq!(team.name, "Équipe");
        assert_eq!(team.folders, vec!["/tmp/a"]);
        // Agent ids keep the caller order; duplicates are the caller's concern
        // in the Electron build too, so only blank values are dropped here.
        assert_eq!(team.agent_ids, vec!["developer", "developer"]);
    }

    #[test]
    fn updates_keep_the_original_creation_date() {
        let (_db, store) = store();
        let team = store.save(&input("Équipe", &["developer"], &[])).unwrap();
        let updated = store
            .save(&TeamInput {
                id: Some(team.id.clone()),
                name: "Renommée".into(),
                agent_ids: vec!["tester".into()],
                allow_run: true,
                ..Default::default()
            })
            .unwrap();
        assert_eq!(updated.id, team.id);
        assert_eq!(updated.name, "Renommée");
        assert!(updated.allow_run);
        assert_eq!(updated.created_at, team.created_at);
        assert_eq!(store.list().unwrap().len(), 1);
    }

    #[test]
    fn capabilities_decode_folder_flags() {
        let (_db, store) = store();
        let team = store
            .save(&input("Équipe", &["developer"], &["/tmp/ro", "/tmp/rw [WRITABLE]"]))
            .unwrap();
        let capabilities = store.capabilities(&team.id).unwrap();
        assert_eq!(capabilities.folders, vec!["/tmp/ro", "/tmp/rw"]);
        assert_eq!(capabilities.writable.len(), 1);
        assert!(capabilities.writable.contains("/tmp/rw"));
        assert!(!capabilities.allow_run);
        assert!(!capabilities.has_machine());
    }

    #[test]
    fn unknown_capabilities_are_empty() {
        let (_db, store) = store();
        let capabilities = store.capabilities("inconnue").unwrap();
        assert!(capabilities.folders.is_empty());
    }

    #[test]
    fn assigns_an_existing_machine_and_refuses_a_foreign_one() {
        let (db, store) = store();
        db.lock()
            .execute(
                "INSERT INTO virtual_machines(id,name,team_id,pages,created_at) VALUES('vm-1','PC','', '[]','2026-01-01')",
                [],
            )
            .unwrap();
        let first = store
            .save(&TeamInput {
                name: "Équipe".into(),
                agent_ids: vec!["developer".into()],
                virtual_machine_id: Some("vm-1".into()),
                vm_allow_run: true,
                ..Default::default()
            })
            .unwrap();
        assert_eq!(first.virtual_machine.as_deref(), Some("vm-1"));
        assert!(first.vm_allow_run);

        let error = store
            .save(&TeamInput {
                name: "Autre".into(),
                agent_ids: vec!["developer".into()],
                virtual_machine_id: Some("vm-1".into()),
                ..Default::default()
            })
            .unwrap_err();
        assert!(error.to_string().contains("déjà assigné"), "{error}");

        let error = store
            .save(&TeamInput {
                name: "Autre".into(),
                agent_ids: vec!["developer".into()],
                virtual_machine_id: Some("vm-inconnue".into()),
                ..Default::default()
            })
            .unwrap_err();
        assert!(error.to_string().contains("inconnu"), "{error}");
    }

    #[test]
    fn deleting_a_team_unbinds_its_machine_and_removes_missions() {
        let (db, store) = store();
        db.lock()
            .execute(
                "INSERT INTO virtual_machines(id,name,team_id,pages,created_at) VALUES('vm-1','PC','', '[]','2026-01-01')",
                [],
            )
            .unwrap();
        let team = store
            .save(&TeamInput {
                name: "Équipe".into(),
                agent_ids: vec!["developer".into()],
                virtual_machine_id: Some("vm-1".into()),
                ..Default::default()
            })
            .unwrap();
        db.lock()
            .execute(
                "INSERT INTO missions(id,team_id,title,status,result,created_at) VALUES('m1',?1,'t','completed','', '2026-01-01')",
                params![team.id],
            )
            .unwrap();
        db.lock()
            .execute(
                "INSERT INTO mission_events(id,mission_id,agent_id,content,created_at) VALUES('e1','m1','developer','ok','2026-01-01')",
                [],
            )
            .unwrap();

        assert!(store.delete(&team.id).unwrap());
        assert!(store.get(&team.id).unwrap().is_none());
        let remaining: i64 = db
            .lock()
            .query_row("SELECT COUNT(*) FROM mission_events", [], |row| row.get(0))
            .unwrap();
        assert_eq!(remaining, 0);
        let owner: Option<String> = db
            .lock()
            .query_row("SELECT team_id FROM virtual_machines WHERE id='vm-1'", [], |row| row.get(0))
            .unwrap();
        assert!(owner.is_none());
        assert!(!store.delete("inconnue").unwrap());
    }

    #[test]
    fn set_machine_binds_and_clears() {
        let (db, store) = store();
        db.lock()
            .execute(
                "INSERT INTO virtual_machines(id,name,team_id,pages,created_at) VALUES('vm-1','PC','', '[]','2026-01-01')",
                [],
            )
            .unwrap();
        let team = store.save(&input("Équipe", &["developer"], &[])).unwrap();
        store.set_machine(&team.id, Some("vm-1")).unwrap();
        assert_eq!(
            store.get(&team.id).unwrap().unwrap().virtual_machine.as_deref(),
            Some("vm-1")
        );
        store.set_machine(&team.id, None).unwrap();
        assert!(store.get(&team.id).unwrap().unwrap().virtual_machine.is_none());
        assert!(store.set_machine("inconnue", None).is_err());
    }
}
