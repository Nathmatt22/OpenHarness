/**
 * The harness used to append its capability blurb (MCP catalog, skills, web
 * access policy) to the first user message of a conversation, so the user saw
 * it as their own words. It now rides with the system prompt instead; this
 * helper cleans the messages already stored in existing conversations.
 */

const MARKERS = [
  'Accès web contraint disponible',
  'Outils MCP disponibles',
  'Skills disponibles (procédures'
];

/** Trailing instruction that only made sense next to the injected blurb. */
const TRAILING_HINT = /Pour obtenir le contenu d['’]un fichier/;
const escapeRegExp = (value: string) => value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
const MARKER_LINE = new RegExp(`^[ \\t]*(?:[-*•][ \\t]+)?(?:${MARKERS.map(escapeRegExp).join('|')})`, 'm');

/**
 * Cut the injected capability block (and its trailing action hint) off a user
 * message. Only a marker at the start of a line counts, so a normal sentence
 * that mentions one of these phrases is left intact.
 */
export function stripHarnessIntro(content: string): string {
  const text = String(content ?? '');
  const found = MARKER_LINE.exec(text);
  if (!found) return text;
  let cut = found.index;
  while (cut > 0 && /[\s-]/.test(text[cut - 1])) cut -= 1;
  const hint = TRAILING_HINT.exec(text);
  if (hint && hint.index > found.index) {
    let start = hint.index;
    while (start > 0 && /\s/.test(text[start - 1])) start -= 1;
    cut = Math.min(cut, start);
  }
  return text.slice(0, cut).trim();
}
