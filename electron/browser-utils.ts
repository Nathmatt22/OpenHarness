/**
 * Pure helpers for the agent browser (no Electron import so they stay unit
 * testable): URL normalization, human-challenge detection and snapshot text.
 */

export class BrowserPolicyError extends Error {}

const MAX_TEXT = 14_000;
const MAX_ELEMENTS = 120;

/** Normalize a user/model URL to http(s), refusing anything else. */
export function normalizeBrowserUrl(raw: string): string {
  let value = String(raw ?? '').trim();
  if (!value) throw new BrowserPolicyError('URL vide.');
  if (!/^[a-z][a-z0-9+.-]*:/i.test(value)) value = `https://${value}`;
  let url: URL;
  try { url = new URL(value); } catch { throw new BrowserPolicyError(`URL invalide : ${raw}`); }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    throw new BrowserPolicyError('Seules les URL http(s) sont autorisées dans le navigateur.');
  }
  if (url.username || url.password) {
    throw new BrowserPolicyError('Les identifiants dans l’URL sont refusés.');
  }
  return url.toString();
}

/** Host allowlist check (empty list = every host allowed). */
export function hostAllowed(url: string, domains: string[]): boolean {
  const list = domains.map((entry) => entry.trim().toLowerCase()).filter(Boolean);
  if (!list.length) return true;
  let host = '';
  try { host = new URL(url).hostname.toLowerCase(); } catch { return false; }
  return list.some((entry) => host === entry || host.endsWith(`.${entry}`));
}

/** True when a click/typing target looks like a challenge the user must solve. */
export function detectChallenge(text: string, html = ''): string {
  // Scripts and styles mention captcha libraries on ordinary pages: ignore them.
  const visibleHtml = html
    .replace(/<script[\s\S]*?<\/script>/gi, ' ')
    .replace(/<style[\s\S]*?<\/style>/gi, ' ');
  const haystack = `${text}\n${visibleHtml}`.toLowerCase();
  const rules: [RegExp, string][] = [
    [/recaptcha|hcaptcha|turnstile|captcha/, 'captcha'],
    [/cloudflare|checking your browser|just a moment\.\.\./, 'vérification Cloudflare'],
    [/verify (that )?you are (a )?human|are you a robot|not a robot/, 'vérification anti-robot'],
    [/unusual traffic|automated (queries|requests)|access denied/, 'blocage anti-bot'],
    [/two-factor authentication|enter (your )?2fa code|2fa code|verification code (sent|required)/, 'vérification en deux étapes']
  ];
  for (const [pattern, label] of rules) {
    if (pattern.test(haystack)) return label;
  }
  return '';
}

export interface SnapshotData {
  url: string;
  title: string;
  text: string;
  interactive: string[];
  challenge?: string;
}

/** Render one page snapshot for the model (bounded, with stable element refs). */
export function formatSnapshot(data: SnapshotData): string {
  const text = String(data.text ?? '').slice(0, MAX_TEXT);
  const elements = (data.interactive ?? []).slice(0, MAX_ELEMENTS);
  const lines = [
    `Page : ${data.title || '(sans titre)'}`,
    `URL : ${data.url}`,
    data.challenge ? `⚠ INTERVENTION HUMAINE PROBABLE : ${data.challenge}. Utilise browser_request_user et demande à l’utilisateur de résoudre la vérification dans la fenêtre du navigateur.` : '',
    '',
    'Éléments interactifs (utilise la référence entre crochets avec browser_click / browser_type) :',
    elements.length ? elements.join('\n') : '(aucun élément interactif détecté)',
    '',
    'Texte de la page :',
    text || '(page vide)',
    text.length >= MAX_TEXT ? '… (texte tronqué, utilise browser_scroll pour lire la suite)' : ''
  ];
  return lines.filter((line) => line !== '').join('\n');
}

/** Human-readable status for the settings card and the handoff banner. */
export interface BrowserStatus {
  open: boolean;
  visible: boolean;
  url: string;
  title: string;
}
