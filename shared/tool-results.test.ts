import { describe, expect, it } from 'vitest';
import { isToolResultsMessage, parseToolResults, stripActionLines, TOOL_RESULTS_PREFIX } from './tool-results';

const stored = `${TOOL_RESULTS_PREFIX} (dossiers assignés) :
WEB_CONTENT https://www.prix-carburants.gouv.fr/
Prix des carburants en France
Gazole 1,72 €

MCP_RESULT [t1] server::search
{"hits":[]}

WEB_CONTENT impossible : HTTP 404

Continue à partir de ces résultats. Ces lignes outil ne sont pas des réponses de l’utilisateur.`;

describe('tool results', () => {
  it('only recognizes the internal result message', () => {
    expect(isToolResultsMessage(stored)).toBe(true);
    expect(isToolResultsMessage('Bonjour')).toBe(false);
  });

  it('splits a result message into compact entries', () => {
    const entries = parseToolResults(stored);
    expect(entries).toHaveLength(3);
    expect(entries[0]).toMatchObject({ kind: 'web', detail: 'https://www.prix-carburants.gouv.fr/', ok: true });
    expect(entries[0].body).toContain('Gazole 1,72 €');
    expect(entries[1]).toMatchObject({ kind: 'mcp', tag: 't1', detail: 'server::search', ok: true });
    expect(entries[2]).toMatchObject({ kind: 'web', ok: false });
  });

  it('does not mark a successful result as failed when its URL or path contains error', () => {
    const entries = parseToolResults(`${TOOL_RESULTS_PREFIX} (dossiers assignés) :
WEB_CONTENT https://exemple.org/error-handling
Guide des erreurs HTTP

FILE_CONTENT /projet/error.log
journal`);
    expect(entries.map((entry) => entry.ok)).toEqual([true, true]);
  });

  it('keeps the internal continuation line out of every body', () => {
    for (const entry of parseToolResults(stored)) expect(entry.body).not.toContain('Continue à partir');
  });

  it('strips action markers from a draft answer', () => {
    expect(stripActionLines('Je vérifie.\nWEB_READ: https://exemple.org\nJe reviens.'))
      .toBe('Je vérifie.\n\nJe reviens.');
  });

  it('never strips marker-like lines inside a fenced code block', () => {
    const code = 'Voici le code :\n```html\n<pre>\nRUN: npm test\nDELETE: ancien\n</pre>\n```\nTerminé.';
    expect(stripActionLines(code)).toBe(code);
  });
});
