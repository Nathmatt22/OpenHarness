import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { planRun, type SandboxMode } from './sandbox';

/**
 * Native coding tools for the desktop agent.
 *
 * Every path is resolved inside the project root chosen by the user. Reads are
 * bounded, writes are checkpointed by the caller before touching disk, and the
 * shell runs with the project as working directory. These tools replace the
 * old whole-file `READ:`/`WRITE:` markers for Claude/OpenAI connections while
 * the marker path stays available for providers without tool calling.
 */

export interface ToolSpec {
  name: string;
  description: string;
  inputSchema: Record<string, unknown>;
}

export interface ToolOutcome {
  output: string;
  isError?: boolean;
}

export interface ProjectToolContext {
  root: string;
  signal?: AbortSignal;
  /** Called with the absolute path right before it is modified. */
  onBeforeWrite?: (absolutePath: string) => void;
  /** Cap on one command's captured output (bytes). */
  maxOutputBytes?: number;
  /** OS confinement for run_command (off/auto/strict). */
  sandbox?: SandboxMode;
}

const MAX_READ_BYTES = 2 * 1024 * 1024;
const MAX_WRITE_BYTES = 2 * 1024 * 1024;
const MAX_OUTPUT_BYTES = 60_000;
const MAX_LIST_ENTRIES = 400;
const MAX_GREP_MATCHES = 120;
const MAX_GLOB_FILES = 800;
const DEFAULT_RUN_TIMEOUT = 120_000;
const IGNORED_DIRS = new Set([
  '.git', 'node_modules', 'dist', 'dist-electron', 'build', 'release', '.next', 'out',
  'target', 'coverage', '.cache', '.turbo', 'vendor', 'Pods', '__pycache__', '.venv', 'venv'
]);

const str = (value: unknown, fallback = ''): string => typeof value === 'string' ? value : fallback;

/** Reject NUL bytes and resolve a user/model supplied path inside the root. */
export function resolveInsideRoot(root: string, target = '.'): string {
  const raw = str(target, '.').trim() || '.';
  if (raw.includes('\u0000')) throw new Error('Chemin invalide.');
  const realRoot = fs.realpathSync.native(root);
  const absolute = path.resolve(realRoot, raw);
  let probe = absolute;
  for (let i = 0; i < 64 && !fs.existsSync(probe); i += 1) probe = path.dirname(probe);
  const realProbe = fs.realpathSync.native(probe);
  if (realProbe !== realRoot && !realProbe.startsWith(realRoot + path.sep)) {
    throw new Error('Chemin hors du projet sélectionné.');
  }
  return absolute;
}

function rel(root: string, absolute: string): string {
  const value = path.relative(fs.realpathSync.native(root), absolute);
  return value ? value.split(path.sep).join('/') : '.';
}

function bounded(text: string, max = MAX_OUTPUT_BYTES): string {
  return text.length > max ? `${text.slice(0, max)}\n… (sortie tronquée)` : text;
}

function looksBinary(buffer: Buffer): boolean {
  return buffer.subarray(0, 8192).includes(0);
}

/** Walk a directory, skipping heavy/generated folders, bounded in count. */
function walk(root: string, start: string, out: string[], limit: number): void {
  if (out.length >= limit) return;
  let entries: fs.Dirent[] = [];
  try { entries = fs.readdirSync(start, { withFileTypes: true }); } catch { return; }
  entries.sort((a, b) => a.name.localeCompare(b.name));
  for (const entry of entries) {
    if (out.length >= limit) return;
    if (entry.isSymbolicLink()) continue;
    if (entry.name.startsWith('.') && entry.name !== '.env.example' && entry.name !== '.github') {
      // Dotfiles are hidden from automatic listing, but tools can still read them.
      if (entry.isDirectory()) continue;
    }
    if (entry.isDirectory()) {
      if (IGNORED_DIRS.has(entry.name)) continue;
      walk(root, path.join(start, entry.name), out, limit);
    } else {
      out.push(rel(root, path.join(start, entry.name)));
    }
  }
}

/** Convert a glob (`**`, `*`, `?`) into a regular expression over `/` paths. */
export function globToRegExp(glob: string): RegExp {
  const normalized = glob.replace(/\\/g, '/').replace(/^\.\//, '');
  let source = '';
  for (let i = 0; i < normalized.length; i += 1) {
    const char = normalized[i];
    if (char === '*') {
      if (normalized[i + 1] === '*') {
        i += 1;
        if (normalized[i + 1] === '/') { i += 1; source += '(?:.*/)?'; }
        else source += '.*';
      } else source += '[^/]*';
    } else if (char === '?') source += '[^/]';
    else source += char.replace(/[.+^${}()|[\]\\]/g, '\\$&');
  }
  return new RegExp(`^${source}$`);
}

function globMatches(glob: string, relative: string): boolean {
  const re = globToRegExp(glob);
  return re.test(relative) || (!glob.includes('/') && re.test(path.posix.basename(relative)));
}

function lineCount(text: string): number {
  return text.length ? text.split('\n').length : 0;
}

function runGit(root: string, args: string[], signal?: AbortSignal): Promise<string> {
  return new Promise((resolve, reject) => {
    const child = spawn('git', args, { cwd: root, windowsHide: true, signal });
    let out = '';
    let err = '';
    child.stdout.on('data', (chunk) => { out += chunk.toString(); });
    child.stderr.on('data', (chunk) => { err += chunk.toString(); });
    child.on('error', reject);
    child.on('close', (code) => {
      if (code === 0) resolve(out);
      else reject(new Error((err || out || `git ${args[0]} a échoué (code ${code})`).trim()));
    });
  });
}

/** Tool catalog sent to Claude/OpenAI. */
export function projectToolSpecs(): ToolSpec[] {
  return [
    {
      name: 'list_dir',
      description: 'List files and folders of a directory inside the project (recursive, bounded). Use "." for the project root.',
      inputSchema: {
        type: 'object', properties: {
          path: { type: 'string', description: 'Relative directory (default ".").' },
          depth: { type: 'number', description: 'Maximum depth (1-4, default 2).' }
        }, required: []
      }
    },
    {
      name: 'read_file',
      description: 'Read a text file inside the project, with line numbers. Use offset/limit for large files instead of reading everything.',
      inputSchema: {
        type: 'object', properties: {
          path: { type: 'string', description: 'Relative file path.' },
          offset: { type: 'number', description: 'First line (1-based, default 1).' },
          limit: { type: 'number', description: 'Number of lines (default 400, max 2000).' }
        }, required: ['path']
      }
    },
    {
      name: 'write_file',
      description: 'Create or replace a file with the given content. Prefer edit_file for small changes to existing files.',
      inputSchema: {
        type: 'object', properties: {
          path: { type: 'string' },
          content: { type: 'string' }
        }, required: ['path', 'content']
      }
    },
    {
      name: 'edit_file',
      description: 'Replace an exact snippet in a file. old_string must match exactly and be unique unless replace_all is true.',
      inputSchema: {
        type: 'object', properties: {
          path: { type: 'string' },
          old_string: { type: 'string' },
          new_string: { type: 'string' },
          replace_all: { type: 'boolean' }
        }, required: ['path', 'old_string', 'new_string']
      }
    },
    {
      name: 'delete_path',
      description: 'Delete a file or an empty folder inside the project.',
      inputSchema: {
        type: 'object', properties: {
          path: { type: 'string' },
          recursive: { type: 'boolean', description: 'Allow deleting a non-empty folder.' }
        }, required: ['path']
      }
    },
    {
      name: 'grep',
      description: 'Search a regular expression in project files. Returns path:line: text, skipping dependencies and generated folders.',
      inputSchema: {
        type: 'object', properties: {
          pattern: { type: 'string' },
          path: { type: 'string', description: 'Sub-directory or file (default project root).' },
          glob: { type: 'string', description: 'Only files matching this glob, e.g. "*.ts" or "src/**/*.tsx".' },
          max_results: { type: 'number' }
        }, required: ['pattern']
      }
    },
    {
      name: 'glob',
      description: 'List project files matching a glob pattern (supports ** and *), e.g. "src/**/*.ts".',
      inputSchema: {
        type: 'object', properties: {
          pattern: { type: 'string' },
          path: { type: 'string', description: 'Sub-directory to search (default project root).' }
        }, required: ['pattern']
      }
    },
    {
      name: 'run_command',
      description: 'Run a shell command in the project (build, tests, git…). Returns exit code plus stdout/stderr, bounded.',
      inputSchema: {
        type: 'object', properties: {
          command: { type: 'string' },
          cwd: { type: 'string', description: 'Relative working directory (default project root).' },
          timeout_ms: { type: 'number', description: 'Timeout in milliseconds (default 120000, max 600000).' }
        }, required: ['command']
      }
    },
    {
      name: 'git_status',
      description: 'Show the git branch and working tree status of the project.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'git_diff',
      description: 'Show the current diff (unstaged by default, or staged).',
      inputSchema: {
        type: 'object', properties: {
          path: { type: 'string', description: 'Optional file or folder to restrict the diff.' },
          staged: { type: 'boolean' }
        }, required: []
      }
    },
    {
      name: 'git_commit',
      description: 'Stage the given paths (or everything) and create a git commit. Never pushes.',
      inputSchema: {
        type: 'object', properties: {
          message: { type: 'string' },
          files: { type: 'array', items: { type: 'string' } }
        }, required: ['message']
      }
    },
    {
      name: 'update_plan',
      description: 'Maintain a short task plan for multi-step work. Send the complete, updated list of steps.',
      inputSchema: {
        type: 'object', properties: {
          steps: { type: 'array', items: { type: 'string' } }
        }, required: ['steps']
      }
    },
    {
      name: 'remember',
      description: 'Save a durable project fact or preference to .openharness/memory.md so future sessions know it.',
      inputSchema: {
        type: 'object', properties: { note: { type: 'string' } }, required: ['note']
      }
    }
  ];
}

export function isProjectTool(name: string): boolean {
  return projectToolSpecs().some((tool) => tool.name === name);
}

/** One entry of the code-mode file panel. */
export interface ProjectEntry {
  path: string;
  folder: boolean;
}

/** Flat list of files and folders of the project, for the code-mode file panel. */
export function listProjectEntries(root: string, limit = 400): ProjectEntry[] {
  const realRoot = fs.realpathSync.native(root);
  const entries: ProjectEntry[] = [];
  const walkDir = (dir: string, depth: number): void => {
    if (entries.length >= limit || depth > 5) return;
    let children: fs.Dirent[] = [];
    try { children = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    children.sort((a, b) => {
      if (a.isDirectory() !== b.isDirectory()) return a.isDirectory() ? -1 : 1;
      return a.name.localeCompare(b.name);
    });
    for (const child of children) {
      if (entries.length >= limit) return;
      if (child.name === '.git' || child.name === 'node_modules') continue;
      const full = path.join(dir, child.name);
      const relative = path.relative(realRoot, full).split(path.sep).join('/');
      if (child.isDirectory()) {
        entries.push({ path: relative, folder: true });
        walkDir(full, depth + 1);
      } else if (child.isFile()) {
        entries.push({ path: relative, folder: false });
      }
    }
  };
  walkDir(realRoot, 0);
  return entries;
}

/** Read one text file of the project for the code-mode preview (bounded). */
export function readProjectFile(root: string, relative: string): string {
  const target = resolveInsideRoot(root, relative);
  const stat = fs.statSync(target);
  if (stat.isDirectory()) throw new Error('Ce chemin est un dossier.');
  if (stat.size > 512 * 1024) throw new Error('Fichier trop volumineux pour l’aperçu.');
  const buffer = fs.readFileSync(target);
  if (looksBinary(buffer)) throw new Error('Fichier binaire : pas d’aperçu texte.');
  return buffer.toString('utf8');
}

/** Execute one project tool; never throws, failures come back as tool errors. */
export async function executeProjectTool(name: string, rawInput: unknown, ctx: ProjectToolContext): Promise<ToolOutcome> {
  const input = (rawInput && typeof rawInput === 'object' ? rawInput : {}) as Record<string, any>;
  const root = ctx.root;
  try {
    switch (name) {
      case 'list_dir': {
        const target = resolveInsideRoot(root, str(input.path, '.'));
        if (!fs.statSync(target).isDirectory()) throw new Error('Ce chemin n’est pas un dossier.');
        const depth = Math.max(1, Math.min(4, Number(input.depth) || 2));
        const files: string[] = [];
        const startDepth = target.split(path.sep).length;
        const collect = (dir: string) => {
          if (files.length >= MAX_LIST_ENTRIES) return;
          const entries = fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name));
          for (const entry of entries) {
            if (files.length >= MAX_LIST_ENTRIES) return;
            const full = path.join(dir, entry.name);
            const depthNow = full.split(path.sep).length - startDepth;
            if (entry.isDirectory()) {
              if (IGNORED_DIRS.has(entry.name)) continue;
              files.push(`${rel(root, full)}/`);
              if (depthNow < depth) collect(full);
            } else {
              files.push(rel(root, full));
            }
          }
        };
        collect(target);
        return { output: files.length ? files.join('\n') : '(dossier vide)' };
      }
      case 'read_file': {
        const target = resolveInsideRoot(root, str(input.path));
        const stat = fs.statSync(target);
        if (stat.isDirectory()) throw new Error('Utilise list_dir pour un dossier.');
        if (stat.size > MAX_READ_BYTES) throw new Error(`Fichier trop volumineux (${stat.size} octets) : lis une partie avec grep.`);
        const buffer = fs.readFileSync(target);
        if (looksBinary(buffer)) throw new Error('Fichier binaire : la lecture texte est refusée.');
        const text = buffer.toString('utf8');
        const lines = text.split('\n');
        const offset = Math.max(1, Math.floor(Number(input.offset) || 1));
        const limit = Math.max(1, Math.min(2000, Math.floor(Number(input.limit) || 400)));
        const slice = lines.slice(offset - 1, offset - 1 + limit);
        if (!slice.length) return { output: `(aucune ligne à partir de ${offset}; le fichier fait ${lines.length} lignes)` };
        const numbered = slice.map((line, index) => `${String(offset + index).padStart(5)} | ${line}`).join('\n');
        const truncated = offset - 1 + limit < lines.length;
        return {
          output: `${rel(root, target)} (${lines.length} lignes)${truncated ? ', extrait partiel — continue avec offset' : ''}\n${numbered}`
        };
      }
      case 'write_file': {
        const target = resolveInsideRoot(root, str(input.path));
        const content = str(input.content);
        const size = Buffer.byteLength(content, 'utf8');
        if (size > MAX_WRITE_BYTES) throw new Error(`Écriture trop volumineuse (${size} octets > ${MAX_WRITE_BYTES}).`);
        if (fs.existsSync(target) && fs.statSync(target).isDirectory()) throw new Error('Ce chemin est un dossier.');
        ctx.onBeforeWrite?.(target);
        fs.mkdirSync(path.dirname(target), { recursive: true });
        fs.writeFileSync(target, content, 'utf8');
        return { output: `Écrit ${rel(root, target)} (${lineCount(content)} lignes, ${size} octets).` };
      }
      case 'edit_file': {
        const target = resolveInsideRoot(root, str(input.path));
        const oldString = str(input.old_string);
        const newString = str(input.new_string);
        if (!oldString) throw new Error('old_string est requis (utilise write_file pour créer un fichier).');
        const before = fs.readFileSync(target, 'utf8');
        const count = before.split(oldString).length - 1;
        if (count === 0) throw new Error('old_string introuvable — relis le fichier et copie un extrait exact.');
        if (count > 1 && !input.replace_all) throw new Error(`old_string apparaît ${count} fois : ajoute du contexte ou passe replace_all=true.`);
        const after = input.replace_all ? before.split(oldString).join(newString) : before.replace(oldString, () => newString);
        if (Buffer.byteLength(after, 'utf8') > MAX_WRITE_BYTES) throw new Error('Résultat trop volumineux.');
        ctx.onBeforeWrite?.(target);
        fs.writeFileSync(target, after, 'utf8');
        return { output: `Modifié ${rel(root, target)} (${count} remplacement${count > 1 ? 's' : ''}).` };
      }
      case 'delete_path': {
        const target = resolveInsideRoot(root, str(input.path));
        if (target === fs.realpathSync.native(root)) throw new Error('Impossible de supprimer la racine du projet.');
        const stat = fs.statSync(target);
        ctx.onBeforeWrite?.(target);
        if (stat.isDirectory()) {
          if (input.recursive) fs.rmSync(target, { recursive: true, force: true });
          else fs.rmdirSync(target);
        } else {
          fs.rmSync(target, { force: true });
        }
        return { output: `Supprimé ${rel(root, target)}.` };
      }
      case 'grep': {
        const pattern = str(input.pattern);
        if (!pattern) throw new Error('pattern est requis.');
        let re: RegExp;
        try { re = new RegExp(pattern, 'i'); } catch { throw new Error('Expression régulière invalide.'); }
        const base = resolveInsideRoot(root, str(input.path, '.'));
        const files: string[] = [];
        if (fs.statSync(base).isFile()) files.push(rel(root, base));
        else walk(root, base, files, 5000);
        const max = Math.max(1, Math.min(MAX_GREP_MATCHES, Number(input.max_results) || 60));
        const glob = str(input.glob);
        const matches: string[] = [];
        for (const relative of files) {
          if (matches.length >= max) break;
          if (glob && !globMatches(glob, relative)) continue;
          let buffer: Buffer;
          try {
            const full = path.join(fs.realpathSync.native(root), relative);
            if (fs.statSync(full).size > 1_000_000) continue;
            buffer = fs.readFileSync(full);
          } catch { continue; }
          if (looksBinary(buffer)) continue;
          const lines = buffer.toString('utf8').split('\n');
          for (let i = 0; i < lines.length && matches.length < max; i += 1) {
            if (re.test(lines[i])) matches.push(`${relative}:${i + 1}: ${lines[i].trim().slice(0, 400)}`);
          }
        }
        return { output: matches.length ? matches.join('\n') : 'Aucun résultat.' };
      }
      case 'glob': {
        const pattern = str(input.pattern);
        if (!pattern) throw new Error('pattern est requis.');
        const base = resolveInsideRoot(root, str(input.path, '.'));
        const files: string[] = [];
        if (fs.statSync(base).isFile()) files.push(rel(root, base));
        else walk(root, base, files, 8000);
        const found = files.filter((file) => globMatches(pattern, file)).slice(0, MAX_GLOB_FILES);
        return { output: found.length ? found.join('\n') : 'Aucun fichier ne correspond.' };
      }
      case 'run_command': {
        const command = str(input.command).trim();
        if (!command) throw new Error('command est requis.');
        const cwd = resolveInsideRoot(root, str(input.cwd, '.'));
        if (!fs.statSync(cwd).isDirectory()) throw new Error('cwd doit être un dossier.');
        const timeout = Math.max(1000, Math.min(600_000, Number(input.timeout_ms) || DEFAULT_RUN_TIMEOUT));
        const plan = planRun(command, root, cwd, ctx.sandbox ?? 'off');
        return await new Promise<ToolOutcome>((resolve) => {
          const child = spawn(plan.file, plan.args, {
            cwd, shell: plan.shell, windowsHide: true,
            env: { ...process.env, PWD: cwd }
          });
          const cap = ctx.maxOutputBytes ?? MAX_OUTPUT_BYTES;
          let stdout = '';
          let stderr = '';
          let timedOut = false;
          const timer = setTimeout(() => { timedOut = true; child.kill(); }, timeout);
          const onAbort = () => child.kill();
          ctx.signal?.addEventListener('abort', onAbort, { once: true });
          child.stdout.on('data', (chunk) => { if (stdout.length < cap) stdout += chunk.toString(); });
          child.stderr.on('data', (chunk) => { if (stderr.length < cap) stderr += chunk.toString(); });
          child.on('error', (error) => {
            clearTimeout(timer);
            ctx.signal?.removeEventListener('abort', onAbort);
            resolve({ output: `Échec du lancement : ${error.message}`, isError: true });
          });
          child.on('close', (code, signal) => {
            clearTimeout(timer);
            ctx.signal?.removeEventListener('abort', onAbort);
            const parts = [
              `${timedOut ? `Délai de ${timeout} ms dépassé` : `Code de sortie : ${code ?? signal ?? 'inconnu'}`}`,
              plan.sandboxed ? 'Bac à sable : écritures limitées au projet.' : (plan.note ?? '')
            ].filter(Boolean);
            if (stdout.trim()) parts.push(`stdout:\n${bounded(stdout, cap)}`);
            if (stderr.trim()) parts.push(`stderr:\n${bounded(stderr, cap)}`);
            resolve({ output: parts.join('\n\n'), isError: timedOut || code !== 0 });
          });
        });
      }
      case 'git_status': {
        const branch = await runGit(root, ['rev-parse', '--abbrev-ref', 'HEAD'], ctx.signal).catch(() => '');
        const status = await runGit(root, ['status', '--porcelain=v1', '-b'], ctx.signal)
          .catch((error) => { throw new Error(`Dépôt git indisponible : ${error.message}`); });
        return { output: `${branch ? `Branche : ${branch.trim()}` : ''}\n${status}`.trim() };
      }
      case 'git_diff': {
        const args = ['diff'];
        if (input.staged) args.push('--staged');
        const target = str(input.path);
        if (target) args.push('--', resolveInsideRoot(root, target));
        const diff = await runGit(root, args, ctx.signal);
        return { output: diff.trim() ? bounded(diff) : 'Aucune modification.' };
      }
      case 'git_commit': {
        const message = str(input.message).trim();
        if (!message) throw new Error('message est requis.');
        const files: string[] = Array.isArray(input.files)
          ? input.files.map((file: unknown) => rel(root, resolveInsideRoot(root, String(file))))
          : [];
        await runGit(root, files.length ? ['add', '--', ...files] : ['add', '-A'], ctx.signal);
        const out = await runGit(root, ['commit', '-m', message], ctx.signal);
        return { output: bounded(out) };
      }
      case 'update_plan': {
        const steps = Array.isArray(input.steps) ? input.steps.map((step: unknown) => String(step).trim()).filter(Boolean).slice(0, 20) : [];
        if (!steps.length) throw new Error('steps doit contenir au moins une étape.');
        return { output: `Plan :\n${steps.map((step, index) => `${index + 1}. ${step}`).join('\n')}` };
      }
      case 'remember': {
        const note = str(input.note).trim();
        if (!note) throw new Error('note est requise.');
        const file = path.join(root, '.openharness', 'memory.md');
        fs.mkdirSync(path.dirname(file), { recursive: true });
        const line = `- ${new Date().toISOString().slice(0, 10)} — ${note.slice(0, 4000)}\n`;
        fs.appendFileSync(file, line, 'utf8');
        return { output: `Mémorisé dans .openharness/memory.md : ${note.slice(0, 200)}` };
      }
      default:
        return { output: `Outil inconnu : ${name}`, isError: true };
    }
  } catch (error) {
    return { output: error instanceof Error ? error.message : String(error), isError: true };
  }
}
