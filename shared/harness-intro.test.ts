import { describe, expect, it } from 'vitest';
import { stripHarnessIntro } from './harness-intro';

describe('stripHarnessIntro', () => {
  it('removes the glued web-access block from a legacy solo message', () => {
    const stored = 'Explique-moi ce site- \n- Accès web contraint disponible : pour lire une page web, écris une ligne complète "WEB_READ: https://…".\n- Le contenu textuel de la page te revient dans un message étiqueté WEB_CONTENT.';
    expect(stripHarnessIntro(stored)).toBe('Explique-moi ce site');
  });

  it('removes MCP, skills and the trailing action hint', () => {
    const stored = 'Bonjour\n\nOutils MCP disponibles (serveurs Model Context Protocol connectés) :\n- fs::read\nSkills disponibles (procédures réutilisables) :\n- audit\n\nPour obtenir le contenu d\'un fichier ou exécuter une action, utilise les lignes actions décrites ci-dessus dans ta réponse.';
    expect(stripHarnessIntro(stored)).toBe('Bonjour');
  });

  it('leaves a normal message untouched', () => {
    expect(stripHarnessIntro('Salut, ça va ?')).toBe('Salut, ça va ?');
  });

  it('keeps a user sentence that mentions a marker in the middle of a line', () => {
    const message = 'Explique la phrase « Outils MCP disponibles » et la suite';
    expect(stripHarnessIntro(message)).toBe(message);
  });

  it('keeps a normal question about the legacy action hint', () => {
    const message = 'Pour obtenir le contenu d’un fichier, que dois-je écrire ?';
    expect(stripHarnessIntro(message)).toBe(message);
  });
});
