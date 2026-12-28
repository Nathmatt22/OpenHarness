# Design vectoriel (```ohdesign)

OpenHarness sait générer des designs **vectoriels et structurés** : logos,
illustrations, affiches, motifs. Le résultat n'est pas une image aplatie mais un
fichier de projet lisible, composé d'éléments séparés que l'on peut déplacer,
recolorer, réécrire ou supprimer.

## Demander un design à l'IA

Dans le chat (individuel ou tchat d'équipe), demandez par exemple :

> fais un logo pour une marque de chaussettes

Le prompt système (`RESPONSE_STYLE` dans `electron/main.ts`, `Prompts.kt` sur
Android) demande au modèle de répondre avec un seul bloc ```` ```ohdesign ```` :
du JSON au format OpenHarness Design. Le bloc devient une carte d'artefact dans
la conversation, avec un aperçu immédiat (fond en damier pour montrer la
transparence).

Toute demande de design — logo, illustration, affiche, motif, mais aussi
croquis, wireframe, maquette ou mockup d'interface, d'écran, d'application, de
site web ou de boutique — passe par ce pipeline ```` ```ohdesign ````, jamais par
une page ou un site web ```` ```html ````. Même si la demande contient les mots
« interface », « site », « page » ou « application », un croquis ou une maquette
reste un design. Le bloc ```` ```html ```` est réservé aux pages et outils
réellement interactifs (calculatrice, chronomètre, jeu simple…).

En plus du prompt, le code route la demande : `isDesignRequest` (bureau :
`shared/design.ts`, Android : `util/Design.kt`) détecte le vocabulaire de design
et ajoute `DESIGN_TURN_RULE` au prompt système du tour. Si le modèle répond
quand même par un bloc HTML ou SVG, `needsDesignCorrection` le détecte et le tour
est relancé une fois avec `DESIGN_CORRECTION_PROMPT` pour obtenir un bloc
```ohdesign (la réponse intermédiaire est masquée).

Le prompt des équipes et les agents utilisent le même contrat de réponse ; la
possibilité de régénérer un design (« Régénérer ») envoie
`design.revisePrompt` avec la demande de modification.

## Format de projet (`.ohdesign.json`)

```json
{
  "format": "openharness-design",
  "version": 1,
  "title": "Logo Chaussettes",
  "canvas": { "width": 512, "height": 512, "background": null },
  "elements": [
    { "id": "fond", "name": "Fond", "type": "rect", "x": 0, "y": 0, "width": 512, "height": 512, "fill": "#f4efe6" },
    { "id": "chaussette", "type": "path", "x": 40, "y": 60, "d": "M0 0 L120 0 L120 200 L0 200 Z", "fill": "#d97757" },
    { "id": "boule", "type": "ellipse", "x": 300, "y": 120, "rx": 42, "ry": 42, "fill": "#1f2937" },
    { "id": "titre", "type": "text", "x": 256, "y": 430, "text": "CHAUSSETTES", "fontSize": 36, "fontWeight": 700, "textAnchor": "middle", "fill": "#1f2937" }
  ]
}
```

- `canvas.background` vaut `null` (transparent) par défaut.
- Chaque élément est indépendant, avec un `id` unique et un `type` :
  - `rect` : `x`, `y` = coin haut gauche, `width`, `height` ;
  - `ellipse` : `x`, `y` = centre, `rx`, `ry` ;
  - `path` : `d` en coordonnées locales, `x`, `y` = translation appliquée ;
  - `text` : `x`, `y`, `text`, `fontSize`, `fontWeight`, `fontFamily`,
    `textAnchor` (`start`, `middle`, `end`).
- Champs communs : `fill`, `stroke`, `strokeWidth`, `opacity`, `name`.

Le lecteur (`parseDesign` / `tryParseDesign` dans `shared/design.ts`) répare les
petits écarts (id manquant ou en double, dimensions absentes, couleur
invalide) et refuse un document illisible. Les couleurs, les tracés et les
textes sont validés puis échappés avant tout rendu SVG.

## Éditeur dans l'application (premier niveau)

Le panneau d'artefact (`src/ui/ArtifactPanel.tsx`) ouvre pour un design :

- l'onglet **Éditeur** (`src/ui/DesignEditor.tsx`) : liste des éléments,
  sélection (clic sur le dessin ou dans la liste), déplacement à la souris ou
  par les champs X/Y, changement de couleur (pastille + code hexadécimal),
  modification du texte et de sa taille, suppression ;
- l'onglet **Source** : le JSON brut, modifiable à la main ;

et trois exports :

| Bouton | Fichier | Usage |
|---|---|---|
| Projet | `nom.ohdesign.json` | projet réutilisable, réouvrable dans l'application |
| SVG | `nom.svg` | retouche vectorielle (Illustrator, Figma, Inkscape, Canva…) |
| PNG | `nom.png` | image à fond transparent, prête pour Photoshop, Canva, etc. |

Le PNG est calculé dans le rendu par `designToPngBlob` : le SVG est dessiné
dans un canevas sans remplissage de fond, puis exporté en `image/png`.

Les modifications sont enregistrées dans le message avec le bouton
**Enregistrer** (même mécanisme `artifact:save` que les artefacts HTML/SVG :
le bloc ```` ```ohdesign ```` est réécrit dans la réponse).

Le style reprend les variables du thème existant (Material You compris) dans
`src/ui/style.css` (section « Vector design editor »).

## Application Android (`mobile/`)

La même fonctionnalité existe dans l'app Android native (Kotlin + Compose) :

- `util/Design.kt` — même modèle que `shared/design.ts` (lecture, validation,
  réécriture des id manquants, opérations d'édition pures, export SVG, noms de
  fichiers). Le fichier `.ohdesign.json` est identique à celui du bureau.
- `util/Artifacts.kt` — détection du bloc ```` ```ohdesign ````, titre, aperçu
  (page HTML sans script avec le SVG sur fond en damier).
- `ui/DesignEditor.kt` — éditeur Compose : liste des éléments, sélection au
  toucher, déplacement au glisser ou par les champs X/Y, couleur (pastilles +
  code hexadécimal), texte et taille, suppression. L'aperçu est dessiné sur un
  `Canvas` Compose ; le PNG transparent est calculé avec `android.graphics`
  (`designToBitmap`).
- `ui/ArtifactView.kt` — onglets « Éditeur » et « Source » du dialogue
  d'artefact pour un design.
- `data/Prompts.kt` — mêmes consignes de génération que le bureau.
- `util/I18n.kt` — textes français et anglais (`design.*`).
- Export : les boutons Projet / SVG / PNG écrivent le fichier dans le cache
  (`designs/`) puis ouvrent le partage Android (`Intent.ACTION_SEND` via
  `FileProvider`, autorité `${applicationId}.files`, `res/xml/design_paths.xml`)
  pour enregistrer dans Fichiers, Drive, envoyer à Canva, etc.
- `app/src/test/.../util/DesignTest.kt` — tests JVM du format, des exports et
  de la détection des blocs.

## Fichiers

- `shared/design.ts` — modèle, validation, opérations d'édition pures, export
  SVG, nom de fichiers.
- `shared/design.test.ts` — tests du format et des exports.
- `shared/artifacts.ts` — détection du bloc ```` ```ohdesign ````, titre, aperçu.
- `src/ui/DesignEditor.tsx` — éditeur et export PNG (bureau).
- `src/ui/ArtifactPanel.tsx` — intégration dans le panneau d'artefact.
- `src/ui/i18n.ts` — textes français et anglais (`design.*`).
- `electron/main.ts` — consigne de génération dans le prompt système.
- `mobile/app/src/main/java/io/openharness/mobile/util/Design.kt` — modèle Android.
- `mobile/app/src/main/java/io/openharness/mobile/ui/DesignEditor.kt` — éditeur et
  exports Android.
- `docs/DESIGN.md` — ce document.

## Éditeur de photo (plus tard, non construit)

L'architecture est prête pour un futur éditeur d'images dans l'application :
ajouter un type d'élément `image` (`{ "type": "image", "x", "y", "width",
"height", "src": "data:image/png;base64,…" }`) dans `shared/design.ts`, puis
une barre d'outils raster (recadrage, filtres, masques) dans l'éditeur. Le
parseur, la liste des éléments, les opérations `updateElement` /
`moveElement` / `removeElement` et les exports SVG/PNG acceptent déjà une liste
d'éléments hétérogène : seuls `normalizeElement`, `elementToSvg` et l'interface
de l'éditeur auront besoin d'un cas `image`. Voir la note en tête de
`shared/design.ts` et de `src/ui/DesignEditor.tsx`.

## Limites connues de cette première version

- Pas encore de rotation, d'échelle par poignées, ni d'édition des points d'un
  tracé dans l'application (le fichier et le SVG permettent de le faire dans
  un outil externe).
- Pas de réordonnancement des calques (l'ordre de la liste est l'ordre de
  dessin) ni d'annulation hors du bouton « Réinitialiser ».
- Un seul PNG par taille de canevas (pas de facteur d'échelle 2x).
- Sur Android, les modifications faites dans l'éditeur ne sont pas réécrites
  dans le message : elles servent aux exports (projet, SVG, PNG). Le bouton
  « Enregistrer » du bureau n'a pas encore d'équivalent mobile.
- Sur Android, l'export passe par le partage système (pas de choix direct du
  dossier) et l'aperçu en ligne (carte dans le message) reste une image
  statique : l'édition se fait dans le dialogue « Agrandir ».
- Pas d'export direct « Enregistrer sous… » via une boîte de dialogue système.
