# Thèmes

OpenHarness propose quatre thèmes, choisissables dans **Paramètres → Thème de
l'interface** (mémorisé d'une session à l'autre) :

| Thème | Description |
|---|---|
| OpenHarness sombre | Thème d'origine (violet `#8b7bf7` sur charbon). |
| OpenHarness clair | Variante claire du thème d'origine. |
| **Claude sombre** | Reproduction de l'interface claude.ai en mode sombre. |
| **Claude clair** | Reproduction de l'interface claude.ai en mode clair. |

## Le thème Claude

La reproduction suit les couleurs de claude.ai :

- **Accent terracotta** `#d97757` (boutons, focus, avatar, timeline) ;
- **Mode sombre** : fond `#262624`, surfaces `#1f1e1d`/`#30302e`, texte crème
  `#f5f4ef` ;
- **Mode clair** : fond avoine `#f5f4ee`, cartes `#faf9f5`, texte `#3d3929` ;
- **Typographie** : titres en serif (`ui-serif`, Georgia) comme les en-têtes de
  claude.ai, corps en `ui-sans-serif` ;
- **Rayons** plus doux (14–18 px) et focus terracotta au lieu du violet.

Les palettes vivent dans `src/ui/style.css` (blocs `.app.claude` et
`.app.claude.light`) ; le sélecteur et la persistance dans
`src/ui/hooks.ts` (`useTheme`, clé de réglage `ui.theme`).
