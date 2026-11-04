# Skills dans OpenHarness

OpenHarness est **compatible avec le format Agent Skills standard** (SKILL.md)
utilisé par Claude Code, Claude Desktop, Codex CLI (GPT) et d'autres. Les
skills existantes fonctionnent telles quelles — aucune conversion.

## Où déposer les skills

| Source | Dossier | Produit |
|---|---|---|
| Claude | `~/.claude/skills` | Claude Code / Claude Desktop |
| Codex (GPT) | `~/.codex/skills` | OpenAI Codex CLI |
| OpenHarness | `~/.openharness/skills` | OpenHarness |
| Projet | `<projet>/.claude/skills` et `<projet>/.openharness/skills` | ce dépôt |

Chaque skill est un dossier contenant un `SKILL.md` :

```markdown
---
name: pdf-processor
description: Extrait le texte des PDF. Utiliser quand l'utilisateur fournit un PDF.
---

1. Ouvre le fichier avec l'outil MCP approprié.
2. …
```

Les fichiers rangés à côté du `SKILL.md` (scripts, modèles…) sont listés avec
la skill : l'agent sait qu'ils existent et peut les lire via ses outils.

## Ce que les agents peuvent faire

La liste des skills disponibles est injectée dans le premier message de chaque
conversation (nom, description, source). L'agent en charge une avec :

```
MSKILL: pdf-processor
```

Le contenu intégral de la skill arrive alors dans la conversation
(`SKILL_CONTENT …`) et l'agent l'applique. Un nom sans préfixe est résolu dans
l'ordre : OpenHarness → Claude → Codex → projet. L'identifiant complet
(`claude/pdf-processor`) lève toute ambiguïté.

Les skills sont visibles (et prévisualisables) dans **Paramètres → Skills**.

## Limites volontaires

- Lecture seule : OpenHarness ne crée ni ne modifie jamais vos skills.
- Corps plafonné à 48 Ko par skill, 32 skills annoncées par conversation.
- Les skills ne s'exécutent jamais seules : elles donnent des *instructions* au
  modèle, qui reste soumis aux mêmes politiques (dossiers assignés,
  environnement virtuel, outils MCP).
