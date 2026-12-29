import { describe, expect, it } from 'vitest';
import { formatDuration } from './format';

describe('duration formatting', () => {
  it('rounds the total number of seconds instead of showing 60 seconds', () => {
    expect(formatDuration(119_600)).toBe('2 min 0 s');
    expect(formatDuration(119_400)).toBe('1 min 59 s');
    expect(formatDuration(185_000)).toBe('3 min 5 s');
  });

  it('keeps short durations readable', () => {
    expect(formatDuration(840)).toBe('840 ms');
    expect(formatDuration(3_200)).toContain('3,2 s');
  });
});
