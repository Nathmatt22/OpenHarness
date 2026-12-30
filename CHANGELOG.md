# Changelog

## 0.9.61 - Intégrations natives Android : Google Agenda et Gmail

- **Android** : nouvelles intégrations directes sans MCP. Google Agenda et Gmail se connectent en OAuth 2.0 + PKCE depuis Paramètres → Intégrations (client Google de type « Application de bureau », retour loopback sur 127.0.0.1). Le Client secret et les jetons sont chiffrés par Android Keystore, rafraîchis automatiquement et révoqués à la déconnexion.
- **Outils agent** : `list_events`, `search_events`, `create_event` pour l’agenda ; `inbox`, `search`, `read`, `send` pour Gmail. L’envoi d’e-mail exige `confirm: true` et l’agent doit d’abord montrer le destinataire, l’objet et le corps. La base `NativeIntegrations` permet d’ajouter d’autres services.
- **Interface** : cartes Connecté/Déconnecté, bouton Connecter/Annuler, messages d’erreur clairs, champs Client ID / Client secret préremplissables par secrets GitHub Actions (`GOOGLE_OAUTH_CLIENT_ID`, `GOOGLE_OAUTH_CLIENT_SECRET`). Les intégrations GitHub, Stack Overflow, Gmail IMAP et MCP restent disponibles. Guide : `docs/ANDROID-INTEGRATIONS.md`.
- **Android** : `versionCode` 77 et `versionName` 0.9.61.

## 0.9.57 - Audit : sécurité, flux et releases

- **Bureau** : confinement des liens symboliques (VM, cwd, grep), courses des contrôleurs de streaming, erreurs SSE et JSON, compaction, checkpoints pris avant écriture et nettoyage des conversations, dépôt de mise à jour, SSRF IPv4 mappée, réassignation des VM et remplacement littéral dans `edit_file`.
- **Interface** : conservation des droits `[WRITABLE]` à l’édition d’une équipe, marqueurs d’intro coupés seulement en début de ligne, faux échecs d’outils, blocs JSON d’étude multiples, validation de l’historique, interpolation i18n, arrondi des durées, menu contextuel des champs numériques, équipe et fil actifs, réponses asynchrones obsolètes.
- **Android** : dépôt GitHub des mises à jour, notifications GitHub et slug ASCII, déchunkage UTF-8 par octets, « Exécuter maintenant » forcé et unique, verrou d’envoi, lecture bornée à 64 Ko, overlap court de continuation, aperçu d’artefact ouvert, widget non exporté, hauteur vide et budget mémoire des frames.
- **Headless et CI** : `oh.mjs` retire les secrets de l’environnement des commandes, accepte un endpoint custom sans clé, borne `grep`, tue l’arbre de processus au timeout ; tests Android avant APK, keystore obligatoire sans repli debug, suppression du doublon de publication Android, plage `auto-release` complète et checkout sans credentials persistants.
- **Android** : `versionCode` 73 et `versionName` 0.9.57. Détail de l’audit et risques résiduels : `docs/AUDIT-v0.9.57.md`.

## 0.9.17 - Correctif : plus de crash avec une image sur Android

- Une photo jointe faisait planter l’application : la 0.9.16 stockait l’image en base64 dans la ligne SQLite du message, or Android refuse de relire une ligne de plus d’environ 2 Mo (`Row too big to fit into CursorWindow`), ce qui levait une exception au moment de rafraîchir le fil.
- Les pièces jointes sont maintenant écrites dans un fichier à part (`files/attachments`) et la ligne ne contient qu’un court pointeur ; une conversation ne peut plus être bloquée par le poids d’une image.
- Les photos sont redimensionnées (1568 px max) et ré-encodées en JPEG avant l’envoi : moins de mémoire, de données et de jetons ; les GIF passent tels quels.
- La migration de base (v5) supprime les anciennes pièces jointes inline trop grandes, et l’ouverture d’un fil reste possible même si une ligne héritée est illisible.
- Le rafraîchissement du fil après une réponse est protégé : une erreur de lecture ne termine plus l’application.

## 0.9.16 - Pièces jointes sur Android

- Les trois thèmes (OpenHarness, Claude, ChatGPT) ont un bouton trombone dans le composeur : « Photos » ouvre la galerie, « Fichiers » le sélecteur de documents.
- Quatre fichiers par message (8 Mo maximum chacun) : images PNG/JPEG/WebP/GIF envoyées nativement, PDF nativement chez Claude (et signalés chez OpenAI), fichiers texte et code insérés dans le message.
- Les fichiers en attente apparaissent au-dessus du champ avec un ×, le bouton d’envoi s’active même sans texte, et les noms restent visibles sous les messages envoyés.
- Les pièces jointes sont conservées avec l’historique de la conversation (colonne `attachments`, migration de base v4) et renvoyées au fournisseur aux tours suivants, comme sur le bureau.

## 0.9.7 - Correctif : pont IPC rétabli (preload sandboxé)

- La 0.9.6 rendait le pont IPC muet : le preload important désormais un module local (`../shared/ipc-channels`), or un preload **sandboxé** ne peut require que `electron` et quelques modules internes. Le script échouait entièrement, `window.openharness` disparaissait et chaque action répondait « aucun pont IPC ici ».
- Le preload redevient autonome : ses listes de canaux sont écrites sur place, avec `files:pick` et `team:pickFolder`. Le processus principal continue de lire la liste partagée.
- Deux tests empêchent le retour du problème : aucun import local dans le preload, et listes du preload strictement identiques à `shared/ipc-channels.ts`.
- Important : dans la 0.9.6, la page Paramètres ne peut pas vérifier les mises à jour (le pont manque). Il faut installer la 0.9.7 manuellement depuis la release pour retrouver un pont fonctionnel.

## 0.9.6 - Correctif : bouton « joindre un fichier »

- Le bouton d’attachement échouait avec « IPC method not allowed » : le canal `files:pick` existait dans le processus principal mais manquait dans la liste autorisée du pont preload, qui rejetait l’appel avant de l’envoyer.
- Les listes de canaux IPC (méthodes et événements) sont désormais définies une seule fois dans `shared/ipc-channels.ts` et lues par les deux côtés : une méthode ne peut plus être déclarée d’un côté et refusée de l’autre.
- Un test lit les appels `api()` des écrans et vérifie que chaque canal utilisé est autorisé (méthodes et abonnements), pour que cette classe de panne ne revienne pas.

## 0.9.5 - Vérification et installation des mises à jour sur ordinateur

- **Paramètres → Mises à jour** (Windows, Linux, macOS) : la version installée est affichée, la dernière release GitHub du dépôt est vérifiée automatiquement à l’ouverture de la page (et manuellement avec « Vérifier les mises à jour »), avec un cache de dix minutes.
- **Nouveautés et téléchargement** : la version disponible, sa taille et les notes de release sont affichées ; le téléchargement se fait dans l’application avec un pourcentage en direct et ne laisse jamais un fichier incomplet utilisable.
- **Installation dans l’app** : sur Windows l’installeur NSIS est lancé puis l’application se ferme pour laisser remplacer ses fichiers ; sur Linux l’AppImage en cours est remplacée et relancée ; sur macOS le dmg est ouvert pour glisser OpenHarness dans Applications ; ailleurs le fichier est révélé dans son dossier.
- La vérification utilise la même source que l’édition Android (dernière release du dépôt, installeur choisi selon la plateforme et l’architecture), sans store ni navigateur.
- Vérifié par tests (111/111, dont la comparaison de versions et le choix de l’installeur), typecheck et build ; le téléchargement et les installeurs eux-mêmes n’ont pas pu être exécutés dans cet environnement.

## 0.9.4 - Mêmes thèmes et mêmes réglages sur ordinateur et Android

- **Thème GPT sur ordinateur** : l’édition bureau propose maintenant, comme Android, les trois identités OpenHarness, **Claude** et **GPT**, chacune en sombre et en clair. GPT reprend les gris de ChatGPT et son vert, avec les mêmes rayons de coins arrondis.
- **AMOLED sur Android** : en plus des trois thèmes, un interrupteur AMOLED rend les fonds noirs absolus sur les thèmes sombres et blancs purs sur les thèmes clairs, exactement comme sur ordinateur.
- **Connexions API modifiables sur Android** : bouton « Modifier » sur chaque connexion, formulaire rechargé (nom, type, Base URL, modèle) et mise à jour sur place ; une clé API laissée vide conserve la clé chiffrée existante.
- **Équipes modifiables sur Android** : « Modifier » recharge le nom, les agents cochés et les dossiers assignés de l’équipe, puis « Mettre à jour l’équipe » enregistre les changements.
- Les deux éditions partagent donc les mêmes thèmes (OpenHarness, Claude, GPT × sombre/clair, plus AMOLED) et les mêmes formulaires de modification des connexions et des équipes.
- Restent propres à l’édition bureau, faute d’équivalent mobile : mode incognito, titres automatiques, journal de débogage, environnements virtuels d’équipe, serveurs MCP stdio, écriture/dossier et lancement d’applications.

## 0.9.3 - Connexions et équipes modifiables, clic droit copier/coller

- **Connexions API modifiables** : chaque connexion de Paramètres → Connexions API a un bouton « Modifier » qui recharge son nom, son type, sa Base URL et son modèle dans le formulaire. La clé API laissée vide conserve la clé chiffrée existante ; le bouton devient « Mettre à jour la connexion » et un bouton Annuler revient à la création.
- **Équipes modifiables** : le même bouton « Modifier » sur une équipe recharge son nom, ses agents participants, ses dossiers assignés, le lancement d’applications et son environnement virtuel, puis met à jour l’équipe existante au lieu d’en créer une seconde.
- **Serveurs MCP modifiables** : « Modifier » préremplit le nom (verrouillé) et la configuration JSON pour corriger un serveur existant, puis « Mettre à jour le serveur ».
- **Menu contextuel Copier / Coller** : un clic droit dans un champ de texte, une zone de saisie ou sur du texte sélectionné ouvre un menu avec Couper, Copier, Coller et Tout sélectionner, dans la langue de l’interface. Il n’apparaît pas sur les conversations et dossiers de la barre latérale, qui gardent leur propre menu.
- Presse-papiers lu et écrit par le processus principal (canaux IPC `clipboard:read` / `clipboard:write`), le rendu restant isolé.
- Vérifié par tests (105/105), typecheck et build ; l’interface n’a pas été lancée ici (pas d’écran dans cet environnement).

## 0.9.2 - Titres automatiques, mode incognito et journal de débogage

- **Titres automatiques** : après le premier échange, l’IA nomme la conversation en 2 à 5 mots. Un titre choisi à la main n’est jamais écrasé, et les conversations incognito et les tchats d’équipe sont exclus. La barre latérale se met à jour dès que le titre arrive.
- **Mode incognito** : un bouton « Nouvelle conversation » avec l’icône fantôme ouvre une conversation masquée de l’historique, supprimée dès qu’on la quitte (autre conversation, équipe, agents, paramètres, nouvelle conversation) et purgée au démarrage comme à la fermeture de l’application. Une bannière le signale dans le chat.
- **Journal de débogage** : dans Paramètres → Journal de débogage, un journal local facultatif et désactivé par défaut. Il enregistre requêtes et réponses complètes des modèles, usage et durée, actions des agents (recherche web, MCP, skills, fichiers, VM), navigations web (DNS, redirections, contenu brut et extrait), ouvertures de liens et erreurs IPC ou de rendu avec pile d’appels. Fichier `<userData>/logs/openharness-debug.log`, rotation à 25 Mo, boutons Ouvrir le dossier / Rafraîchir / Effacer et aperçu des dernières entrées.
- **Journal et sécurité** : clés API, jetons, cookies, mots de passe et identifiants d’URL masqués, pièces jointes binaires remplacées par leur taille, et les conversations incognito ne sont jamais journalisées.
- **Android** : `versionCode` 18 et `versionName` 0.9.2.

## 0.9.1 - Réponses naturelles, pièces jointes et annulation des écritures

- **Réponses naturelles** : les agents intégrés ne récitent plus le gabarit « Faits / Incertitudes / Hypothèses ». Leurs instructions sont rafraîchies au démarrage, les étiquettes sont interdites dans le contrat commun, le prompt demande d’enchaîner les recherches avant de rédiger, et les réponses intermédiaires entre deux actions ne s’affichent plus comme des bulles séparées.
- **Pièces jointes** : images, PDF et fichiers texte dans le chat simple et le tchat d’équipe (4 fichiers, 8 Mo), stockés avec le message et réaffichés dans les bulles. Claude reçoit images et PDF nativement, OpenAI reçoit images et texte.
- **Annulation des écritures** : un journal `file_edits` restaure le contenu précédent, recrée un fichier supprimé ou retire un dossier créé. Boutons « ↺ Annuler » dans le tchat d’équipe et sur la page Équipes.
- **Liens** : les URL des étapes `WEB_READ` et les liens http(s) des réponses s’ouvrent dans le navigateur système.
- **Correctifs** : AMOLED fonctionne avec Claude sombre ; le bouton « pause » du menu devient une croix et le menu un hamburger.
- **Releases automatiques** : chaque push sur `main` publie désormais une release (bump de version automatique si le push n’en contient pas), avec les installeurs Windows, Linux, macOS Intel/Apple Silicon et les APK.
- **Android** : `versionCode` 17 et `versionName` 0.9.1.
- Limites connues : les commandes `RUN` ne sont pas annulables, et le journal d’annulation n’est pas encore exposé sur toutes les pages.

## 0.9.0 - Agents dédiés, dossiers de discussions et texte fluide

- **Page Agents** : « Agents » quitte les paramètres pour une page dédiée. On y crée un agent (nom, rôle, icône, instructions système), on le modifie et on le supprime depuis sa carte, avec un état vide clair. Les agents personnalisés restent disponibles dans le sélecteur de conversation.
- **Paramètres** : l’entrée « Connexions » devient « Paramètres » et ouvre simplement la page. La mise en page passe en une seule colonne lisible (au lieu de deux colonnes qui poussaient les cartes à droite) et les explications les plus longues sont raccourcies.
- **Dossiers de discussions** : créez des dossiers nommés pour ranger vos conversations ; ils apparaissent dans la barre latérale, se replient, se renomment et se suppriment (les conversations reviennent alors dans la liste principale).
- **Clic droit sur une conversation** : menu contextuel avec « Créer un dossier », « Mettre dans un dossier existant » (ou « Sans dossier »), « Renommer » et « Supprimer » en rouge, avec boîtes de dialogue intégrées.
- **Génération plus fluide** : le texte diffusé est révélé image par image à un rythme régulier au lieu d’apparaître par paquets réseau, avec un curseur qui respire, une transition douce sur le dernier bloc et des animations d’apparition retravaillées — désactivées si le système demande moins de mouvement.
- **Base de données** : nouvelle table `folders` et colonne `conversations.folder_id`, migrées automatiquement au démarrage.
- **Android** : `versionCode` 16 et `versionName` 0.9.0 pour que la mise à jour intégrée propose cette release.

## 0.8.4 - Deux dmg macOS, un pour Intel et un pour Apple Silicon

- **La vraie cause sur Mac Intel** : les dmg 0.8.1 et 0.8.2 ne contenaient qu’une tranche **arm64**. Le dmg « universel » de 0.8.3 corrigeait le binaire principal, mais le module natif `better_sqlite3.node` embarqué restait arm64 : sur un Mac Intel, l’application se serait arrêtée dès l’ouverture de la base de données.
- **Correction** : deux images disque sont maintenant compilées chacune nativement sur son architecture, donc avec le bon module SQLite — `OpenHarness-0.8.4-x64.dmg` pour les Mac Intel et `OpenHarness-0.8.4-arm64.dmg` pour les Mac Apple Silicon. Les deux workflows de release (tag et publication automatique) produisent et attachent les deux fichiers.
- Contrôlé en extrayant les images publiées : binaire principal et `better_sqlite3.node` dans l’architecture annoncée pour chacune.
- Le reste est identique à 0.8.3.

## 0.8.3 - Le dmg macOS tourne aussi sur Mac Intel, recherche web et suivi d’usage

- **dmg universel** : les versions 0.8.1 et 0.8.2 étaient compilées sur un runner macOS Apple Silicon et ne contenaient que la tranche **arm64**. Sur un Mac Intel (x86_64), macOS refuse alors l’application (« non prise en charge sur ce type de Mac »). La configuration macOS construit maintenant une application **universelle** (arm64 + x86_64), fusionnée avec `@electron/universal` : un seul dmg pour les Mac Intel et Apple Silicon, module natif `better-sqlite3` compris.
- **Recherche web réelle** : le marqueur `WEB_SEARCH:` interroge DuckDuckGo (HTML puis version légère) et bascule sur Wikipédia si besoin ; les résultats reviennent en titres, extraits et liens que l’agent peut ouvrir avec `WEB_READ`.
- **Suivi d’usage** : chaque réponse indique les tokens entrée/sortie et sa durée, le fil affiche le total de la conversation, et une mention signale les comptages estimés. Réglable dans Paramètres → Usage.
- **Thème AMOLED** : une case dans Paramètres → Thème force les noirs purs sur les thèmes sombres et les blancs purs sur les thèmes clairs, pour toutes les identités ; le choix est mémorisé.
- **Équipe en direct** : chaque tour d’agent s’affiche dès qu’il est écrit au lieu d’attendre la fin de la mission.
- **Intro du harness déplacée** : le rappel des capacités (web, MCP, skills) part dans le prompt système au lieu du premier message de l’utilisateur, et les conversations existantes sont nettoyées à l’affichage.

## 0.8.2 - Interface menthe et ardoise, activité dépliable

- **Nouvelle identité visuelle** sur le bureau et sur Android, reprise des maquettes de référence : ardoise sombre et accent menthe, surfaces plates à filets fins, rayons resserrés, un seul bouton principal par écran. Les thèmes Claude (terracotta, titres serif) et GPT (vert) gardent leur identité et suivent la même structure.
- **Bureau** : barre latérale réduite au wordmark « OpenHarness », bouton « Nouvelle conversation », navigation Discuter / Équipes / Agents / Connexions, historique « Récentes » sans icônes, pied avec l’état de connexion et « Changer de thème ». En-tête de page avec titre et sous-titre, sélection d’agent en pastilles colorées au-dessus du fil, état vide centré (nom de l’agent, description, invite), composeur en carte avec bouton « Envoyer ».
- **Écran Équipes** : pipeline horizontal des agents avec leurs rôles, carte de mission (« Lancer la mission », état prêt, journal des tours) et panneau « Ce que l’équipe peut faire » — dossiers partagés en lecture/écriture, lancement d’applications, PC virtuel — dont les interrupteurs sont réellement enregistrés.
- **Android** : mêmes couleurs et composants, wordmark, tiroir Discuter / Équipes / Distant / Connexions, pastilles d’agents dans le chat, état vide et bouton d’envoi en encre foncée sur le menthe.
- **Activité dépliable** (PR #2) : chaque tour montre ses étapes — réflexion, page web, outil MCP, skill, lecture ou écriture de fichiers, commande, action dans l’environnement virtuel — dans une carte compacte ; un clic affiche exactement ce que l’agent a reçu. Les marqueurs d’action (`WEB_READ:`, `READ:`…) et les résultats d’outils ne polluent plus la réponse, et les réponses courtes restent courtes.
- **APK** : `versionCode` 13 et `versionName` 0.8.2, pour que la mise à jour intégrée de l’application propose bien cette release.

## 0.8.1 - Interface refondue (bureau et Android), release macOS

- **Interface refondue** (bureau Windows/Linux et Android) : un même langage visuel inspiré des clients Claude Code et Codex — surfaces neutres, accent unique, barre latérale avec les trois espaces expliqués, en-tête affichant la connexion et le modèle, composeur en carte et sommaire des paramètres. L’accueil propose trois suggestions cliquables pour démarrer une conversation.
- **Release complète** : chaque release joint les exécutables Windows (NSIS), Linux (AppImage), Android (APK) et désormais **macOS (dmg)**.
- **CI de validation** : un nouveau workflow compile l’application de bureau (tests, typecheck, build) et l’édition Android (APK debug et release) à chaque branche et pull request. Il a déjà rattrapé un import Compose manquant dans le monogramme « H ».

## 0.8.0 - Mise à jour depuis l’app, avec une signature stable (Android)

- **Mise à jour intégrée** (Paramètres → Mise à jour de l’application) : l’app interroge la dernière release de ce dépôt, compare avec la version installée, affiche la version disponible, sa taille et les nouveautés, télécharge `OpenHarness-release.apk` avec une barre de progression, puis confie l’APK à l’installateur Android. Aucun store, aucun navigateur. Une vérification silencieuse a lieu à chaque démarrage ; le bouton « Vérifier » la relance à la demande.
- **Même signature partout** : `mobile/keystore/openharness-release.jks` est désormais versionné et les APK release sont signés avec (empreinte SHA‑256 `4D:CA:54:20:9E:AA:75:65:C0:31:C6:D9:27:CD:AD:2A:54:55:51:42:20:48:0F:71:6E:45:38:79:79:1D:C2:88`). Avant, chaque exécution du CI générait une clé de debug différente : Android refusait alors toute mise à jour par-dessus une version publiée. Si le fichier manque, la compilation retombe sur la clé de debug plutôt que d’échouer.
  - Conséquence assumée et documentée : la clé est publique. Pour une distribution hors store sans secret dans le CI, c’est le seul moyen d’obtenir une signature identique entre le CI et un poste local. Les APK publiés jusqu’en 0.7.4 ayant été signés par des clés éphémères, une seule réinstallation manuelle est necessaire pour passer à 0.8.0 ; les suivantes se font depuis l’app.
  - L’app demande `REQUEST_INSTALL_PACKAGES` et ouvre le réglage « Installer des applications inconnues » quand il manque, puis reprend l’installation au retour.
- Vérifié sur émulateur Pixel 6 (Android 14) : signature de l’APK release contrôlée avec `apksigner` (empreinte identique à la clé versionnée), carte de mise à jour alimentée par la vraie API GitHub, puis parcours complet téléchargement → installateur → version installée mise à jour, sans désinstallation.

## 0.7.4 - Une erreur distante reste affichée

- Dans le client distant intégré, le message d’erreur renvoyé par l’autre appareil (par exemple « Aucune connexion API configurée sur le téléphone ») était effacé par le rafraîchissement de l’état une seconde plus tard. Il reste maintenant affiché jusqu’à l’action suivante, et l’erreur éventuelle du chat de l’autre appareil est affichée séparément.
- Vérifié sur émulateur contre le vrai serveur `RemoteServer` de l’application (`127.0.0.1:8787`, code d’appairage) : connexion, état de l’agent, puis envoi d’un message et erreur du serveur toujours visible après plusieurs rafraîchissements.

## 0.7.3 - Le mode distant se pilote depuis l’app, et les trois espaces partout (Android)

- **Mode distant sans navigateur** : l’écran « Mode distant » contient désormais un client complet (« Piloter un appareil depuis cette app »). On saisit l’adresse de l’autre téléphone (`192.168.1.24:8787`, `http://…` accepté, port 8787 par défaut) et le code à 6 chiffres, et la conversation de l’autre appareil s’ouvre dans l’app : messages en direct, texte diffusé, composeur, bouton Arrêter, nouvelle conversation et sélecteur de conversations. `net/RemoteClient.kt` parle les mêmes routes `/api/*` sur une socket simple — pas de dépendance ajoutée, et le blocage du HTTP en clair par Android ne s’applique pas, ce qui était la raison du navigateur.
- La page web du serveur reste disponible pour un ordinateur, mais elle n’est plus nécessaire entre deux téléphones. Les textes de l’écran Distant le disent, et la note de sécurité parle de « l’autre appareil » plutôt que du navigateur.
- **Claude et ChatGPT ont les trois espaces** : leur tiroir latéral reçoit la section « Espaces » avec Individuel, Équipe et Distant, l’espace actif surligné et pastillé, comme le tiroir OpenHarness. Les écrans Équipe et Distant s’ouvrent donc aussi depuis ces thèmes.
- Vérifié sur un émulateur Pixel 6 (Android 14) : connexion à un serveur distant simulé depuis l’app, envoi d’un message reçu côté serveur, réponse et texte diffusé affichés, nouvelle conversation, arrêt, déconnexion ; tiroirs Claude et ChatGPT avec les trois espaces.

## 0.7.2 - Sélecteur de modèle dans le chat (Android)

- Le modèle affiché dans l'en-tête ChatGPT et sous le composeur Claude est désormais un vrai sélecteur : il ouvre la liste des identifiants que l'API de la connexion active expose (`GET /models`, formats OpenAI et Anthropic), avec « Automatique » en tête et une entrée pour relancer la liste quand elle est indisponible.
- Le choix est mémorisé (`chat.model`), quitte le mode automatique, s'affiche dans l'en-tête et sous le composeur, et devient le modèle envoyé aux tours suivants.
- Vérifié sur émulateur avec une API locale : liste affichée, sélection, redémarrage de l'application, puis requête observée côté serveur avec `model = gpt-4o-mini` dans ChatGPT et `claude-sonnet-4` dans Claude.

## 0.7.1 - Les thèmes reprennent vraiment l’interface (Android)

- **Claude** n’est plus une palette mais une mise en page : en-tête avec le mot-symbole serif « Claude » centré et bouton de nouvelle conversation, tiroir latéral (Nouvelle conversation, Discussions, Agents, Paramètres), accueil serif avec trois suggestions cliquables, messages de l’utilisateur en bulle arrondie à droite, réponses sans bulle précédées d’un petit repère, composeur en cadre arrondi avec bouton d’envoi carré, modèle affiché sous le champ et mention « Claude peut faire des erreurs ».
- **ChatGPT** : en-tête « ChatGPT » avec le modèle actif et un bouton d’édition, tiroir latéral resserré, accueil « Comment puis-je vous aider ? » avec suggestions en pastilles, messages de l’utilisateur en bulle grise très arrondie, réponses pleine largeur sans bulle, composeur en pilule avec bouton d’envoi rond et mention de prudence.
- L’identité OpenHarness garde son écran d’origine ; seuls les thèmes Claude et GPT changent de disposition, pas seulement de couleurs.
- Vérifié sur un émulateur Pixel 6 (Android 14) : accueil, envoi d’un message, bascule d’un thème à l’autre, tiroirs latéraux.

## 0.7.0 - Thèmes Claude/GPT, intégrations (MCP) et agents 24/7 (Android)

- **Thèmes** : trois identités d’interface, en sombre et en clair — OpenHarness (violet), **Claude** (charbon/avoine, accent terracotta, titres serif) et **GPT** (neutres de ChatGPT, accent vert). Sélecteur dans Paramètres → Thème de l’interface, mémorisé (`ui.theme`).
- **Animations de réflexion** : points qui respirent en séquence avec statut tournant (« Réflexion… », « Analyse du contexte… », « Vérification des outils… », « Rédaction… ») pendant l’attente, pulsation discrète pendant le streaming, et indicateur animé dans les missions d’équipe.
- **Intégrations** (Paramètres → Intégrations) : GitHub (jeton PAT : notifications, issues, création d’issue, recherche), Stack Overflow (recherche publique), **Gmail** (IMAP/SMTP avec mot de passe d’application : boîte de réception, recherche, envoi sous confirmation explicite) et **serveurs MCP** en HTTP (JSON-RPC `initialize` / `tools/list` / `tools/call`, réponses JSON ou SSE).
  - Les outils activés sont annoncés à l’agent dans son prompt ; il les appelle par une ligne `MTOOL: <intégration>.<outil> | {arguments JSON}`. Résultats renvoyés en `MTOOL_RESULT`, jusqu’à trois allers-retours par message, dans le chat comme dans les agents 24/7. Aucun appel n’est simulé : un refus ou une panne revient à l’agent sous forme de texte.
  - Jetons et mots de passe chiffrés par Android Keystore ; Gmail exige en plus `confirm: true`, donc l’accord de l’utilisateur, avant tout envoi.
- **Agents 24/7** : tâches récurrentes (15/30/60/240 min) confiées à WorkManager — elles s’exécutent même application fermée, écrivent leur dernier résultat dans l’application et notifient quand les notifications sont autorisées. Android n’autorise pas un processus permanent : le rythme est au mieux de 15 minutes et Doze peut l’espacer ; c’est indiqué dans l’écran Paramètres.

- **Mode distant** : l’édition Android embarque un petit serveur HTTP local (`net/RemoteServer.kt`, port 8787, aucune dépendance ajoutée). Depuis un ordinateur, une tablette ou un second téléphone sur le même Wi‑Fi, on ouvre l’adresse affichée puis on saisit le code d’appairage à 6 chiffres pour piloter la conversation : envoyer un message, arrêter la génération, créer ou ouvrir une conversation. Téléphone et navigateur voient les mêmes messages en temps réel (texte diffusé compris).
  - Sécurité : chaque appel `/api/*` exige le code (401 sinon, réponse retardée de 250 ms), la page d’appairage ne contient jamais le code, les clés API restent chiffrées sur le téléphone et ne partent jamais vers le navigateur ; le serveur écoute uniquement les adresses locales et s’arrête avec l’application.
  - Codes et adresses se renouvellent depuis l’écran « Mode distant » (bouton « Nouveau code ») ; les clients inactifs sont oubliés au bout de 2 minutes.
- **Mode automatique** : une bascule « Auto » dans le tchat (et dans Paramètres → Mode automatique) interroge l’API de la connexion active (`GET /models`, formats Claude et OpenAI) puis retient le modèle le plus capable au lieu du Model ID figé. Classement déterministe (Opus > Sonnet > GPT‑5 / o3 / GPT‑4.1 / GPT‑4o > …), variantes mini, nano, embedding, audio et modération écartées, cache de 10 minutes par connexion, repli silencieux sur le Model ID configuré si la liste est indisponible.
- Vérifié : `assembleDebug` + `lintDebug` (SDK 34, JDK 17), 24 contrôles JVM des intégrations contre un serveur mock (GitHub REST, Stack Exchange, MCP JSON-RPC, en-têtes Bearer, erreurs remontées en texte, parsing `MTOOL`) et 41 contrôles du serveur distant (page servie, code jamais divulgué, 401, envoi, UTF‑8, arrêt, classement `/models`).

## 0.6.1 - Édition Android compatible Android 7 (Nougat)

- **Android 7.0 et 7.1** : `minSdk` de l'application mobile abaissé de 26 (Android 8) à **24** — Android 7.1 (API 25) est couvert par la même borne. Les appareils récents ne changent pas (`targetSdk` reste 34).
  - `java.time`, utilisé par les horodatages SQLite (`HarnessDb`), n'existe sur Android qu'à partir de l'API 26 : le **désucrage des bibliothèques Java** (`isCoreLibraryDesugaringEnabled` + `desugar_jdk_libs 2.1.2`) fournit le backport dans l'APK.
- **Icône de lancement sur Android 7** : jusque-là seule une icône adaptative `mipmap-anydpi-v26` existait, ressource absente avant Android 8 (aucune icône au lanceur). Ajout de `mipmap-anydpi/ic_launcher.xml` et `ic_launcher_round.xml` pointant vers `drawable/ic_launcher_legacy.xml` ; l'icône adaptative reste prioritaire à partir d'Android 8.
- Vérifié avec JDK 17 / SDK 34 : `assembleDebug`, `assembleRelease` et `lintDebug` (0 erreur, aucune alerte `NewApi`). L'APK release annonce `sdkVersion 24`, `targetSdkVersion 34`.

## 0.6.0 - Accès web contraint et rendu markdown

- **Accès web pour tous les agents** : nouveau marqueur `WEB_READ: <url>` (tchat individuel, tchat d'équipe, missions). La page est récupérée par le processus principal, convertie en texte markdown (titres, liens, listes) et injectée sous forme de message `WEB_CONTENT`.
  - Politique de confinement stricte : http/https uniquement, DNS résolu puis vérifié **avant** connexion (localhost, réseaux privés, métadonnées cloud et plages de test refusés — anti DNS-rebinding), 256 Ko / 20 s par page, 3 redirections, types textuels seulement, GET en lecture seule. Erreurs remontées à l'agent (`WEB_CONTENT impossible : …`) au lieu d'être inventées.
  - Test de bout en bout : lecture d'une page du serveur de test, injection du contenu, refus des cibles privées.
- **Rendu markdown dans les conversations** : titres, gras/italique, listes, citations, blocs de code (avec langage), liens cliquables — dans les tchats individuels et d'équipe, y compris pendant le streaming.
  - Moteur maison sans dépendance, sûr par construction : échappement du HTML **avant** toute interprétation, liste fermée de balises, liens limités à http/https/mailto avec `rel="noopener noreferrer"`, `javascript:` et `data:` affichés comme texte brut.
- Carte « Accès web » dans Paramètres → Skills (rappel de la politique).
- Nouveaux tests : `electron/web.test.ts` (SSRF, extraction HTML→markdown, fetch de bout en bout), `src/ui/markdown.test.ts` (sécurité XSS, rendu), + 2 scénarios `WEB_READ` e2e — **92 tests** au total.

## 0.5.1 - Correction du plantage SQL au premier message (chat solo)

- **Corrigé** : « no such column: a.connection_id » — l'injection du catalogue de skills interrogeait une colonne inexistante (`agents.connection_id`) et faisait échouer `chat:send`. La bascule est désormais un réglage global (`skills.enabled`, activé par défaut) avec une case « Proposer les skills aux agents » dans Paramètres → Skills.
- **Corrigé au passage** : les conversations **individuelles** n'exécutaient jamais les marqueurs d'action (`MSKILL:`, `MTOOL:`…) — seuls les tchats d'équipe et missions le faisaient. Le chat solo passe maintenant par la même boucle d'outils que les équipes (avec le bouton « Arrêter » opérationnel).
- Test de régression : premier message solo avec une skill sur disque — le catalogue est injecté, `MSKILL` renvoie le contenu, l'intro n'est pas dupliquée au second message.
- Retrait de la colonne `connections.skills_enabled` (jamais exposée dans l'interface).

## 0.5.0 - MCP, Skills et thème Claude

- **MCP (Model Context Protocol)** : nouveau client MCP standard (JSON-RPC 2.0 sur stdio, `electron/mcp.ts`). Les serveurs se déclarent dans `Paramètres → Serveurs MCP` avec le même format JSON que Claude Desktop / Cursor (`mcp-servers.json`), connectés au démarrage, et leurs outils sont annoncés à tous les agents (individuel, tchat d'équipe, missions). Un agent appelle un outil par une ligne `MTOOL: serveur::outil | {arguments JSON}` ; le résultat revient étiqueté `MCP_RESULT` dans le même tour. Confinement : outil forcément listé par son serveur, arguments plafonnés (256 Ko), réponses tronquées (32 Ko), arrêt propre des processus à la fermeture.
- **Skills (Claude, GPT/Codex, OpenHarness, projet)** : lecture du format standard `SKILL.md` (frontmatter YAML). Sources analysées : `~/.claude/skills`, `~/.codex/skills`, `~/.openharness/skills` et `.claude/skills` du projet. Le catalogue est injecté au premier message ; un agent charge une skill par une ligne `MSKILL: nom` et reçoit son contenu intégral (`SKILL_CONTENT`). Aperçu et liste dans `Paramètres → Skills`.
- **Thème Claude** : reproduction de l'interface claude.ai en sombre et en clair (accent terracotta `#d97757`, fonds charbon/avoine, titres serif, rayons doux). Sélecteur dans `Paramètres → Thème de l'interface`, mémorisé d'une session à l'autre (réglage `ui.theme`) ; le bouton sombre/clair de la barre latérale est conservé.
- Tests : 16 nouveaux tests — cycle MCP complet contre un vrai serveur stdio (initialisation, `tools/list`, `tools/call`, erreurs outil, arguments invalides, statuts, fichier de config) et découverture des skills (frontmatter, multi-sources, dédoublonnage, chargement, catalogue). Total : 70 tests.
- Documentation : `docs/MCP.md`, `docs/SKILLS.md`, `docs/THEMES.md`.

## 0.4.1 - Correction de l'ouverture de l'environnement virtuel

- **Corrigé** : les boutons « Ouvrir le bureau virtuel » / « Web » échouaient systématiquement — `vme:open` et `vme:files` cherchaient l'espace de travail en traitant l'identifiant de la *machine* comme celui d'une *équipe* (échec « Cette équipe n'a pas d'environnement virtuel »). La résolution du dossier passe désormais par une résolution directe machine → espace de travail (`machineWorkspace`).
- Les erreurs d'ouverture sont désormais affichées (vue Équipe et tchat d'équipe) au lieu d'être avalées silencieusement.
- Test de régression : `vme:open` régénère le bureau et `vme:files` liste l'espace par identifiant machine.

## 0.4.0 - Environnements virtuels d'équipe (PC virtuel) et build Android

- **Environnements virtuels** : chaque équipe peut se voir assigner un PC virtuel (`Paramètres → Environnements virtuels`) : un espace de travail isolé dans les données protégées de l'application (`userData/vm-environments/<id>`, avec `Desktop/`, `Documents/`, `Downloads/`), un bureau web dédié (`bureau.html`, généré sans ressource externe) ouvert dans une fenêtre Electron séparée, et un navigateur de machine dont la navigation est restreinte aux raccourcis http(s) configurés (session persistante `persist:vme-<id>` par machine).
- Les agents agissent dans la machine par marqueurs lignes complètes : `VM_LS`, `VM_READ`, `VM_WRITE` (512 Ko max, `\n`/`\t` échappés), `VM_MKDIR`, `VM_DELETE`, et `VM_RUN`/`VM_RUN_WAIT` derrière une bascule d'équipe dédiée (« Autoriser les commandes dans l'environnement virtuel ») ; résultats étiquetés (`VM_FILE_CONTENT`, `VM_WRITE_RESULT`, `VM_RUN_RESULT`…) renvoyés dans le même tour (3 tours, 8 actions/tour).
- Confinement identique aux dossiers assignés : chemins relatifs obligatoires, `..` toléré tant que la cible résolue (lexique + realpath, liens symboliques) reste dans la machine, programmes du PATH ou chemins internes uniquement, arguments hors machine refusés, pas d'interprétation shell ; les refus remontent comme texte étiqueté, jamais de contenu externe.
- Une machine n'appartient qu'à une équipe (assignation dans la carte Équipes, sélecteur + bascule commandes) ; la suppression d'une équipe détache sa machine (elle survit non assignée) et la suppression d'une machine assignée est refusée. Vue Équipe et tchat d'équipe affichent la machine et permettent d'ouvrir son bureau web.
- Badge d'activité `vm` (« travaille dans l'environnement virtuel… ») et introduction VM dans missions et tchats d'équipe ; stockage dans une nouvelle table `virtual_machines` + colonnes `teams.virtual_machine`/`teams.vm_allow_run` (migration automatique).
- Tests : 12 nouveaux tests (`electron/vm.test.ts`) couvrant le provisionnement, le confinement fichiers/commandes, la génération du bureau, le cycle de vie IPC (`vme:create/list/delete/open`) et l'usage réel par une mission (écriture dans la machine, refus de VM_RUN sans bascule, blocage de traversée).
- **Build Android** : la CI joint désormais les APKs de l'édition Android native (`mobile/`, Kotlin + Compose, debug + release) à la release GitHub, aux côtés des installateurs Windows et Linux (`npm run build:android`, job `OpenHarness-Android` du workflow de release).

## 0.1.0 - Initial workspace implementation

- Electron/React/TypeScript foundation and dark/light UI.
- SQLite persistence, encrypted provider secret storage, built-in/custom agents.
- Streaming individual chats and sequential team missions.
- Windows NSIS and Linux AppImage packaging configuration.

## 0.1.1 - Interface and connectors

- Component-based UI rewrite: sidebar, chat, team mission timeline, settings.
- Official Claude and OpenAI endpoints enforced in the main process; Custom remains user-configured.
- Removed the default Electron menu bar; added application icons for Windows/Linux.
- Per-conversation connection selection, connection test status, and generation stop.

## 0.1.2 - Settings fixes

- Fixed "Cannot read properties of null (reading 'reset')" when saving a connection: form reset now uses a ref instead of the detached event target.
- "Tester" on a saved connection now uses the stored encrypted key instead of a blank key, so the check no longer always fails with 401.
- Added the missing `connection_id` column to `conversations` (with automatic migration), which previously made the first message of a conversation fail; also fixed the mission events insert column count.
- Success confirmations in settings are now displayed as neutral notices instead of error styling.

## 0.1.3 - Streaming rendering

- Fixed the assistant answer appearing twice: the accumulated stream was never cleared and was rendered on top of the persisted message. The in-flight answer is now a single bubble that grows during streaming, then becomes the persisted message.
- Stream handling moved to refs so event handlers always target the active conversation; the realtime subscription is established once instead of on every conversation switch.

## 0.3.3 - Scroll corrigé, outils plus tolérants

- **Scroll réparé** : en fenêtre agrandie, le tchat d'équipe était clippé sans ascenseur (ligne de grille implicite qui s'étirait). Les rangées de la grille sont clampées (`minmax(0, 1fr)`) et le chat solo retrouve son auto-scroll (le ref de scroll pointe désormais sur un élément avec une boîte, pas un `display: contents`).
- **Chemins plus tolérants** : `..` est accepté tant que la cible résolue reste dans le dossier assigné (vérification lexicale + realpath). Les décorations autour des chemins (backticks, guillemets, puces markdown, gras) sont ignorées ; les marqueurs d'action enrobés dans du markdown (`- **WRITE**: \`fichier\` | contenu`) sont reconnus et dédoublonnés.
- **RUN plus tolérant** : commandes jusqu'à 2000 caractères (au lieu de 512), guillemets autorisés autour des chemins de fichiers (les quotes restent de la syntaxe shell, pas une infraction), `RUN` possible même quand la mission n'a aucun dossier assigné (programme du PATH), programmes relatifs `./outils/x.bat` résolus depuis le dossier de travail du RUN, et fin de phrase décorative tolérée (`RUN: node --version.`).

## 0.3.2 - Live agent activity

- The interface now shows what agents are doing in real time: a pulsing badge (`Alpha réfléchit…`, `Alpha lit les dossiers…`, `écrit un fichier…`, `crée un dossier…`, `supprime…`, `lance une application…`) attached to the streaming bubble in team chat, and a placeholder while the first agent warms up.
- Missions display the same badge next to the running status, fed by a dedicated `agent:activity` event (conversation id, mission id, agent id, state) emitted by the shared turn engine; `idle` clears the badge. The main process allowlist also gates emitted channels now, not just invoked ones.

## 0.3.1 - Team chat

- New shared team conversation: every agent of the roster answers in the same persisted thread, in order, each one seeing what the user and the previous agents said. The thread streams live in the interface, each bubble carries the name and icon of the agent that produced it, and the mention selector targets one agent instead of the whole team.
- Team threads appear in the sidebar history (distinct icon) and reopen with their full content. Team conversations are real rows in the database (`conversations.team_id`, `messages.agent_id`); the solo chat flow is untouched.
- Agents keep their folder capabilities during the chat: `READ`, `WRITE`, `MKDIR`, `DELETE` and `RUN`/`RUN_WAIT` are executed by the main process within the same rules as missions, and the internal tool-result messages are stored for the model but hidden from the thread.
- The turn engine (`runAgentTurn`) and the workspace instructions (`buildWorkspaceContext`) are now shared between missions and team chat; missions keep their own sequential hand-off view.
- Tests: team chat E2E suite (roster order, shared history, attribution of each bubble, READ cycle during a chat, refusal of `teamchat:send` on a solo conversation).

## 0.3.0 - Team workspace write access and application launching

- Folders assigned to a team can now be marked "Écriture" in Settings → Équipes; flagged entries are stored as `path [WRITABLE]` and decoded by `shared/workspace-flags.ts` (single source of truth for main process and renderer).
- During missions, agents can now emit full-line action markers: `WRITE: chemin | contenu` (512 KB max, 2 MB per turn, `\n`/`\t` escapes supported), `MKDIR: chemin` and `DELETE: chemin` (file or empty folder only) in folders flagged writable, and `RUN:` / `RUN_WAIT:` to launch applications when the new team-level toggle "Autoriser le lancement d'applications" is on.
- RUN resolves bare program names on the PATH or paths inside the assigned folders, passes arguments without shell interpolation, captures a bounded output snapshot, and `RUN_WAIT` reports the exit code (120 s max); arguments that look like out-of-root paths are refused.
- Write targets are anchored on their deepest existing ancestor, so a symlinked parent directory cannot smuggle a path out of the writable root; DELETE refuses the folder root and never recurses.
- The team view and mission context show per-folder capability flags; results come back to the agent as tagged tool lines (`FILE_CONTENT`, `WRITE_RESULT`, `MKDIR_RESULT`, `DELETE_RESULT`, `RUN_RESULT`) within the same turn (3 rounds, 6 actions per round).
- Tests: parsing of the new markers, write/delete/mkdir confinement (traversal, symlinks, read-only folders), RUN program/argument confinement and E2E missions covering write+mkdir, refusals without permissions, and an allowed RUN_WAIT execution.

## 0.2.1 - Assisted installer and interface language

- The Windows setup is now a real assisted installer: language selection dialog at startup (French/English, English fallback), license page with provider/mission notices, installation mode page (per-user default, per-machine with elevation), and a changeable installation directory.
- Branded NSIS header bitmap generated by `build/make-icons.py` from the app brand colors; `build/installer.nsh` included for future installer customization.
- The application UI is now bilingual (French/English): a language picker in Settings applies immediately, persists in the local SQLite `settings` table, and falls back to the OS language on first launch.
- New IPC channels `settings:get`/`settings:set` for durable per-installation preferences.

## 0.2.0 - Team workspace folders

- Teams can now be assigned local folders (native folder picker, chips with remove buttons in Settings → Équipes).
- During missions, each agent receives the folder listing in its context and can request a file with a `READ: <fichier>` line; the main process resolves it and feeds the content back within the same turn (up to 3 rounds, 5 files per round).
- File access is strictly read-only and confined: relative paths only, `..` and absolute paths rejected, symlinks resolved against the real path of each assigned folder (escapes refused), binaries and files over 64 KB refused.
- New IPC channels `team:pickFolder`, `workspace:list`, `workspace:read`; mission conversations and the team view show the assigned folders.
- Tests: path confinement (traversal, absolute paths, symlinks, multi-root), READ parsing, and an end-to-end mission with a scripted SSE provider proving the content reaches the agent and escapes are refused.
