import { afterEach, describe, expect, it } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { buildChildEnv, executeTool, requestHeaders, resolveConfig } from './oh.mjs';

const temps = [];
function tempRoot() {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-test-'));
  temps.push(dir);
  return dir;
}

afterEach(() => {
  for (const dir of temps.splice(0)) fs.rmSync(dir, { recursive: true, force: true });
});

describe('oh.mjs environment and providers', () => {
  it('removes API keys, tokens and secrets from the child environment', () => {
    const env = buildChildEnv({
      PATH: '/usr/bin',
      HOME: '/tmp/home',
      OPENAI_API_KEY: 'a',
      ANTHROPIC_API_KEY: 'b',
      OPENHARNESS_API_KEY: 'c',
      GITHUB_TOKEN: 'd',
      MY_SECRET: 'e',
      DB_PASSWORD: 'f'
    });
    expect(env.PATH).toBe('/usr/bin');
    expect(env.HOME).toBe('/tmp/home');
    expect(env.OPENAI_API_KEY).toBeUndefined();
    expect(env.ANTHROPIC_API_KEY).toBeUndefined();
    expect(env.OPENHARNESS_API_KEY).toBeUndefined();
    expect(env.GITHUB_TOKEN).toBeUndefined();
    expect(env.MY_SECRET).toBeUndefined();
    expect(env.DB_PASSWORD).toBeUndefined();
  });

  it('does not require an API key for a local custom endpoint', () => {
    const saved = {
      OPENAI_API_KEY: process.env.OPENAI_API_KEY,
      ANTHROPIC_API_KEY: process.env.ANTHROPIC_API_KEY,
      OPENHARNESS_API_KEY: process.env.OPENHARNESS_API_KEY
    };
    delete process.env.OPENAI_API_KEY;
    delete process.env.ANTHROPIC_API_KEY;
    delete process.env.OPENHARNESS_API_KEY;
    try {
      const config = resolveConfig({ connection: 'custom', baseUrl: 'http://localhost:11434/v1', model: 'llama3.2' });
      expect(config.key).toBe('');
      expect(config.baseUrl).toBe('http://localhost:11434/v1');
      expect(requestHeaders('openai', config.key)).toEqual({});
    } finally {
      for (const [key, value] of Object.entries(saved)) {
        if (value === undefined) delete process.env[key];
        else process.env[key] = value;
      }
    }
  });

  it('omits empty auth headers and keeps real keys', () => {
    expect(requestHeaders('claude', '')).not.toHaveProperty('x-api-key');
    expect(requestHeaders('claude', 'sk-ant')).toMatchObject({ 'x-api-key': 'sk-ant', 'anthropic-version': '2023-06-01' });
    expect(requestHeaders('openai', 'sk-local')).toEqual({ authorization: 'Bearer sk-local' });
  });
});

describe('oh.mjs tools', () => {
  it('grep ignores a large explicit file and still finds a small one', () => {
    const root = tempRoot();
    fs.writeFileSync(path.join(root, 'gros.txt'), `${'a'.repeat(450_000)}\nneedle\n`);
    fs.writeFileSync(path.join(root, 'petit.txt'), 'needle\n');
    const large = executeTool(root, 'grep', JSON.stringify({ pattern: 'needle', path: 'gros.txt' }));
    expect(large).toBe('Aucun résultat.');
    const small = executeTool(root, 'grep', JSON.stringify({ pattern: 'needle', path: 'petit.txt' }));
    expect(small).toContain('petit.txt:1:');
  });

  it('run_command timeout stops the whole child tree', async () => {
    if (process.platform === 'win32') return;
    const root = tempRoot();
    const command = `node -e "setTimeout(() => require('fs').writeFileSync('survivant.txt', 'x'), 1800)"`;
    const output = await executeTool(root, 'run_command', JSON.stringify({ command, timeout_ms: 1000 }));
    expect(output).toContain('Délai de 1000 ms dépassé');
    await new Promise((resolve) => setTimeout(resolve, 1800));
    expect(fs.existsSync(path.join(root, 'survivant.txt'))).toBe(false);
  }, 15_000);
});
