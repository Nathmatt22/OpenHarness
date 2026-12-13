//! Team workspace: file access confined to the folders explicitly assigned to a
//! team, driven by full-line markers written by the model.
//!
//! All resolution happens here, against the folders stored in the database; the
//! renderer only ever sends relative names. Capabilities are opt-in per team:
//! reads need at least one assigned folder, WRITE / DELETE / MKDIR need a folder
//! marked writable, and RUN / RUN_WAIT need the team-level toggle.

use std::collections::BTreeSet;
use std::path::{Component, Path, PathBuf};
use std::process::Stdio;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Duration;

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::{Error, Result};

const MAX_LIST_ENTRIES: usize = 200;
const MAX_FILE_BYTES: u64 = 64 * 1024;
/// Cap for a single WRITE payload (utf8 bytes).
const MAX_WRITE_BYTES: usize = 512 * 1024;
/// Cap for the total bytes written per agent turn, across WRITE actions.
pub const MAX_TURN_WRITE_BYTES: usize = 2 * 1024 * 1024;
/// Hard cap on captured process output kept per RUN action.
const MAX_OUTPUT_BYTES: usize = 8192;
/// Upper bound before a RUN_WAIT reports a timeout (milliseconds).
const MAX_WAIT_MS: u64 = 120_000;
/// Upper bound before a still-running detached RUN stops being followed.
const MAX_RUN_MS: u64 = 30_000;
/// Longer command lines are refused.
const MAX_COMMAND_CHARS: usize = 2000;

/* ------------------------------- folder flags ------------------------------ */

fn suffix_flag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)\s*\[(READ_ONLY|WRITABLE)\]$").expect("suffix flag regex"))
}

fn prefix_flag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"(?i)^\[(?:DIR )?(READ_ONLY|WRITABLE)\]\s*").expect("prefix flag regex"))
}

/// Decode stored entries (`path` or `path [WRITABLE]`) into clean paths and the
/// writable subset. Legacy `[DIR WRITABLE] path` prefixes are honoured too.
pub fn parse_folder_flags(entries: &[String]) -> (Vec<PathBuf>, BTreeSet<PathBuf>) {
    let mut folders: Vec<PathBuf> = Vec::new();
    let mut writable: BTreeSet<PathBuf> = BTreeSet::new();
    for entry in entries {
        let mut value = entry.trim().to_string();
        if value.is_empty() {
            continue;
        }
        let mut flag = String::new();
        if let Some(caps) = suffix_flag_re().captures(&value) {
            flag = caps[1].to_uppercase();
            let end = caps.get(0).map(|m| m.start()).unwrap_or(value.len());
            value = value[..end].trim().to_string();
        }
        if let Some(caps) = prefix_flag_re().captures(&value) {
            if flag.is_empty() {
                flag = caps[1].to_uppercase();
            }
            let end = caps.get(0).map(|m| m.end()).unwrap_or(0);
            value = value[end..].trim().to_string();
        }
        if value.is_empty() {
            continue;
        }
        let path = PathBuf::from(&value);
        if !folders.contains(&path) {
            folders.push(path.clone());
        }
        if flag == "WRITABLE" {
            writable.insert(path);
        }
    }
    (folders, writable)
}

/// Encode folders and their writable subset back into stored entries.
pub fn encode_folder_flags(folders: &[PathBuf], writable: &BTreeSet<PathBuf>) -> Vec<String> {
    folders
        .iter()
        .map(|folder| {
            let value = folder.to_string_lossy().to_string();
            if writable.contains(folder) {
                format!("{value} [WRITABLE]")
            } else {
                value
            }
        })
        .collect()
}

/// Per-folder capability summary, as the settings UI shows it.
pub fn folder_embeds(entries: &[String]) -> Vec<FolderCapability> {
    let (folders, writable) = parse_folder_flags(entries);
    folders
        .into_iter()
        .map(|folder| FolderCapability {
            folder: folder.to_string_lossy().to_string(),
            writable: writable.contains(&folder),
        })
        .collect()
}

/// One assigned folder and its write capability.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct FolderCapability {
    pub folder: String,
    pub writable: bool,
}

/* ---------------------------------- types --------------------------------- */

/// One entry of an assigned folder.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct WorkspaceEntry {
    pub name: String,
    #[serde(rename = "type")]
    pub kind: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub size: Option<u64>,
}

/// Listing of one assigned folder.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct FolderListing {
    pub folder: String,
    pub entries: Vec<WorkspaceEntry>,
}

/// What an agent changed, kept so the user can undo it.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum FileEditKind {
    Write,
    Delete,
    Mkdir,
}

/// One journalled change.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct FileEdit {
    pub path: String,
    pub relative: String,
    pub before: Option<String>,
    pub after: Option<String>,
    pub kind: FileEditKind,
}

/// A parsed action request.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedRequest {
    /// Uppercase action name: READ | WRITE | DELETE | MKDIR | RUN | RUN_WAIT…
    pub action: String,
    /// Relative path — or the full command line for RUN / RUN_WAIT.
    pub path: String,
    /// File content for WRITE (everything after the first `|`).
    pub content: String,
    /// Optional caller tag echoed back so the model can pair request and answer.
    pub tag: Option<String>,
}

/// Assigned folders plus capabilities, and an optional undo journal.
pub struct WorkspaceFolders {
    pub folders: Vec<PathBuf>,
    pub writable: BTreeSet<PathBuf>,
    pub allow_run: bool,
    /// Called for every write, delete or created folder.
    pub journal: Option<Arc<dyn Fn(FileEdit) + Send + Sync>>,
}

impl WorkspaceFolders {
    pub fn new(folders: Vec<PathBuf>, writable: BTreeSet<PathBuf>, allow_run: bool) -> Self {
        Self { folders, writable, allow_run, journal: None }
    }

    /// Build from stored entries (`path` / `path [WRITABLE]`).
    pub fn from_entries(entries: &[String], allow_run: bool) -> Self {
        let (folders, writable) = parse_folder_flags(entries);
        Self::new(folders, writable, allow_run)
    }

    pub fn with_journal(mut self, journal: Arc<dyn Fn(FileEdit) + Send + Sync>) -> Self {
        self.journal = Some(journal);
        self
    }
}

/// Bytes written during the current agent turn.
#[derive(Debug, Clone, Default)]
pub struct WriteBudget {
    pub write_bytes: usize,
}

/// Outcome of launching an application.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RunResult {
    pub ok: bool,
    pub summary: String,
}

/// RUN options.
#[derive(Debug, Clone, Default)]
pub struct RunOptions {
    pub wait: bool,
    pub cwd: Option<String>,
}

/* ------------------------------ path helpers ------------------------------ */

/// Lexical cleanup: drop `.`, resolve `..` without touching the filesystem.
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

/// Absolute, lexically normalised form of `path` (no symlink resolution).
fn lexical_absolute(path: &Path) -> PathBuf {
    if path.is_absolute() {
        return lexical(path);
    }
    let base = std::env::current_dir().unwrap_or_default();
    lexical(&base.join(path))
}

/// Deepest existing ancestor of a (possibly not yet existing) path, symlinks
/// resolved. `None` when nothing exists at all.
fn existing_ancestor(candidate: &Path) -> Option<PathBuf> {
    let mut current = candidate.to_path_buf();
    for _ in 0..64 {
        if let Ok(real) = current.canonicalize() {
            return Some(real);
        }
        match current.parent() {
            Some(parent) => current = parent.to_path_buf(),
            None => return None,
        }
    }
    None
}

fn escape_write() -> Error {
    Error::policy("Chemin hors des dossiers en écriture.")
}

fn escape_read() -> Error {
    Error::policy("Chemin hors des dossiers assignés.")
}

/// Verify a write target (which may not exist yet) stays inside the writable
/// root. Tolerant to `..`: the lexical target must resolve inside the root, and
/// the deepest existing ancestor is re-checked through symlinks.
fn resolve_for_write(root: &Path, candidate: &Path) -> Result<PathBuf> {
    let real_root = root.canonicalize()?;
    let lexical_root = lexical_absolute(root);
    let target = lexical_absolute(candidate);
    if target != lexical_root && !target.starts_with(&lexical_root) {
        return Err(escape_write());
    }
    let anchor = existing_ancestor(candidate).ok_or_else(escape_write)?;
    if anchor != real_root && !anchor.starts_with(&real_root) {
        return Err(escape_write());
    }
    Ok(target)
}

fn prefix_decor_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"^[`'"<{(\[]+"#).expect("prefix decoration regex"))
}

fn suffix_decor_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"[`'\"<>)\],.;:!]+$"#).expect("suffix decoration regex"))
}

fn invalid_path_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"[\x00-\x1f<>"|]"#).expect("invalid path regex"))
}

fn drive_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-zA-Z]:[\\/]").expect("drive regex"))
}

/// Clean a model-supplied relative path. Deliberately tolerant: decorations
/// (backticks, quotes), trailing punctuation and dots are stripped, and `..` is
/// allowed as long as the resolved target stays inside the assigned root.
fn clean_relative(relative: &str) -> Result<String> {
    let mut clean = relative.trim().to_string();
    clean = prefix_decor_re().replace(&clean, "").to_string();
    clean = suffix_decor_re().replace(&clean, "").to_string();
    clean = clean.trim().to_string();
    if clean.is_empty() || invalid_path_re().is_match(&clean) {
        return Err(Error::policy("Chemin de fichier invalide."));
    }
    if Path::new(&clean).is_absolute()
        || clean.starts_with('/')
        || clean.starts_with('\\')
        || drive_re().is_match(&clean)
    {
        return Err(Error::policy("Chemin hors des dossiers assignés."));
    }
    Ok(clean)
}

/// Resolve `candidate` under `root`, allowing `..` while the final target stays
/// inside the root. Symlinks are re-checked when the leaf exists.
fn resolve_tolerant(root: &Path, candidate: &str, real_root: &Path) -> Result<PathBuf> {
    let joined = lexical_absolute(&root.join(candidate));
    let lexical_root = lexical_absolute(root);
    if joined != lexical_root && !joined.starts_with(&lexical_root) {
        return Err(escape_read());
    }
    match joined.canonicalize() {
        Ok(real) => {
            if real != real_root && !real.starts_with(real_root) {
                return Err(escape_read());
            }
            Ok(real)
        }
        // Leaf (or part of the path) does not exist yet: the lexical check above
        // already guaranteed confinement of the existing prefix.
        Err(_) => Ok(joined),
    }
}

/* ------------------------------ file actions ------------------------------ */

/// List the first entries of every assigned folder.
pub fn list_workspace(folders: &[PathBuf]) -> Result<Vec<FolderListing>> {
    let mut listings = Vec::new();
    for folder in folders {
        let mut names: Vec<String> = Vec::new();
        match std::fs::read_dir(folder) {
            Ok(entries) => {
                for entry in entries.flatten() {
                    names.push(entry.file_name().to_string_lossy().to_string());
                }
            }
            Err(_) => {
                return Err(Error::policy(format!(
                    "Dossier illisible : {}",
                    folder.to_string_lossy()
                )))
            }
        }
        names.sort();
        let mut entries = Vec::new();
        for name in names.into_iter().take(MAX_LIST_ENTRIES) {
            let path = folder.join(&name);
            match std::fs::metadata(&path) {
                Ok(metadata) if metadata.is_dir() => entries.push(WorkspaceEntry {
                    name,
                    kind: "folder".to_string(),
                    size: None,
                }),
                Ok(metadata) => entries.push(WorkspaceEntry {
                    name,
                    kind: "file".to_string(),
                    size: Some(metadata.len()),
                }),
                Err(_) => entries.push(WorkspaceEntry { name, kind: "file".to_string(), size: None }),
            }
        }
        listings.push(FolderListing {
            folder: folder.to_string_lossy().to_string(),
            entries,
        });
    }
    Ok(listings)
}

/// Read one bounded text file from the first assigned folder that hosts it.
pub fn read_workspace_file(folders: &[PathBuf], relative: &str) -> Result<String> {
    let clean = clean_relative(relative)?;
    for root in folders {
        let real_root = match root.canonicalize() {
            Ok(real) => real,
            Err(_) => continue,
        };
        let candidate = match resolve_tolerant(root, &clean, &real_root) {
            Ok(path) => path,
            // Explicit policy refusal: no fallback to the next folder.
            Err(error) if error.is_policy() => return Err(error),
            Err(_) => continue,
        };
        let real = match candidate.canonicalize() {
            Ok(real) => real,
            Err(_) => continue,
        };
        if real != real_root && !real.starts_with(&real_root) {
            continue;
        }
        if !real.exists() {
            continue;
        }
        let metadata = std::fs::metadata(&real)?;
        if metadata.is_dir() {
            return Err(Error::policy("La cible est un dossier, pas un fichier."));
        }
        if metadata.len() > MAX_FILE_BYTES {
            let ko = ((metadata.len() as f64) / 1024.0).round() as u64;
            return Err(Error::policy(format!(
                "Fichier trop volumineux ({ko} Ko, max 64 Ko)."
            )));
        }
        let buffer = std::fs::read(&real)?;
        if buffer.iter().take(8000).any(|byte| *byte == 0) {
            return Err(Error::policy("Fichier binaire non lisible en tant que texte."));
        }
        return Ok(String::from_utf8_lossy(&buffer).to_string());
    }
    Err(Error::policy("Fichier introuvable dans les dossiers assignés."))
}

fn call_journal(journal: Option<&(dyn Fn(FileEdit) + Send + Sync)>, edit: FileEdit) {
    if let Some(callback) = journal {
        callback(edit);
    }
}

/// Write `content` into the first writable assigned folder that can host
/// `relative`. Existing content is read first so the edit can be undone.
pub fn write_workspace_file(
    folders: &[PathBuf],
    writable: &BTreeSet<PathBuf>,
    relative: &str,
    content: &str,
    journal: Option<&(dyn Fn(FileEdit) + Send + Sync)>,
) -> Result<String> {
    let clean = clean_relative(relative)?;
    let data = content.as_bytes();
    if writable.is_empty() {
        return Err(Error::policy("Aucun dossier en écriture pour cette équipe."));
    }
    if data.len() > MAX_WRITE_BYTES {
        let ko = ((data.len() as f64) / 1024.0).round() as u64;
        return Err(Error::policy(format!(
            "Contenu trop volumineux ({ko} Ko, max 512 Ko)."
        )));
    }
    for root in folders {
        if !writable.contains(root) {
            continue;
        }
        let target = resolve_for_write(root, &root.join(&clean))?;
        let mut before: Option<String> = None;
        if target.is_file() {
            // Unreadable previous content: undo becomes a plain delete.
            before = std::fs::read(&target).ok().map(|bytes| String::from_utf8_lossy(&bytes).to_string());
        }
        if let Some(parent) = target.parent() {
            std::fs::create_dir_all(parent)?;
        }
        std::fs::write(&target, data)?;
        call_journal(
            journal,
            FileEdit {
                path: target.to_string_lossy().to_string(),
                relative: clean.clone(),
                before,
                after: Some(content.to_string()),
                kind: FileEditKind::Write,
            },
        );
        return Ok(format!("{} octet(s) écrits", data.len()));
    }
    Err(escape_write())
}

/// Delete a file or an empty folder inside a writable assigned folder (never the
/// root itself).
pub fn delete_workspace_entry(
    folders: &[PathBuf],
    writable: &BTreeSet<PathBuf>,
    relative: &str,
    journal: Option<&(dyn Fn(FileEdit) + Send + Sync)>,
) -> Result<String> {
    let clean = clean_relative(relative)?;
    if writable.is_empty() {
        return Err(Error::policy("Aucun dossier en écriture pour cette équipe."));
    }
    for root in folders {
        if !writable.contains(root) {
            continue;
        }
        let real_root = match root.canonicalize() {
            Ok(real) => real,
            Err(_) => continue,
        };
        let candidate = match resolve_tolerant(root, &clean, &real_root) {
            Ok(path) => path,
            Err(error) if error.is_policy() => return Err(error),
            Err(_) => continue,
        };
        if candidate == real_root {
            return Err(Error::policy("Impossible de supprimer la racine du dossier."));
        }
        let real = match candidate.canonicalize() {
            Ok(real) => real,
            Err(_) => continue,
        };
        if real != real_root && !real.starts_with(&real_root) {
            continue;
        }
        if !real.exists() {
            continue;
        }
        if real == real_root {
            return Err(Error::policy("Impossible de supprimer la racine du dossier."));
        }
        if real.is_dir() {
            // Refuses when not empty: no recursive destruction.
            std::fs::remove_dir(&real)?;
            call_journal(
                journal,
                FileEdit {
                    path: real.to_string_lossy().to_string(),
                    relative: clean.clone(),
                    before: None,
                    after: None,
                    kind: FileEditKind::Mkdir,
                },
            );
            return Ok("dossier supprimé".to_string());
        }
        let before = std::fs::read(&real).ok().map(|bytes| String::from_utf8_lossy(&bytes).to_string());
        std::fs::remove_file(&real)?;
        call_journal(
            journal,
            FileEdit {
                path: real.to_string_lossy().to_string(),
                relative: clean.clone(),
                before,
                after: None,
                kind: FileEditKind::Delete,
            },
        );
        return Ok("fichier supprimé".to_string());
    }
    Err(Error::policy("Fichier introuvable dans les dossiers en écriture."))
}

/// Create a folder (and parents) inside a writable assigned folder.
pub fn mkdir_workspace(
    folders: &[PathBuf],
    writable: &BTreeSet<PathBuf>,
    relative: &str,
    journal: Option<&(dyn Fn(FileEdit) + Send + Sync)>,
) -> Result<String> {
    let clean = clean_relative(relative)?;
    if writable.is_empty() {
        return Err(Error::policy("Aucun dossier en écriture pour cette équipe."));
    }
    for root in folders {
        if !writable.contains(root) {
            continue;
        }
        let target = resolve_for_write(root, &root.join(&clean))?;
        let existed = target.exists();
        std::fs::create_dir_all(&target)?;
        if !existed {
            call_journal(
                journal,
                FileEdit {
                    path: target.to_string_lossy().to_string(),
                    relative: clean.clone(),
                    before: None,
                    after: None,
                    kind: FileEditKind::Mkdir,
                },
            );
        }
        return Ok("dossier prêt".to_string());
    }
    Err(escape_write())
}

/* ----------------------------------- RUN ---------------------------------- */

fn shell_chars_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[&|;<>`\r\n$]").expect("shell chars regex"))
}

fn path_arg_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[a-zA-Z]:[\\/]").expect("path arg regex"))
}

/// Accumulates bounded process output for RUN summaries.
#[derive(Debug, Default)]
struct OutputBuffer {
    total: usize,
    text: String,
}

impl OutputBuffer {
    fn push(&mut self, chunk: &[u8]) {
        self.total += chunk.len();
        if self.total > MAX_OUTPUT_BYTES {
            return;
        }
        if self.text.is_empty() && chunk.contains(&0) {
            self.text = "(sortie binaire — non affichée)".to_string();
            return;
        }
        self.text.push_str(&String::from_utf8_lossy(chunk));
    }

    fn value(&self) -> &str {
        &self.text
    }
}

/// Tokenize a command line supporting double quotes (single quotes off Windows).
fn split_command(raw: &str) -> Result<Vec<String>> {
    let mut parts: Vec<String> = Vec::new();
    let mut current = String::new();
    let mut quote: Option<char> = None;
    for ch in raw.chars() {
        match quote {
            Some(open) => {
                if ch == open {
                    quote = None;
                } else {
                    current.push(ch);
                }
            }
            None => {
                if ch == '"' || (ch == '\'' && !cfg!(windows)) {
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
        return Err(Error::policy("Commande RUN mal formée (guillemet non fermé)."));
    }
    if !current.is_empty() {
        parts.push(current);
    }
    Ok(parts)
}

#[cfg(unix)]
fn is_executable(path: &Path) -> bool {
    use std::os::unix::fs::PermissionsExt;
    path.metadata()
        .map(|metadata| metadata.is_file() && metadata.permissions().mode() & 0o111 != 0)
        .unwrap_or(false)
}

#[cfg(not(unix))]
fn is_executable(path: &Path) -> bool {
    path.is_file()
}

/// Resolve the program to launch: a bare name (resolved on PATH), or a path
/// inside an assigned folder. `run_cwd` is tried first for relative programs.
fn resolve_program(program: &str, folders: &[PathBuf], run_cwd: Option<&Path>) -> Result<PathBuf> {
    let absolute = Path::new(program).is_absolute() || path_arg_re().is_match(program);
    if absolute || program.contains('/') || program.contains('\\') {
        let mut bases: Vec<&Path> = Vec::new();
        if let Some(cwd) = run_cwd {
            bases.push(cwd);
        }
        bases.extend(folders.iter().map(PathBuf::as_path));
        for root in bases {
            let real = match root.join(program).canonicalize() {
                Ok(real) => real,
                Err(_) => continue,
            };
            if let Ok(real_root) = root.canonicalize() {
                if real == real_root || real.starts_with(&real_root) {
                    return Ok(real);
                }
            }
        }
        return Err(escape_read());
    }
    let path = std::env::var_os("PATH").unwrap_or_default();
    for dir in std::env::split_paths(&path) {
        for name in program_candidates(program) {
            let candidate = dir.join(name);
            let Ok(real) = candidate.canonicalize() else { continue };
            if is_executable(&real) {
                return Ok(real);
            }
        }
    }
    Err(Error::policy(format!("Application introuvable : {program}")))
}

#[cfg(windows)]
fn program_candidates(program: &str) -> Vec<String> {
    let exts = std::env::var("PATHEXT").unwrap_or_else(|_| ".COM;.EXE;.BAT;.CMD".to_string());
    let mut out: Vec<String> = Vec::new();
    let upper = program.to_uppercase();
    if exts.split(';').any(|ext| !ext.is_empty() && upper.ends_with(&ext.to_uppercase())) {
        out.push(program.to_string());
    }
    for ext in exts.split(';').filter(|ext| !ext.is_empty()) {
        out.push(format!("{program}{ext}"));
    }
    out
}

#[cfg(not(windows))]
fn program_candidates(program: &str) -> Vec<String> {
    vec![program.to_string()]
}

/// Refuse arguments that look like filesystem paths escaping the assigned
/// folders: `node ../prive/evil.js` must not launder an out-of-root read.
fn assert_args_inside_folders(args: &[String], folders: &[PathBuf]) -> Result<()> {
    for arg in args {
        let looks_like_path = path_arg_re().is_match(arg)
            || arg.starts_with('/')
            || arg.starts_with('\\')
            || arg.starts_with("./")
            || arg.starts_with(".\\")
            || arg.starts_with("../")
            || arg.starts_with("..\\")
            || arg == "."
            || arg == "..";
        if !looks_like_path {
            continue;
        }
        let mut inside = false;
        for root in folders {
            let Ok(real_root) = root.canonicalize() else { continue };
            if let Ok(real) = root.join(arg).canonicalize() {
                if real == real_root || real.starts_with(&real_root) {
                    inside = true;
                    break;
                }
            }
        }
        if !inside {
            return Err(Error::policy("Argument de commande hors des dossiers assignés."));
        }
    }
    Ok(())
}

/// RUN working directory: the requested subfolder of an assigned folder, else
/// the first folder.
fn resolve_run_cwd(folders: &[PathBuf], cwd: Option<&str>) -> Result<PathBuf> {
    let first = folders
        .first()
        .cloned()
        .ok_or_else(|| Error::policy("Aucun dossier assigné."))?;
    let Some(cwd) = cwd else { return Ok(first) };
    let clean = clean_relative(cwd)?;
    for root in folders {
        let Ok(real_root) = root.canonicalize() else { continue };
        let Ok(real) = resolve_tolerant(root, &clean, &real_root) else { continue };
        if real.is_dir() {
            return Ok(real);
        }
    }
    Ok(first)
}

async fn drain<R>(reader: Option<R>, buffer: Arc<Mutex<OutputBuffer>>)
where
    R: tokio::io::AsyncRead + Unpin,
{
    use tokio::io::AsyncReadExt;
    let Some(mut reader) = reader else { return };
    let mut chunk = [0u8; 8192];
    loop {
        match reader.read(&mut chunk).await {
            Ok(0) | Err(_) => break,
            Ok(read) => {
                if let Ok(mut guard) = buffer.lock() {
                    guard.push(&chunk[..read]);
                }
            }
        }
    }
}

/// Launch an application. The program must be a bare name (resolved on PATH) or
/// a path inside the assigned folders. Arguments are passed as an argv array —
/// no shell interpolation. RUN captures a bounded output snapshot; RUN_WAIT also
/// waits for exit (bounded) and reports the exit code.
pub async fn run_application(folders: &[PathBuf], command: &str, opts: RunOptions) -> Result<RunResult> {
    let raw = command.trim();
    if raw.is_empty() {
        return Err(Error::policy("Commande RUN vide."));
    }
    if raw.chars().count() > MAX_COMMAND_CHARS {
        return Err(Error::policy(format!(
            "Commande RUN trop longue ({MAX_COMMAND_CHARS} caractères max)."
        )));
    }
    if shell_chars_re().is_match(raw) {
        return Err(Error::policy("Caractères de shell interdits dans RUN."));
    }
    let parts = split_command(raw)?;
    let program = parts
        .first()
        .ok_or_else(|| Error::policy("Commande RUN vide."))?
        .clone();
    if parts.len() > 1 {
        assert_args_inside_folders(&parts[1..], folders)?;
    }
    let cwd = resolve_run_cwd(folders, opts.cwd.as_deref())?;
    let resolved = resolve_program(&program, folders, Some(&cwd))?;

    let mut process = tokio::process::Command::new(&resolved);
    process
        .args(&parts[1..])
        .current_dir(&cwd)
        .stdin(Stdio::null())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped());
    let mut child = match process.spawn() {
        Ok(child) => child,
        Err(error) => {
            return Ok(RunResult {
                ok: false,
                summary: format!("Lancement impossible : {error}"),
            })
        }
    };
    let pid = child.id().map(|value| value.to_string()).unwrap_or_else(|| "?".to_string());
    let base = format!(
        "{} (pid {pid})",
        resolved
            .file_name()
            .map(|name| name.to_string_lossy().to_string())
            .unwrap_or_else(|| resolved.to_string_lossy().to_string())
    );
    let buffer = Arc::new(Mutex::new(OutputBuffer::default()));
    let stdout_task = tokio::spawn(drain(child.stdout.take(), buffer.clone()));
    let stderr_task = tokio::spawn(drain(child.stderr.take(), buffer.clone()));

    let limit = if opts.wait { MAX_WAIT_MS } else { MAX_RUN_MS };
    let waited = tokio::time::timeout(Duration::from_millis(limit), child.wait()).await;
    match waited {
        Ok(status) => {
            // Give the readers a moment to flush the last chunk.
            let _ = tokio::time::timeout(Duration::from_millis(300), async {
                let _ = stdout_task.await;
                let _ = stderr_task.await;
            })
            .await;
            let code = status.ok().and_then(|status| status.code());
            let ok = if opts.wait { code == Some(0) } else { true };
            let prefix = match (opts.wait, code) {
                (true, Some(code)) => format!("Code de sortie : {code}"),
                (true, None) => "Code de sortie : signal".to_string(),
                (false, Some(code)) => format!("Processus terminé (code {code})"),
                (false, None) => "Processus terminé (code signal)".to_string(),
            };
            let output = buffer.lock().map(|guard| guard.value().to_string()).unwrap_or_default();
            let tail = if output.trim().is_empty() {
                String::new()
            } else {
                format!("\nSortie :\n{output}")
            };
            Ok(RunResult { ok, summary: format!("{prefix} — {base}{tail}") })
        }
        Err(_) => {
            stdout_task.abort();
            stderr_task.abort();
            if opts.wait {
                let _ = child.kill().await;
                Ok(RunResult {
                    ok: false,
                    summary: format!(
                        "Délai dépassé ({} s), processus interrompu — {base}",
                        MAX_WAIT_MS / 1000
                    ),
                })
            } else {
                Ok(RunResult {
                    ok: true,
                    summary: format!(
                        "Toujours en cours après {} s (lancement réussi) — {base}",
                        MAX_RUN_MS / 1000
                    ),
                })
            }
        }
    }
}

/* --------------------------- markers and actions --------------------------- */

fn marker_line_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r"(?im)^[ \t]*(WEB_SEARCH|WEB_READ|MTOOL|MSKILL|VM_RUN_WAIT|VM_RUN|VM_DELETE|VM_MKDIR|VM_WRITE|VM_READ|VM_LS|READ|WRITE|DELETE|MKDIR|RUN_WAIT|RUN):[ \t]+(.+?)[ \t]*$",
        )
        .expect("marker line regex")
    })
}

fn marker_tolerant_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r#"(?i)(?:^|\n)[^\n]*?\b(WEB_SEARCH|WEB_READ|MTOOL|MSKILL|VM_RUN_WAIT|VM_RUN|VM_DELETE|VM_MKDIR|VM_WRITE|VM_READ|VM_LS|READ|WRITE|DELETE|MKDIR|RUN_WAIT|RUN)[`*_~'"]*[:：][ \t]+([^\n]+)"#,
        )
        .expect("tolerant marker regex")
    })
}

fn marker_prefix_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(
            r#"(?i)(WEB_SEARCH|WEB_READ|MTOOL|MSKILL|VM_RUN_WAIT|VM_RUN|VM_DELETE|VM_MKDIR|VM_WRITE|VM_READ|VM_LS|READ|WRITE|DELETE|MKDIR|RUN_WAIT|RUN)[`*_~'"]*[:：]"#,
        )
        .expect("marker prefix regex")
    })
}

fn decorated_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"[`*_~"'«»“”]|\d+\.\s"#).expect("decoration regex"))
}

fn trailing_tag_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^(.*?)\s*\|\s*([A-Za-z0-9-]{1,64})$").expect("tag regex"))
}

fn url_quote_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"[`"'«»“”]+$"#).expect("url quote regex"))
}

fn url_punct_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[.,;!?]+$").expect("url punctuation regex"))
}

fn unwrap_prefix_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[-*•)\s]*\s*").expect("unwrap prefix regex"))
}

fn unwrap_bullet_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[-*•\d.)\s]*\s*").expect("unwrap bullet regex"))
}

fn unwrap_emphasis_open_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"^[*_~`]+").expect("unwrap emphasis open regex"))
}

fn unwrap_emphasis_close_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r"[*_~`]+$").expect("unwrap emphasis close regex"))
}

fn unwrap_quote_open_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"^["'«»“”]+"#).expect("unwrap quote open regex"))
}

fn unwrap_quote_close_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| Regex::new(r#"["'«»“”]+$"#).expect("unwrap quote close regex"))
}

fn unwrap_action_re() -> &'static Regex {
    static RE: OnceLock<Regex> = OnceLock::new();
    RE.get_or_init(|| {
        Regex::new(r"(?i)^(?:READ|WRITE|DELETE|MKDIR|RUN_WAIT|RUN)[:：]\s*").expect("unwrap action regex")
    })
}

/// Strip the decorations models wrap markers in (quotes, backticks, bullets).
fn unwrap_decorations(raw: &str) -> String {
    let mut value = raw.trim().to_string();
    for _ in 0..4 {
        let before = value.clone();
        value = unwrap_bullet_re().replace(&value, "").to_string();
        value = unwrap_prefix_re().replace(&value, "").to_string();
        value = unwrap_emphasis_open_re().replace(&value, "").to_string();
        value = unwrap_emphasis_close_re().replace(&value, "").to_string();
        value = unwrap_quote_open_re().replace(&value, "").to_string();
        value = unwrap_quote_close_re().replace(&value, "").to_string();
        value = unwrap_action_re().replace(&value, "").to_string();
        value = value.trim().to_string();
        if value == before {
            break;
        }
    }
    value
}

/// URLs often end a sentence: strip wrappers and trailing punctuation.
fn clean_url(value: &str) -> String {
    let mut out = value.trim().to_string();
    for _ in 0..3 {
        let before = out.clone();
        out = url_quote_re().replace(&out, "").to_string();
        out = url_punct_re().replace(&out, "").to_string();
        out = out.trim().to_string();
        if out == before {
            break;
        }
    }
    out
}

fn parse_request_line(action: &str, raw: &str) -> ParsedRequest {
    // MTOOL carries `server::tool | {json arguments}`: split at the first pipe.
    if action == "MTOOL" {
        return match raw.find('|') {
            Some(index) => ParsedRequest {
                action: action.to_string(),
                path: raw[..index].trim().to_string(),
                content: raw[index + 1..].trim_start_matches(' ').trim().to_string(),
                tag: None,
            },
            None => ParsedRequest {
                action: action.to_string(),
                path: raw.trim().to_string(),
                content: String::new(),
                tag: None,
            },
        };
    }
    // RUN / RUN_WAIT (and their VM_* twins) carry a full command line: quotes
    // are shell syntax, keep them.
    if matches!(action, "RUN" | "RUN_WAIT" | "VM_RUN" | "VM_RUN_WAIT") {
        let trimmed = raw.trim();
        let mut command = trimmed
            .trim_end_matches(['.', '!', '?', ',', ';', ':'])
            .trim_end_matches('`')
            .trim()
            .to_string();
        if trimmed.chars().filter(|ch| *ch == '"').count() % 2 == 1 {
            command = trimmed.to_string();
        }
        if let Some(caps) = trailing_tag_re().captures(&command) {
            return ParsedRequest {
                action: action.to_string(),
                path: caps[1].trim().to_string(),
                content: String::new(),
                tag: Some(caps[2].to_string()),
            };
        }
        return ParsedRequest {
            action: action.to_string(),
            path: command.trim().to_string(),
            content: String::new(),
            tag: None,
        };
    }
    // WRITE keeps everything after the first `|` as content (pipes allowed
    // inside); every other action treats a trailing `|tag` segment as the tag.
    if matches!(action, "WRITE" | "VM_WRITE") {
        return match raw.find('|') {
            Some(index) => ParsedRequest {
                action: action.to_string(),
                path: unwrap_decorations(raw[..index].trim()),
                content: raw[index + 1..].trim_start_matches(' ').to_string(),
                tag: None,
            },
            None => ParsedRequest {
                action: action.to_string(),
                path: unwrap_decorations(raw),
                content: String::new(),
                tag: None,
            },
        };
    }
    let clean = |value: &str| {
        if action == "WEB_READ" {
            clean_url(value)
        } else {
            value.to_string()
        }
    };
    if let Some(caps) = trailing_tag_re().captures(raw) {
        return ParsedRequest {
            action: action.to_string(),
            path: clean(&unwrap_decorations(caps[1].trim())),
            content: String::new(),
            tag: Some(caps[2].to_string()),
        };
    }
    ParsedRequest {
        action: action.to_string(),
        path: clean(&unwrap_decorations(raw)),
        content: String::new(),
        tag: None,
    }
}

/// Extract action requests from model output, in document order, bounded. Both
/// plain and decorated markers are honoured, `VM_*` included.
pub fn parse_workspace_requests(content: &str, limit: usize) -> Vec<ParsedRequest> {
    let mut requests: Vec<ParsedRequest> = Vec::new();
    for caps in marker_line_re().captures_iter(content) {
        let raw = caps[2].trim_end_matches('\r').trim();
        if raw.is_empty() {
            continue;
        }
        requests.push(parse_request_line(&caps[1].to_uppercase(), raw));
    }
    // Tolerant pass: markers wrapped in markdown decorations are still honoured
    // — the model should not lose its write because it pretty-printed it.
    let mut seen: Vec<String> = requests
        .iter()
        .map(|request| format!("{}:{}", request.action, request.path))
        .collect();
    if requests.len() < limit {
        for caps in marker_tolerant_re().captures_iter(content) {
            let whole = caps.get(0).map(|m| m.as_str()).unwrap_or_default();
            let stripped = marker_prefix_re().replace(whole, "");
            if !decorated_re().is_match(&stripped) {
                continue; // plain full-line markers are handled above
            }
            let rest = caps[2].trim();
            if rest.is_empty() {
                continue;
            }
            let request = parse_request_line(&caps[1].to_uppercase(), rest);
            let key = format!("{}:{}", request.action, request.path);
            if seen.contains(&key) {
                continue;
            }
            seen.push(key);
            requests.push(request);
            if requests.len() >= limit {
                break;
            }
        }
    }
    requests.truncate(limit);
    requests
}

/// READ-only extraction, document order.
pub fn parse_read_requests(content: &str, limit: usize) -> Vec<String> {
    parse_workspace_requests(content, limit)
        .into_iter()
        .filter(|request| request.action == "READ")
        .map(|request| request.path)
        .collect()
}

/// WRITE content is single-line; `\n` and `\t` escapes become real characters.
fn unescape_literal(text: &str) -> String {
    text.replace("\\n", "\n").replace("\\t", "\t")
}

/// Execute one parsed workspace action and return the result as text for the
/// model. Never panics: policy refusals and I/O errors come back as tagged
/// messages so a hostile or buggy request cannot leak more than its refusal.
pub async fn perform_workspace_action(
    workspace: &WorkspaceFolders,
    request: &ParsedRequest,
    budget: &mut WriteBudget,
) -> String {
    let tag = request
        .tag
        .as_ref()
        .map(|tag| format!(" [{tag}]"))
        .unwrap_or_default();
    let journal = workspace.journal.as_deref();
    match request.action.as_str() {
        "READ" => match read_workspace_file(&workspace.folders, &request.path) {
            Ok(content) => format!("FILE_CONTENT{tag} {}\n{content}", request.path),
            Err(error) => format!("FILE_CONTENT{tag} impossible : {error}"),
        },
        "WRITE" => {
            let content = unescape_literal(&request.content);
            let size = content.len();
            if budget.write_bytes + size > MAX_TURN_WRITE_BYTES {
                return format!(
                    "WRITE_RESULT{tag} {} — refusé : quota d'écriture de l'étape atteint.",
                    request.path
                );
            }
            match write_workspace_file(&workspace.folders, &workspace.writable, &request.path, &content, journal) {
                Ok(result) => {
                    budget.write_bytes += size;
                    format!("WRITE_RESULT{tag} {} — {result}.", request.path)
                }
                Err(error) => format!("WRITE_RESULT{tag} impossible : {error}"),
            }
        }
        "DELETE" => match delete_workspace_entry(
            &workspace.folders,
            &workspace.writable,
            &request.path,
            journal,
        ) {
            Ok(result) => format!("DELETE_RESULT{tag} {} — {result}.", request.path),
            Err(error) => format!("DELETE_RESULT{tag} impossible : {error}"),
        },
        "MKDIR" => match mkdir_workspace(&workspace.folders, &workspace.writable, &request.path, journal) {
            Ok(result) => format!("MKDIR_RESULT{tag} {} — {result}.", request.path),
            Err(error) => format!("MKDIR_RESULT{tag} impossible : {error}"),
        },
        "RUN" | "RUN_WAIT" => {
            if !workspace.allow_run {
                return format!(
                    "RUN_RESULT{tag} refusé — le lancement d’applications est désactivé pour cette équipe."
                );
            }
            let options = RunOptions {
                wait: request.action == "RUN_WAIT",
                cwd: request.tag.clone(),
            };
            match run_application(&workspace.folders, &request.path, options).await {
                Ok(result) => {
                    let prefix = if result.ok { "" } else { "échec — " };
                    format!("RUN_RESULT{tag} {prefix}{}", result.summary)
                }
                Err(error) => format!("RUN_RESULT{tag} impossible : {error}"),
            }
        }
        other => format!("ACTION_RESULT{tag} action inconnue : {other}."),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Arc;

    fn temp_dir(name: &str) -> PathBuf {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let mut dir = std::env::temp_dir();
        dir.push(format!("oh-ws-{name}-{}-{nanos}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    fn writable(root: &Path) -> (Vec<PathBuf>, BTreeSet<PathBuf>) {
        let mut set = BTreeSet::new();
        set.insert(root.to_path_buf());
        (vec![root.to_path_buf()], set)
    }

    #[test]
    fn decodes_stored_folder_flags() {
        let entries = vec![
            "/data/notes".to_string(),
            "/data/projet [WRITABLE]".to_string(),
            "[DIR WRITABLE] /data/legacy".to_string(),
            "  ".to_string(),
            "/data/notes".to_string(),
        ];
        let (folders, writable) = parse_folder_flags(&entries);
        assert_eq!(folders.len(), 3);
        assert!(writable.contains(Path::new("/data/projet")));
        assert!(writable.contains(Path::new("/data/legacy")));
        assert!(!writable.contains(Path::new("/data/notes")));

        let encoded = encode_folder_flags(&folders, &writable);
        assert!(encoded.contains(&"/data/projet [WRITABLE]".to_string()));
        assert!(encoded.contains(&"/data/notes".to_string()));

        let embeds = folder_embeds(&entries);
        assert_eq!(embeds[0].folder, "/data/notes");
        assert!(!embeds[0].writable);
        assert!(embeds[1].writable);
    }

    #[test]
    fn parses_plain_and_decorated_markers() {
        let content = "Je vais lire puis écrire.\nREAD: notes/a.txt\nWRITE: notes/b.txt | bonjour\nRUN_WAIT: ls -la\n";
        let requests = parse_workspace_requests(content, 8);
        assert_eq!(requests.len(), 3);
        assert_eq!(requests[0].action, "READ");
        assert_eq!(requests[0].path, "notes/a.txt");
        assert_eq!(requests[1].action, "WRITE");
        assert_eq!(requests[1].path, "notes/b.txt");
        assert_eq!(requests[1].content, "bonjour");
        assert_eq!(requests[2].action, "RUN_WAIT");
        assert_eq!(requests[2].path, "ls -la");
    }

    #[test]
    fn keeps_pipes_in_write_and_reads_trailing_tags() {
        let write = parse_workspace_requests("WRITE: a.txt | x | y", 4);
        assert_eq!(write[0].content, "x | y");

        let read = parse_workspace_requests("READ: notes/a.txt | t1", 4);
        assert_eq!(read[0].path, "notes/a.txt");
        assert_eq!(read[0].tag.as_deref(), Some("t1"));

        let run = parse_workspace_requests("RUN: node build.js | t2", 4);
        assert_eq!(run[0].path, "node build.js");
        assert_eq!(run[0].tag.as_deref(), Some("t2"));
    }

    #[test]
    fn honours_markdown_wrapped_markers() {
        let content = "Je m'en occupe.\n`READ: notes/a.txt`\n";
        let requests = parse_workspace_requests(content, 4);
        assert_eq!(requests.len(), 1);
        assert_eq!(requests[0].action, "READ");
        assert_eq!(requests[0].path, "notes/a.txt");
    }

    #[test]
    fn strips_wrappers_from_urls() {
        let requests = parse_workspace_requests("WEB_READ: «https://example.com/page».", 4);
        assert_eq!(requests[0].path, "https://example.com/page");
    }

    #[test]
    fn refuses_paths_outside_the_assigned_folders() {
        let root = temp_dir("clean");
        std::fs::create_dir_all(root.join("notes")).unwrap();
        std::fs::write(root.join("notes/a.txt"), "contenu").unwrap();

        assert!(clean_relative("../secret.txt").is_ok());
        let (folders, writable) = writable(&root);
        assert!(read_workspace_file(&folders, "../secret.txt").is_err());
        assert!(write_workspace_file(&folders, &writable, "../secret.txt", "x", None).is_err());
        assert!(read_workspace_file(&folders, "/etc/passwd").is_err());
        assert!(read_workspace_file(&folders, "notes/a.txt").unwrap() == "contenu");
        let _ = std::fs::remove_dir_all(root);
    }

    #[cfg(unix)]
    #[test]
    fn refuses_symlink_escapes() {
        let root = temp_dir("symlink");
        let outside = temp_dir("symlink-outside");
        std::fs::write(outside.join("secret.txt"), "privé").unwrap();
        std::os::unix::fs::symlink(&outside, root.join("link")).unwrap();

        let (folders, _) = writable(&root);
        let error = read_workspace_file(&folders, "link/secret.txt").unwrap_err();
        assert!(error.is_policy(), "{error}");
        let _ = std::fs::remove_dir_all(root);
        let _ = std::fs::remove_dir_all(outside);
    }

    #[test]
    fn writes_deletes_and_mkdirs_with_a_journal() {
        let root = temp_dir("write");
        let (folders, writable) = writable(&root);
        let edits: Arc<Mutex<Vec<FileEdit>>> = Arc::new(Mutex::new(Vec::new()));
        let sink = edits.clone();
        let journal = move |edit: FileEdit| sink.lock().unwrap().push(edit);

        assert_eq!(
            write_workspace_file(&folders, &writable, "sub/a.txt", "bonjour", Some(&journal)).unwrap(),
            "7 octet(s) écrits"
        );
        assert_eq!(std::fs::read_to_string(root.join("sub/a.txt")).unwrap(), "bonjour");
        assert_eq!(mkdir_workspace(&folders, &writable, "vide", Some(&journal)).unwrap(), "dossier prêt");
        assert!(root.join("vide").is_dir());
        assert_eq!(
            delete_workspace_entry(&folders, &writable, "sub/a.txt", Some(&journal)).unwrap(),
            "fichier supprimé"
        );
        assert!(!root.join("sub/a.txt").exists());

        let edits = edits.lock().unwrap();
        assert_eq!(edits.len(), 3);
        assert_eq!(edits[0].kind, FileEditKind::Write);
        assert_eq!(edits[0].after.as_deref(), Some("bonjour"));
        assert_eq!(edits[1].kind, FileEditKind::Mkdir);
        assert_eq!(edits[2].kind, FileEditKind::Delete);
        assert_eq!(edits[2].before.as_deref(), Some("bonjour"));

        // Read-only folders are refused.
        let read_only: BTreeSet<PathBuf> = BTreeSet::new();
        let error = write_workspace_file(&folders, &read_only, "x.txt", "x", None).unwrap_err();
        assert_eq!(error.to_string(), "Aucun dossier en écriture pour cette équipe.");
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn enforces_the_turn_write_budget() {
        let root = temp_dir("budget");
        let workspace = WorkspaceFolders::new(writable(&root).0, writable(&root).1, false);
        let mut budget = WriteBudget { write_bytes: MAX_TURN_WRITE_BYTES - 1 };
        let request = ParsedRequest {
            action: "WRITE".to_string(),
            path: "a.txt".to_string(),
            content: "x".repeat(10),
            tag: None,
        };
        let result = perform_workspace_action(&workspace, &request, &mut budget).await;
        assert!(result.contains("quota d'écriture"), "{result}");
        assert!(!root.join("a.txt").exists());
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn performs_read_write_and_refusal_as_text() {
        let root = temp_dir("actions");
        let workspace = WorkspaceFolders::new(writable(&root).0, writable(&root).1, false);
        let mut budget = WriteBudget::default();

        let write = perform_workspace_action(
            &workspace,
            &ParsedRequest {
                action: "WRITE".to_string(),
                path: "note.txt".to_string(),
                content: "ligne1\\nligne2".to_string(),
                tag: Some("t1".to_string()),
            },
            &mut budget,
        )
        .await;
        assert!(write.starts_with("WRITE_RESULT [t1] note.txt — "), "{write}");
        assert_eq!(std::fs::read_to_string(root.join("note.txt")).unwrap(), "ligne1\nligne2");

        let read = perform_workspace_action(
            &workspace,
            &ParsedRequest { action: "READ".to_string(), path: "note.txt".to_string(), content: String::new(), tag: None },
            &mut budget,
        )
        .await;
        assert!(read.starts_with("FILE_CONTENT note.txt\n"), "{read}");
        assert!(read.contains("ligne1\nligne2"));

        let refused = perform_workspace_action(
            &workspace,
            &ParsedRequest { action: "READ".to_string(), path: "../x".to_string(), content: String::new(), tag: None },
            &mut budget,
        )
        .await;
        assert!(refused.contains("impossible"), "{refused}");
        assert_eq!(budget.write_bytes, 13);
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn running_requires_the_team_toggle() {
        let root = temp_dir("run-toggle");
        let workspace = WorkspaceFolders::new(writable(&root).0, writable(&root).1, false);
        let mut budget = WriteBudget::default();
        let result = perform_workspace_action(
            &workspace,
            &ParsedRequest { action: "RUN".to_string(), path: "printf ok".to_string(), content: String::new(), tag: None },
            &mut budget,
        )
        .await;
        assert!(result.starts_with("RUN_RESULT refusé"), "{result}");
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn runs_a_bare_program_and_reports_the_exit_code() {
        let root = temp_dir("run");
        let (folders, _) = writable(&root);
        let result = run_application(&folders, "printf bonjour", RunOptions { wait: true, cwd: None })
            .await
            .unwrap();
        assert!(result.ok, "{}", result.summary);
        assert!(result.summary.contains("Code de sortie : 0"), "{}", result.summary);
        assert!(result.summary.contains("bonjour"), "{}", result.summary);

        let failed = run_application(&folders, "sh -c \"exit 3\"", RunOptions { wait: true, cwd: None })
            .await;
        // `sh` is a bare program; `-c` and the quoted script go through argv.
        if let Ok(failed) = failed {
            assert!(!failed.ok, "{}", failed.summary);
        }
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn refuses_shell_characters_and_outside_paths() {
        let root = temp_dir("run-refuse");
        let (folders, _) = writable(&root);
        assert!(run_application(&folders, "ls && rm -rf /", RunOptions::default()).await.is_err());
        assert!(run_application(&folders, "cat /etc/passwd", RunOptions::default()).await.is_err());
        assert!(run_application(&folders, "   ", RunOptions::default()).await.is_err());
        let _ = std::fs::remove_dir_all(root);
    }

    #[test]
    fn lists_assigned_folders() {
        let root = temp_dir("list");
        std::fs::write(root.join("a.txt"), "x").unwrap();
        std::fs::create_dir_all(root.join("sous")).unwrap();
        let listings = list_workspace(&[root.clone()]).unwrap();
        assert_eq!(listings.len(), 1);
        assert_eq!(listings[0].entries[0].name, "a.txt");
        assert_eq!(listings[0].entries[0].kind, "file");
        assert_eq!(listings[0].entries[0].size, Some(1));
        assert_eq!(listings[0].entries[1].kind, "folder");
        let _ = std::fs::remove_dir_all(root);
    }
}
