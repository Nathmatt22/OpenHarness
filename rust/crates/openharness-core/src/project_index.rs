//! Bounded project index: a file list, regex-extracted symbols and a text
//! search, ported from `electron/project-index.ts`.
//!
//! The index is built in memory, never written to disk, and can be refreshed
//! incrementally (mtime + size) so an unchanged file is not re-parsed. Binary
//! and ignored paths (VCS, dependencies, build output, a simple `.gitignore`
//! subset) are skipped, and every bound is explicit so a huge repository cannot
//! exhaust memory.

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::OnceLock;
use std::time::{SystemTime, UNIX_EPOCH};

use regex::Regex;
use serde::{Deserialize, Serialize};

use crate::error::Result;

/// Directory names and simple suffixes never indexed by default.
pub const DEFAULT_IGNORES: &[&str] = &[
    ".git", ".hg", ".svn", "node_modules", "bower_components", "dist", "dist-electron", "build",
    "out", "release", "coverage", ".next", ".nuxt", ".svelte-kit", ".turbo", ".cache",
    ".parcel-cache", "target", "vendor", "Pods", "__pycache__", ".venv", "venv", ".mypy_cache",
    ".idea", ".vscode", ".gradle", ".terraform", ".min.js", ".min.css", ".map", ".lock", ".png",
    ".jpg", ".jpeg", ".gif", ".webp", ".ico", ".pdf", ".zip", ".gz", ".tar", ".exe", ".dll",
    ".so", ".dylib", ".woff", ".woff2", ".ttf", ".otf", ".mp3", ".mp4", ".mov", ".sqlite", ".db",
    ".bin", ".wasm",
];

const DEFAULT_MAX_FILES: usize = 3000;
const DEFAULT_MAX_FILE_BYTES: u64 = 200_000;
const MAX_SYMBOLS_PER_FILE: usize = 200;
const MAX_TEXT_FILES: usize = 800;
const DEFAULT_SEARCH_LIMIT: usize = 20;
const DEFAULT_MAX_TEXT_FILE_BYTES: u64 = 200_000;
const MAX_LINE_LENGTH: usize = 500;

/// Kind of declaration found by the symbol rules.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum SymbolKind {
    Function,
    Class,
    Interface,
    Type,
    Enum,
    Const,
    Struct,
    Trait,
    Macro,
    Module,
}

/// One declaration found in a file.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectSymbol {
    pub name: String,
    pub kind: SymbolKind,
    /// Project-relative path with `/` separators.
    pub file: String,
    /// 1-based line number.
    pub line: usize,
}

/// One indexed file.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectFile {
    /// Project-relative path with `/` separators.
    pub path: String,
    pub size: u64,
    pub mtime_ms: u64,
    pub symbols: Vec<ProjectSymbol>,
}

/// Counters shown in the UI.
#[derive(Debug, Clone, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct IndexStats {
    pub root: String,
    pub files: usize,
    pub symbols: usize,
    /// Entries skipped because of the ignore list (directories counted once).
    pub ignored: usize,
    /// True when the file cap was reached.
    pub truncated: bool,
    pub built_at_ms: u64,
}

/// Index limits.
#[derive(Debug, Clone, Default)]
pub struct IndexOptions {
    pub max_files: Option<usize>,
    pub max_file_bytes: Option<u64>,
    /// Extra ignored directory or file names, on top of `DEFAULT_IGNORES`.
    pub ignores: Vec<String>,
}

/// Search limits.
#[derive(Debug, Clone, Default)]
pub struct SearchOptions {
    pub limit: Option<usize>,
    /// Also scan file contents for the query.
    pub include_text: bool,
    pub max_text_file_bytes: Option<u64>,
}

/// One search result.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SearchHit {
    pub path: String,
    pub score: u32,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub line: Option<usize>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub symbol: Option<ProjectSymbol>,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub snippet: Option<String>,
}

/// In-memory project index.
#[derive(Debug, Clone, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ProjectIndex {
    pub root: String,
    pub files: Vec<ProjectFile>,
    pub ignored: usize,
    pub truncated: bool,
    pub built_at_ms: u64,
}

type Rules = Vec<(&'static str, Vec<(Regex, SymbolKind)>)>;

fn rules() -> &'static Rules {
    static RULES: OnceLock<Rules> = OnceLock::new();
    RULES.get_or_init(|| {
        let ts = vec![
            (
                r"\bexport\s+(?:default\s+)?(?:async\s+)?function\s+([A-Za-z_$][\w$]*)",
                SymbolKind::Function,
            ),
            (r"\bclass\s+([A-Za-z_$][\w$]*)", SymbolKind::Class),
            (r"\binterface\s+([A-Za-z_$][\w$]*)", SymbolKind::Interface),
            (r"\btype\s+([A-Za-z_$][\w$]*)\s*=", SymbolKind::Type),
            (r"\benum\s+([A-Za-z_$][\w$]*)", SymbolKind::Enum),
            (
                r"\b(?:export\s+)?const\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?(?:function\b|\(|[A-Za-z_$][\w$]*\s*=>)",
                SymbolKind::Const,
            ),
        ];
        let js = vec![
            ts[0].clone(),
            ts[1].clone(),
            ts[5].clone(),
        ];
        let py = vec![
            (r"^\s*(?:async\s+)?def\s+([A-Za-z_]\w*)\s*\(", SymbolKind::Function),
            (r"^\s*class\s+([A-Za-z_]\w*)", SymbolKind::Class),
            (r"^\s*([A-Za-z_]\w*)\s*=\s*(?:async\s+)?lambda\b", SymbolKind::Const),
        ];
        let go = vec![
            (r"^\s*func\s+(?:\([^)]*\)\s*)?([A-Za-z_]\w*)\s*\(", SymbolKind::Function),
            (r"^\s*type\s+([A-Za-z_]\w*)\s+struct\b", SymbolKind::Struct),
            (r"^\s*type\s+([A-Za-z_]\w*)\s+interface\b", SymbolKind::Interface),
            (r"^\s*type\s+([A-Za-z_]\w*)\s+[A-Za-z_\[\]]", SymbolKind::Type),
        ];
        let rs = vec![
            (
                r"^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(?:unsafe\s+)?fn\s+([A-Za-z_]\w*)",
                SymbolKind::Function,
            ),
            (
                r"^\s*(?:pub(?:\([^)]*\))?\s+)?struct\s+([A-Za-z_]\w*)",
                SymbolKind::Struct,
            ),
            (
                r"^\s*(?:pub(?:\([^)]*\))?\s+)?trait\s+([A-Za-z_]\w*)",
                SymbolKind::Trait,
            ),
            (
                r"^\s*(?:pub(?:\([^)]*\))?\s+)?enum\s+([A-Za-z_]\w*)",
                SymbolKind::Enum,
            ),
            (
                r"^\s*(?:pub(?:\([^)]*\))?\s+)?type\s+([A-Za-z_]\w*)",
                SymbolKind::Type,
            ),
            (
                r"^\s*(?:pub(?:\([^)]*\))?\s+)?mod\s+([A-Za-z_]\w*)",
                SymbolKind::Module,
            ),
            (r"^\s*macro_rules!\s*([A-Za-z_]\w*)", SymbolKind::Macro),
        ];
        let compile = |rules: Vec<(&'static str, SymbolKind)>| -> Vec<(Regex, SymbolKind)> {
            rules
                .into_iter()
                .filter_map(|(pattern, kind)| Regex::new(pattern).ok().map(|regex| (regex, kind)))
                .collect()
        };
        vec![
            (".ts", compile(ts.clone())),
            (".tsx", compile(ts)),
            (".js", compile(js.clone())),
            (".jsx", compile(js.clone())),
            (".mjs", compile(js.clone())),
            (".cjs", compile(js)),
            (".py", compile(py)),
            (".go", compile(go)),
            (".rs", compile(rs)),
        ]
    })
}

fn text_extensions() -> &'static HashSet<&'static str> {
    static EXTENSIONS: OnceLock<HashSet<&'static str>> = OnceLock::new();
    EXTENSIONS.get_or_init(|| {
        let mut set: HashSet<&'static str> = rules().iter().map(|(extension, _)| *extension).collect();
        for extension in [
            ".md", ".mdx", ".txt", ".json", ".jsonc", ".yml", ".yaml", ".toml", ".css", ".scss",
            ".less", ".html", ".htm", ".xml", ".sh", ".bash", ".zsh", ".sql", ".graphql", ".java",
            ".kt", ".kts", ".swift", ".c", ".h", ".cc", ".cpp", ".hpp", ".cs", ".rb", ".php",
            ".lua", ".vue", ".svelte", ".astro",
        ] {
            set.insert(extension);
        }
        set
    })
}

/// Lowercase extension including the dot, or an empty string.
fn extension(file: &str) -> String {
    Path::new(file)
        .extension()
        .map(|extension| format!(".{}", extension.to_string_lossy().to_lowercase()))
        .unwrap_or_default()
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}

fn mtime_ms(metadata: &fs::Metadata) -> u64 {
    metadata
        .modified()
        .ok()
        .and_then(|time| time.duration_since(UNIX_EPOCH).ok())
        .map(|duration| duration.as_millis() as u64)
        .unwrap_or(0)
}

/// Extract symbols from one file's source (bounded, name-deduped).
pub fn extract_symbols(file: &str, content: &str) -> Vec<ProjectSymbol> {
    let extension = extension(file);
    let Some((_, file_rules)) = rules().iter().find(|(name, _)| *name == extension) else {
        return Vec::new();
    };
    if file_rules.is_empty() {
        return Vec::new();
    }
    let mut symbols: Vec<ProjectSymbol> = Vec::new();
    let mut seen: HashSet<(SymbolKind, String)> = HashSet::new();
    for (index, line) in content.split('\n').enumerate() {
        let line = line.strip_suffix('\r').unwrap_or(line);
        if line.len() > MAX_LINE_LENGTH {
            continue;
        }
        for (regex, kind) in file_rules {
            let Some(captures) = regex.captures(line) else { continue };
            let Some(name) = captures.get(1).map(|capture| capture.as_str()) else { continue };
            let key = (*kind, name.to_string());
            if !seen.insert(key) {
                continue;
            }
            symbols.push(ProjectSymbol {
                name: name.to_string(),
                kind: *kind,
                file: file.replace('\\', "/"),
                line: index + 1,
            });
            if symbols.len() >= MAX_SYMBOLS_PER_FILE {
                return symbols;
            }
        }
    }
    symbols
}

/// Read a simple `.gitignore` subset (names, folders and `*.ext` patterns).
fn gitignore_patterns(root: &Path) -> Vec<String> {
    let file = root.join(".gitignore");
    let Ok(metadata) = fs::metadata(&file) else { return Vec::new() };
    if metadata.len() > 64 * 1024 {
        return Vec::new();
    }
    let Ok(content) = fs::read_to_string(&file) else { return Vec::new() };
    content
        .split('\n')
        .map(|line| line.trim().to_string())
        .filter(|line| !line.is_empty() && !line.starts_with('#') && !line.starts_with('!'))
        .map(|line| line.trim_start_matches('/').trim_end_matches('/').to_string())
        .filter(|line| !line.is_empty() && !line.contains("**") && !line.contains('?'))
        .take(200)
        .collect()
}

fn is_ignored(relative: &str, name: &str, extra: &HashSet<String>, patterns: &[String]) -> bool {
    if extra.contains(name) || DEFAULT_IGNORES.contains(&name) {
        return true;
    }
    for suffix in DEFAULT_IGNORES {
        if suffix.starts_with('.') && suffix.len() <= 12 && name.ends_with(suffix) {
            return true;
        }
    }
    let posix = relative.replace('\\', "/");
    for pattern in patterns {
        if name == pattern.as_str() || posix == *pattern || posix.starts_with(&format!("{pattern}/")) {
            return true;
        }
        if let Some(extension) = pattern.strip_prefix("*.") {
            if name.ends_with(&format!(".{extension}")) {
                return true;
            }
        }
    }
    false
}

struct WalkState {
    files: Vec<PathBuf>,
    ignored: usize,
    truncated: bool,
}

fn walk(root: &Path, directory: &Path, state: &mut WalkState, options: &Options, patterns: &[String], extra: &HashSet<String>) {
    if state.truncated {
        return;
    }
    let Ok(entries) = fs::read_dir(directory) else { return };
    let mut collected: Vec<(String, fs::FileType, PathBuf)> = Vec::new();
    for entry in entries.flatten() {
        let name = entry.file_name().to_string_lossy().to_string();
        let Ok(file_type) = entry.file_type() else { continue };
        collected.push((name, file_type, entry.path()));
    }
    collected.sort_by(|left, right| left.0.cmp(&right.0));
    for (name, file_type, path) in collected {
        if state.files.len() >= options.max_files {
            state.truncated = true;
            return;
        }
        let relative = path
            .strip_prefix(root)
            .map(|value| value.to_string_lossy().replace('\\', "/"))
            .unwrap_or_default();
        // Never follow symlinks: the index must not escape the project root.
        if file_type.is_symlink() {
            state.ignored += 1;
            continue;
        }
        if is_ignored(&relative, &name, extra, patterns) {
            state.ignored += 1;
            continue;
        }
        if file_type.is_dir() {
            walk(root, &path, state, options, patterns, extra);
            continue;
        }
        if !file_type.is_file() {
            continue;
        }
        if !text_extensions().contains(extension(&name).as_str()) {
            state.ignored += 1;
            continue;
        }
        state.files.push(path);
    }
}

/// Resolved index limits.
struct Options {
    max_files: usize,
    max_file_bytes: u64,
}

impl ProjectIndex {
    /// Build the index of one project from scratch.
    pub fn build(root: impl AsRef<Path>, options: &IndexOptions) -> Result<Self> {
        Self::refresh_from(root.as_ref(), options, None)
    }

    /// Re-scan the project, reusing the symbols of unchanged files.
    pub fn refresh(&mut self, options: &IndexOptions) -> Result<()> {
        let root = self.root.clone();
        let next = Self::refresh_from(Path::new(&root), options, Some(self))?;
        *self = next;
        Ok(())
    }

    fn refresh_from(root: &Path, options: &IndexOptions, previous: Option<&ProjectIndex>) -> Result<Self> {
        let absolute_root = root.canonicalize()?;
        let resolved = Options {
            max_files: options.max_files.unwrap_or(DEFAULT_MAX_FILES).clamp(1, 20_000),
            max_file_bytes: options
                .max_file_bytes
                .unwrap_or(DEFAULT_MAX_FILE_BYTES)
                .clamp(1024, 2_000_000),
        };
        let extra: HashSet<String> = options.ignores.iter().cloned().collect();
        let patterns = gitignore_patterns(&absolute_root);
        let mut state = WalkState { files: Vec::new(), ignored: 0, truncated: false };
        walk(&absolute_root, &absolute_root, &mut state, &resolved, &patterns, &extra);

        let cached: HashMap<&str, &ProjectFile> = previous
            .map(|index| index.files.iter().map(|file| (file.path.as_str(), file)).collect())
            .unwrap_or_default();

        let mut files: Vec<ProjectFile> = Vec::new();
        for absolute in &state.files {
            let Ok(metadata) = fs::metadata(absolute) else { continue };
            let relative = absolute
                .strip_prefix(&absolute_root)
                .map(|value| value.to_string_lossy().replace('\\', "/"))
                .unwrap_or_default();
            let size = metadata.len();
            let modified = mtime_ms(&metadata);
            if let Some(previous) = cached.get(relative.as_str()) {
                if previous.mtime_ms == modified && previous.size == size {
                    files.push((*previous).clone());
                    continue;
                }
            }
            let symbols = read_symbols(absolute, size, &relative, resolved.max_file_bytes);
            files.push(ProjectFile { path: relative, size, mtime_ms: modified, symbols });
        }
        files.sort_by(|left, right| left.path.cmp(&right.path));
        Ok(Self {
            root: absolute_root.to_string_lossy().to_string(),
            files,
            ignored: state.ignored,
            truncated: state.truncated,
            built_at_ms: now_ms(),
        })
    }

    /// Number of indexed files.
    pub fn len(&self) -> usize {
        self.files.len()
    }

    /// True when nothing is indexed.
    pub fn is_empty(&self) -> bool {
        self.files.is_empty()
    }

    /// Counters for the UI.
    pub fn stats(&self) -> IndexStats {
        IndexStats {
            root: self.root.clone(),
            files: self.files.len(),
            symbols: self.files.iter().map(|file| file.symbols.len()).sum(),
            ignored: self.ignored,
            truncated: self.truncated,
            built_at_ms: self.built_at_ms,
        }
    }

    /// Search by symbol name, then path, and optionally file contents.
    pub fn search(&self, query: &str, options: &SearchOptions) -> Vec<SearchHit> {
        let text = query.trim();
        if text.is_empty() {
            return Vec::new();
        }
        let needle = text.to_lowercase();
        let limit = options.limit.unwrap_or(DEFAULT_SEARCH_LIMIT).clamp(1, 200);
        let max_text_bytes = options
            .max_text_file_bytes
            .unwrap_or(DEFAULT_MAX_TEXT_FILE_BYTES)
            .clamp(1024, 2_000_000);
        let mut hits: HashMap<(String, usize), SearchHit> = HashMap::new();
        let mut add = |hit: SearchHit| {
            let key = (hit.path.clone(), hit.line.unwrap_or(0));
            match hits.get(&key) {
                Some(current) if current.score >= hit.score => {}
                _ => {
                    hits.insert(key, hit);
                }
            }
        };

        for file in &self.files {
            let lower_path = file.path.to_lowercase();
            let base = lower_path.rsplit('/').next().unwrap_or(&lower_path);
            let path_score = if base == needle {
                60
            } else if base.contains(&needle) {
                32
            } else if lower_path.contains(&needle) {
                18
            } else {
                0
            };
            let mut symbol_on_path = false;
            for symbol in &file.symbols {
                let name = symbol.name.to_lowercase();
                let symbol_score = if name == needle {
                    100
                } else if name.starts_with(&needle) {
                    72
                } else if name.contains(&needle) {
                    46
                } else {
                    0
                };
                if symbol_score == 0 {
                    continue;
                }
                symbol_on_path = true;
                add(SearchHit {
                    path: file.path.clone(),
                    score: symbol_score + path_score,
                    line: Some(symbol.line),
                    symbol: Some(symbol.clone()),
                    snippet: None,
                });
            }
            if path_score > 0 && !symbol_on_path {
                add(SearchHit {
                    path: file.path.clone(),
                    score: path_score,
                    line: None,
                    symbol: None,
                    snippet: None,
                });
            }
        }

        if options.include_text && needle.chars().count() >= 2 {
            let mut scanned = 0usize;
            for file in &self.files {
                if scanned >= MAX_TEXT_FILES {
                    break;
                }
                if !text_extensions().contains(extension(&file.path).as_str()) {
                    continue;
                }
                scanned += 1;
                if let Some(hit) = text_hit(Path::new(&self.root).join(&file.path), &file.path, &needle, max_text_bytes) {
                    add(hit);
                }
            }
        }

        let mut results: Vec<SearchHit> = hits.into_values().collect();
        results.sort_by(|left, right| {
            right
                .score
                .cmp(&left.score)
                .then_with(|| left.path.cmp(&right.path))
                .then_with(|| left.line.unwrap_or(0).cmp(&right.line.unwrap_or(0)))
        });
        results.truncate(limit);
        results
    }
}

fn read_symbols(absolute: &Path, size: u64, relative: &str, max_file_bytes: u64) -> Vec<ProjectSymbol> {
    if size > max_file_bytes {
        return Vec::new();
    }
    match fs::read_to_string(absolute) {
        Ok(content) => extract_symbols(relative, &content),
        Err(_) => Vec::new(),
    }
}

fn clamp_boundary(text: &str, mut index: usize, forward: bool) -> usize {
    if index >= text.len() {
        let mut value = text.len();
        while value > 0 && !text.is_char_boundary(value) {
            value -= 1;
        }
        return value;
    }
    while index > 0 && !text.is_char_boundary(index) {
        index = if forward { index + 1 } else { index - 1 };
    }
    index.min(text.len())
}

fn squash_whitespace(text: &str) -> String {
    text.split_whitespace().collect::<Vec<&str>>().join(" ")
}

fn text_hit(absolute: PathBuf, relative: &str, needle: &str, max_bytes: u64) -> Option<SearchHit> {
    let metadata = fs::metadata(&absolute).ok()?;
    if metadata.len() > max_bytes {
        return None;
    }
    let content = fs::read_to_string(&absolute).ok()?;
    let lower = content.to_lowercase();
    let position = lower.find(needle)?;
    let line = content[..clamp_boundary(&content, position.min(content.len()), false)]
        .matches('\n')
        .count()
        + 1;
    let start = clamp_boundary(&content, position.saturating_sub(70), false);
    let end = clamp_boundary(&content, position + needle.len() + 90, true);
    let snippet = squash_whitespace(&content[start..end.max(start)]);
    Some(SearchHit {
        path: relative.to_string(),
        score: 12,
        line: Some(line),
        symbol: None,
        snippet: Some(snippet),
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp_project(name: &str, files: &[(&str, &str)]) -> PathBuf {
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|duration| duration.as_nanos())
            .unwrap_or(0);
        let mut root = std::env::temp_dir();
        root.push(format!("oh-index-{name}-{}-{nanos}", std::process::id()));
        fs::create_dir_all(&root).unwrap();
        for (relative, content) in files {
            let path = root.join(relative);
            fs::create_dir_all(path.parent().unwrap()).unwrap();
            fs::write(&path, content).unwrap();
        }
        root
    }

    #[test]
    fn finds_typescript_declarations() {
        let names: Vec<String> = extract_symbols(
            "src/a.ts",
            "export function alpha() {}\nexport class Beta {}\nexport interface Gamma {}\nexport type Delta = string;\nexport const epsilon = () => 1;\n",
        )
        .into_iter()
        .map(|symbol| symbol.name)
        .collect();
        for expected in ["alpha", "Beta", "Gamma", "Delta", "epsilon"] {
            assert!(names.iter().any(|name| name == expected), "{expected} missing from {names:?}");
        }
    }

    #[test]
    fn finds_python_go_and_rust_declarations() {
        let python: Vec<String> = extract_symbols("a.py", "def hello():\nclass Thing:")
            .into_iter()
            .map(|symbol| symbol.name)
            .collect();
        assert!(python.contains(&"hello".to_string()));
        assert!(python.contains(&"Thing".to_string()));

        let go: Vec<String> = extract_symbols("a.go", "func Do() {}\ntype Item struct {}")
            .into_iter()
            .map(|symbol| symbol.name)
            .collect();
        assert!(go.contains(&"Do".to_string()));
        assert!(go.contains(&"Item".to_string()));

        let rust: Vec<String> = extract_symbols("a.rs", "pub fn run() {}\npub struct State;")
            .into_iter()
            .map(|symbol| symbol.name)
            .collect();
        assert!(rust.contains(&"run".to_string()));
        assert!(rust.contains(&"State".to_string()));
        assert_eq!(extract_symbols("a.rs", "pub fn run() {}")[0].kind, SymbolKind::Function);
    }

    #[test]
    fn ignores_non_code_files() {
        assert!(extract_symbols("notes.md", "function fake() {}").is_empty());
    }

    #[test]
    fn indexes_code_and_skips_ignored_paths() {
        let root = temp_project(
            "ignores",
            &[
                ("src/a.ts", "export function alpha() {}\n"),
                ("node_modules/pkg/index.js", "function hidden() {}\n"),
                ("generated/out.ts", "export function generated() {}\n"),
                (".gitignore", "generated\n"),
                ("README.md", "# projet\n"),
            ],
        );
        let index = ProjectIndex::build(&root, &IndexOptions::default()).unwrap();
        let paths: Vec<&str> = index.files.iter().map(|file| file.path.as_str()).collect();
        assert!(paths.contains(&"src/a.ts"));
        assert!(paths.contains(&"README.md"));
        assert!(!paths.contains(&"node_modules/pkg/index.js"));
        assert!(!paths.contains(&"generated/out.ts"));
        assert!(index.ignored > 0);
        assert!(!index.truncated);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn reuses_symbols_until_the_file_changes() {
        let root = temp_project("refresh", &[("src/a.ts", "export function alpha() {}\n")]);
        let mut index = ProjectIndex::build(&root, &IndexOptions::default()).unwrap();
        assert_eq!(index.files[0].symbols[0].name, "alpha");

        let file = root.join("src/a.ts");
        fs::write(&file, "export function beta() {}\n").unwrap();
        // Same size: only the mtime can tell the file changed.
        let handle = fs::OpenOptions::new().write(true).open(&file).unwrap();
        handle.set_modified(SystemTime::now() + std::time::Duration::from_secs(5)).unwrap();
        index.refresh(&IndexOptions::default()).unwrap();
        let names: Vec<&str> = index.files[0].symbols.iter().map(|symbol| symbol.name.as_str()).collect();
        assert!(names.contains(&"beta"), "{names:?}");
        assert!(!names.contains(&"alpha"));

        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn reports_truncation_when_the_cap_is_reached() {
        let root = temp_project(
            "cap",
            &[("a.ts", "export const a = 1;\n"), ("b.ts", "export const b = 2;\n")],
        );
        let index = ProjectIndex::build(&root, &IndexOptions { max_files: Some(1), ..Default::default() }).unwrap();
        assert_eq!(index.files.len(), 1);
        assert!(index.truncated);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn ranks_an_exact_symbol_name_first() {
        let root = temp_project(
            "rank",
            &[
                ("src/auth/session.ts", "export function createSession() {}\nexport function revokeSession() {}\n"),
                ("src/ui/login.tsx", "export const LoginForm = () => null;\n"),
                ("docs/notes.md", "La session expire après une heure.\n"),
            ],
        );
        let index = ProjectIndex::build(&root, &IndexOptions::default()).unwrap();

        let hits = index.search("createSession", &SearchOptions::default());
        assert_eq!(hits[0].symbol.as_ref().map(|symbol| symbol.name.as_str()), Some("createSession"));
        assert_eq!(hits[0].path, "src/auth/session.ts");

        let partial = index.search("Session", &SearchOptions::default());
        assert!(partial
            .iter()
            .any(|hit| hit.symbol.as_ref().map(|symbol| symbol.name.as_str()) == Some("revokeSession")));
        let path_hit = index.search("login", &SearchOptions::default());
        assert!(path_hit.iter().any(|hit| hit.path == "src/ui/login.tsx"));

        assert!(index.search("expire", &SearchOptions::default()).is_empty());
        let text = index.search("expire", &SearchOptions { include_text: true, ..Default::default() });
        assert_eq!(text[0].path, "docs/notes.md");
        assert!(text[0].snippet.as_deref().unwrap_or_default().contains("expire"));

        assert_eq!(index.search("session", &SearchOptions { limit: Some(1), ..Default::default() }).len(), 1);
        assert!(index.search("   ", &SearchOptions::default()).is_empty());
        assert_eq!(index.stats().files, 3);
        let _ = fs::remove_dir_all(root);
    }

    #[test]
    fn ignores_symlinks_that_leave_the_project() {
        #[cfg(unix)]
        {
            let root = temp_project("symlink", &[("src/a.ts", "export function alpha() {}\n")]);
            let outside = temp_project("symlink-outside", &[("secret.ts", "export function secret() {}\n")]);
            std::os::unix::fs::symlink(outside.join("secret.ts"), root.join("leak.ts")).unwrap();
            let index = ProjectIndex::build(&root, &IndexOptions::default()).unwrap();
            assert!(!index.files.iter().any(|file| file.path == "leak.ts"));
            let _ = fs::remove_dir_all(root);
            let _ = fs::remove_dir_all(outside);
        }
    }
}
