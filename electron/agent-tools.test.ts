import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { executeProjectTool, resolveInsideRoot, globToRegExp, projectToolSpecs } from './agent-tools';

let root = '';
const ctx = () => ({ root });

beforeEach(() => {
  root = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-tools-'));
  fs.mkdirSync(path.join(root, 'src'), { recursive: true });
  fs.writeFileSync(path.join(root, 'src', 'app.ts'), 'const a = 1;\nconst b = 2;\nconst c = 3;\n');
  fs.writeFileSync(path.join(root, 'README.md'), '# Projet\n');
});

afterEach(() => { fs.rmSync(root, { recursive: true, force: true }); });

describe('path confinement', () => {
  it('refuses a path outside the project', () => {
    expect(() => resolveInsideRoot(root, '../outside.txt')).toThrow(/hors du projet/);
  });
  it('accepts a nested relative path', () => {
    expect(resolveInsideRoot(root, 'src/app.ts')).toContain('app.ts');
  });
});

describe('file tools', () => {
  it('reads a line range with numbers and a continuation hint', async () => {
    const result = await executeProjectTool('read_file', { path: 'src/app.ts', offset: 2, limit: 1 }, ctx());
    expect(result.output).toContain('2 | const b = 2;');
    expect(result.output).toContain('offset');
    expect(result.output).not.toContain('const a');
  });

  it('edits a unique snippet and refuses an ambiguous one', async () => {
    const ok = await executeProjectTool('edit_file', {
      path: 'src/app.ts', old_string: 'const b = 2;', new_string: 'const b = 42;'
    }, ctx());
    expect(ok.isError).toBeFalsy();
    expect(fs.readFileSync(path.join(root, 'src', 'app.ts'), 'utf8')).toContain('const b = 42;');

    const ambiguous = await executeProjectTool('edit_file', {
      path: 'src/app.ts', old_string: 'const', new_string: 'let'
    }, ctx());
    expect(ambiguous.isError).toBe(true);
    expect(ambiguous.output).toMatch(/apparaît 3 fois/);
  });

  it('reports a missing snippet instead of writing', async () => {
    const result = await executeProjectTool('edit_file', {
      path: 'src/app.ts', old_string: 'introuvable', new_string: 'x'
    }, ctx());
    expect(result.isError).toBe(true);
    expect(result.output).toMatch(/introuvable/);
  });

  it('keeps replacement patterns such as $& literal when editing', async () => {
    fs.writeFileSync(path.join(root, 'src', 'price.ts'), 'const price = 1;\n');
    const result = await executeProjectTool('edit_file', {
      path: 'src/price.ts', old_string: '1', new_string: '$& + 1'
    }, ctx());
    expect(result.isError).toBeFalsy();
    expect(fs.readFileSync(path.join(root, 'src', 'price.ts'), 'utf8')).toBe('const price = $& + 1;\n');
  });

  it('does not grep a symlink that points outside the project', async () => {
    const outside = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-grep-out-'));
    fs.writeFileSync(path.join(outside, 'secret.txt'), 'SECRET_GREP_SYMLINK');
    try {
      try { fs.symlinkSync(path.join(outside, 'secret.txt'), path.join(root, 'leak.txt'), 'file'); } catch { return; }
      const result = await executeProjectTool('grep', { pattern: 'SECRET_GREP_SYMLINK' }, ctx());
      expect(result.output).not.toContain('SECRET_GREP_SYMLINK');
    } finally {
      fs.rmSync(outside, { recursive: true, force: true });
    }
  });

  it('creates a file and notifies the checkpoint hook first', async () => {
    const seen: string[] = [];
    await executeProjectTool('write_file', { path: 'new/dir/file.txt', content: 'hello' }, {
      root, onBeforeWrite: (file) => seen.push(file)
    });
    expect(fs.readFileSync(path.join(root, 'new', 'dir', 'file.txt'), 'utf8')).toBe('hello');
    expect(seen[0]).toContain(path.join('new', 'dir', 'file.txt'));
  });

  it('lists and searches project files', async () => {
    const listing = await executeProjectTool('list_dir', { path: '.', depth: 2 }, ctx());
    expect(listing.output).toContain('src/app.ts');
    expect(listing.output).toContain('README.md');

    const found = await executeProjectTool('grep', { pattern: 'const b', glob: '*.ts' }, ctx());
    expect(found.output).toBe('src/app.ts:2: const b = 2;');

    const globbed = await executeProjectTool('glob', { pattern: 'src/**/*.ts' }, ctx());
    expect(globbed.output).toContain('src/app.ts');
  });
});

describe('glob matcher', () => {
  it('supports ** and *', () => {
    expect(globToRegExp('src/**/*.ts').test('src/a/b/c.ts')).toBe(true);
    expect(globToRegExp('src/*.ts').test('src/a/b.ts')).toBe(false);
    expect(globToRegExp('*.md').test('README.md')).toBe(true);
  });
});

describe('shell tool', () => {
  it('returns the exit code and output', async () => {
    const command = process.platform === 'win32' ? 'echo hello' : 'echo hello';
    const result = await executeProjectTool('run_command', { command }, ctx());
    expect(result.isError).toBeFalsy();
    expect(result.output).toContain('hello');
    expect(result.output).toContain('Code de sortie : 0');
  });

  it('flags a failing command', async () => {
    const command = process.platform === 'win32' ? 'exit /b 3' : 'exit 3';
    const result = await executeProjectTool('run_command', { command }, ctx());
    expect(result.isError).toBe(true);
    expect(result.output).toContain('Code de sortie : 3');
  });
});

describe('plan and memory', () => {
  it('updates the plan', async () => {
    const result = await executeProjectTool('update_plan', { steps: ['Lire', 'Modifier', 'Tester'] }, ctx());
    expect(result.output).toContain('1. Lire');
    expect(result.output).toContain('3. Tester');
  });

  it('appends durable notes to the project memory', async () => {
    await executeProjectTool('remember', { note: 'Toujours lancer npm test.' }, ctx());
    const memory = fs.readFileSync(path.join(root, '.openharness', 'memory.md'), 'utf8');
    expect(memory).toContain('Toujours lancer npm test.');
  });

  it('exposes a stable tool catalog', () => {
    const names = projectToolSpecs().map((tool) => tool.name);
    expect(names).toEqual(expect.arrayContaining(['read_file', 'edit_file', 'grep', 'run_command', 'git_diff']));
  });
});
