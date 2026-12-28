import { describe, expect, it } from 'vitest';
import { createLatestGuard } from './latest';

describe('latest async result guard', () => {
  it('ignores a result that started before a newer action', () => {
    const guard = createLatestGuard();
    const first = guard.begin();
    expect(guard.isCurrent(first)).toBe(true);
    const second = guard.begin();
    expect(guard.isCurrent(first)).toBe(false);
    expect(guard.isCurrent(second)).toBe(true);
  });
});
