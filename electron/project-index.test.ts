import { describe, it, expect, afterEach, beforeEach } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  getProjectIndex, searchProject, clearProjectIndex, extractSymbols
} from './project-index';

const roots: string[] = [];

function makeProject(files: Record<string, string>): string {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-index-'));
  roots.push(root);
  for (const [relative, content] of Object.entries(files)) {
    const absolute = path.join(root, relative);
    fs.mkdirSync(path.dirname(absolute), { recursive: true });
    fs.writeFileSync(absolute, content);
  }
  return root;
}

afterEach(() => {
  for (const root of roots.splice(0)) {
    clearProjectIndex(root);
    fs.rmSync(root, { recursive: true, force: true });
  }
});

describe('symbol extraction', () => {
  it('finds TypeScript functions, classes, types and arrow constants', () => {
    const names = extractSymbols('src/a.ts', [
      'export function alpha() {}',
      'export class Beta {}',
      'export interface Gamma {}',
      'export type Delta = string;',
      'export const epsilon = () => 1;'
    ].join('\n')).map((symbol) => symbol.name);
    expect(names).toEqual(expect.arrayContaining(['alpha', 'Beta', 'Gamma', 'Delta', 'epsilon']));
  });

  it('finds Python, Go and Rust declarations', () => {
    expect(extractSymbols('a.py', 'def hello():\nclass Thing:').map((s) => s.name))
      .toEqual(expect.arrayContaining(['hello', 'Thing']));
    expect(extractSymbols('a.go', 'func Do() {}\ntype Item struct {}').map((s) => s.name))
      .toEqual(expect.arrayContaining(['Do', 'Item']));
    expect(extractSymbols('a.rs', 'pub fn run() {}\npub struct State;').map((s) => s.name))
      .toEqual(expect.arrayContaining(['run', 'State']));
  });

  it('ignores non-code files', () => {
    expect(extractSymbols('notes.md', 'function fake() {}')).toEqual([]);
  });
});

describe('project index', () => {
  it('indexes code and skips ignored paths', () => {
    const root = makeProject({
      'src/a.ts': 'export function alpha() {}\n',
      'node_modules/pkg/index.js': 'function hidden() {}\n',
      'generated/out.ts': 'export function generated() {}\n',
      '.gitignore': 'generated\n',
      'README.md': '# projet\n'
    });
    const index = getProjectIndex(root);
    const paths = index.files.map((file) => file.path);
    expect(paths).toContain('src/a.ts');
    expect(paths).toContain('README.md');
    expect(paths).not.toContain('node_modules/pkg/index.js');
    expect(paths).not.toContain('generated/out.ts');
    expect(index.ignored).toBeGreaterThan(0);
    expect(index.truncated).toBe(false);
  });

  it('re-parses a file only when its mtime changes', () => {
    const root = makeProject({ 'src/a.ts': 'export function alpha() {}\n' });
    expect(getProjectIndex(root).files[0].symbols.map((s) => s.name)).toContain('alpha');

    const file = path.join(root, 'src/a.ts');
    fs.writeFileSync(file, 'export function beta() {}\n');
    const future = new Date(Date.now() + 5000);
    fs.utimesSync(file, future, future);

    const symbols = getProjectIndex(root).files[0].symbols.map((s) => s.name);
    expect(symbols).toContain('beta');
    expect(symbols).not.toContain('alpha');
  });

  it('reports truncation when the file cap is reached', () => {
    const root = makeProject({ 'a.ts': 'export const a = 1;\n', 'b.ts': 'export const b = 2;\n' });
    const index = getProjectIndex(root, { maxFiles: 1 });
    expect(index.files).toHaveLength(1);
    expect(index.truncated).toBe(true);
  });
});

describe('project search', () => {
  let root = '';
  let index!: ReturnType<typeof getProjectIndex>;
  beforeEach(() => {
    root = makeProject({
      'src/auth/session.ts': 'export function createSession() {}\nexport function revokeSession() {}\n',
      'src/ui/login.tsx': 'export const LoginForm = () => null;\n',
      'docs/notes.md': 'La session expire après une heure.\n'
    });
    index = getProjectIndex(root);
  });

  it('ranks an exact symbol name first', () => {
    const hits = searchProject(index, 'createSession');
    expect(hits[0].symbol?.name).toBe('createSession');
    expect(hits[0].path).toBe('src/auth/session.ts');
  });

  it('matches partial symbol names and paths', () => {
    expect(searchProject(index, 'Session').some((hit) => hit.symbol?.name === 'revokeSession')).toBe(true);
    expect(searchProject(index, 'login').some((hit) => hit.path === 'src/ui/login.tsx')).toBe(true);
  });

  it('scans text only when asked', () => {
    expect(searchProject(index, 'expire')).toHaveLength(0);
    const hits = searchProject(index, 'expire', { includeText: true });
    expect(hits[0].path).toBe('docs/notes.md');
    expect(hits[0].snippet).toContain('expire');
  });

  it('honours the result limit', () => {
    expect(searchProject(index, 'session', { limit: 1 })).toHaveLength(1);
  });
});
