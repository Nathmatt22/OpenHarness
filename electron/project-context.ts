import fs from 'node:fs';
import path from 'node:path';
import { spawnSync } from 'node:child_process';

/**
 * Project context injected into every coding turn: git branch/status, a bounded
 * file tree, and the project instructions (AGENTS.md, CLAUDE.md, local rules and
 * the memory file written by the `remember` tool). Cached briefly so a turn does
 * not shell out on every round.
 */

const MAX_TREE_ENTRIES = 160;
const MAX_RULE_BYTES = 10_000;
const MAX_MEMORY_BYTES = 6_000;
const CACHE_TTL_MS = 5_000;
const IGNORED = new Set([
  '.git', 'node_modules', 'dist', 'dist-electron', 'build', 'release', '.next', 'out',
  'target', 'coverage', '.cache', '.turbo', 'vendor', 'Pods', '__pycache__', '.venv', 'venv'
]);
const RULE_FILES = ['AGENTS.md', 'CLAUDE.md', '.openharness/rules.md', '.openharness/memory.md'];

const cache = new Map<string, { at: number; text: string }>();

function git(root: string, args: string[]): string {
  const result = spawnSync('git', args, { cwd: root, encoding: 'utf8', timeout: 2500, windowsHide: true });
  return result.status === 0 ? String(result.stdout || '').trim() : '';
}

function tree(root: string): string[] {
  const out: string[] = [];
  const walk = (dir: string, depth: number) => {
    if (out.length >= MAX_TREE_ENTRIES || depth > 2) return;
    let entries: fs.Dirent[] = [];
    try { entries = fs.readdirSync(dir, { withFileTypes: true }); } catch { return; }
    entries.sort((a, b) => a.name.localeCompare(b.name));
    for (const entry of entries) {
      if (out.length >= MAX_TREE_ENTRIES) return;
      if (entry.name.startsWith('.') && entry.isDirectory()) continue;
      const full = path.join(dir, entry.name);
      const relative = path.relative(root, full).split(path.sep).join('/');
      if (entry.isDirectory()) {
        if (IGNORED.has(entry.name)) continue;
        out.push(`${relative}/`);
        walk(full, depth + 1);
      } else {
        out.push(relative);
      }
    }
  };
  walk(root, 0);
  return out;
}

function readRule(root: string, relative: string): string {
  try {
    const file = path.join(root, relative);
    const stat = fs.statSync(file);
    if (!stat.isFile() || stat.size > MAX_RULE_BYTES * 4) return '';
    const text = fs.readFileSync(file, 'utf8');
    const max = relative.endsWith('memory.md') ? MAX_MEMORY_BYTES : MAX_RULE_BYTES;
    return text.length > max ? `${text.slice(0, max)}\n… (tronqué)` : text;
  } catch { return ''; }
}

/** Build the bounded project briefing for the system prompt. */
export function buildProjectContext(root: string): string {
  if (!root) return '';
  let real = root;
  try { real = fs.realpathSync.native(root); } catch { return ''; }
  const cached = cache.get(real);
  if (cached && Date.now() - cached.at < CACHE_TTL_MS) return cached.text;

  const branch = git(real, ['rev-parse', '--abbrev-ref', 'HEAD']);
  const status = git(real, ['status', '--porcelain=v1', '-b']);
  const sections: string[] = [
    'Projet ouvert :',
    `- Racine : ${real}`,
    branch ? `- Branche git : ${branch}` : '- Pas de dépôt git détecté.',
    status ? `- État git :\n${status.split('\n').slice(0, 40).join('\n')}` : ''
  ];
  const files = tree(real);
  if (files.length) {
    sections.push(`- Arborescence (${files.length} entrées max) :\n${files.join('\n')}`);
  }
  for (const rule of RULE_FILES) {
    const content = readRule(real, rule);
    if (content) sections.push(`\n### ${rule}\n${content}`);
  }
  sections.push([
    '',
    'Tu travailles directement dans ce projet avec les outils fournis (list_dir, read_file, grep, glob, edit_file, write_file, run_command, git_*).',
    'Lis avant de modifier, préfère edit_file aux réécritures complètes, et vérifie ton travail (tests/build) quand c’est possible.',
    'N’invente jamais le contenu d’un fichier : lis-le. Les chemins sont relatifs à la racine du projet.'
  ].join('\n'));

  const text = sections.filter(Boolean).join('\n');
  cache.set(real, { at: Date.now(), text });
  return text;
}

/** Forget the cached context (after an edit or a settings change). */
export function invalidateProjectContext(root?: string): void {
  if (!root) cache.clear();
  else {
    try { cache.delete(fs.realpathSync.native(root)); } catch { cache.delete(root); }
  }
}
