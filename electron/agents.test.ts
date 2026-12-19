import { describe, it, expect } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';
import { builtInAgents } from './agents';

describe('built-in agents', () => {
  it('keeps the ten stable agent ids', () => {
    const ids = builtInAgents.map((agent) => agent.id);
    expect(ids).toEqual([
      'assistant', 'developer', 'reviewer', 'tester', 'researcher',
      'writer', 'security', 'architect', 'analyst', 'automation'
    ]);
    expect(new Set(ids).size).toBe(ids.length);
  });

  it('gives the Developer agent a full read, plan, write and verify workflow', () => {
    const developer = builtInAgents.find((agent) => agent.id === 'developer');
    expect(developer).toBeDefined();
    const text = developer!.instructions;
    expect(text).toMatch(/prends le temps/i);
    expect(text).toMatch(/lire les fichiers existants/i);
    expect(text).toMatch(/planifier/i);
    expect(text).toMatch(/Écrire/i);
    expect(text).toMatch(/vérifier concrètement/i);
    expect(text).toMatch(/build.*tests/i);
    expect(text).toMatch(/Ne déclare jamais un travail terminé sans l’avoir vérifié/i);
    expect(text).toMatch(/résumé de ce qui a été changé et vérifié/i);
  });

  it('keeps the mobile Developer instructions in sync with desktop', () => {
    const kotlin = fs.readFileSync(
      path.resolve(process.cwd(), 'mobile/app/src/main/java/io/openharness/mobile/data/Agents.kt'),
      'utf8'
    );
    expect(kotlin).toContain('Tu prends le temps de bien livrer, pas de livrer vite.');
    expect(kotlin).toContain('Ne déclare jamais un travail terminé sans l’avoir vérifié.');
  });
});
