//! Native coding tools for the agent.
//!
//! Every path is resolved inside the project root chosen by the user. Reads and
//! writes are bounded, a write notifies the caller (which snapshots the file),
//! and the shell runs with the project as working directory.

use std::collections::BTreeSet;
use std::path::{Component, Path, PathBuf};
use std::process::Stdio;
use std::sync::Arc;
use std::time::Duration;

use regex::{Regex, RegexBuilder};
use serde_json::{json, Value};

use crate::approvals::{needs_approval, ApprovalOutcome, ApprovalRegistry, ApprovalRequest};
use crate::error::{Error, Result};
use crate::models::ToolSpec;
use crate::sandbox::{plan_current, RunPlan, SandboxMode};

/// Largest file `read_file` accepts.
pub const MAX_READ_BYTES: u64 = 2 * 1024 * 1024;
const MAX_WRITE_BYTES: usize = 2 * 1024 * 1024;
const MAX_OUTPUT_BYTES: usize = 60_000;
const MAX_LIST_ENTRIES: usize = 400;
const MAX_GREP_MATCHES: usize = 120;
const MAX_GLOB_FILES: usize = 800;
const DEFAULT_RUN_TIMEOUT_MS: u64 = 120_000;
const MAX_RUN_TIMEOUT_MS: u64 = 600_000;

/// Folders never walked automatically: dependencies and build output.
const IGNORED_DIRS: &[&str] = &[
    ".git",
    "node_modules",
    "dist",
    "dist-electron",
    "build",
    "release",
    ".next",
    "out",
    "target",
    "coverage",
    ".cache",
    ".turbo",
    "vendor",
    "Pods",
    "__pycache__",
    ".venv",
    "venv",
];

/// Everything a project tool needs.
#[derive(Clone)]
pub struct ProjectToolContext {
    /// Absolute project root.
    pub root: PathBuf,
    /// Called with the absolute path right before it is modified.
    pub on_before_write: Option<Arc<dyn Fn(&Path) + Send + Sync>>,
    /// Cap on one command's captured output (bytes).
    pub max_output_bytes: usize,
    /// OS confinement applied to `run_command`.
    pub sandbox: SandboxMode,
    /// Confirmation gate for destructive calls; `None` means no gate.
    pub approvals: Option<Arc<ApprovalRegistry>>,
    /// Tools the user allowed once and for all.
    pub allowed_tools: BTreeSet<String>,
    /// How long a confirmation may stay pending.
    pub approval_timeout: Duration,
    /// Called right before waiting, so the shell can show the request.
    pub on_approval: Option<Arc<dyn Fn(&ApprovalRequest) + Send + Sync>>,
}

impl ProjectToolContext {
    pub fn new(root: impl Into<PathBuf>) -> Self {
        Self {
            root: root.into(),
            on_before_write: None,
            max_output_bytes: MAX_OUTPUT_BYTES,
            sandbox: SandboxMode::Off,
            approvals: None,
            allowed_tools: BTreeSet::new(),
            approval_timeout: Duration::from_secs(300),
            on_approval: None,
        }
    }

    /// Attach the checkpoint snapshot callback.
    pub fn with_writer_snapshot(mut self, callback: Arc<dyn Fn(&Path) + Send + Sync>) -> Self {
        self.on_before_write = Some(callback);
        self
    }

    /// Apply an OS sandbox to `run_command`.
    pub fn with_sandbox(mut self, mode: SandboxMode) -> Self {
        self.sandbox = mode;
        self
    }

    /// Require a confirmation before destructive calls.
    pub fn with_approvals(
        mut self,
        registry: Arc<ApprovalRegistry>,
        allowed_tools: BTreeSet<String>,
        notify: Arc<dyn Fn(&ApprovalRequest) + Send + Sync>,
    ) -> Self {
        self.approvals = Some(registry);
        self.allowed_tools = allowed_tools;
        self.on_approval = Some(notify);
        self
    }
}

/// Result of one tool call.
#[derive(Debug, Clone)]
pub struct ToolOutcome {
    pub output: String,
    pub is_error: bool,
}

impl ToolOutcome {
    fn ok(output: impl Into<String>) -> Self {
        Self { output: output.into(), is_error: false }
    }

    fn error(output: impl Into<String>) -> Self {
        Self { output: output.into(), is_error: true }
    }
}

/// Lexical cleanup: drop `.` and resolve `..` without touching the filesystem.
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

/// Reject NUL bytes and resolve a model-supplied path inside the root.
///
/// The deepest part of the path that exists is canonicalized, so a symlinked
/// component cannot smuggle the target outside the project.
pub fn resolve_inside_root(root: &Path, target: &str) -> Result<PathBuf> {
    if target.contains('\0') {
        return Err(Error::policy("Chemin invalide."));
    }
    let raw = if target.trim().is_empty() { "." } else { target.trim() };
    let real_root = root.canonicalize()?;
    let absolute = lexical(&real_root.join(raw));
    let mut probe = absolute.clone();
    for _ in 0..64 {
        if probe.exists() {
            break;
        }
        match probe.parent() {
            Some(parent) => probe = parent.to_path_buf(),
            None => break,
        }
    }
    let real_probe = probe.canonicalize()?;
    if real_probe != real_root && !real_probe.starts_with(&real_root) {
        return Err(Error::policy("Chemin hors du projet sélectionné."));
    }
    Ok(absolute)
}

/// Project-relative path with `/` separators.
pub fn relative_path(root: &Path, absolute: &Path) -> String {
    let real_root = root.canonicalize().unwrap_or_else(|_| root.to_path_buf());
    let real_absolute = absolute.canonicalize().unwrap_or_else(|_| absolute.to_path_buf());
    match real_absolute.strip_prefix(&real_root) {
        Ok(relative) => {
            let text = relative.to_string_lossy().replace('\\', "/");
            if text.is_empty() {
                ".".to_string()
            } else {
                text
            }
        }
        Err(_) => real_absolute.to_string_lossy().replace('\\', "/"),
    }
}

fn bounded(text: &str, max: usize) -> String {
    if text.chars().count() > max {
        let truncated: String = text.chars().take(max).collect();
        format!("{truncated}\n… (sortie tronquée)")
    } else {
        text.to_string()
    }
}

fn looks_binary(buffer: &[u8]) -> bool {
    buffer.iter().take(8192).any(|byte| *byte == 0)
}

/// Convert a glob (`**`, `*`, `?`) into a regular expression over `/` paths.
pub fn glob_to_regex(glob: &str) -> String {
    let normalized = glob.replace('\\', "/");
    let normalized = normalized.strip_prefix("./").unwrap_or(normalized.as_str());
    let chars: Vec<char> = normalized.chars().collect();
    let mut out = String::new();
    let mut index = 0;
    while index < chars.len() {
        let ch = chars[index];
        match ch {
            '*' => {
                if index + 1 < chars.len() && chars[index + 1] == '*' {
                    index += 2;
                    if index < chars.len() && chars[index] == '/' {
                        index += 1;
                        out.push_str("(?:.*/)?");
                    } else {
                        out.push_str(".*");
                    }
                    continue;
                }
                out.push_str("[^/]*");
            }
            '?' => out.push_str("[^/]"),
            '.' | '+' | '^' | '$' | '{' | '}' | '(' | ')' | '|' | '[' | ']' | '\\' => {
                out.push('\\');
                out.push(ch);
            }
            _ => out.push(ch),
        }
        index += 1;
    }
    out
}

/// Match a project-relative path against a glob.
pub fn glob_matches(glob: &str, relative: &str) -> bool {
    let pattern = format!("^{}$", glob_to_regex(glob));
    let Ok(regex) = Regex::new(&pattern) else { return false };
    if regex.is_match(relative) {
        return true;
    }
    // A bare pattern (`*.rs`) also matches the file name at any depth.
    if !glob.contains('/') {
        if let Some(base) = relative.rsplit('/').next() {
            return regex.is_match(base);
        }
    }
    false
}

/// Walk `start`, skipping heavy folders, sorted, bounded in count.
fn walk(root: &Path, start: &Path, out: &mut Vec<String>, limit: usize) {
    if out.len() >= limit {
        return;
    }
    let Ok(entries) = std::fs::read_dir(start) else { return };
    let mut collected: Vec<(String, bool, PathBuf)> = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().to_string();
        let is_dir = entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false);
        collected.push((name, is_dir, entry.path()));
    }
    collected.sort_by(|left, right| left.0.cmp(&right.0));
    for (name, is_dir, path) in collected {
        if out.len() >= limit {
            return;
        }
        if name.starts_with('.') && name != ".env.example" && name != ".github" {
            if is_dir {
                continue;
            }
        }
        if is_dir {
            if IGNORED_DIRS.contains(&name.as_str()) {
                continue;
            }
            walk(root, &path, out, limit);
        } else {
            out.push(relative_path(root, &path));
        }
    }
}

/// Tool catalog sent to the model.
pub fn project_tool_specs() -> Vec<ToolSpec> {
    vec![
        spec(
            "list_dir",
            "List files and folders of a directory inside the project (recursive, bounded). Use \".\" for the project root.",
            json!({
                "type": "object",
                "properties": {
                    "path": { "type": "string", "description": "Relative directory (default \".\")." },
                    "depth": { "type": "number", "description": "Maximum depth (1-4, default 2)." }
                },
                "required": []
            }),
        ),
        spec(
            "read_file",
            "Read a text file inside the project, with line numbers. Use offset/limit for large files instead of reading everything.",
            json!({
                "type": "object",
                "properties": {
                    "path": { "type": "string", "description": "Relative file path." },
                    "offset": { "type": "number", "description": "First line (1-based, default 1)." },
                    "limit": { "type": "number", "description": "Number of lines (default 400, max 2000)." }
                },
                "required": ["path"]
            }),
        ),
        spec(
            "write_file",
            "Create or replace a file with the given content. Prefer edit_file for small changes to existing files.",
            json!({
                "type": "object",
                "properties": { "path": { "type": "string" }, "content": { "type": "string" } },
                "required": ["path", "content"]
            }),
        ),
        spec(
            "edit_file",
            "Replace an exact snippet in a file. old_string must match exactly and be unique unless replace_all is true.",
            json!({
                "type": "object",
                "properties": {
                    "path": { "type": "string" },
                    "old_string": { "type": "string" },
                    "new_string": { "type": "string" },
                    "replace_all": { "type": "boolean" }
                },
                "required": ["path", "old_string", "new_string"]
            }),
        ),
        spec(
            "delete_path",
            "Delete a file or an empty folder inside the project.",
            json!({
                "type": "object",
                "properties": {
                    "path": { "type": "string" },
                    "recursive": { "type": "boolean", "description": "Allow deleting a non-empty folder." }
                },
                "required": ["path"]
            }),
        ),
        spec(
            "grep",
            "Search a regular expression in project files. Returns path:line: text, skipping dependencies and generated folders.",
            json!({
                "type": "object",
                "properties": {
                    "pattern": { "type": "string" },
                    "path": { "type": "string", "description": "Sub-directory or file (default project root)." },
                    "glob": { "type": "string", "description": "Only files matching this glob, e.g. \"*.ts\" or \"src/**/*.tsx\"." },
                    "max_results": { "type": "number" }
                },
                "required": ["pattern"]
            }),
        ),
        spec(
            "glob",
            "List project files matching a glob pattern (supports ** and *), e.g. \"src/**/*.ts\".",
            json!({
                "type": "object",
                "properties": {
                    "pattern": { "type": "string" },
                    "path": { "type": "string", "description": "Sub-directory to search (default project root)." }
                },
                "required": ["pattern"]
            }),
        ),
        spec(
            "run_command",
            "Run a shell command in the project (build, tests, git…). Returns exit code plus stdout/stderr, bounded.",
            json!({
                "type": "object",
                "properties": {
                    "command": { "type": "string" },
                    "cwd": { "type": "string", "description": "Relative working directory (default project root)." },
                    "timeout_ms": { "type": "number", "description": "Timeout in milliseconds (default 120000, max 600000)." }
                },
                "required": ["command"]
            }),
        ),
        spec("git_status", "Show the git branch and working tree status of the project.", json!({ "type": "object", "properties": {}, "required": [] })),
        spec(
            "git_diff",
            "Show the current diff (unstaged by default, or staged).",
            json!({
                "type": "object",
                "properties": {
                    "path": { "type": "string", "description": "Optional file or folder to restrict the diff." },
                    "staged": { "type": "boolean" }
                },
                "required": []
            }),
        ),
        spec(
            "git_commit",
            "Stage the given paths (or everything) and create a git commit. Never pushes.",
            json!({
                "type": "object",
                "properties": {
                    "message": { "type": "string" },
                    "files": { "type": "array", "items": { "type": "string" } }
                },
                "required": ["message"]
            }),
        ),
        spec(
            "update_plan",
            "Maintain a short task plan for multi-step work. Send the complete, updated list of steps.",
            json!({
                "type": "object",
                "properties": { "steps": { "type": "array", "items": { "type": "string" } } },
                "required": ["steps"]
            }),
        ),
        spec(
            "remember",
            "Save a durable project fact or preference to .openharness/memory.md so future sessions know it.",
            json!({
                "type": "object",
                "properties": { "note": { "type": "string" } },
                "required": ["note"]
            }),
        ),
    ]
}

fn spec(name: &str, description: &str, input_schema: Value) -> ToolSpec {
    ToolSpec { name: name.to_string(), description: description.to_string(), input_schema }
}

/// True when `name` is a native project tool.
pub fn is_project_tool(name: &str) -> bool {
    project_tool_specs().iter().any(|tool| tool.name == name)
}

fn string_field(input: &Value, key: &str) -> String {
    input.get(key).and_then(Value::as_str).unwrap_or_default().to_string()
}

fn number_field(input: &Value, key: &str) -> Option<f64> {
    input.get(key).and_then(Value::as_f64)
}

fn bool_field(input: &Value, key: &str) -> bool {
    input.get(key).and_then(Value::as_bool).unwrap_or(false)
}

/// Execute one project tool. Never panics: failures come back as tool errors.
pub async fn execute_project_tool(name: &str, input: &Value, ctx: &ProjectToolContext) -> ToolOutcome {
    if let Err(error) = approval_gate(name, input, ctx).await {
        return ToolOutcome::error(error.to_string());
    }
    match run_tool(name, input, ctx).await {
        Ok(output) => ToolOutcome::ok(output),
        Err(error) => ToolOutcome::error(error.to_string()),
    }
}

/// Ask the user before a destructive call, when a gate is configured.
async fn approval_gate(name: &str, input: &Value, ctx: &ProjectToolContext) -> Result<()> {
    let Some(registry) = &ctx.approvals else { return Ok(()) };
    if !needs_approval(name, input, &ctx.allowed_tools) {
        return Ok(());
    }
    let request = registry.request_call(name, input, approval_detail(name, input));
    if let Some(notify) = &ctx.on_approval {
        notify(&request);
    }
    let pending = request.id.clone();
    let registry = registry.clone();
    let timeout = ctx.approval_timeout;
    // The registry waits on a condition variable: keep it off the async worker.
    let outcome = tokio::task::spawn_blocking(move || registry.wait(&pending, timeout))
        .await
        .unwrap_or(ApprovalOutcome::Cancelled);
    match outcome {
        ApprovalOutcome::Approved => Ok(()),
        ApprovalOutcome::Denied => Err(Error::policy("Action refusée par l’utilisateur.")),
        ApprovalOutcome::Cancelled => Err(Error::policy("Action annulée : aucune confirmation reçue.")),
        ApprovalOutcome::TimedOut => {
            Err(Error::policy("Action refusée : délai de confirmation dépassé."))
        }
    }
}

/// What the user is asked to confirm.
fn approval_detail(name: &str, input: &Value) -> String {
    match name {
        "run_command" => string_field(input, "command"),
        "git_commit" => string_field(input, "message"),
        _ => string_field(input, "path"),
    }
}

async fn run_tool(name: &str, input: &Value, ctx: &ProjectToolContext) -> Result<String> {
    let root = ctx.root.clone();
    match name {
        "list_dir" => list_dir(&root, input),
        "read_file" => read_file(&root, input),
        "write_file" => write_file(&root, input, ctx),
        "edit_file" => edit_file(&root, input, ctx),
        "delete_path" => delete_path(&root, input, ctx),
        "grep" => grep(&root, input),
        "glob" => glob(&root, input),
        "run_command" => run_command(&root, input, ctx).await,
        "git_status" => git_status(&root).await,
        "git_diff" => git_diff(&root, input).await,
        "git_commit" => git_commit(&root, input).await,
        "update_plan" => update_plan(input),
        "remember" => remember(&root, input),
        other => Err(Error::invalid(format!("Outil inconnu : {other}"))),
    }
}

fn list_dir(root: &Path, input: &Value) -> Result<String> {
    let target = resolve_inside_root(root, &string_field(input, "path"))?;
    if !target.is_dir() {
        return Err(Error::invalid("Ce chemin n’est pas un dossier."));
    }
    let depth = number_field(input, "depth").unwrap_or(2.0).clamp(1.0, 4.0) as usize;
    let mut files: Vec<String> = Vec::new();
    collect(root, &target, 0, depth, &mut files);
    if files.is_empty() {
        return Ok("(dossier vide)".to_string());
    }
    Ok(files.join("\n"))
}

fn collect(root: &Path, dir: &Path, depth_now: usize, max_depth: usize, out: &mut Vec<String>) {
    if out.len() >= MAX_LIST_ENTRIES {
        return;
    }
    let Ok(entries) = std::fs::read_dir(dir) else { return };
    let mut collected: Vec<(String, bool, PathBuf)> = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().to_string();
        let is_dir = entry.file_type().map(|kind| kind.is_dir()).unwrap_or(false);
        collected.push((name, is_dir, entry.path()));
    }
    collected.sort_by(|left, right| left.0.cmp(&right.0));
    for (name, is_dir, path) in collected {
        if out.len() >= MAX_LIST_ENTRIES {
            return;
        }
        if is_dir {
            if IGNORED_DIRS.contains(&name.as_str()) {
                continue;
            }
            out.push(format!("{}/", relative_path(root, &path)));
            if depth_now + 1 < max_depth {
                collect(root, &path, depth_now + 1, max_depth, out);
            }
        } else {
            out.push(relative_path(root, &path));
        }
    }
}

fn read_file(root: &Path, input: &Value) -> Result<String> {
    let target = resolve_inside_root(root, &string_field(input, "path"))?;
    let metadata = std::fs::metadata(&target)?;
    if metadata.is_dir() {
        return Err(Error::invalid("Utilise list_dir pour un dossier."));
    }
    if metadata.len() > MAX_READ_BYTES {
        return Err(Error::invalid(format!(
            "Fichier trop volumineux ({} octets) : lis une partie avec grep.",
            metadata.len()
        )));
    }
    let buffer = std::fs::read(&target)?;
    if looks_binary(&buffer) {
        return Err(Error::invalid("Fichier binaire : la lecture texte est refusée."));
    }
    let text = String::from_utf8_lossy(&buffer);
    let lines: Vec<&str> = text.split('\n').collect();
    let offset = number_field(input, "offset").unwrap_or(1.0).max(1.0) as usize;
    let limit = number_field(input, "limit").unwrap_or(400.0).clamp(1.0, 2000.0) as usize;
    if offset > lines.len() {
        return Ok(format!(
            "(aucune ligne à partir de {offset}; le fichier fait {} lignes)",
            lines.len()
        ));
    }
    let end = (offset - 1 + limit).min(lines.len());
    let slice = &lines[offset - 1..end];
    let numbered = slice
        .iter()
        .enumerate()
        .map(|(index, line)| format!("{:>5} | {}", offset + index, line))
        .collect::<Vec<String>>()
        .join("\n");
    let truncated = if end < lines.len() { ", extrait partiel — continue avec offset" } else { "" };
    Ok(format!(
        "{} ({} lignes){}\n{}",
        relative_path(root, &target),
        lines.len(),
        truncated,
        numbered
    ))
}

fn write_file(root: &Path, input: &Value, ctx: &ProjectToolContext) -> Result<String> {
    let target = resolve_inside_root(root, &string_field(input, "path"))?;
    let content = string_field(input, "content");
    let size = content.len();
    if size > MAX_WRITE_BYTES {
        return Err(Error::invalid(format!("Écriture trop volumineuse ({size} octets > {MAX_WRITE_BYTES}).")));
    }
    if target.is_dir() {
        return Err(Error::invalid("Ce chemin est un dossier."));
    }
    if let Some(snapshot) = &ctx.on_before_write {
        snapshot(&target);
    }
    if let Some(parent) = target.parent() {
        std::fs::create_dir_all(parent)?;
    }
    std::fs::write(&target, &content)?;
    let lines = if content.is_empty() { 0 } else { content.split('\n').count() };
    Ok(format!("Écrit {} ({lines} lignes, {size} octets).", relative_path(root, &target)))
}

fn edit_file(root: &Path, input: &Value, ctx: &ProjectToolContext) -> Result<String> {
    let target = resolve_inside_root(root, &string_field(input, "path"))?;
    let old_string = string_field(input, "old_string");
    let new_string = string_field(input, "new_string");
    if old_string.is_empty() {
        return Err(Error::invalid("old_string est requis (utilise write_file pour créer un fichier)."));
    }
    let before = std::fs::read_to_string(&target)?;
    let count = before.matches(old_string.as_str()).count();
    if count == 0 {
        return Err(Error::invalid("old_string introuvable — relis le fichier et copie un extrait exact."));
    }
    if count > 1 && !bool_field(input, "replace_all") {
        return Err(Error::invalid(format!(
            "old_string apparaît {count} fois : ajoute du contexte ou passe replace_all=true."
        )));
    }
    let after = if bool_field(input, "replace_all") {
        before.replace(old_string.as_str(), &new_string)
    } else {
        before.replacen(old_string.as_str(), &new_string, 1)
    };
    if after.len() > MAX_WRITE_BYTES {
        return Err(Error::invalid("Résultat trop volumineux."));
    }
    if let Some(snapshot) = &ctx.on_before_write {
        snapshot(&target);
    }
    std::fs::write(&target, &after)?;
    let suffix = if count > 1 { "s" } else { "" };
    Ok(format!("Modifié {} ({count} remplacement{suffix}).", relative_path(root, &target)))
}

fn delete_path(root: &Path, input: &Value, ctx: &ProjectToolContext) -> Result<String> {
    let target = resolve_inside_root(root, &string_field(input, "path"))?;
    let real_root = root.canonicalize()?;
    if target.canonicalize().map(|real| real == real_root).unwrap_or(false) {
        return Err(Error::invalid("Impossible de supprimer la racine du projet."));
    }
    if !target.exists() {
        return Err(Error::NotFound(format!("{}", relative_path(root, &target))));
    }
    if let Some(snapshot) = &ctx.on_before_write {
        snapshot(&target);
    }
    if target.is_dir() {
        if bool_field(input, "recursive") {
            std::fs::remove_dir_all(&target)?;
        } else {
            std::fs::remove_dir(&target)?;
        }
    } else {
        std::fs::remove_file(&target)?;
    }
    Ok(format!("Supprimé {}.", relative_path(root, &target)))
}

fn grep(root: &Path, input: &Value) -> Result<String> {
    let pattern = string_field(input, "pattern");
    if pattern.is_empty() {
        return Err(Error::invalid("pattern est requis."));
    }
    let regex = RegexBuilder::new(&pattern)
        .case_insensitive(true)
        .build()
        .map_err(|_| Error::invalid("Expression régulière invalide."))?;
    let base = resolve_inside_root(root, &string_field(input, "path"))?;
    let mut files: Vec<String> = Vec::new();
    if base.is_file() {
        files.push(relative_path(root, &base));
    } else {
        walk(root, &base, &mut files, 5000);
    }
    let max = number_field(input, "max_results").unwrap_or(60.0).clamp(1.0, MAX_GREP_MATCHES as f64) as usize;
    let glob_filter = string_field(input, "glob");
    let mut matches: Vec<String> = Vec::new();
    for relative in files {
        if matches.len() >= max {
            break;
        }
        if !glob_filter.is_empty() && !glob_matches(&glob_filter, &relative) {
            continue;
        }
        let full = root.join(&relative);
        let Ok(metadata) = std::fs::metadata(&full) else { continue };
        if metadata.len() > 1_000_000 {
            continue;
        }
        let Ok(buffer) = std::fs::read(&full) else { continue };
        if looks_binary(&buffer) {
            continue;
        }
        let text = String::from_utf8_lossy(&buffer);
        for (index, line) in text.split('\n').enumerate() {
            if matches.len() >= max {
                break;
            }
            if regex.is_match(line) {
                let trimmed: String = line.trim().chars().take(400).collect();
                matches.push(format!("{relative}:{}: {trimmed}", index + 1));
            }
        }
    }
    if matches.is_empty() {
        return Ok("Aucun résultat.".to_string());
    }
    Ok(matches.join("\n"))
}

fn glob(root: &Path, input: &Value) -> Result<String> {
    let pattern = string_field(input, "pattern");
    if pattern.is_empty() {
        return Err(Error::invalid("pattern est requis."));
    }
    let base = resolve_inside_root(root, &string_field(input, "path"))?;
    let mut files: Vec<String> = Vec::new();
    if base.is_file() {
        files.push(relative_path(root, &base));
    } else {
        walk(root, &base, &mut files, 8000);
    }
    let found: Vec<String> = files
        .into_iter()
        .filter(|file| glob_matches(&pattern, file))
        .take(MAX_GLOB_FILES)
        .collect();
    if found.is_empty() {
        return Ok("Aucun fichier ne correspond.".to_string());
    }
    Ok(found.join("\n"))
}

async fn run_command(root: &Path, input: &Value, ctx: &ProjectToolContext) -> Result<String> {
    let command = string_field(input, "command");
    let command = command.trim();
    if command.is_empty() {
        return Err(Error::invalid("command est requis."));
    }
    let cwd = resolve_inside_root(root, &string_field(input, "cwd"))?;
    if !cwd.is_dir() {
        return Err(Error::invalid("cwd doit être un dossier."));
    }
    let timeout_ms = number_field(input, "timeout_ms")
        .unwrap_or(DEFAULT_RUN_TIMEOUT_MS as f64)
        .clamp(1000.0, MAX_RUN_TIMEOUT_MS as f64) as u64;

    let plan = plan_current(command, root, &cwd, ctx.sandbox)?;
    let mut process = planned_command(&plan);
    process
        .current_dir(&cwd)
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .stdin(Stdio::null())
        .kill_on_drop(true);
    let child = process.spawn()?;
    match tokio::time::timeout(Duration::from_millis(timeout_ms), child.wait_with_output()).await {
        Ok(output) => {
            let output = output?;
            let mut parts = vec![match output.status.code() {
                Some(code) => format!("Code de sortie : {code}"),
                None => "Code de sortie : signal".to_string(),
            }];
            let confinement = if plan.sandboxed {
                "Bac à sable : écritures limitées au projet.".to_string()
            } else {
                plan.note.clone().unwrap_or_default()
            };
            if !confinement.is_empty() {
                parts.push(confinement);
            }
            let stdout = String::from_utf8_lossy(&output.stdout);
            let stderr = String::from_utf8_lossy(&output.stderr);
            if !stdout.trim().is_empty() {
                parts.push(format!("stdout:\n{}", bounded(&stdout, ctx.max_output_bytes)));
            }
            if !stderr.trim().is_empty() {
                parts.push(format!("stderr:\n{}", bounded(&stderr, ctx.max_output_bytes)));
            }
            Ok(parts.join("\n\n"))
        }
        Err(_) => Ok(format!("Délai de {timeout_ms} ms dépassé, processus interrompu")),
    }
}

#[cfg(windows)]
fn shell_command(command: &str) -> tokio::process::Command {
    let mut process = tokio::process::Command::new("cmd");
    process.arg("/C").arg(command);
    process
}

#[cfg(not(windows))]
fn shell_command(command: &str) -> tokio::process::Command {
    let mut process = tokio::process::Command::new("sh");
    process.arg("-c").arg(command);
    process
}

/// Build the process to spawn from a sandbox plan.
fn planned_command(plan: &RunPlan) -> tokio::process::Command {
    if plan.shell {
        return shell_command(&plan.file);
    }
    let mut process = tokio::process::Command::new(&plan.file);
    process.args(&plan.args);
    process
}

async fn run_git(root: &Path, args: &[&str]) -> Result<String> {
    let output = tokio::process::Command::new("git")
        .args(args)
        .current_dir(root)
        .output()
        .await?;
    if output.status.success() {
        return Ok(String::from_utf8_lossy(&output.stdout).to_string());
    }
    let stderr = String::from_utf8_lossy(&output.stderr).trim().to_string();
    let stdout = String::from_utf8_lossy(&output.stdout).trim().to_string();
    let detail = if !stderr.is_empty() { stderr } else if !stdout.is_empty() { stdout } else { format!("git {} a échoué", args.first().unwrap_or(&"?")) };
    Err(Error::invalid(detail))
}

async fn git_status(root: &Path) -> Result<String> {
    let branch = run_git(root, &["rev-parse", "--abbrev-ref", "HEAD"]).await.unwrap_or_default();
    let status = run_git(root, &["status", "--porcelain=v1", "-b"]).await?;
    let prefix = if branch.trim().is_empty() { String::new() } else { format!("Branche : {}\n", branch.trim()) };
    Ok(format!("{prefix}{status}").trim().to_string())
}

async fn git_diff(root: &Path, input: &Value) -> Result<String> {
    let mut args: Vec<String> = vec!["diff".to_string()];
    if bool_field(input, "staged") {
        args.push("--staged".to_string());
    }
    let target = string_field(input, "path");
    if !target.is_empty() {
        args.push("--".to_string());
        args.push(resolve_inside_root(root, &target)?.to_string_lossy().to_string());
    }
    let borrowed: Vec<&str> = args.iter().map(String::as_str).collect();
    let diff = run_git(root, &borrowed).await?;
    if diff.trim().is_empty() {
        return Ok("Aucune modification.".to_string());
    }
    Ok(bounded(&diff, MAX_OUTPUT_BYTES))
}

async fn git_commit(root: &Path, input: &Value) -> Result<String> {
    let message = string_field(input, "message").trim().to_string();
    if message.is_empty() {
        return Err(Error::invalid("message est requis."));
    }
    let files: Vec<String> = input
        .get("files")
        .and_then(Value::as_array)
        .map(|values| {
            values
                .iter()
                .filter_map(Value::as_str)
                .map(|file| resolve_inside_root(root, file).map(|path| relative_path(root, &path)))
                .collect::<Result<Vec<String>>>()
        })
        .transpose()?
        .unwrap_or_default();
    if files.is_empty() {
        run_git(root, &["add", "-A"]).await?;
    } else {
        let mut args: Vec<&str> = vec!["add", "--"];
        args.extend(files.iter().map(String::as_str));
        run_git(root, &args).await?;
    }
    let output = run_git(root, &["commit", "-m", &message]).await?;
    Ok(bounded(&output, MAX_OUTPUT_BYTES))
}

fn update_plan(input: &Value) -> Result<String> {
    let steps: Vec<String> = input
        .get("steps")
        .and_then(Value::as_array)
        .map(|values| {
            values
                .iter()
                .filter_map(Value::as_str)
                .map(|step| step.trim().to_string())
                .filter(|step| !step.is_empty())
                .take(20)
                .collect()
        })
        .unwrap_or_default();
    if steps.is_empty() {
        return Err(Error::invalid("steps doit contenir au moins une étape."));
    }
    let plan = steps
        .iter()
        .enumerate()
        .map(|(index, step)| format!("{}. {step}", index + 1))
        .collect::<Vec<String>>()
        .join("\n");
    Ok(format!("Plan :\n{plan}"))
}

fn remember(root: &Path, input: &Value) -> Result<String> {
    let note = string_field(input, "note").trim().to_string();
    if note.is_empty() {
        return Err(Error::invalid("note est requise."));
    }
    let file = root.join(".openharness").join("memory.md");
    if let Some(parent) = file.parent() {
        std::fs::create_dir_all(parent)?;
    }
    let today = chrono::Utc::now().format("%Y-%m-%d").to_string();
    let capped: String = note.chars().take(4000).collect();
    let line = format!("- {today} — {capped}\n");
    use std::io::Write;
    let mut handle = std::fs::OpenOptions::new().create(true).append(true).open(&file)?;
    handle.write_all(line.as_bytes())?;
    let preview: String = note.chars().take(200).collect();
    Ok(format!("Mémorisé dans .openharness/memory.md : {preview}"))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::{AtomicBool, Ordering};

    fn temp_project(name: &str) -> PathBuf {
        let nanos = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let mut dir = std::env::temp_dir();
        dir.push(format!("oh-tools-{name}-{}-{nanos}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        dir
    }

    #[tokio::test]
    async fn destructive_calls_wait_for_a_denied_confirmation() {
        let root = temp_project("approval");
        std::fs::write(root.join("garde.txt"), "garde").unwrap();
        let registry = Arc::new(ApprovalRegistry::new());
        let notified = Arc::new(AtomicBool::new(false));
        let answer = registry.clone();
        let seen = notified.clone();
        let ctx = ProjectToolContext::new(&root).with_approvals(
            registry,
            BTreeSet::new(),
            Arc::new(move |request: &ApprovalRequest| {
                seen.store(true, Ordering::SeqCst);
                let registry = answer.clone();
                let id = request.id.clone();
                std::thread::spawn(move || {
                    std::thread::sleep(Duration::from_millis(50));
                    registry.respond(&id, false);
                });
            }),
        );

        let outcome = execute_project_tool("delete_path", &json!({ "path": "garde.txt" }), &ctx).await;
        assert!(outcome.is_error, "{}", outcome.output);
        assert!(outcome.output.contains("refusée"), "{}", outcome.output);
        assert!(notified.load(Ordering::SeqCst), "the shell must be told about the request");
        assert!(root.join("garde.txt").exists(), "a denial must leave the file alone");
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn allowed_tools_bypass_the_gate() {
        let root = temp_project("allowed");
        std::fs::write(root.join("ok.txt"), "ok").unwrap();
        let mut allowed = BTreeSet::new();
        allowed.insert("delete_path".to_string());
        let ctx = ProjectToolContext::new(&root).with_approvals(
            Arc::new(ApprovalRegistry::new()),
            allowed,
            Arc::new(|_: &ApprovalRequest| panic!("no confirmation expected")),
        );
        let outcome = execute_project_tool("delete_path", &json!({ "path": "ok.txt" }), &ctx).await;
        assert!(!outcome.is_error, "{}", outcome.output);
        assert!(!root.join("ok.txt").exists());
        let _ = std::fs::remove_dir_all(root);
    }

    #[tokio::test]
    async fn sandbox_auto_keeps_the_command_working() {
        let root = temp_project("sandbox");
        let ctx = ProjectToolContext::new(&root).with_sandbox(SandboxMode::Auto);
        let outcome = execute_project_tool("run_command", &json!({ "command": "printf ok" }), &ctx).await;
        assert!(!outcome.is_error, "{}", outcome.output);
        assert!(outcome.output.contains("ok"), "{}", outcome.output);
        let _ = std::fs::remove_dir_all(root);
    }

    #[test]
    fn glob_patterns_match_like_the_electron_build() {
        assert!(glob_matches("*.rs", "src/main.rs"));
        assert!(glob_matches("src/**/*.rs", "src/a/b/main.rs"));
        assert!(glob_matches("src/**/*.rs", "src/main.rs"));
        assert!(!glob_matches("src/*.rs", "src/a/main.rs"));
        assert!(glob_matches("src/*.rs", "src/main.rs"));
        assert!(glob_matches("?.toml", "a.toml"));
        assert!(!glob_matches("?.toml", "ab.toml"));
        assert!(glob_matches("a.b", "a.b"));
        assert!(!glob_matches("a.b", "axb"));
    }

    #[test]
    fn glob_regex_escapes_dots() {
        assert_eq!(glob_to_regex("*.rs"), "[^/]*\\.rs");
        assert_eq!(glob_to_regex("src/**/*.ts"), "src/(?:.*/)?[^/]*\\.ts");
    }
}
