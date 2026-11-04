# MCP (Model Context Protocol) dans OpenHarness

OpenHarness parle le **MCP standard** (JSON-RPC 2.0 sur stdio) : n'importe quel
serveur MCP compatible Claude Desktop / Cursor / Codex peut être connecté, et
ses outils deviennent disponibles à **tous les agents** (individuel, tchat
d'équipe, missions multi-agents).

## Ajouter un serveur

**Paramètres → Serveurs MCP** : donnez un nom et la configuration JSON —
exactement la même forme que `claude_desktop_config.json` :

```json
{
  "command": "npx",
  "args": ["-y", "@modelcontextprotocol/server-filesystem", "C:\\projets"],
  "env": { "MY_TOKEN": "..." },
  "cwd": "C:\\projets"
}
```

La configuration est enregistrée dans `~/.openharness/mcp-servers.json`
(`{"mcpServers": { "<nom>": … }}`). Vous pouvez aussi y écrire directement
(puis redémarrer l'application ou cliquer « Connecter »).

## Ce que les agents peuvent faire

Au premier message d'une conversation, chaque agent reçoit le catalogue des
outils MCP connectés (nom, description, arguments). Il appelle un outil avec
une ligne complète dans sa réponse :

```
MTOOL: filesystem::read_file | {"path": "notes.txt"}
```

Le résultat arrive en retour dans la même conversation (`MCP_RESULT …`), ce qui
permet aux agents d'enchaîner plusieurs appels dans un même tour (3 rounds max).

## Confinement

- Un outil **doit** avoir été listé par son serveur (`tools/list`) : impossible
  d'appeler un outil inventé.
- Les arguments sont plafonnés (256 Ko), les réponses tronquées (32 Ko).
- Toute la communication passe par le processus principal ; le renderer ne
  parle jamais au serveur directement.
- Les processus MCP sont arrêtés proprement à la fermeture de l'application.
