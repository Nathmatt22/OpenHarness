/**
 * Material You colour sources for the desktop Material 3 theme.
 *
 * The default palette (no stored colour) stays the baseline Material 3 palette
 * in `style.css`. When the user picks a source colour, the tonal roles are
 * derived from it in OKLCH so light and dark stay consistent. Android uses the
 * same roles and the same OKLCH recipe in `Theme.kt`.
 */

export type MaterialSeed = { id: string; hex: string };

/** Source colours offered as swatches, on desktop and Android alike. */
export const MATERIAL_SEEDS: MaterialSeed[] = [
  { id: 'violet', hex: '#6750a4' },
  { id: 'blue', hex: '#0b57d0' },
  { id: 'teal', hex: '#006a6a' },
  { id: 'green', hex: '#146c2e' },
  { id: 'amber', hex: '#7a5b00' },
  { id: 'orange', hex: '#9a4600' },
  { id: 'red', hex: '#b3261e' },
  { id: 'pink', hex: '#b61f5e' }
];

/** CSS custom properties rewritten when a source colour is active. */
export const MATERIAL_VAR_KEYS = [
  '--bg', '--surface', '--surface-2', '--surface-3', '--line', '--line-strong',
  '--text', '--text-2', '--text-3', '--accent', '--accent-ink', '--accent-soft',
  '--nav-active', '--m3-primary-container', '--m3-on-primary-container',
  '--m3-secondary-container', '--m3-on-secondary-container',
  '--m3-tertiary-container', '--m3-on-tertiary-container',
  '--m3-surface-container-lowest', '--m3-surface-container-low'
];

/** Accepts `#rgb` / `#rrggbb`, returns lowercase `#rrggbb` or an empty string. */
export function normalizeMaterialColor(value: unknown): string {
  if (typeof value !== 'string') return '';
  const raw = value.trim().replace(/^#/, '');
  const full = raw.length === 3 ? raw.split('').map((c) => c + c).join('') : raw;
  return /^[0-9a-fA-F]{6}$/.test(full) ? `#${full.toLowerCase()}` : '';
}

const clamp = (v: number, min: number, max: number) => Math.min(max, Math.max(min, v));
const toLinear = (c: number) => (c <= 0.04045 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4));
const toSrgb = (c: number) => (c <= 0.0031308 ? 12.92 * c : 1.055 * Math.pow(c, 1 / 2.4) - 0.055);

function hexToOklch(hex: string): { l: number; c: number; h: number } {
  const n = parseInt(hex.slice(1), 16);
  const r = toLinear(((n >> 16) & 255) / 255);
  const g = toLinear(((n >> 8) & 255) / 255);
  const b = toLinear((n & 255) / 255);
  const l_ = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b);
  const m_ = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b);
  const s_ = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
  const L = 0.2104542553 * l_ + 0.793617785 * m_ - 0.0040720468 * s_;
  const A = 1.9779984951 * l_ - 2.428592205 * m_ + 0.4505937099 * s_;
  const B = 0.0259040371 * l_ + 0.7827717662 * m_ - 0.808675766 * s_;
  return { l: L, c: Math.hypot(A, B), h: (Math.atan2(B, A) * 180) / Math.PI };
}

function oklchToHex(l: number, c: number, hue: number): string {
  const rad = (hue * Math.PI) / 180;
  const a = c * Math.cos(rad);
  const b = c * Math.sin(rad);
  const l_ = l + 0.3963377774 * a + 0.2158037573 * b;
  const m_ = l - 0.1055613458 * a - 0.0638541728 * b;
  const s_ = l - 0.0894841775 * a - 1.291485548 * b;
  const ll = l_ ** 3;
  const mm = m_ ** 3;
  const ss = s_ ** 3;
  const r = clamp(toSrgb(clamp(4.0767416621 * ll - 3.3077115913 * mm + 0.2309699292 * ss, 0, 1)), 0, 1);
  const g = clamp(toSrgb(clamp(-1.2684380046 * ll + 2.6097574011 * mm - 0.3413193965 * ss, 0, 1)), 0, 1);
  const bl = clamp(toSrgb(clamp(-0.0041960863 * ll - 0.7034186147 * mm + 1.707614701 * ss, 0, 1)), 0, 1);
  const hex = (v: number) => Math.round(v * 255).toString(16).padStart(2, '0');
  return `#${hex(r)}${hex(g)}${hex(bl)}`;
}

/**
 * Builds the Material 3 tonal roles for a source colour. Returns null when the
 * colour is invalid, so callers keep the default palette in `style.css`.
 */
export function materialPalette(seed: string, light: boolean, amoled: boolean): Record<string, string> | null {
  const hex = normalizeMaterialColor(seed);
  if (!hex) return null;
  const s = hexToOklch(hex);
  const h = s.c > 0.004 ? s.h : 0;
  const pC = s.c < 0.015 ? 0.03 : clamp(s.c * 1.1, 0.07, 0.16);
  const nC = clamp(s.c * 0.12, 0.004, 0.022);
  const nvC = clamp(s.c * 0.22, 0.008, 0.04);
  const th = (h + 60) % 360;
  const tone = (l: number, c: number, hue = h) => oklchToHex(l, c, hue);

  if (light) {
    const accent = tone(0.48, pC);
    const primaryContainer = tone(0.9, 0.055);
    const secondaryContainer = tone(0.9, 0.045);
    const tertiaryContainer = tone(0.89, 0.055, th);
    const vars: Record<string, string> = {
      '--bg': tone(0.985, nC),
      '--surface': tone(0.955, nC),
      '--surface-2': tone(0.925, nC),
      '--surface-3': tone(0.895, nC),
      '--line': tone(0.84, nvC),
      '--line-strong': tone(0.58, nvC),
      '--text': tone(0.25, 0.02),
      '--text-2': tone(0.42, 0.025),
      '--text-3': tone(0.55, 0.025),
      '--accent': accent,
      '--accent-ink': tone(0.99, 0.01),
      '--accent-soft': `${accent}1f`,
      '--nav-active': secondaryContainer,
      '--m3-primary-container': primaryContainer,
      '--m3-on-primary-container': tone(0.3, 0.13),
      '--m3-secondary-container': secondaryContainer,
      '--m3-on-secondary-container': tone(0.3, 0.05),
      '--m3-tertiary-container': tertiaryContainer,
      '--m3-on-tertiary-container': tone(0.3, 0.12, th),
      '--m3-surface-container-lowest': tone(0.99, nC),
      '--m3-surface-container-low': tone(0.97, nC)
    };
    if (amoled) {
      vars['--bg'] = '#ffffff';
      vars['--surface'] = '#ffffff';
      vars['--surface-2'] = '#f3edf7';
      vars['--surface-3'] = '#ece6f0';
      vars['--line'] = '#d8d2dc';
      vars['--line-strong'] = '#b0aab6';
    }
    return vars;
  }

  const accent = tone(0.82, pC);
  const secondaryContainer = tone(0.38, 0.045);
  const primaryContainer = tone(0.42, 0.11);
  const tertiaryContainer = tone(0.42, 0.08, th);
  const vars: Record<string, string> = {
    '--bg': tone(0.17, nC),
    '--surface': tone(0.22, nC),
    '--surface-2': tone(0.27, nC),
    '--surface-3': tone(0.32, nC),
    '--line': tone(0.42, nvC),
    '--line-strong': tone(0.68, nvC),
    '--text': tone(0.92, 0.015),
    '--text-2': tone(0.8, 0.02),
    '--text-3': tone(0.68, 0.025),
    '--accent': accent,
    '--accent-ink': tone(0.3, 0.11),
    '--accent-soft': `${accent}1f`,
    '--nav-active': secondaryContainer,
    '--m3-primary-container': primaryContainer,
    '--m3-on-primary-container': tone(0.9, 0.055),
    '--m3-secondary-container': secondaryContainer,
    '--m3-on-secondary-container': tone(0.9, 0.04),
    '--m3-tertiary-container': tertiaryContainer,
    '--m3-on-tertiary-container': tone(0.9, 0.05, th),
    '--m3-surface-container-lowest': tone(0.14, nC),
    '--m3-surface-container-low': tone(0.195, nC)
  };
  if (amoled) {
    vars['--bg'] = '#000000';
    vars['--surface'] = '#0e0d12';
    vars['--surface-2'] = '#15141a';
    vars['--surface-3'] = '#1c1a21';
    vars['--line'] = '#2a2730';
    vars['--line-strong'] = '#49454f';
  }
  return vars;
}
