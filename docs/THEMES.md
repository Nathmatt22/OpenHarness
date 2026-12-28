# Thèmes

OpenHarness propose plusieurs thèmes, choisissables dans **Paramètres → Thème de
l'interface** (mémorisé d'une session à l'autre) :

| Thème | Description |
|---|---|
| **Material You sombre** | Thème par défaut : rôles Material 3 (accent `#D0BCFF`, surfaces tonales, boutons pilules, champs remplis, dialogues 28 px). |
| **Material You clair** | Variante claire Material 3 (accent `#6750A4`, fond `#FEF7FF`). |
| OpenHarness sombre | Thème d'origine (violet `#8b7bf7` sur charbon). |
| OpenHarness clair | Variante claire du thème d'origine. |
| **Claude sombre** | Reproduction de l'interface claude.ai en mode sombre. |
| **Claude clair** | Reproduction de l'interface claude.ai en mode clair. |
| GPT sombre | Neutres de ChatGPT, accent vert. |
| GPT clair | Variante claire de ChatGPT. |
| **CLI (terminal)** | Toute l'interface façon terminal de commande monochrome : police monospace, texte clair sur fond sombre neutre, bordures en tirets, invites `$` / `>` et curseur bloc. Angles totalement carrés (rayon 0). Toujours sombre. |

## Material 3 / Material You

La palette Material 3 vit dans `src/ui/style.css` (blocs `:root.material-root`)
et les composants `.app.material` (boutons, champs, cartes, dialogues, menus,
commutateurs, Études). Sur Android, `ui/theme/Theme.kt` mappe le schéma
Material 3 (couleurs dynamiques du fond d'écran sur Android 12+, palette de
secours sinon) sur les mêmes rôles ; l'option **Material You** est le thème par
défaut pour les nouvelles installations, et les réglages `ui.theme` existants
restent reconnus (`harness`, `claude`, `gpt`, `material`). Le commutateur AMOLED
s'applique aussi à Material You.

Quand Material You est actif, la couleur d'accent se choisit dans **Paramètres →
Couleur Material You** : couleurs sources proposées (violet, bleu, turquoise,
vert, ambre, orange, rouge, rose), couleur libre sur desktop, ou **Fond
d'écran** sur Android (couleurs dynamiques Android 12+). Le choix est mémorisé
dans `ui.materialColor` (`#rrggbb`, vide = palette par défaut / fond d'écran).
Desktop : palette calculée en OKLCH dans `src/ui/material-color.ts` et appliquée
en variables CSS ; Android : même recette dans `ui/theme/Theme.kt`.
Un Material You sans couleur enregistrée garde exactement la palette
précédente.

## Le thème CLI

Le thème **CLI (terminal)** habille toute l'application comme un terminal de
commande monochrome : police monospace partout (`--font-sans` /
`--font-display`), texte clair sur fonds sombres neutres (aucune couleur
d'accent, aucun vert), angles totalement carrés (rayon 0 partout), bordures en tirets, invites `$` / `>`
sur les titres, les cartes et les messages, boutons `[ … ]` et curseur bloc
clignotant après le titre de page. Il reste sombre quand on bascule
clair/sombre et suit le commutateur AMOLED.

Desktop : bloc `:root.cli-root` / `.app.cli` dans `src/ui/style.css`, thème
`cli` dans `src/ui/hooks.ts` (`useTheme`, clé `ui.theme`). Android :
`ThemeStyle.CLI` et `CliTokens` dans `ui/theme/Theme.kt` (palette monochrome,
typographie monospace et formes carrées), préfixes `> ` / `$ ` dans
`ui/Components.kt`, réglage `cli` dans `ui.theme`.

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
