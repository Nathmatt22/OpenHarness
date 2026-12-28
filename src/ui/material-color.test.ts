import { describe, expect, it } from 'vitest';
import { MATERIAL_SEEDS, MATERIAL_VAR_KEYS, materialPalette, normalizeMaterialColor } from './material-color';

describe('material-color', () => {
  it('normalizes hex colours and rejects anything else', () => {
    expect(normalizeMaterialColor('#6750A4')).toBe('#6750a4');
    expect(normalizeMaterialColor('abc')).toBe('#aabbcc');
    expect(normalizeMaterialColor('red')).toBe('');
    expect(normalizeMaterialColor(undefined)).toBe('');
  });

  it('builds every Material 3 role for a seed in light and dark', () => {
    for (const seed of MATERIAL_SEEDS) {
      for (const light of [true, false]) {
        const vars = materialPalette(seed.hex, light, false);
        expect(vars).not.toBeNull();
        for (const key of MATERIAL_VAR_KEYS) {
          expect(vars![key]).toMatch(/^#[0-9a-f]{6}(1f)?$/);
        }
        expect(vars!['--accent']).not.toBe(vars!['--bg']);
      }
    }
  });

  it('keeps AMOLED surfaces pure black / white over a seed palette', () => {
    expect(materialPalette('#0b57d0', false, true)!['--bg']).toBe('#000000');
    expect(materialPalette('#0b57d0', true, true)!['--bg']).toBe('#ffffff');
    expect(materialPalette('#0b57d0', false, false)!['--bg']).not.toBe('#000000');
  });

  it('returns null for an invalid seed so the default palette stays active', () => {
    expect(materialPalette('nope', true, false)).toBeNull();
  });
});
