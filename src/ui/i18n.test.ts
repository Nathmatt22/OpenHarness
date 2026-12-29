import { describe, expect, it } from 'vitest';
import { makeT } from './i18n';

describe('translation interpolation', () => {
  it('keeps replacement patterns such as $& literal in variables', () => {
    const t = makeT('fr');
    expect(t('side.deleteBody', { title: 'Tarif $& TTC' })).toContain('Tarif $& TTC');
    expect(t('side.deleteBody', { title: "L'offre $' spéciale" })).toContain("L'offre $' spéciale");
  });

  it('replaces every occurrence of a variable', () => {
    const t = makeT('fr');
    expect(t('side.deleteBody', { title: 'Test' })).toBe('Supprimer « Test » ? Les messages seront effacés.');
  });
});
