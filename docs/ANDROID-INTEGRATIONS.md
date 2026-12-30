# Intégrations natives Android (Google Agenda, Gmail)

L’app Android connecte directement Google Agenda et Gmail avec OAuth 2.0 et PKCE.
Aucun serveur MCP, aucun terminal et aucun secret codé en dur ne sont nécessaires.
Les outils sont exposés à l’agent avec le système existant `MTOOL` :

| Intégration | Outils |
| --- | --- |
| Google Agenda | `list_events`, `search_events`, `create_event` |
| Gmail (Google) | `inbox`, `search`, `read`, `send` |

`send` refuse d’envoyer sans `"confirm": true`. La consigne système demande à
l’agent d’afficher d’abord le destinataire, l’objet et le corps, puis de
demander la confirmation à l’utilisateur.

## Ce que thefire doit créer côté Google (une seule fois)

1. Ouvrir la **Google Cloud Console** : <https://console.cloud.google.com/>.
2. Créer ou choisir un projet (par exemple `OpenHarness`).
3. **APIs & Services → Library** : activer
   - **Google Calendar API**
   - **Gmail API**
4. **APIs & Services → OAuth consent screen** :
   - Type d’utilisateur : **External** (ou **Internal** avec un compte Google Workspace).
   - Renseigner le nom de l’application, l’e-mail de support et l’e-mail du développeur.
   - **Scopes** : ajouter
     - `https://www.googleapis.com/auth/calendar.events`
     - `https://www.googleapis.com/auth/gmail.readonly`
     - `https://www.googleapis.com/auth/gmail.send`
     - `openid` et `email` (scopes de base, pour afficher l’adresse du compte connecté)
   - En mode **Testing**, ajouter l’adresse Gmail de thefire dans **Test users**.
     Attention : Google fait expirer les jetons de rafraîchissement des applications
     en mode Testing au bout de 7 jours. Pour un usage personnel durable, passer
     **Publishing status** à **In production** (l’écran « Google n’a pas vérifié
     cette application » s’affiche alors : **Advanced → Go to …**).
5. **APIs & Services → Credentials → Create credentials → OAuth client ID** :
   - Application type : **Desktop app** (« Application de bureau »).
   - Nom : par exemple `OpenHarness Android`.
   - Copier le **Client ID** et le **Client secret**.

Ne pas créer un client de type « Android » : son URI de redirection dépend de
l’identifiant et doit être connu à la compilation. Le client « Desktop app »
accepte le retour loopback `http://127.0.0.1:<port>/oauth2redirect` utilisé par
l’app, ce qui permet de saisir les identifiants directement dans le téléphone.

## Connexion dans l’app (sans terminal)

1. Ouvrir **Paramètres → Intégrations**.
2. Coller le **Client ID OAuth Google** et le **Client secret OAuth Google**.
3. Toucher **Connecter** à côté de **Google Agenda** ou **Gmail (Google)**.
4. Le navigateur s’ouvre sur l’écran de consentement Google. Accepter les
   autorisations demandées.
5. Le navigateur affiche « Connexion autorisée ». Revenir dans OpenHarness :
   la carte passe à **Connecté** avec l’adresse du compte.

Le Client secret, le jeton d’accès et le jeton de rafraîchissement sont chiffrés
par Android Keystore (AES/GCM) et rangés dans la colonne secrète de l’intégration.
Ils ne sont jamais renvoyés à l’interface ni envoyés dans le prompt. Le jeton
d’accès est rafraîchi automatiquement. **Déconnecter** supprime l’intégration et
révoque le jeton auprès de Google.

## Préremplir les identifiants dans les builds (optionnel)

Pour que l’utilisateur n’ait rien à coller, deux secrets GitHub Actions peuvent
être ajoutés dans **Settings → Secrets and variables → Actions** du dépôt :

- `GOOGLE_OAUTH_CLIENT_ID`
- `GOOGLE_OAUTH_CLIENT_SECRET`

Les workflows Android les transmettent à Gradle, qui les met dans `BuildConfig`
et préremplit les champs de l’écran Intégrations. En local :

```bash
cd mobile
GOOGLE_OAUTH_CLIENT_ID=… GOOGLE_OAUTH_CLIENT_SECRET=… ./gradlew assembleRelease
```

Un client OAuth « Desktop app » n’a pas de secret confidentiel au sens de Google
(il est embarqué dans toute app installée) : le risque reste limité aux scopes
accordés par l’utilisateur qui se connecte.

## Erreurs fréquentes

- **redirect_uri_mismatch** : le client créé n’est pas de type « Desktop app ».
- **invalid_client** : Client ID ou Client secret incorrect.
- **access_denied** : l’utilisateur a refusé l’écran de consentement.
- **invalid_grant** au bout de 7 jours : application encore en mode Testing ;
  reconnecter ou passer en Production.
- **Accès Google refusé (403)** : une API (Calendar ou Gmail) n’est pas activée
  dans le projet Google Cloud.
