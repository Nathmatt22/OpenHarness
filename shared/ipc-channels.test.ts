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
    const used = usedChannels(/api\(\)\('([a-z]+:[a-z]+)'/g);
    expect(used).toContain('files:pick');
    for (const channel of used) expect(INVOKE_CHANNELS).toContain(channel as never);
  });

  it('allows every event the renderer subscribes to', () => {
    const used = usedChannels(/api\(\)\.on\('([a-z]+:[a-z]+)'/g);
    for (const channel of used) expect(EVENT_CHANNELS).toContain(channel as never);
  });
});
