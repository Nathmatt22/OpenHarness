import { describe, it, expect } from 'vitest';
import { normalizeDelegations, formatDelegationResults } from './delegation';

describe('parallel delegation', () => {
  it('accepts one task or a bounded list', () => {
    expect(normalizeDelegations({ task: 'explore' }).tasks).toEqual(['explore']);
    expect(normalizeDelegations({ tasks: ['a', ' ', 'b'] }).tasks).toEqual(['a', 'b']);
    expect(normalizeDelegations({ tasks: ['1', '2', '3', '4', '5'] }).tasks).toHaveLength(4);
    expect(normalizeDelegations({}).tasks).toEqual([]);
  });

  it('formats several results with their task label', () => {
    const text = formatDelegationResults(['tâche A', 'tâche B'], ['résultat A', 'résultat B']);
    expect(text).toContain('Sous-tâche 1');
    expect(text).toContain('résultat B');
    expect(formatDelegationResults(['seule'], ['ok'])).toBe('ok');
  });
});
