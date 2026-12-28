# Audit OpenHarness v0.9.57

Audit ciblé de la version 0.9.56 (branche `audit/v0.9.57`), lot par lot : chaque correctif confirmé est accompagné d’un test de régression qui échouait avant le correctif et passe après. Validation uniquement via GitHub Actions (tests, typecheck, build, tests unitaires Android et compilation des APK).

## Correctifs confirmés

### Electron

| Problème | Correctif | Test |
| --- | --- | --- |
| Contournement du confinement par liens symboliques (VM, `cwd`, lecture/libération, `walk`, `edit_file`) et erreurs de politique avalées | Résolution réelle vérifiée sans masquer `PolicyError`, liens ignorés au listage | `electron/vm.test.ts`, `electron/workspace.test.ts`, `electron/agent-tools.test.ts`, `electron/mission.workspace.test.ts` |
| Courses entre envois/arrêt/reprise (contrôleurs de flux partagés) | Contrôleurs par requête (`electron/controllers.ts`) | `electron/controllers.test.ts` |
| Erreurs SSE avalées et catch JSON trop large | Erreur SSE relayée, catch limité au parsing JSON | `electron/providers.test.ts` |
| Compaction : ajout de tours plus anciens malgré le budget dépassé | Arrêt de la sélection dès le budget atteint | `electron/compaction.test.ts` |
| Checkpoints pris après écriture, doublons et ordre de restauration | Callback `beforeEdit`, un instantané par couple checkpoint/chemin, première ligne restaurée | `electron/checkpoints.test.ts` |
| Lignes orphelines (`checkpoint_files`, `checkpoints`, `agent_runs`) après suppression ou purge incognito | Nettoyage dans `conversation:delete` et `purgeIncognito` | `electron/checkpoints.test.ts` / `electron/controllers.test.ts` |
| Mise à jour bureau pointant vers un autre dépôt | Dépôt canonique `lucas76-max/OpenHarness` | `electron/update-core.test.ts` |
| SSRF : IPv4 mappée en IPv6 hexadécimale/étendue non bloquée | Formes mappées refusées | `electron/web.test.ts` |
| Équipe réenregistrée liée à une VM sans détacher l’ancienne | Détachement de l’ancienne VM avant liaison | `electron/vm.test.ts` / `electron/mission.workspace.test.ts` |
| `edit_file` interprétait `$&` dans le texte de remplacement | Remplacement littéral par fonction | `electron/agent-tools.test.ts` |

### Shared et interface

| Problème | Correctif | Test |
| --- | --- | --- |
| Édition d’équipe perdait `[WRITABLE]` | `reencodeEditedFolders` conserve les droits des dossiers gardés | `shared/workspace-flags.test.ts` |
| `stripHarnessIntro` coupait une phrase utilisateur contenant un marqueur | Marqueurs reconnus seulement en début de ligne, indice retiré seulement après un bloc | `shared/harness-intro.test.ts` |
| Faux échec d’outil quand l’URL/le chemin contient `error` | Détection d’échec ancrée en début ou après tiret cadratin | `shared/tool-results.test.ts` |
| `extractStudyJson` ne lisait que le premier bloc de code | Parcours de tous les blocs, priorité au bloc `json` | `shared/study.test.ts` |
| Matériel d’étude corrompu dans l’historique | Validation structurelle `isStudyMaterial` | `shared/study.test.ts` |
| Interpolation i18n corrompue par `$&`/`$'` | Remplacement littéral par découpage/jonction | `src/ui/i18n.test.ts` |
| Durée affichée « 1 min 60 s » | Arrondi du total en secondes | `src/ui/usage.test.ts` |
| Menu contextuel sur champ numérique (`setSelectionRange` interdit) | Types numériques exclus | `src/ui/editable.test.ts` |
| Tchat d’équipe : mauvaise équipe pour un fil ouvert ou JSON invalide | Résolution équipe/fil et décodage sûr des listes | `src/ui/team-chat.test.ts` |
| Résultats asynchrones obsolètes écrasant le fil actif | Jeton de dernier appel et vérification du fil actif | `src/ui/latest.test.ts` |

### Android

| Problème | Correctif | Test |
| --- | --- | --- |
| Mises à jour cherchées sur `Nathmatt22/OpenHarness` | Dépôt `lucas76-max/OpenHarness` | `UpdaterTest` |
| Notifications GitHub : tableau nu non lu, slug non ASCII | Lecture du tableau nu (ou objet enveloppé), slug ASCII replié | `IntegrationsFormatTest` |
| Déchunkage HTTP par caractères, cassant l’UTF-8 | Déchunkage par octets | `RemoteClientDechunkTest` |
| « Exécuter maintenant » ne forçait pas la veille et doublonnait les tâches | Drapeau `FORCE_KEY`, travail unique `REPLACE` | `VeilleRulesTest` |
| Double envoi rapide avant le passage asynchrone de `busy` | Verrou synchrone `TurnGate` | `TurnGateTest` |
| `Workspace.read` lisait sans borne après un contrôle de taille | Lecture bornée à 64 Ko pendant le flux | `WorkspaceLimitsTest` |
| `Continuation.merge` dupliquait les overlaps courts sans saut de ligne | Tout overlap ≥ 3 est retiré | `ContinuationTest` |
| Aperçu automatique d’un artefact encore en streaming | `!part.open` exigé | `ArtifactsTest` |
| Widget : hauteur de lignes vide à 18 dp, frames non budgétées, receiver exporté | 0 dp si vide, budget de 8 Mo, `exported=false` | `WidgetSecurityTest` |

### Scripts et workflows

| Problème | Correctif | Test |
| --- | --- | --- |
| `oh.mjs` transmettait les clés API au shell | Environnement enfant filtré (`buildChildEnv`) | `scripts/oh.test.mjs` |
| Endpoint custom local exigeait une clé | Clé optionnelle en custom, en-tête d’auth omis si vide | `scripts/oh.test.mjs` |
| `grep` lisait un gros fichier passé explicitement | Fichiers > 400 Ko ignorés, y compris en chemin explicite | `scripts/oh.test.mjs` |
| Timeout tuait seulement le shell | Groupe de processus tué sur POSIX, arbre via `taskkill` sur Windows | `scripts/oh.test.mjs` |
| Les releases ne lançaient pas les tests unitaires Android | `testDebugUnitTest` ajouté à CI, `release.yml`, `build.yml` | `scripts/workflows.test.ts` |
| Repli silencieux sur la signature debug si le keystore manque | Repli supprimé, échec Gradle et contrôle dans les workflows | `scripts/workflows.test.ts` |
| Publication d’APK en double sur les tags (`android.yml` et `build.yml`) | Job `release` retiré d’`android.yml` | `scripts/workflows.test.ts` |
| `auto-release` ne regardait que `HEAD^`, ratant un bump antérieur du push | Comparaison `github.event.before..HEAD` | `scripts/workflows.test.ts` |
| `desktop-installers` persistait le jeton GitHub au checkout | `persist-credentials: false` | `scripts/workflows.test.ts` |

## Non corrigé volontairement / risques résiduels

- **`VM_RUN` sans bac à sable OS** : les commandes s’exécutent toujours directement sur la machine hôte (confinement de chemins seulement). Un vrai bac à sable demanderait une refonte du moteur d’exécution ; à traiter séparément.
- **Connexion de sites dans le navigateur** : la vérification de l’hôte initial ne couvre pas une redirection vers un autre domaine après authentification.
- **Clé de signature Android** : le keystore reste committé avec son mot de passe dans `mobile/app/build.gradle.kts` pour ne pas casser la continuité des mises à jour. Sa rotation est un chantier séparé (nouvelle clé, migration manuelle).
- **Widget `exported=false`** : conforme au modèle Android où le système délivre les broadcasts protégés, mais à confirmer sur un lanceur réel (mise à jour du widget après redémarrage et redimensionnement).
- **Interface et Android non exécutés ici** : seuls les tests JVM/JSDOM/Node, le typecheck et les builds CI ont tourné. Les parcours UI (équipe, chat, menu contextuel, widgets, frames d’animation) et l’application Android elle-même n’ont pas été ouverts sur un appareil.
- **Releases réelles** : les workflows `release.yml`, `desktop-installers.yml`, `auto-release.yml` et `android.yml` n’ont pas été déclenchés sur `main`/tag pendant cette PR ; leur comportement de publication reste à vérifier après fusion.
