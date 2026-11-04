import fs from 'node:fs';
import path from 'node:path';

/**
 * Agent Skills (Anthropic "Agent Skills" / SKILL.md) and GPT/Codex skills.
 *
 * A skill is a folder carrying a `SKILL.md` with YAML frontmatter:
 *
 *     ---
 *     name: pdf-processor
 *     description: Extracts text from PDF files. Use when…
 *     ---
 *
 *     (markdown instructions, optionally referencing bundled files)
 *
 * Sources scanned (home-relative, read-only):
 *   - `~/.claude/skills`   (Claude Code / Claude Desktop)
 *   - `~/.codex/skills`    (OpenAI Codex CLI)
 *   - `~/.openharness/skills` (OpenHarness itself)
 * plus project-local `.claude/skills` and `.openharness/skills` folders.
 *
 * Skills are surfaced to agents two ways:
 *   1. a compact catalog in the system prompt ("Skills disponibles");
 *   2. a full-line `MSKILL: <name>` marker that injects the skill body as the
 *      next user message (the main process executes it — see main.ts).
 */

/** Upper bound on the frontmatter block (guards against monster files). */
const MAX_FRONTMATTER = 16 * 1024;
/** Upper bound on a skill body sent to the model. */
export const MAX_SKILL_BODY = 48 * 1024;
/** Upper bound of skills surfaced in one intro. */
export const MAX_SKILLS = 32;
/** Upper bound of scanned roots. */
const MAX_ROOTS = 12;

export class SkillError extends Error {}

function fail(message: string): never { throw new SkillError(message); }

export interface SkillMeta {
  /** Skill id: `source/name` (unique across sources). */
  id: string;
  /** Frontmatter `name`, defaulting to the folder name. */
  name: string;
  /** One-line description from the frontmatter (or first heading). */
  description: string;
  /** Where the skill was found: claude | codex | openharness | project. */
  source: string;
  /** Absolute folder path. */
  folder: string;
  /** Files bundled next to SKILL.md (relative names, SKILL.md excluded). */
  files: string[];
}

export interface SkillBody extends SkillMeta {
  /** The markdown instructions after the frontmatter. */
  body: string;
}

/** Candidate skill roots for the current platform, in scan order. */
export function skillRoots(home: string, projectDir?: string): { source: string; dir: string }[] {
  const roots = [
    { source: 'claude', dir: path.join(home, '.claude', 'skills') },
    { source: 'codex', dir: path.join(home, '.codex', 'skills') },
    { source: 'openharness', dir: path.join(home, '.openharness', 'skills') }
  ];
  if (projectDir) {
    roots.push({ source: 'project', dir: path.join(projectDir, '.claude', 'skills') });
    roots.push({ source: 'project', dir: path.join(projectDir, '.openharness', 'skills') });
  }
  return roots.slice(0, MAX_ROOTS);
}

/** Parse a `SKILL.md` body: YAML frontmatter + markdown instructions. */
export function parseSkillMarkdown(raw: string): { name: string; description: string; body: string } {
  const text = String(raw ?? '').replace(/^\uFEFF/, '');
  const match = new RegExp(`^---\\r?\\n([\\s\\S]{0,${MAX_FRONTMATTER}}?)\\r?\\n---\\r?\\n?`).exec(text);
  if (!match) {
    // No frontmatter: the first heading is the name, everything is the body.
    const heading = /^#\s+(.+)$/m.exec(text);
    return { name: heading?.[1]?.trim() ?? '', description: '', body: text.trim() };
  }
  const front = match[1];
  const body = text.slice(match[0].length).trim();
  const fields: Record<string, string> = {};
  for (const line of front.split(/\r?\n/)) {
    const m = /^([A-Za-z][A-Za-z0-9_-]*)\s*:\s*(.*)$/.exec(line.trim());
    if (!m) continue;
    let value = m[2].trim();
    if ((value.startsWith('"') && value.endsWith('"') && value.length >= 2)
      || (value.startsWith("'") && value.endsWith("'") && value.length >= 2)) {
      value = value.slice(1, -1);
    }
    if (!fields[m[1].toLowerCase()]) fields[m[1].toLowerCase()] = value;
  }
  return {
    name: fields.name ?? '',
    description: fields.description ?? fields.desc ?? '',
    body
  };
}

/** List the files bundled next to `SKILL.md` (bounded, SKILL.md excluded). */
function bundledFiles(folder: string): string[] {
  try {
    return fs.readdirSync(folder)
      .filter((f) => f !== 'SKILL.md' && !f.startsWith('.'))
      .slice(0, 24);
  } catch {
    return [];
  }
}

/** Scan one root and collect its skills (one folder = one skill). */
function scanRoot(root: { source: string; dir: string }): SkillMeta[] {
  let entries: string[] = [];
  try { entries = fs.readdirSync(root.dir, { withFileTypes: true }).map((e) => e.name); }
  catch { return []; } // root missing: fine
  const skills: SkillMeta[] = [];
  for (const entry of entries.slice(0, 64)) {
    const folder = path.join(root.dir, entry);
    try {
      if (!fs.statSync(folder).isDirectory()) continue;
      const file = path.join(folder, 'SKILL.md');
      if (!fs.existsSync(file)) continue;
      const raw = fs.readFileSync(file, 'utf8');
      const parsed = parseSkillMarkdown(raw);
      // The folder name is the canonical id (Claude-compatible); frontmatter or
      // heading names are only for display.
      const name = entry.trim().slice(0, 64);
      skills.push({
        id: `${root.source}/${name}`,
        name,
        description: parsed.description.slice(0, 300) || parsed.body.split('\n').find((l) => l.trim())?.slice(0, 200) || '',
        source: root.source,
        folder,
        files: bundledFiles(folder)
      });
    } catch { continue; } // unreadable entry: skip
  }
  return skills;
}

/** Scan every root and return the deduplicated skill catalog. */
export function listSkills(home: string, projectDir?: string): SkillMeta[] {
  const seen = new Set<string>();
  const all: SkillMeta[] = [];
  for (const root of skillRoots(home, projectDir)) {
    for (const skill of scanRoot(root)) {
      if (seen.has(skill.id)) continue;
      seen.add(skill.id);
      all.push(skill);
      if (all.length >= MAX_SKILLS * 2) return all;
    }
  }
  return all;
}

/** Load one skill's full body by id (`source/name`). */
export function loadSkill(home: string, id: string, projectDir?: string): SkillBody {
  const skills = listSkills(home, projectDir);
  const skill = skills.find((s) => s.id === id || s.name === id);
  if (!skill) fail(`Skill « ${id} » introuvable (sources : Claude, Codex, OpenHarness, projet).`);
  let body = '';
  try { body = fs.readFileSync(path.join(skill.folder, 'SKILL.md'), 'utf8'); }
  catch { fail(`Skill « ${id} » illisible.`); }
  const parsed = parseSkillMarkdown(body);
  if (parsed.body.length > MAX_SKILL_BODY) {
    fail(`Skill « ${id} » trop volumineux (${Math.round(parsed.body.length / 1024)} Ko, max 48 Ko).`);
  }
  return { ...skill, name: parsed.name || skill.name, body: parsed.body || body };
}

/**
 * Compact catalog for the system prompt: `- name — description (source)`.
 * Empty string when no skill exists.
 */
export function skillCatalogSummary(skills: SkillMeta[]): string {
  if (!skills.length) return '';
  return skills
    .slice(0, MAX_SKILLS)
    .map((s) => `- ${s.name}${s.description ? ` — ${s.description}` : ''} (${s.source})`)
    .join('\n');
}

/** Default per-source folders (used by the settings surface for hints). */
export function sourcePaths(home: string): { source: string; dir: string; exists: boolean }[] {
  return skillRoots(home).map((root) => ({ source: root.source, dir: root.dir, exists: fs.existsSync(root.dir) }));
}
