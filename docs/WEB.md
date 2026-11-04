# Accès web dans OpenHarness

Tous les agents (tchats individuels, tchats d'équipe, missions) peuvent lire
des pages web avec un marqueur d'action plein-ligne :

```
WEB_READ: https://exemple.org/article
```

Le contenu textuel de la page arrive dans la conversation sous la forme d'un
message étiqueté `WEB_CONTENT` (même mécanique que `MTOOL` et `MSKILL`).

## Ce que l'agent reçoit

La page est convertie en texte proche du markdown : titre de la page, titres
(`#`, `##`…), paragraphes, liens conservés sous forme `[texte](url)`, listes,
alternative textuelle des images. Les `<script>`, `<style>`, iframes et
commentaires sont retirés. Le rendu final est tronqué à 12 000 caractères.

## Politique de sécurité (non configurable)

OpenHarness effectue lui-même la requête — le modèle n'a jamais accès au
réseau directement, et la lecture est **en lecture seule** (GET uniquement) :

| Garde | Valeur |
|---|---|
| Schémas | `http:` et `https:` uniquement (pas de `file:`, `data:`, `ftp:`) |
| Identifiants dans l'URL | refusés (`user:pass@…`) |
| Réseaux privés | refusés (localhost, 10/8, 172.16/12, 192.168/16, 169.254/16 incl. métadonnées cloud, 100.64/10, CGNAT, plages de test, IPv6 ULA/link-local/multicast) |
| Vérification | DNS résolu **avant** connexion et chaque adresse vérifiée (anti rebinding) |
| Redirections | 3 maximum, même politique à chaque saut |
| Taille | 256 Ko remis au modèle (4 Mo max décodés) |
| Délai | 20 s par page, toutes redirections incluses |
| Types | textuels uniquement (`text/*`, JSON, XML…) — binaires refusés |

Une erreur (`HTTP 404`, DNS, refus politique…) remonte à l'agent dans le
message `WEB_CONTENT impossible : …` : il peut en informer l'utilisateur au
lieu d'inventer un contenu.

## Interface

La carte **Paramètres → Skills** rappelle la politique (rappel visuel ; la
lecture web contrainte est toujours active). Les conversations affichent les
réponses des agents en **markdown rendu** (titres, listes, code, liens) — le
moteur de rendu est sans dépendance et échappe tout le HTML brut : le contenu
d'une page web ne peut jamais exécuter de script dans OpenHarness.

## Limites volontaires

- Pas de recherche web : l'agent doit connaître l'URL (fournie par
  l'utilisateur ou par une skill).
- Pas de cookies, pas de JavaScript : certaines pages (SPA) renvoient un
  squelette HTML vide.
- Un seul `GET` par marqueur ; les formulaires et connexions ne sont pas
  couverts.
