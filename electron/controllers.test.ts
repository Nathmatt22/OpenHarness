import { describe, expect, it } from 'vitest';
import { abortController, releaseController, setController } from './controllers';

describe('active stream controllers', () => {
  it('keeps the newest controller when an older run finishes', () => {
    const map = new Map<string, AbortController>();
    const first = new AbortController();
    const second = new AbortController();
    setController(map, 'conv-1', first);
    setController(map, 'conv-1', second);
    releaseController(map, 'conv-1', first);
    expect(map.get('conv-1')).toBe(second);
    expect(second.signal.aborted).toBe(false);
    expect(abortController(map, 'conv-1')).toBe(true);
    expect(second.signal.aborted).toBe(true);
  });

  it('releases the controller only when it is still the active one', () => {
    const map = new Map<string, AbortController>();
    const first = new AbortController();
    setController(map, 'conv-2', first);
    releaseController(map, 'conv-2', first);
    expect(map.has('conv-2')).toBe(false);
  });
});
