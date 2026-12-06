import fs from 'node:fs';
import path from 'node:path';
import { describe, expect, it } from 'vitest';
import { EVENT_CHANNELS, INVOKE_CHANNELS } from './ipc-channels';

/** Channels the renderer actually calls, read from the UI sources. */
function usedChannels(pattern: RegExp): string[] {
  const directory = path.join(process.cwd(), 'src', 'ui');
  const channels = new Set<string>();
  for (const file of fs.readdirSync(directory)) {
    if (!/\.(ts|tsx)$/.test(file)) continue;
    const source = fs.readFileSync(path.join(directory, file), 'utf8');
    for (const match of source.matchAll(pattern)) channels.add(match[1]);
  }
  return [...channels];
}

describe('IPC allowlists', () => {
  it('has no duplicate channel', () => {
    expect(new Set(INVOKE_CHANNELS).size).toBe(INVOKE_CHANNELS.length);
    expect(new Set(EVENT_CHANNELS).size).toBe(EVENT_CHANNELS.length);
  });

  it('allows every method the renderer invokes', () => {
    // This is the regression: `files:pick` was missing and the attach button
    // failed with "IPC method not allowed".
    const used = usedChannels(/api\(\)\('([a-z]+:[a-zA-Z]+)'/g);
    expect(used).toContain('files:pick');
    for (const channel of used) expect(INVOKE_CHANNELS).toContain(channel as never);
  });

  it('allows every event the renderer subscribes to', () => {
    const used = usedChannels(/api\(\)\.on\('([a-z]+:[a-zA-Z]+)'/g);
    for (const channel of used) expect(EVENT_CHANNELS).toContain(channel as never);
  });

  it('keeps the preload self-contained for the sandbox', () => {
    // A sandboxed preload's require() only resolves electron and a few builtins.
    // A relative import makes the whole preload fail, so window.openharness
    // disappears ("aucun pont IPC ici").
    const source = fs.readFileSync(path.join(process.cwd(), 'electron', 'preload.ts'), 'utf8');
    const imports = [...source.matchAll(/^import .* from '([^']+)'/gm)].map((match) => match[1]);
    expect(imports).toEqual(['electron']);
  });

  it('keeps the sandboxed preload lists identical to the shared ones', () => {
    // The preload cannot import this module (sandboxed require only resolves
    // electron and a few builtins), so its literal copies must match exactly.
    const source = fs.readFileSync(path.join(process.cwd(), 'electron', 'preload.ts'), 'utf8');
    const block = (name: string) =>
      new RegExp(`const ${name} = new Set<string>\\(\\[([\\s\\S]*?)\\]\\)`).exec(source)?.[1] ?? '';
    const names = (text: string) => [...text.matchAll(/'([a-z]+:[a-zA-Z]+)'/g)].map((match) => match[1]);
    expect(names(block('invokeChannels')).sort()).toEqual([...INVOKE_CHANNELS].sort());
    expect(names(block('eventChannels')).sort()).toEqual([...EVENT_CHANNELS].sort());
  });
});
