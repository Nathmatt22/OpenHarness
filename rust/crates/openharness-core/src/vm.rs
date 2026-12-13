//! Team virtual machines ("PC virtuel").
//!
//! A machine is a private workspace under `<base>/vm-environments/<id>`, owned
//! by at most one team and isolated from the host layout:
//!
//! - every path an agent touches is resolved inside the machine root;
//! - commands run with the machine folder as working directory, as an argv
//!   array (no shell interpolation);
//! - the web surface is a self-contained HTML desktop page that loads no
//!   remote asset.

use std::path::{Component, Path, PathBuf};
use std::process::Stdio;
use std::time::Duration;

use rusqlite::params;
use serde::{Deserialize, Serialize};

use crate::db::Database;
use crate::error::{Error, Result};
use crate::models::{new_id, now_iso};

/// Hard cap on captured command output.
const MAX_OUTPUT_BYTES: usize = 8192;
/// Upper bound before `vm_run(wait = true)` reports a timeout.
const MAX_WAIT_MS: u64 = 120_000;
/// Upper bound before a detached `vm_run` stops being followed.
const MAX_RUN_MS: u64 = 30_000;
const MAX_LIST_ENTRIES: usize = 200;
const MAX_FILE_BYTES: u64 = 64 * 1024;
const MAX_WRITE_BYTES: usize = 512 * 1024;
const LOCK: &str = "machine.lock";
const DESKTOP: &str = "bureau.html";

/// One shortcut rendered on the machine desktop.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct MachinePage {
    pub label: String,
    pub url: String,
}

/// One machine row, as returned to the UI.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Machine {
    pub id: String,
    pub name: String,
    pub team_id: Option<String>,
    pub pages: Vec<MachinePage>,
    pub created_at: String,
    /// False while a provisioning or teardown lock is present.
    pub ready: bool,
}

/// One entry of a machine folder.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct MachineEntry {
    pub name: String,
    #[serde(rename = "type")]
    pub kind: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub size: Option<u64>,
}

/// Result of one `VM_RUN`.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct MachineRunResult {
    pub ok: bool,
    pub summary: String,
}

/* ------------------------------- locations -------------------------------- */

/// Folder that holds every machine.
pub fn machines_root(base_dir: &Path) -> PathBuf {
    base_dir.join("vm-environments")
}

/// Folder of one machine. The id is checked so it cannot escape the root.
pub fn machine_folder(base_dir: &Path, id: &str) -> Result<PathBuf> {
    if id.is_empty() || id.contains('/') || id.contains('\\') || id.contains("..") || id.contains('\0') {
        return Err(Error::policy("Identifiant d’environnement invalide."));
    }
    Ok(machines_root(base_dir).join(id))
}

/* --------------------------------- schema --------------------------------- */

fn ensure_schema(db: &Database) -> Result<()> {
    db.lock().execute_batch(
        "CREATE TABLE IF NOT EXISTS virtual_machines(
           id TEXT PRIMARY KEY,
           name TEXT,
           team_id TEXT,
           pages TEXT,
           created_at TEXT
         );",
    )?;
    Ok(())
}

/* ------------------------------- provisioning ----------------------------- */

/// Create a machine row and provision its folder, README and desktop page.
pub fn create_vm(
    db: &Database,
    base_dir: &Path,
    name: &str,
    team_id: Option<&str>,
) -> Result<Machine> {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return Err(Error::invalid("Le nom de l’environnement est requis."));
    }
    ensure_schema(db)?;
    let id = new_id();
    let folder = machine_folder(base_dir, &id)?;
    std::fs::create_dir_all(&folder)?;
    for sub in ["Desktop", "Documents", "Downloads", "Bureau"] {
        std::fs::create_dir_all(folder.join(sub))?;
    }
    let readme = folder.join("README.txt");
    if !readme.exists() {
        std::fs::write(
            &readme,
            "Environnement virtuel OpenHarness.\nTout ce que les agents de l’équipe écrivent ici reste confiné dans ce dossier.\n",
        )?;
    }
    let pages = parse_pages(&[]);
    desktop_html(&folder, trimmed, &pages)?;
    let created_at = now_iso();
    {
        let conn = db.lock();
        let stored = serde_json::to_string(&pages)?;
        conn.execute(
            "INSERT INTO virtual_machines(id,name,team_id,pages,created_at) VALUES(?1,?2,?3,?4,?5)",
            params![id, trimmed, team_id, stored, created_at],
        )?;
    }
    // Provisioning is synchronous: the lock file, when present, is stale.
    let _ = std::fs::remove_file(folder.join(LOCK));
    Ok(Machine {
        id,
        name: trimmed.to_string(),
        team_id: team_id.map(str::to_string),
        pages,
        created_at,
        ready: true,
    })
}

/// Every machine, newest first.
pub fn list_vms(db: &Database, base_dir: &Path) -> Result<Vec<Machine>> {
    ensure_schema(db)?;
    let rows: Vec<(String, String, Option<String>, Option<String>, String)> = {
        let conn = db.lock();
        let mut statement = conn.prepare(
            "SELECT id,name,team_id,pages,created_at FROM virtual_machines ORDER BY created_at DESC",
        )?;
        let mapped = statement.query_map([], |row| {
            Ok((
                row.get(0)?,
                row.get::<_, Option<String>>(1)?.unwrap_or_default(),
                row.get(2)?,
                row.get(3)?,
                row.get::<_, Option<String>>(4)?.unwrap_or_default(),
            ))
        })?;
        let mut out = Vec::new();
        for row in mapped {
            out.push(row?);
        }
        out
    };
    Ok(rows
        .into_iter()
        .map(|(id, name, team_id, pages, created_at)| {
            let ready = machine_folder(base_dir, &id)
                .map(|folder| folder.is_dir() && !folder.join(LOCK).exists())
                .unwrap_or(false);
            Machine {
                pages: decode_pages(pages.as_deref()),
                id,
                name,
                team_id: team_id.filter(|value| !value.is_empty()),
                created_at,
                ready,
            }
        })
        .collect())
}

/// Delete a machine and its folder. A machine still assigned to a team is kept.
pub fn delete_vm(db: &Database, base_dir: &Path, id: &str) -> Result<bool> {
    ensure_schema(db)?;
    let row: Option<(Option<String>,)> = {
        let conn = db.lock();
        conn.query_row("SELECT team_id FROM virtual_machines WHERE id = ?1", params![id], |row| {
            Ok((row.get(0)?,))
        })
        .ok()
    };
    let Some((team_id,)) = row else { return Ok(false) };
    if team_id.filter(|value| !value.is_empty()).is_some() {
        return Err(Error::policy(
            "Détachez d’abord la machine d’une équipe avant de la supprimer.",
        ));
    }
    let folder = machine_folder(base_dir, id)?;
    if folder.exists() {
        std::fs::remove_dir_all(&folder)?;
    }
    db.lock()
        .execute("DELETE FROM virtual_machines WHERE id = ?1", params![id])?;
    Ok(true)
}

/// Entries of the machine root, by machine id.
pub fn vm_files(base_dir: &Path, id: &str) -> Result<Vec<MachineEntry>> {
    vm_ls(&machine_folder(base_dir, id)?, ".")
}

/* -------------------------------- pages ---------------------------------- */

/// Parse desktop shortcuts (`https://…` and `Nom | https://…` only).
pub fn parse_pages(raw: &[String]) -> Vec<MachinePage> {
    let mut pages: Vec<MachinePage> = Vec::new();
    for item in raw.iter().take(12) {
        let text = item.trim();
        if text.is_empty() {
            continue;
        }
        let parts: Vec<String> = if text.contains('|') {
            text.split('|').map(|part| part.trim().to_string()).collect()
        } else {
            vec![text.to_string()]
        };
        let Some(url) = parts.iter().find(|part| is_http_url(part)) else { continue };
        if pages.iter().any(|page| &page.url == url) {
            continue;
        }
        let label = parts
            .iter()
            .find(|part| *part != url && part.chars().count() <= 40)
            .cloned()
            .unwrap_or_else(|| host_label(url));
        pages.push(MachinePage { label, url: url.clone() });
    }
    pages
}

fn is_http_url(value: &str) -> bool {
    let lower = value.to_lowercase();
    if !(lower.starts_with("http://") || lower.starts_with("https://")) {
        return false;
    }
    !value.chars().any(|ch| ch.is_whitespace() || ch == '|')
}

fn host_label(url: &str) -> String {
    let without_scheme = url.splitn(2, "://").nth(1).unwrap_or(url);
    let host = without_scheme.split('/').next().unwrap_or(without_scheme);
    let host = host.strip_prefix("www.").unwrap_or(host);
    let base = host.rsplit_once('.').map(|(head, _)| head).unwrap_or(host);
    let base = if base.is_empty() { host } else { base };
    let mut chars = base.chars();
    match chars.next() {
        Some(first) => first.to_uppercase().collect::<String>() + chars.as_str(),
        None => url.to_string(),
    }
}

fn decode_pages(raw: Option<&str>) -> Vec<MachinePage> {
    let Some(text) = raw else { return Vec::new() };
    if text.trim().is_empty() {
        return Vec::new();
    }
    if let Ok(pages) = serde_json::from_str::<Vec<MachinePage>>(text) {
        return pages;
    }
    // Older rows stored plain strings, one URL (or `label | url`) each.
    if let Ok(strings) = serde_json::from_str::<Vec<String>>(text) {
        return parse_pages(&strings);
    }
    Vec::new()
}

/* ------------------------------- confinement ------------------------------ */

fn lexical(path: &Path) -> PathBuf {
    let mut out = PathBuf::new();
    for component in path.components() {
        match component {
            Component::ParentDir => {
                out.pop();
            }
            Component::CurDir => {}
            other => out.push(other.as_os_str()),
        }
    }
    out
}

fn inside(root: &Path, candidate: &Path) -> bool {
    candidate == root || candidate.starts_with(root)
}

/// Deepest existing ancestor, symlinks resolved.
fn existing_ancestor(candidate: &Path) -> PathBuf {
    let mut current = candidate.to_path_buf();
    for _ in 0..64 {
        if let Ok(real) = current.canonicalize() {
            return real;
        }
        match current.parent() {
            Some(parent) => current = parent.to_path_buf(),
            None => break,
        }
    }
    PathBuf::new()
}

/// Clean a machine-relative path; absolute paths and escapes are refused.
pub fn clean_relative(relative: &str) -> Result<String> {
    let mut clean = relative.trim();
    clean = clean.trim_start_matches(|ch: char| "`'\"<{([".contains(ch));
    clean = clean.trim_end_matches(|ch: char| "`'\">)],.;:!".contains(ch));
    let clean = clean.trim();
    if clean.is_empty() {
        return Err(Error::policy("Chemin de fichier invalide."));
    }
    if clean.chars().any(|ch| "<>\"|".contains(ch) || (ch as u32) < 0x20) {
        return Err(Error::policy("Chemin de fichier invalide."));
    }
    let path = Path::new(clean);
    let looks_absolute = path.is_absolute()
        || clean.starts_with('/')
        || clean.starts_with('\\')
        || (clean.len() > 2
            && clean.as_bytes()[1] == b':'
            && matches!(clean.as_bytes()[2], b'/' | b'\\'));
    if looks_absolute {
        return Err(Error::policy("Chemin hors de l’environnement virtuel."));
    }
    Ok(clean.to_string())
}

/// Resolve an existing (or future) path under the machine root, symlink-safe.
fn resolve_tolerant(root: &Path, clean: &str) -> Result<PathBuf> {
    let real_root = root.canonicalize()?;
    let lexical_root = lexical(root);
    let joined = lexical(&lexical_root.join(clean));
    if !inside(&lexical_root, &joined) {
        return Err(Error::policy("Chemin hors de l’environnement virtuel."));
    }
    match joined.canonicalize() {
        Ok(real) => {
            if !inside(&real_root, &real) {
                return Err(Error::policy("Chemin hors de l’environnement virtuel."));
            }
            Ok(real)
        }
        Err(_) => Ok(joined),
    }
}

/// Resolve a write target that may not exist yet.
fn resolve_for_write(root: &Path, clean: &str) -> Result<PathBuf> {
    let real_root = root.canonicalize()?;
    let lexical_root = lexical(root);
    let joined = lexical(&lexical_root.join(clean));
    if !inside(&lexical_root, &joined) {
        return Err(Error::policy("Chemin hors de l’environnement virtuel."));
    }
    let anchor = existing_ancestor(&joined);
    if anchor.as_os_str().is_empty() || !inside(&real_root, &anchor) {
        return Err(Error::policy("Chemin hors de l’environnement virtuel."));
    }
    Ok(joined)
}

/* ------------------------------- file actions ----------------------------- */

/// List a folder inside the machine (`relative` defaults to the root).
pub fn vm_ls(folder: &Path, relative: &str) -> Result<Vec<MachineEntry>> {
    let raw = relative.trim();
    let clean = if raw.is_empty() || raw == "." || raw == "./" {
        ".".to_string()
    } else {
        clean_relative(raw)?
    };
    let target = if clean == "." {
        folder.canonicalize()?
    } else {
        resolve_tolerant(folder, &clean)?
    };
    let mut names: Vec<String> = Vec::new();
    for entry in std::fs::read_dir(&target)
        .map_err(|_| Error::policy("Dossier illisible dans l’environnement virtuel."))?
        .flatten()
    {
        names.push(entry.file_name().to_string_lossy().to_string());
    }
    names.sort();
    let mut out = Vec::new();
    for name in names.into_iter().take(MAX_LIST_ENTRIES) {
        let path = target.join(&name);
        out.push(match std::fs::metadata(&path) {
            Ok(meta) if meta.is_dir() => MachineEntry { name, kind: "folder".into(), size: None },
            Ok(meta) => MachineEntry { name, kind: "file".into(), size: Some(meta.len()) },
            Err(_) => MachineEntry { name, kind: "file".into(), size: None },
        });
    }
    Ok(out)
}

/// Read a text file inside the machine.
pub fn vm_read(folder: &Path, relative: &str) -> Result<String> {
    let clean = clean_relative(relative)?;
    let real = resolve_tolerant(folder, &clean)?;
    let meta = std::fs::metadata(&real)
        .map_err(|_| Error::policy("Fichier introuvable dans l’environnement virtuel."))?;
    if meta.is_dir() {
        return Err(Error::policy("Fichier introuvable dans l’environnement virtuel."));
    }
    if meta.len() > MAX_FILE_BYTES {
        return Err(Error::policy(format!(
            "Fichier trop volumineux ({} Ko, max 64 Ko).",
            meta.len() / 1024
        )));
    }
    let buffer = std::fs::read(&real)?;
    if buffer.iter().take(8000).any(|byte| *byte == 0) {
        return Err(Error::policy("Fichier binaire non lisible en tant que texte."));
    }
    Ok(String::from_utf8_lossy(&buffer).to_string())
}

/// Write a text file inside the machine (parents are created).
pub fn vm_write(folder: &Path, relative: &str, content: &str) -> Result<String> {
    let clean = clean_relative(relative)?;
    let bytes = content.as_bytes();
    if bytes.len() > MAX_WRITE_BYTES {
        return Err(Error::policy(format!(
            "Contenu trop volumineux ({} Ko, max 512 Ko).",
            bytes.len() / 1024
        )));
    }
    let target = resolve_for_write(folder, &clean)?;
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::write(&target, bytes)?;
    Ok(format!("{} octet(s) écrits", bytes.len()))
}

/// Create a folder (and parents) inside the machine.
pub fn vm_mkdir(folder: &Path, relative: &str) -> Result<String> {
    let clean = clean_relative(relative)?;
    let target = resolve_for_write(folder, &clean)?;
    std::fs::create_dir_all(&target)?;
    Ok("dossier prêt".to_string())
}

/// Delete a file or an empty folder inside the machine (never the root).
pub fn vm_delete(folder: &Path, relative: &str) -> Result<String> {
    let clean = clean_relative(relative)?;
    let real_root = folder.canonicalize()?;
    let candidate = resolve_tolerant(folder, &clean)?;
    let real = candidate
        .canonicalize()
        .map_err(|_| Error::policy("Fichier introuvable dans l’environnement virtuel."))?;
    if real == real_root {
        return Err(Error::policy("Impossible de supprimer la racine de l’environnement."));
    }
    if !inside(&real_root, &real) {
        return Err(Error::policy("Chemin hors de l’environnement virtuel."));
    }
    if real.is_dir() {
        // Refuses a non-empty folder: no recursive destruction.
        std::fs::remove_dir(&real)?;
        Ok("dossier supprimé".to_string())
    } else {
        std::fs::remove_file(&real)?;
        Ok("fichier supprimé".to_string())
    }
}

/* ---------------------------------- run ----------------------------------- */

/// Split a command line, honouring double quotes (and single quotes off Windows).
fn split_command(raw: &str) -> Result<Vec<String>> {
    let mut parts: Vec<String> = Vec::new();
    let mut current = String::new();
    let mut quote: Option<char> = None;
    for ch in raw.chars() {
        match quote {
            Some(active) => {
                if ch == active {
                    quote = None;
                } else {
                    current.push(ch);
                }
            }
            None => {
                let opens = ch == '"' || (ch == '\'' && !cfg!(windows));
                if opens {
                    quote = Some(ch);
                } else if ch.is_whitespace() {
                    if !current.is_empty() {
                        parts.push(std::mem::take(&mut current));
                    }
                } else {
                    current.push(ch);
                }
            }
        }
    }
    if quote.is_some() {
        return Err(Error::policy("Commande mal formée (guillemet non fermé)."));
    }
    if !current.is_empty() {
        parts.push(current);
    }
    Ok(parts)
}

fn looks_like_path(arg: &str) -> bool {
    arg.starts_with('/')
        || arg.starts_with('\\')
        || arg.starts_with("./")
        || arg.starts_with(".\\")
        || arg.starts_with("../")
        || arg.starts_with("..\\")
        || arg == "."
        || arg == ".."
        || (arg.len() > 2 && arg.as_bytes()[1] == b':' && matches!(arg.as_bytes()[2], b'/' | b'\\'))
}

/// Resolve the program: a bare name on PATH, or a path inside the machine.
fn resolve_program(program: &str, folder: &Path) -> Result<PathBuf> {
    if program.contains('/') || program.contains('\\') || Path::new(program).is_absolute() {
        let real_root = folder.canonicalize()?;
        let real = lexical(&real_root.join(program))
            .canonicalize()
            .map_err(|_| Error::policy("Chemin hors de l’environnement virtuel."))?;
        if !inside(&real_root, &real) {
            return Err(Error::policy("Chemin hors de l’environnement virtuel."));
        }
        return Ok(real);
    }
    let path_var = std::env::var_os("PATH").unwrap_or_default();
    for dir in std::env::split_paths(&path_var) {
        let candidate = dir.join(program);
        if !candidate.is_file() {
            continue;
        }
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            let executable = std::fs::metadata(&candidate)
                .map(|meta| meta.permissions().mode() & 0o111 != 0)
                .unwrap_or(false);
            if !executable {
                continue;
            }
        }
        return Ok(candidate);
    }
    Err(Error::policy(format!("Application introuvable : {program}")))
}

fn assert_args_inside_machine(args: &[String], folder: &Path) -> Result<()> {
    let real_root = folder.canonicalize()?;
    for arg in args {
        if !looks_like_path(arg) {
            continue;
        }
        let inside_machine = lexical(&real_root.join(arg))
            .canonicalize()
            .map(|real| inside(&real_root, &real))
            .unwrap_or(false);
        if !inside_machine {
            return Err(Error::policy("Argument de commande hors de l’environnement virtuel."));
        }
    }
    Ok(())
}

fn resolve_run_cwd(folder: &Path, cwd: Option<&str>) -> PathBuf {
    let Some(cwd) = cwd else { return folder.to_path_buf() };
    let Ok(clean) = clean_relative(cwd) else { return folder.to_path_buf() };
    match resolve_tolerant(folder, &clean) {
        Ok(real) if real.is_dir() => real,
        _ => folder.to_path_buf(),
    }
}

/// Run a command inside the machine. Arguments are passed as an argv array.
pub async fn vm_run(
    folder: &Path,
    command: &str,
    wait: bool,
    cwd: Option<&str>,
) -> Result<MachineRunResult> {
    let raw = command.trim();
    if raw.is_empty() {
        return Err(Error::policy("Commande vide."));
    }
    if raw.chars().count() > 2000 {
        return Err(Error::policy("Commande trop longue (2000 caractères max)."));
    }
    if raw.chars().any(|ch| "&|;<>`\r\n$".contains(ch)) {
        return Err(Error::policy("Caractères de shell interdits."));
    }
    let parts = split_command(raw)?;
    let Some(program) = parts.first() else {
        return Err(Error::policy("Commande vide."));
    };
    let args = &parts[1..];
    if !args.is_empty() {
        assert_args_inside_machine(args, folder)?;
    }
    let work_dir = resolve_run_cwd(folder, cwd);
    let resolved = resolve_program(program, folder)?;
    let base_name = resolved
        .file_name()
        .map(|name| name.to_string_lossy().to_string())
        .unwrap_or_else(|| program.clone());

    let mut process = tokio::process::Command::new(&resolved);
    process
        .args(args)
        .current_dir(&work_dir)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .kill_on_drop(wait);
    let child = match process.spawn() {
        Ok(child) => child,
        Err(error) => {
            return Ok(MachineRunResult {
                ok: false,
                summary: format!("Lancement impossible : {error}"),
            })
        }
    };
    let pid = child.id().unwrap_or(0);
    let budget = if wait { MAX_WAIT_MS } else { MAX_RUN_MS };
    let outcome = tokio::time::timeout(Duration::from_millis(budget), child.wait_with_output()).await;
    let prefix = format!("{base_name} (pid {pid})");
    match outcome {
        Ok(Ok(output)) => {
            let text = combined_output(&output.stdout, &output.stderr);
            let tail = if text.is_empty() { String::new() } else { format!("\nSortie :\n{text}") };
            let code = output.status.code();
            let (ok, head) = if wait {
                (code == Some(0), format!("Code de sortie : {}", code.map(|value| value.to_string()).unwrap_or_else(|| "signal".into())))
            } else {
                (true, format!("Processus terminé (code {})", code.map(|value| value.to_string()).unwrap_or_else(|| "signal".into())))
            };
            Ok(MachineRunResult { ok, summary: format!("{head} — {prefix}{tail}") })
        }
        Ok(Err(error)) => Ok(MachineRunResult {
            ok: false,
            summary: format!("Lancement impossible : {error}"),
        }),
        Err(_) if wait => Ok(MachineRunResult {
            ok: false,
            summary: format!("Délai dépassé ({} s), processus interrompu — {prefix}", MAX_WAIT_MS / 1000),
        }),
        Err(_) => Ok(MachineRunResult {
            ok: true,
            summary: format!("Toujours en cours après {} s (lancement réussi) — {prefix}", MAX_RUN_MS / 1000),
        }),
    }
}

/// Bounded, UTF-8 output of a finished process.
fn combined_output(stdout: &[u8], stderr: &[u8]) -> String {
    let mut total = stdout.len() + stderr.len();
    if total == 0 {
        return String::new();
    }
    let binary = stdout.iter().any(|byte| *byte == 0) || stderr.iter().any(|byte| *byte == 0);
    if binary {
        return "(sortie binaire — non affichée)".to_string();
    }
    let mut text = String::new();
    for chunk in [stdout, stderr] {
        let remaining = MAX_OUTPUT_BYTES.saturating_sub(text.len());
        if remaining == 0 {
            break;
        }
        let slice = &chunk[..chunk.len().min(remaining)];
        text.push_str(&String::from_utf8_lossy(slice));
    }
    total = total.min(MAX_OUTPUT_BYTES);
    let _ = total;
    text
}

/* ------------------------------ web desktop ------------------------------- */

/// JSON literal safe to embed inside a `<script>` block: `<`, `>` and `&` are
/// escaped so a name cannot close the tag or open a new one.
fn script_json(value: &str) -> String {
    serde_json::to_string(value)
        .unwrap_or_else(|_| "\"\"".to_string())
        .replace('<', "\\u003c")
        .replace('>', "\\u003e")
        .replace('&', "\\u0026")
}

/// Write the machine desktop page and return its path.
pub fn desktop_html(folder: &Path, machine_name: &str, pages: &[MachinePage]) -> Result<PathBuf> {
    if !folder.is_dir() {
        return Err(Error::NotFound(folder.to_string_lossy().to_string()));
    }
    let shortcuts: Vec<String> = pages
        .iter()
        .map(|page| {
            format!(
                "    {{ label: {}, url: {} }}",
                script_json(&page.label),
                script_json(&page.url)
            )
        })
        .collect();
    let html = format!(
        r#"<!doctype html>
<html lang="fr">
<head>
<meta charset="utf-8" />
<title>OpenHarness — Environnement virtuel</title>
<style>
  :root {{ color-scheme: dark; --bg:#0b0d12; --panel:#14161c; --line:#272932; --text:#e8e9ee; --muted:#8e93a3; --accent:#8b7bf7; }}
  * {{ box-sizing: border-box; }}
  body {{ margin:0; font-family: system-ui, 'Segoe UI', sans-serif; background:
    radial-gradient(1200px 600px at 20% -10%, #1c1830 0%, transparent 60%),
    radial-gradient(900px 500px at 100% 110%, #10233a 0%, transparent 55%), var(--bg);
    color:var(--text); height:100vh; display:flex; flex-direction:column; }}
  header {{ display:flex; align-items:center; gap:10px; padding:12px 18px; background:var(--panel); border-bottom:1px solid var(--line); }}
  header .dot {{ width:10px; height:10px; border-radius:99px; background:var(--accent); box-shadow:0 0 12px var(--accent); }}
  header h1 {{ font-size:14px; margin:0; font-weight:600; }}
  header .tag {{ font-size:10px; color:var(--muted); border:1px solid var(--line); padding:2px 8px; border-radius:99px; }}
  main {{ flex:1; overflow:auto; padding:34px 40px; }}
  .hero h2 {{ font-size:24px; margin:0 0 6px; }}
  .hero p {{ color:var(--muted); font-size:13px; margin:0 0 26px; }}
  .grid {{ display:grid; grid-template-columns:repeat(auto-fill, minmax(180px, 1fr)); gap:12px; max-width:860px; }}
  a.app {{ display:block; background:var(--panel); border:1px solid var(--line); border-radius:14px; padding:16px; text-decoration:none; color:var(--text); }}
  a.app:hover {{ border-color:var(--accent); }}
  a.app .glyph {{ width:38px; height:38px; border-radius:10px; background:linear-gradient(135deg,#8b7bf7,#5a8bd4); display:grid; place-items:center; font-size:18px; margin-bottom:10px; }}
  a.app .label {{ font-weight:600; font-size:13px; }}
  a.app .host {{ display:block; color:var(--muted); font-size:10.5px; margin-top:3px; word-break:break-all; }}
  .tip {{ margin-top:26px; color:var(--muted); font-size:11.5px; max-width:640px; line-height:1.6; }}
</style>
</head>
<body>
<header><span class="dot"></span><h1 id="name"></h1><span class="tag">environnement virtuel</span></header>
<main>
  <div class="hero">
    <h2>Bureau de l’environnement virtuel</h2>
    <p>Cette machine est confinée dans son propre dossier ; les agents de l’équipe y travaillent.</p>
  </div>
  <div class="grid" id="apps"></div>
  <p class="tip">Astuce : les agents utilisent les marqueurs VM_READ / VM_WRITE / VM_LS / VM_RUN / VM_RUN_WAIT pour agir ici.
  Ce bureau web reste dans sa fenêtre dédiée et ne charge aucune ressource externe.</p>
</main>
<script>
  var pages = [
{}
  ];
  document.getElementById('name').textContent = {};
  var grid = document.getElementById('apps');
  pages.forEach(function (p) {{
    var a = document.createElement('a');
    a.className = 'app';
    a.href = p.url;
    a.target = '_self';
    var g = document.createElement('div');
    g.className = 'glyph';
    g.textContent = '🌐';
    var l = document.createElement('div');
    l.className = 'label';
    l.textContent = p.label;
    var h = document.createElement('div');
    h.className = 'host';
    h.textContent = p.url;
    a.appendChild(g); a.appendChild(l); a.appendChild(h);
    grid.appendChild(a);
  }});
</script>
</body>
</html>
"#,
        shortcuts.join(",\n"),
        script_json(machine_name)
    );
    let path = folder.join(DESKTOP);
    std::fs::write(&path, html)?;
    Ok(path)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_base(name: &str) -> PathBuf {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let mut dir = std::env::temp_dir();
        dir.push(format!("oh-vm-{name}-{}-{nanos}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[test]
    fn provisions_lists_and_deletes_a_machine() {
        let base = temp_base("lifecycle");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "PC Alpha", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();
        assert!(folder.join("Desktop").is_dir());
        assert!(folder.join("Documents").is_dir());
        assert!(folder.join("README.txt").is_file());
        assert!(folder.join(DESKTOP).is_file());
        assert!(machine.ready);

        let rows = list_vms(&db, &base).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].name, "PC Alpha");
        assert!(rows[0].team_id.is_none());

        let files: Vec<String> = vm_files(&base, &machine.id)
            .unwrap()
            .into_iter()
            .map(|entry| entry.name)
            .collect();
        assert!(files.contains(&"README.txt".to_string()));

        assert!(delete_vm(&db, &base, &machine.id).unwrap());
        assert!(!folder.exists());
        assert!(list_vms(&db, &base).unwrap().is_empty());
    }

    #[test]
    fn refuses_to_delete_an_assigned_machine() {
        let base = temp_base("assigned");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "PC Équipe", Some("team-1")).unwrap();
        let error = delete_vm(&db, &base, &machine.id).unwrap_err();
        assert!(error.to_string().contains("Détachez d’abord"), "{error}");
        assert!(machine_folder(&base, &machine.id).unwrap().is_dir());
    }

    #[test]
    fn reads_writes_lists_and_deletes_inside_the_machine() {
        let base = temp_base("files");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "PC Fichiers", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();

        assert!(vm_write(&folder, "Documents/notes.md", "# Notes\nContenuVM").unwrap().contains("octet"));
        assert_eq!(vm_read(&folder, "Documents/notes.md").unwrap(), "# Notes\nContenuVM");
        assert_eq!(vm_mkdir(&folder, "Documents/archives").unwrap(), "dossier prêt");
        let names: Vec<String> = vm_ls(&folder, "Documents").unwrap().into_iter().map(|entry| entry.name).collect();
        assert!(names.contains(&"archives".to_string()));
        assert!(names.contains(&"notes.md".to_string()));
        assert_eq!(vm_delete(&folder, "Documents/notes.md").unwrap(), "fichier supprimé");
        assert!(!folder.join("Documents").join("notes.md").exists());
        assert_eq!(vm_ls(&folder, ".").unwrap().len() >= 4, true);
    }

    #[test]
    fn refuses_paths_escaping_the_machine() {
        let base = temp_base("escape");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "PC Confiné", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();
        std::fs::write(base.join("secret.txt"), "TOPSECRET").unwrap();

        for bad in ["../secret.txt", "../../etc/passwd", "/etc/passwd", "C:/Windows/system.ini"] {
            let error = vm_read(&folder, bad).unwrap_err();
            assert!(error.is_policy(), "{bad} should be refused: {error}");
            assert!(!error.to_string().contains("TOPSECRET"));
        }
        assert!(vm_write(&folder, "../escape.txt", "x").unwrap_err().is_policy());
        assert!(vm_delete(&folder, ".").unwrap_err().is_policy());
        assert!(vm_delete(&folder, "..").unwrap_err().is_policy());
        assert!(!base.join("escape.txt").exists());
    }

    #[test]
    fn enforces_read_and_write_bounds() {
        let base = temp_base("bounds");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "PC Bornes", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();

        let big = "x".repeat(MAX_WRITE_BYTES + 1);
        assert!(vm_write(&folder, "big.txt", &big).unwrap_err().is_policy());

        std::fs::write(folder.join("large.txt"), vec![b'a'; (MAX_FILE_BYTES + 1) as usize]).unwrap();
        assert!(vm_read(&folder, "large.txt").unwrap_err().is_policy());

        std::fs::write(folder.join("bin.dat"), [0u8, 1, 2, 3]).unwrap();
        assert!(vm_read(&folder, "bin.dat").unwrap_err().is_policy());
    }

    #[tokio::test]
    async fn runs_commands_inside_the_machine() {
        let base = temp_base("run");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "PC Commandes", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();

        let result = vm_run(&folder, "printf vm-ok", true, None).await.unwrap();
        assert!(result.ok, "{}", result.summary);
        assert!(result.summary.contains("vm-ok"), "{}", result.summary);
        assert!(result.summary.contains("Code de sortie : 0"), "{}", result.summary);
        assert!(result.summary.contains("pid"), "{}", result.summary);

        for forbidden in ["echo a && echo b", "echo a | cat", "echo `id`", "echo $HOME"] {
            let error = vm_run(&folder, forbidden, true, None).await.unwrap_err();
            assert!(error.is_policy(), "{forbidden} should be refused");
        }
        assert!(vm_run(&folder, "programme-qui-nexiste-pas-xyz", true, None).await.unwrap_err().is_policy());
    }

    #[test]
    fn writes_the_desktop_page() {
        let base = temp_base("desktop");
        let db = Database::open_in_memory().unwrap();
        let pages = parse_pages(&[
            "Wikipédia | https://fr.wikipedia.org".to_string(),
            "https://example.org".to_string(),
            "ftp://bad".to_string(),
            "javascript:alert(1)".to_string(),
        ]);
        assert_eq!(pages.len(), 2);
        assert_eq!(pages[0].label, "Wikipédia");
        assert_eq!(pages[0].url, "https://fr.wikipedia.org");
        assert!(!pages[1].label.is_empty());

        let machine = create_vm(&db, &base, "PC Test", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();
        let path = desktop_html(&folder, "PC Test", &pages).unwrap();
        let html = std::fs::read_to_string(path).unwrap();
        assert!(html.contains("PC Test"));
        assert!(html.contains("https://fr.wikipedia.org"));
        assert!(!html.contains("ftp://bad"));
        assert!(!html.contains("javascript:"));
    }

    #[test]
    fn escapes_the_machine_name_in_the_desktop_page() {
        let base = temp_base("xss");
        let db = Database::open_in_memory().unwrap();
        let machine = create_vm(&db, &base, "</script><img onerror=1>", None).unwrap();
        let folder = machine_folder(&base, &machine.id).unwrap();
        let html = std::fs::read_to_string(folder.join(DESKTOP)).unwrap();
        assert!(!html.contains("</script><img onerror=1>"));
    }

    #[test]
    fn ids_cannot_escape_the_machines_root() {
        let base = temp_base("ids");
        assert!(machine_folder(&base, "../x").is_err());
        assert!(machine_folder(&base, "a/b").is_err());
        assert!(machine_folder(&base, "").is_err());
    }
}
