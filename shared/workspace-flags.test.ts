import { describe, expect, it } from 'vitest';
import { encodeFolderFlags, parseFolderFlags, reencodeEditedFolders } from './workspace-flags';

describe('folder flags', () => {
  it('keeps writable rights of retained folders when editing a team', () => {
    const original = ['/projets/docs [WRITABLE]', '/projets/lecture'];
    expect(reencodeEditedFolders(original, ['/projets/docs', '/projets/nouveau']))
      .toEqual(['/projets/docs [WRITABLE]', '/projets/nouveau']);
  });

  it('drops removed folders and keeps new folders read-only', () => {
    const original = ['/projets/docs [WRITABLE]', '/projets/lecture [WRITABLE]'];
    const stored = reencodeEditedFolders(original, ['/projets/lecture', '/projets/neuf']);
    const parsed = parseFolderFlags(stored);
    expect(parsed.folders).toEqual(['/projets/lecture', '/projets/neuf']);
    expect([...parsed.writable]).toEqual(['/projets/lecture']);
  });

  it('round-trips encoded entries', () => {
    const entries = encodeFolderFlags(['/a', '/b'], new Set(['/b']));
    expect(parseFolderFlags(entries).writable.has('/b')).toBe(true);
  });
});
