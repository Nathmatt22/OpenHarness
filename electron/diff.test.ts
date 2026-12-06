import { describe, it, expect } from 'vitest';
import { diffLines, unifiedDiff, diffStat } from './diff';

describe('unified diff', () => {
  it('reports added and removed lines', () => {
    const text = unifiedDiff('a\nb\nc', 'a\nB\nc', 'src/a.ts');
    expect(text).toContain('--- src/a.ts');
    expect(text).toContain('-b');
    expect(text).toContain('+B');
    expect(diffStat('a\nb\nc', 'a\nB\nc')).toEqual({ added: 1, removed: 1 });
  });

  it('marks unchanged files and handles empty files', () => {
    expect(unifiedDiff('same', 'same')).toMatch(/aucune différence/i);
    expect(diffLines('', 'x')).toEqual([{ kind: '+', text: 'x' }]);
    expect(diffLines('x', '')).toEqual([{ kind: '-', text: 'x' }]);
  });
});
