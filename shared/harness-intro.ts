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

/**
 * Cut the injected capability block (and its trailing action hint) off a user
 * message. The block starts with a bullet that may be glued to the user's last
 * word, hence the walk back over separators before the marker.
 */
export function stripHarnessIntro(content: string): string {
  const text = String(content ?? '');
  let cut = text.length;
  for (const marker of MARKERS) {
    const at = text.indexOf(marker);
    if (at === -1) continue;
    let start = at;
    while (start > 0 && /[\s-]/.test(text[start - 1])) start -= 1;
    cut = Math.min(cut, start);
  }
  const hint = TRAILING_HINT.exec(text);
  if (hint) {
    let start = hint.index;
    while (start > 0 && /\s/.test(text[start - 1])) start -= 1;
    cut = Math.min(cut, start);
  }
  return (cut === text.length ? text : text.slice(0, cut)).trim();
}
