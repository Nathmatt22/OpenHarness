import fs from 'node:fs';
import path from 'node:path';

/**
 * Bounded project index: a file list, regex-extracted symbols and a text search.
 *
 * The index is built in memory, never written to disk, and refreshed per file
 * with its mtime/size so an unchanged file is not re-parsed. Binary and ignored
 * paths (node_modules, dist, VCS, a simple .gitignore subset) are skipped, and
 * every bound is explicit so a huge repository cannot exhaust memory.
 */

export type SymbolKind =
  | 'function' | 'class' | 'interface' | 'type' | 'enum' | 'const'
  | 'struct' | 'trait' | 'macro' | 'module';

export interface ProjectSymbol {
  name: string;
  kind: SymbolKind;
  /** Project-relative path with forward slashes. */
  file: string;
  /** 1-based line number. */
  line: number;
}

export interface ProjectFile {
  /** Project-relative path with forward slashes. */
  path: string;
  size: number;
  mtimeMs: number;
  symbols: ProjectSymbol[];
}

export interface ProjectIndex {
  root: string;
  files: ProjectFile[];
  /** Entries skipped because of the ignore list (directories counted once). */
  ignored: number;
  /** True when the file cap was reached. */
  truncated: boolean;
  builtAt: number;
}

export interface IndexOptions {
  maxFiles?: number;
  maxFileBytes?: number;
  /** Extra ignored directory/file names (on top of DEFAULT_IGNORES). */
  ignores?: string[];
}

export interface SearchOptions {
  /** Maximum hits returned (default 20). */
  limit?: number;
  /** Also scan file contents for the query (default false). */
  includeText?: boolean;
  /** Files larger than this are not scanned for text (default 200 KB). */
  maxTextFileBytes?: number;
}

export interface SearchHit {
  path: string;
  score: number;
  line?: number;
  symbol?: ProjectSymbol;
  snippet?: string;
}

/** Directory names (and simple suffixes) never indexed by default. */
export const DEFAULT_IGNORES = [
  '.git', '.hg', '.svn', 'node_modules', 'bower_components',
  'dist', 'dist-electron', 'build', 'out', 'release', 'coverage',
  '.next', '.nuxt', '.svelte-kit', '.turbo', '.cache', '.parcel-cache',
  'target', 'vendor', 'Pods', '__pycache__', '.venv', 'venv', '.mypy_cache',
  '.idea', '.vscode', '.gradle', '.terraform',
  '.min.js', '.min.css', '.map', '.lock', '.png', '.jpg', '.jpeg', '.gif',
  '.webp', '.ico', '.pdf', '.zip', '.gz', '.tar', '.exe', '.dll', '.so',
  '.dylib', '.woff', '.woff2', '.ttf', '.otf', '.mp3', '.mp4', '.mov',
  '.sqlite', '.db', '.bin', '.wasm'
];

const DEFAULT_MAX_FILES = 3000;
const DEFAULT_MAX_FILE_BYTES = 200_000;
const MAX_SYMBOLS_PER_FILE = 200;
const MAX_TEXT_FILES = 800;

const CODE_RULES: Record<string, [RegExp, SymbolKind][]> = {
  '.ts': [
    [/\bexport\s+(?:default\s+)?(?:async\s+)?function\s+([A-Za-z_$][\w$]*)/, 'function'],
    [/\bclass\s+([A-Za-z_$][\w$]*)/, 'class'],
    [/\binterface\s+([A-Za-z_$][\w$]*)/, 'interface'],
    [/\btype\s+([A-Za-z_$][\w$]*)\s*=/, 'type'],
    [/\benum\s+([A-Za-z_$][\w$]*)/, 'enum'],
    [/\b(?:export\s+)?const\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?(?:function\b|\(|[A-Za-z_$][\w$]*\s*=>)/, 'const']
  ],
  '.tsx': [],
  '.js': [
    [/\bexport\s+(?:default\s+)?(?:async\s+)?function\s+([A-Za-z_$][\w$]*)/, 'function'],
    [/\bclass\s+([A-Za-z_$][\w$]*)/, 'class'],
    [/\b(?:export\s+)?const\s+([A-Za-z_$][\w$]*)\s*=\s*(?:async\s*)?(?:function\b|\(|[A-Za-z_$][\w$]*\s*=>)/, 'const']
  ],
  '.jsx': [],
  '.mjs': [],
  '.cjs': [],
  '.py': [
    [/^\s*(?:async\s+)?def\s+([A-Za-z_]\w*)\s*\(/, 'function'],
    [/^\s*class\s+([A-Za-z_]\w*)/, 'class'],
    [/^\s*([A-Za-z_]\w*)\s*=\s*(?:async\s+)?lambda\b/, 'const']
  ],
  '.go': [
    [/^\s*func\s+(?:\([^)]*\)\s*)?([A-Za-z_]\w*)\s*\(/, 'function'],
    [/^\s*type\s+([A-Za-z_]\w*)\s+struct\b/, 'struct'],
    [/^\s*type\s+([A-Za-z_]\w*)\s+interface\b/, 'interface'],
    [/^\s*type\s+([A-Za-z_]\w*)\s+[A-Za-z_[\]]/, 'type']
  ],
  '.rs': [
    [/^\s*(?:pub(?:\([^)]*\))?\s+)?(?:async\s+)?(?:unsafe\s+)?fn\s+([A-Za-z_]\w*)/, 'function'],
    [/^\s*(?:pub(?:\([^)]*\))?\s+)?struct\s+([A-Za-z_]\w*)/, 'struct'],
    [/^\s*(?:pub(?:\([^)]*\))?\s+)?trait\s+([A-Za-z_]\w*)/, 'trait'],
    [/^\s*(?:pub(?:\([^)]*\))?\s+)?enum\s+([A-Za-z_]\w*)/, 'enum'],
    [/^\s*(?:pub(?:\([^)]*\))?\s+)?type\s+([A-Za-z_]\w*)/, 'type'],
    [/^\s*(?:pub(?:\([^)]*\))?\s+)?mod\s+([A-Za-z_]\w*)/, 'module'],
    [/^\s*macro_rules!\s*([A-Za-z_]\w*)/, 'macro']
  ]
};
CODE_RULES['.tsx'] = CODE_RULES['.ts'];
CODE_RULES['.jsx'] = CODE_RULES['.js'];
CODE_RULES['.mjs'] = CODE_RULES['.js'];
CODE_RULES['.cjs'] = CODE_RULES['.js'];

const TEXT_EXTENSIONS = new Set([
  ...Object.keys(CODE_RULES), '.md', '.mdx', '.txt', '.json', '.jsonc', '.yml', '.yaml',
  '.toml', '.css', '.scss', '.less', '.html', '.htm', '.xml', '.sh', '.bash', '.zsh',
  '.sql', '.graphql', '.java', '.kt', '.kts', '.swift', '.c', '.h', '.cc', '.cpp',
  '.hpp', '.cs', '.rb', '.php', '.lua', '.vue', '.svelte', '.astro'
]);

const ignoreCache = new Map<string, string[]>();
const indexCache = new Map<string, ProjectIndex>();

function toPosix(value: string): string {
  return value.split(path.sep).join('/');
}

/** Read a simple .gitignore subset (names, folders and *.ext patterns). */
function gitignorePatterns(root: string): string[] {
  const cached = ignoreCache.get(root);
  if (cached) return cached;
  let patterns: string[] = [];
  try {
    const file = path.join(root, '.gitignore');
    if (fs.statSync(file).size <= 64 * 1024) {
      patterns = fs.readFileSync(file, 'utf8')
        .split(/\r?\n/)
        .map((line) => line.trim())
        .filter((line) => line && !line.startsWith('#') && !line.startsWith('!'))
        .map((line) => line.replace(/^\/+/, '').replace(/\/+$/, ''))
        .filter((line) => line && !line.includes('**') && !line.includes('?'))
        .slice(0, 200);
    }
  } catch { /* no .gitignore */ }
  ignoreCache.set(root, patterns);
  return patterns;
}

function isIgnored(relative: string, name: string, extra: Set<string>, root: string): boolean {
  if (extra.has(name)) return true;
  if (DEFAULT_IGNORES.includes(name)) return true;
  for (const suffix of DEFAULT_IGNORES) {
    if (suffix.startsWith('.') && suffix.length <= 12 && name.endsWith(suffix)) return true;
  }
  const posix = toPosix(relative);
  for (const pattern of gitignorePatterns(root)) {
    if (name === pattern || posix === pattern || posix.startsWith(`${pattern}/`)) return true;
    if (pattern.startsWith('*.') && name.endsWith(pattern.slice(1))) return true;
  }
  return false;
}

/** Extract symbols from one file's source (bounded, name-deduped). */
export function extractSymbols(file: string, content: string): ProjectSymbol[] {
  const rules = CODE_RULES[path.extname(file).toLowerCase()];
  if (!rules?.length) return [];
  const symbols: ProjectSymbol[] = [];
  const seen = new Set<string>();
  const lines = content.split(/\r?\n/);
  for (let index = 0; index < lines.length; index += 1) {
    const line = lines[index];
    if (line.length > 500) continue;
    for (const [pattern, kind] of rules) {
      const match = pattern.exec(line);
      if (!match?.[1]) continue;
      const name = match[1];
      const key = `${kind}:${name}`;
      if (seen.has(key)) continue;
      seen.add(key);
      symbols.push({ name, kind, file: toPosix(file), line: index + 1 });
      if (symbols.length >= MAX_SYMBOLS_PER_FILE) return symbols;
    }
  }
  return symbols;
}

function readSymbols(absolute: string, size: number, relative: string, maxFileBytes: number): ProjectSymbol[] {
  if (size > maxFileBytes) return [];
  try {
    return extractSymbols(relative, fs.readFileSync(absolute, 'utf8'));
  } catch { return []; }
}

function walk(
  root: string, directory: string, state: { files: string[]; ignored: number; truncated: boolean },
  options: Required<IndexOptions>
): void {
  if (state.truncated) return;
  let entries: fs.Dirent[];
  try { entries = fs.readdirSync(directory, { withFileTypes: true }); } catch { return; }
  entries.sort((a, b) => a.name.localeCompare(b.name));
  for (const entry of entries) {
    if (state.files.length >= options.maxFiles) { state.truncated = true; return; }
    const absolute = path.join(directory, entry.name);
    const relative = toPosix(path.relative(root, absolute));
    // Never follow symlinks: the index must not escape the project root.
    if (entry.isSymbolicLink()) { state.ignored += 1; continue; }
    if (isIgnored(relative, entry.name, new Set(options.ignores), root)) { state.ignored += 1; continue; }
    if (entry.isDirectory()) { walk(root, absolute, state, options); continue; }
    if (!entry.isFile()) continue;
    if (!TEXT_EXTENSIONS.has(path.extname(entry.name).toLowerCase())) { state.ignored += 1; continue; }
    state.files.push(absolute);
  }
}

/**
 * Build or refresh the index of one project. Unchanged files reuse their
 * previous symbols (mtime + size), changed or new files are re-parsed, deleted
 * files disappear. Returns a sorted, bounded snapshot.
 */
export function getProjectIndex(root: string, options: IndexOptions = {}): ProjectIndex {
  const absoluteRoot = fs.realpathSync.native(root);
  const resolved: Required<IndexOptions> = {
    maxFiles: Math.max(1, Math.min(20_000, options.maxFiles ?? DEFAULT_MAX_FILES)),
    maxFileBytes: Math.max(1024, Math.min(2_000_000, options.maxFileBytes ?? DEFAULT_MAX_FILE_BYTES)),
    ignores: options.ignores ?? []
  };
  const previous = indexCache.get(absoluteRoot);
  const previousByPath = new Map((previous?.files ?? []).map((file) => [file.path, file]));
  const state = { files: [] as string[], ignored: 0, truncated: false };
  walk(absoluteRoot, absoluteRoot, state, resolved);

  const files: ProjectFile[] = [];
  for (const absolute of state.files) {
    let stat: fs.Stats;
    try { stat = fs.statSync(absolute); } catch { continue; }
    const relative = toPosix(path.relative(absoluteRoot, absolute));
    const cached = previousByPath.get(relative);
    if (cached && cached.mtimeMs === stat.mtimeMs && cached.size === stat.size) {
      files.push(cached);
      continue;
    }
    files.push({
      path: relative,
      size: stat.size,
      mtimeMs: stat.mtimeMs,
      symbols: readSymbols(absolute, stat.size, relative, resolved.maxFileBytes)
    });
  }
  files.sort((a, b) => a.path.localeCompare(b.path));
  const index: ProjectIndex = {
    root: absoluteRoot,
    files,
    ignored: state.ignored,
    truncated: state.truncated,
    builtAt: Date.now()
  };
  indexCache.set(absoluteRoot, index);
  return index;
}

/** Drop the cached index of one project, or every cached project. */
export function clearProjectIndex(root?: string): void {
  if (!root) { indexCache.clear(); ignoreCache.clear(); return; }
  try {
    const absoluteRoot = fs.realpathSync.native(root);
    indexCache.delete(absoluteRoot);
    ignoreCache.delete(absoluteRoot);
  } catch {
    indexCache.delete(root);
    ignoreCache.delete(root);
  }
}

function textHit(absolute: string, relative: string, query: string, maxBytes: number): SearchHit | undefined {
  try {
    const stat = fs.statSync(absolute);
    if (stat.size > maxBytes) return undefined;
    const content = fs.readFileSync(absolute, 'utf8');
    const index = content.toLowerCase().indexOf(query);
    if (index === -1) return undefined;
    const line = content.slice(0, index).split('\n').length;
    const start = Math.max(0, index - 70);
    const snippet = content.slice(start, index + query.length + 90).replace(/\s+/g, ' ').trim();
    return { path: relative, line, score: 12, snippet };
  } catch { return undefined; }
}

/**
 * Search by symbol name, then path, and optionally file contents. Results are
 * ranked (exact symbol > prefix > substring > text) and deduplicated per line.
 */
export function searchProject(
  indexOrRoot: ProjectIndex | string,
  query: string,
  options: SearchOptions = {}
): SearchHit[] {
  const text = String(query ?? '').trim();
  if (!text) return [];
  const index = typeof indexOrRoot === 'string' ? getProjectIndex(indexOrRoot) : indexOrRoot;
  const needle = text.toLowerCase();
  const limit = Math.max(1, Math.min(200, options.limit ?? 20));
  const maxTextBytes = Math.max(1024, Math.min(2_000_000, options.maxTextFileBytes ?? 200_000));
  const hits = new Map<string, SearchHit>();
  const add = (hit: SearchHit) => {
    const key = `${hit.path}:${hit.line ?? 0}`;
    const current = hits.get(key);
    if (!current || hit.score > current.score) hits.set(key, hit);
  };

  for (const file of index.files) {
    const lowerPath = file.path.toLowerCase();
    const base = lowerPath.split('/').pop() || lowerPath;
    const pathScore = base === needle ? 60 : base.includes(needle) ? 32 : lowerPath.includes(needle) ? 18 : 0;
    let symbolOnPath = false;
    for (const symbol of file.symbols) {
      const name = symbol.name.toLowerCase();
      const symbolScore = name === needle ? 100 : name.startsWith(needle) ? 72 : name.includes(needle) ? 46 : 0;
      if (!symbolScore) continue;
      symbolOnPath = true;
      add({ path: file.path, line: symbol.line, symbol, score: symbolScore + pathScore });
    }
    if (pathScore && !symbolOnPath) add({ path: file.path, score: pathScore });
  }

  if (options.includeText && needle.length >= 2) {
    let scanned = 0;
    for (const file of index.files) {
      if (scanned >= MAX_TEXT_FILES) break;
      if (!TEXT_EXTENSIONS.has(path.extname(file.path).toLowerCase())) continue;
      scanned += 1;
      const hit = textHit(path.join(index.root, file.path), file.path, needle, maxTextBytes);
      if (hit) add(hit);
    }
  }

  return [...hits.values()]
    .sort((a, b) => b.score - a.score || a.path.localeCompare(b.path) || (a.line ?? 0) - (b.line ?? 0))
    .slice(0, limit);
}
