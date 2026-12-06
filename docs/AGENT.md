# Agent de code

Le chat individuel est un agent qui travaille dans un **dossier de projet** choisi
par l'utilisateur. Sans projet ouvert, il reste un chat avec accès web, MCP et
skills, mais ne peut ni lire ni modifier de fichiers.

## Ouvrir un projet

Dans le chat, la barre sous les agents affiche le dossier courant. « Ouvrir un
projet » choisit un dossier (dialogue système) et l'attache à la conversation
(`conversations.project_path`). Le choix est propre à chaque conversation :
plusieurs chats peuvent travailler dans des projets différents, et une
conversation garde son projet quand on la rouvre.

Le prompt système reçoit alors, à chaque tour :

- la racine, la branche et l'état `git status` ;
- une arborescence bornée (160 entrées, dossiers générés ignorés) ;
- `AGENTS.md`, `CLAUDE.md`, `.openharness/rules.md` et
  `.openharness/memory.md` s'ils existent (bornés) ;
- la consigne de lire avant d'écrire et de vérifier après.

## Outils natifs

Pour les connexions Claude et OpenAI (et les endpoints compatibles qui
supportent les outils), le modèle reçoit de vrais outils JSON au lieu des
marqueurs texte. Les marqueurs restent actifs pour les fournisseurs sans tool
calling et pour les équipes (politique lecture/écriture par dossier).

| Outil | Rôle |
| --- | --- |
| `list_dir` | arborescence d'un dossier (profondeur 1-4) |
| `read_file` | lecture avec numéros de ligne, `offset`/`limit` (max 2000 lignes) |
| `write_file` | création/remplacement (2 Mo max) |
| `edit_file` | remplacement d'un extrait exact, `replace_all` optionnel |
| `delete_path` | fichier ou dossier vide (`recursive` pour un dossier plein) |
| `grep` | regex dans les fichiers, filtre glob, `chemin:ligne: texte` |
| `glob` | fichiers correspondant à `src/**/*.ts`, etc. |
| `run_command` | shell réel dans le projet (stdout/stderr, code de sortie, timeout) |
| `git_status` / `git_diff` / `git_commit` | état, diff, commit local (jamais de push) |
| `update_plan` | plan de tâche multi-étapes |
| `remember` | fait durable dans `.openharness/memory.md` |
| `delegate_task` | sous-agent au contexte neuf, même projet, sans récursion |
| `web_search` / `web_read` | recherche et lecture web (SSRF-guardées) |
| `browser_open` / `browser_snapshot` / `browser_click` / `browser_type` / `browser_press` / `browser_scroll` / `browser_back` / `browser_screenshot` / `browser_wait` / `browser_request_user` / `browser_close` | vrai navigateur Chromium piloté (navigation, saisie, captures) |
| `use_skill` | charge une skill `SKILL.md` |
| `mcp__serveur__outil` | outils des serveurs MCP connectés |

Tous les chemins sont résolus dans la racine du projet (refus des sorties par
`..`, liens symboliques vérifiés). `run_command` est un vrai shell : il n'est
pas confiné par un bac à sable OS, c'est le choix explicite de l'utilisateur qui
ouvre le projet.

## Navigateur et vision

L'agent peut piloter un vrai navigateur Chromium (`electron/browser-agent.ts`)
au lieu de seulement lire du HTML :

- `browser_open` charge une URL http(s) et renvoie le texte de la page et ses
  éléments interactifs, chacun étiqueté `[eN]`.
- `browser_click`, `browser_type` (avec `submit`), `browser_press`,
  `browser_scroll` et `browser_back` agissent sur la vraie page ; les références
  `[eN]` sont rafraîchies à chaque snapshot et après chaque action.
- `browser_screenshot` renvoie une capture JPEG (≤1280 px) au modèle comme
  image réelle : il voit la mise en page, les images et les erreurs visuelles,
  pas seulement le texte. Les fichiers sont écrits dans
  `userData/browser-shots/`.
- `browser_forward`, `browser_find` (comme Ctrl+F), `browser_reader`
  (extraction lisible : titres, paragraphes, listes, liens), `browser_select`
  (listes déroulantes) et `browser_wait_for` (sélecteur `css:` ou texte
  visible) couvrent les pages dynamiques et les formulaires réels.
- `browser_wait` laisse le temps à une page dynamique de se charger.
- Une allowlist de domaines (`browser.domains`) peut restreindre le navigateur
  à certains hôtes et sous-domaines.

La fenêtre vit dans une session persistante séparée (`persist:agent-browser`) :
les cookies d'un site restent donc disponibles d'une navigation à l'autre. Elle
n'a ni accès Node, ni permissions OS (caméra, micro, notifications, presse-papier
refusés), ni téléchargements, ni popups, ni `file:`/`data:`/`javascript:` ; les
identifiants dans l'URL sont refusés. Le choix « Afficher la fenêtre pendant la
navigation » (Paramètres → Navigateur de l'agent) la montre en direct.

### Captcha et vérification humaine

Une page qui ressemble à un captcha, un « Checking your browser » Cloudflare, un
blocage anti-bot ou une demande de 2FA déclenche un **passage de main** : la
fenêtre est affichée, l'événement `browser:handoff` fait apparaître une bannière
dans le chat, et les instructions données au modèle lui interdisent de contourner
la vérification. Il appelle `browser_request_user`, l'utilisateur résout le
defi dans la fenêtre réelle, répond « c'est fait », puis l'agent reprend avec
`browser_snapshot`. Les sessions étant persistantes, un site déjà validé ne
redemande généralement pas de captcha.

## Sécurité des commandes

- **Bac à sable OS** (`electron/sandbox.ts`, réglage `agent.sandbox`) : en mode
  `auto`, `run_command` est confiné avec bubblewrap (Linux : écritures limitées
  au projet, réseau conservé) ou sandbox-exec (macOS). En `strict`, la commande
  est refusée si aucun bac à sable n'est disponible. Windows n'en a pas : le
  mode `auto` s'exécute normalement avec un avertissement, `strict` refuse.
- **Approbations** (`agent.approvals`) : les commandes destructrices (`rm -rf`,
  `sudo`, `git push/reset --hard`, `curl | sh`…), les suppressions et les
  commits attendent un accord dans le chat (« Autoriser », « Toujours
  autoriser », « Refuser »). Les lectures et éditions normales restent
  automatiques.

## Index et recherche de projet

`search_project` interroge un index en mémoire (chemins, symboles extraits par
regex pour TS/JS/Python/Go/Rust, texte optionnel), rafraîchi par mtime et borné
en nombre de fichiers. Il complète `grep` pour retrouver vite un symbole.

## Mode headless (CLI)

`openharness "instruction" --project <dossier>` (ou `node scripts/oh.mjs …`)
lance une boucle d'outils locale (lecture, écriture, grep, shell) avec un
fournisseur OpenAI-compatible ou Anthropic, sans Electron ni SQLite. Les clés
viennent de `OPENAI_API_KEY` / `ANTHROPIC_API_KEY` / `OPENHARNESS_API_KEY`.
Limites : pas d'historique, de checkpoints, de MCP ni de navigateur.

## Consommation et diagnostic

- Paramètres → Consommation agrège les tokens entrée/sortie stockés par message
  (totaux, 14 derniers jours, conversations les plus coûteuses).
- Paramètres → Journal : « Déboguer avec IA » envoie le journal local au modèle
  et affiche une explication de trois phrases ; « Exporter le diagnostic »
  produit un JSON (versions, réglages non secrets, journal) à joindre à un bug.

## Checkpoints et restauration

Avant chaque écriture, modification ou suppression, le contenu précédent du
fichier est enregistré dans SQLite (`checkpoints`, `checkpoint_files`) sous le
tour en cours. Le bouton « Restaurer » du chat liste les tours et remet tous les
fichiers dans leur état d'avant (ou supprime ceux qui venaient d'être créés).
Les fichiers binaires ou de plus de 1,5 Mo sont signalés « ignorés » plutôt que
perdus silencieusement.

## Vérification

Si une commande de vérification est configurée (Paramètres → Agent de code,
par exemple `npm test` ou `npm run typecheck`), l'agent est invité à la lancer
avec `run_command`. S'il a modifié des fichiers sans le faire, le moteur lance
la commande une fois à la fin du tour et renvoie la sortie au modèle pour qu'il
corrige les erreurs réelles. Le brouillon intermédiaire est masqué : seule la
réponse finale apparaît.

## Réglages (Paramètres → Agent de code)

- **Tokens de sortie maximum** : 1024 à 32000 (défaut 8192).
- **Tours d'outils maximum par message** : 2 à 40 (défaut 12).
- **Commande de vérification** : facultative.
- **Outils natifs** : désactivables pour un endpoint compatible qui refuserait
  les définitions d'outils (retour aux marqueurs).

## Recherche web (Paramètres → Recherche web)

Sans clé, `web_search` utilise DuckDuckGo (HTML) puis Wikipédia. Avec une clé,
l'utilisateur choisit Brave, Tavily, Exa ou Serper ; la clé est chiffrée avec
`safeStorage` et ne quitte jamais le processus principal. En cas d'échec de
l'API, la recherche gratuite reprend en repli.

## Limites connues

- MCP : stdio et HTTP/SSE (en-têtes statiques type Bearer) ; pas d'OAuth.
- Les approbations couvrent les outils sensibles listés plus haut, pas chaque
  outil individuellement ; un tour interrompu n'est pas encore repris
  automatiquement.
- Le navigateur ne télécharge rien, n'accepte pas les popups et ne se connecte
  pas tout seul (pas de gestionnaire de mots de passe) : l'utilisateur reste
  maître des captchas et des connexions.
- Les sous-agents sont séquentiels (un appel = un sous-agent).
- Un endpoint personnalisé qui refuse `tools` doit désactiver les outils natifs.

## Mode « Réfléchir »

Un bouton facultatif dans la barre de composition (à côté du trombone) demande
au modèle de raisonner avant de répondre. Le choix est mémorisé
(`settings.ui.think`).

- **Claude** : extended thinking natif (`thinking: { type: 'enabled',
  budget_tokens }`) ; le raisonnement arrive dans l'étape « Réflexion »
  repliable de l'activité, jamais dans la réponse visible.
- **OpenAI o-series / gpt-5** : `reasoning_effort: medium`. Les fournisseurs
  compatibles qui renvoient `reasoning_content` (DeepSeek, Qwen…) sont aussi
  capturés et affichés dans la même étape.
- **Autres modèles** : une consigne de réflexion silencieuse est ajoutée au
  prompt ; le rendu reste identique.
- Coût : réponse plus lente et davantage de tokens. Le mode est désactivé par
  défaut.
