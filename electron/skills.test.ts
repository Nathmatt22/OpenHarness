import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { listSkills, loadSkill, parseSkillMarkdown, skillCatalogSummary, sourcePaths } from './skills';

/**
 * Tests for the skills module (electron/skills.ts): SKILL.md frontmatter
 * parsing, the multi-source scan (Claude, Codex, OpenHarness, project),
 * deduplication, body loading and the prompt catalog.
 */

describe('SKILL.md parsing', () => {
  it('extracts frontmatter fields and body', () => {
    const parsed = parseSkillMarkdown(
      '---\nname: pdf-processor\ndescription: "Extraire le texte des PDF"\n---\n\n# Étapes\n\n1. Ouvre le fichier.\n'
    );
    expect(parsed.name).toBe('pdf-processor');
    expect(parsed.description).toBe('Extraire le texte des PDF');
    expect(parsed.body).toContain('# Étapes');
    expect(parsed.body).not.toContain('---');
  });

  it('falls back to the first heading without frontmatter', () => {
    const parsed = parseSkillMarkdown('# Revue de code\n\nRelis le diff.');
    expect(parsed.name).toBe('Revue de code');
    expect(parsed.body).toContain('Relis le diff');
  });

  it('keeps unquoted values verbatim', () => {
    const parsed = parseSkillMarkdown('---\nname: test\ndescription: Utilise quand l’utilisateur cite des PDFs, xlsx…\n---\nCORPS');
    expect(parsed.description).toBe('Utilise quand l’utilisateur cite des PDFs, xlsx…');
    expect(parsed.body).toBe('CORPS');
  });
});

describe('skill discovery', () => {
  let home: string;
  let project: string;

  beforeAll(() => {
    home = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-skills-home-'));
    project = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-skills-proj-'));

    // Claude Code skill with bundled files.
    write(path.join(home, '.claude', 'skills', 'pdf-tools', 'SKILL.md'),
      '---\nname: pdf-tools\ndescription: Manipule des PDF.\n---\nCorps claude.');
    fs.writeFileSync(path.join(home, '.claude', 'skills', 'pdf-tools', 'helpers.py'), 'print("ok")');

    // Codex (GPT) skill.
    write(path.join(home, '.codex', 'skills', 'web-research', 'SKILL.md'),
      '---\nname: web-research\ndescription: Cherche sur le web.\n---\nCorps codex.');

    // OpenHarness skill without frontmatter (folder name wins).
    write(path.join(home, '.openharness', 'skills', 'drafting', 'SKILL.md'), '# Rédaction\nCorps oh.');

    // Project-local Claude skill with the same name as another source (dedup).
    write(path.join(project, '.claude', 'skills', 'pdf-tools', 'SKILL.md'),
      '---\nname: pdf-tools\ndescription: Doublon projet.\n---\nCorps projet.');

    // A folder without SKILL.md is ignored.
    fs.mkdirSync(path.join(home, '.claude', 'skills', 'vide'), { recursive: true });
  });

  afterAll(() => {
    for (const dir of [home, project]) fs.rmSync(dir, { recursive: true, force: true });
  });

  function write(file: string, content: string) {
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, content);
  }

  it('scans every source; a name resolves to the first source', () => {
    const skills = listSkills(home, project);
    const ids = skills.map((s) => s.id);
    expect(ids).toContain('claude/pdf-tools');
    expect(ids).toContain('codex/web-research');
    expect(ids).toContain('openharness/drafting');
    // Distinct sources may expose the same folder name: ids stay unique.
    expect(ids.filter((id) => id.endsWith('pdf-tools'))).toHaveLength(2);
    // A bare name resolves to the home source (scan order), not the project.
    expect(loadSkill(home, 'pdf-tools', project).source).toBe('claude');
    const claude = skills.find((s) => s.id === 'claude/pdf-tools')!;
    expect(claude.source).toBe('claude');
    expect(claude.files).toContain('helpers.py');
    // The folder without SKILL.md is not a skill.
    expect(ids).not.toContain('claude/vide');
  });

  it('loads the full body of one skill by name or id', () => {
    const byName = loadSkill(home, 'web-research', project);
    expect(byName.source).toBe('codex');
    expect(byName.body).toBe('Corps codex.');
    const byId = loadSkill(home, 'claude/pdf-tools', project);
    expect(byId.name).toBe('pdf-tools');
    expect(byId.body).toContain('Corps claude.');
  });

  it('refuses unknown skills', () => {
    expect(() => loadSkill(home, 'inexistante', project)).toThrow(/introuvable/);
  });

  it('renders the prompt catalog and source paths', () => {
    const summary = skillCatalogSummary(listSkills(home, project));
    expect(summary).toContain('- pdf-tools — Manipule des PDF. (claude)');
    expect(summary).toContain('- web-research — Cherche sur le web. (codex)');
    const sources = sourcePaths(home);
    expect(sources.find((s) => s.source === 'claude')?.exists).toBe(true);
    expect(sources.find((s) => s.source === 'codex')?.exists).toBe(true);
    expect(sources.find((s) => s.source === 'openharness')?.exists).toBe(true);
  });

  it('returns nothing for an empty home', () => {
    const empty = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-skills-empty-'));
    expect(listSkills(empty)).toEqual([]);
    expect(skillCatalogSummary([])).toBe('');
    fs.rmSync(empty, { recursive: true, force: true });
  });
});
