/**
 * In-memory stand-in for the Rust shell.
 *
 * Every command name matches the Tauri command it replaces. Data lives only in
 * the page: reloading the window resets it. Settings survive in localStorage so
 * the language and agent choices behave like the real application.
 */

import type {
  Agent,
  Automation,
  AutomationDraft,
  AutomationRun,
  ChatEvent,
  Connection,
  ConnectionDraft,
  Conversation,
  McpServer,
  Message,
  Mission,
  MissionEvent,
  Skill,
  SkillBody,
  Team,
  TeamChatThread,
  TeamDraft,
  Unsubscribe
} from './types';

const SETTINGS_PREFIX = 'openharness:';

const AGENTS: Agent[] = [
  { id: 'assistant', name: 'Assistant', description: 'Assistance générale et organisation.', icon: 'sparkles', tools: [] },
  { id: 'developer', name: 'Developer', description: 'Développement logiciel et débogage.', icon: 'code', tools: ['read_files'] },
  { id: 'reviewer', name: 'Code Reviewer', description: 'Analyse critique et recommandations de code.', icon: 'search', tools: ['read_files'] },
  { id: 'tester', name: 'Tester', description: 'Stratégie de tests et analyse des erreurs.', icon: 'check', tools: [] },
  { id: 'researcher', name: 'Researcher', description: 'Recherche et synthèse documentaire.', icon: 'globe', tools: [] },
  { id: 'writer', name: 'Writer', description: 'Rédaction et documentation.', icon: 'edit', tools: [] },
  { id: 'security', name: 'Security', description: 'Analyse de risques et sécurité.', icon: 'shield', tools: ['read_files'] },
  { id: 'architect', name: 'Architect', description: 'Architecture et planification logicielle.', icon: 'layers', tools: [] },
  { id: 'analyst', name: 'Analyst', description: 'Analyse de données et documents.', icon: 'chart', tools: [] },
  { id: 'automation', name: 'Automation', description: 'Scripts et workflows contrôlés.', icon: 'workflow', tools: [] }
];

let connections: Connection[] = [
  { id: 'demo-claude', name: 'Claude (démo)', type: 'claude', model: 'claude-sonnet-4-5', baseUrl: null }
];

const conversations: Conversation[] = [];
const messagesByConversation = new Map<string, Message[]>();
const cancelled = new Set<string>();
const cancelledMissions = new Set<string>();
const listeners = new Set<(event: ChatEvent) => void>();

const DEMO_ANSWER = [
  'Voici une réponse de démonstration. Elle arrive par petits morceaux, comme le flux d’un vrai fournisseur.',
  '',
  'Exemple de bloc de code :',
  '',
  '```rust',
  'fn main() {',
  '    println!("Bonjour depuis OpenHarness");',
  '}',
  '```',
  '',
  'Dans Tauri, cette interface parle au cœur Rust. Ici, elle utilise un adaptateur de démonstration : aucune requête réseau n’est envoyée.'
].join('\n');

/* ---------------------------------- seeds --------------------------------- */

let teams: Team[] = [
  {
    id: 'team-studio',
    name: 'Studio Rust',
    agentIds: ['developer', 'reviewer'],
    folders: [{ path: '/home/utilisateur/projets/openharness', writable: true }],
    allowRun: false,
    createdAt: new Date(Date.now() - 86400000 * 4).toISOString()
  },
  {
    id: 'team-veille',
    name: 'Veille produit',
    agentIds: ['researcher', 'writer', 'analyst'],
    folders: [{ path: '/home/utilisateur/docs', writable: false }],
    allowRun: true,
    createdAt: new Date(Date.now() - 86400000 * 2).toISOString()
  }
];

const missions: Mission[] = [
  {
    id: 'mission-demo',
    teamId: 'team-studio',
    title: 'Passer le module providers en revue',
    status: 'done',
    result: 'Revue terminée : deux cas limites signalés, aucun blocage.',
    createdAt: new Date(Date.now() - 3600000 * 5).toISOString()
  }
];

const missionEvents: MissionEvent[] = [
  {
    id: 'ev-demo-1',
    missionId: 'mission-demo',
    agentId: 'developer',
    content: 'Lecture de providers.rs et de ses tests.',
    createdAt: new Date(Date.now() - 3600000 * 5).toISOString()
  },
  {
    id: 'ev-demo-2',
    missionId: 'mission-demo',
    agentId: 'reviewer',
    content: 'Revue du diff proposé, deux cas limites relevés.',
    createdAt: new Date(Date.now() - 3600000 * 4.8).toISOString()
  }
];

const threads: TeamChatThread[] = [
  {
    id: 'thread-demo',
    teamId: 'team-studio',
    title: 'Fil d’équipe — Studio Rust',
    createdAt: new Date(Date.now() - 3600000 * 26).toISOString()
  }
];
const threadMessages = new Map<string, Message[]>([
  [
    'thread-demo',
    [
      {
        id: 'th-1',
        role: 'user',
        content: 'Où en est la migration des providers ?',
        createdAt: new Date(Date.now() - 3600000 * 25).toISOString()
      },
      {
        id: 'th-2',
        role: 'assistant',
        content: 'Le module Rust compile et les tests SSE passent. Il reste le transport WebSocket du navigateur.',
        createdAt: new Date(Date.now() - 3600000 * 24.9).toISOString()
      }
    ]
  ]
]);

function nextRun(kind: 'hourly' | 'daily' | 'interval', value?: string | number): string {
  const now = new Date();
  if (kind === 'hourly') {
    now.setMinutes(0, 0, 0);
    now.setHours(now.getHours() + 1);
    return now.toISOString();
  }
  if (kind === 'interval') {
    const minutes = typeof value === 'number' ? value : Number(value ?? 60) || 60;
    return new Date(now.getTime() + minutes * 60000).toISOString();
  }
  const [hours, minutes] = String(value ?? '09:00').split(':').map((part) => Number(part) || 0);
  const target = new Date(now);
  target.setHours(hours, minutes, 0, 0);
  if (target.getTime() <= now.getTime()) {
    target.setDate(target.getDate() + 1);
  }
  return target.toISOString();
}

let automations: Automation[] = [
  {
    id: 'auto-revue',
    title: 'Revue quotidienne du dépôt',
    agentId: 'reviewer',
    connectionId: 'demo-claude',
    prompt: 'Relis les modifications de la veille et signale les régressions.',
    projectPath: '/home/utilisateur/projets/openharness',
    schedule: { kind: 'daily', value: '08:30' },
    enabled: true,
    nextRunAt: nextRun('daily', '08:30'),
    lastRunAt: new Date(Date.now() - 3600000 * 12).toISOString()
  },
  {
    id: 'auto-veille',
    title: 'Veille fournisseurs',
    agentId: 'researcher',
    connectionId: 'demo-claude',
    prompt: 'Cherche les nouveautés des API Anthropic et OpenAI.',
    projectPath: null,
    schedule: { kind: 'hourly' },
    enabled: false,
    nextRunAt: nextRun('hourly'),
    lastRunAt: null
  },
  {
    id: 'auto-tests',
    title: 'Vérifier les tests toutes les 30 minutes',
    agentId: 'tester',
    connectionId: 'demo-claude',
    prompt: 'Lance cargo test et résume les échecs.',
    projectPath: '/home/utilisateur/projets/openharness',
    schedule: { kind: 'interval', value: 30 },
    enabled: true,
    nextRunAt: nextRun('interval', 30),
    lastRunAt: new Date(Date.now() - 1800000).toISOString()
  }
];

const automationRuns: AutomationRun[] = [
  {
    id: 'run-1',
    automationId: 'auto-revue',
    status: 'done',
    message: 'Aucune régression détectée sur les 4 fichiers modifiés.',
    startedAt: new Date(Date.now() - 3600000 * 12).toISOString(),
    finishedAt: new Date(Date.now() - 3600000 * 11.9).toISOString()
  },
  {
    id: 'run-2',
    automationId: 'auto-tests',
    status: 'failed',
    message: 'cargo test : 1 test en échec (sse::tests::handles_crlf).',
    startedAt: new Date(Date.now() - 1800000).toISOString(),
    finishedAt: new Date(Date.now() - 1790000).toISOString()
  }
];

let mcpServers: McpServer[] = [
  {
    name: 'filesystem',
    transport: 'stdio',
    command: 'npx',
    args: ['-y', '@modelcontextprotocol/server-filesystem', '/home/utilisateur'],
    status: 'connected',
    error: null,
    tools: ['read_file', 'write_file', 'list_directory', 'search_files']
  },
  {
    name: 'veille-web',
    transport: 'http',
    url: 'https://mcp.exemple.dev/sse',
    status: 'disconnected',
    error: null,
    tools: []
  }
];

const SKILLS: Skill[] = [
  { name: 'revue-de-code', description: 'Grille de revue : bugs, risques, régressions.', source: 'projet' },
  { name: 'redaction-fr', description: 'Ton et formats de rédaction française.', source: 'utilisateur' }
];

const SKILL_BODIES: Record<string, SkillBody> = {
  'revue-de-code': {
    name: 'revue-de-code',
    description: 'Grille de revue : bugs, risques, régressions.',
    source: 'projet',
    body: [
      '# Revue de code',
      '',
      '## Ordre de lecture',
      '1. Comportement visible cassé.',
      '2. Risque de sécurité ou de perte de données.',
      '3. Régression de performance mesurable.',
      '4. Style, seulement ensuite.',
      '',
      '## Règle',
      'Chaque remarque cite le fichier et la ligne, et propose une correction.'
    ].join('\n')
  },
  'redaction-fr': {
    name: 'redaction-fr',
    description: 'Ton et formats de rédaction française.',
    source: 'utilisateur',
    body: [
      '# Rédaction française',
      '',
      'Phrases courtes, voix active, un idée par phrase.',
      'Pas de jargon sans définition.',
      'Les titres restent descriptifs.'
    ].join('\n')
  }
};

/* --------------------------------- helpers -------------------------------- */

function newId(prefix: string): string {
  return `${prefix}-${Math.random().toString(36).slice(2, 10)}`;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => window.setTimeout(resolve, ms));
}

function emit(event: ChatEvent): void {
  for (const listener of listeners) {
    listener(event);
  }
}

/** Word-sized chunks so the streaming answer stays readable. */
function chunks(text: string): string[] {
  const out: string[] = [];
  for (const word of text.split(/(?=\s)/)) {
    if (word.length <= 12) {
      out.push(word);
      continue;
    }
    for (let index = 0; index < word.length; index += 12) {
      out.push(word.slice(index, index + 12));
    }
  }
  return out;
}

function findConversation(id: string): Conversation {
  const conversation = conversations.find((item) => item.id === id);
  if (!conversation) {
    throw new Error('Conversation introuvable.');
  }
  return conversation;
}

function findTeam(id: string): Team {
  const team = teams.find((item) => item.id === id);
  if (!team) {
    throw new Error('Équipe introuvable.');
  }
  return team;
}

function copy<T>(value: T): T {
  return JSON.parse(JSON.stringify(value)) as T;
}

export function onChatEvent(handler: (event: ChatEvent) => void): Unsubscribe {
  listeners.add(handler);
  return () => {
    listeners.delete(handler);
  };
}

function setting(key: string): string | null {
  try {
    return window.localStorage.getItem(SETTINGS_PREFIX + key);
  } catch {
    return null;
  }
}

function storeSetting(key: string, value: string): void {
  try {
    window.localStorage.setItem(SETTINGS_PREFIX + key, value);
  } catch {
    // Private mode: the choice simply does not persist.
  }
}

async function sendChat(conversationId: string, _connectionId: string, content: string): Promise<void> {
  const history = messagesByConversation.get(conversationId) ?? [];
  history.push({
    id: newId('msg'),
    role: 'user',
    content,
    createdAt: new Date().toISOString()
  });
  messagesByConversation.set(conversationId, history);
  cancelled.delete(conversationId);

  emit({ kind: 'thinking', conversationId, text: 'Je regarde le projet…' });
  await sleep(240);
  if (cancelled.has(conversationId)) {
    return;
  }

  emit({ kind: 'tool', conversationId, name: 'list_dir', state: 'running' });
  await sleep(320);
  if (cancelled.has(conversationId)) {
    return;
  }
  emit({
    kind: 'tool',
    conversationId,
    name: 'list_dir',
    state: 'done',
    output: 'src/\nCargo.toml\nREADME.md'
  });

  let streamed = '';
  for (const chunk of chunks(DEMO_ANSWER)) {
    if (cancelled.has(conversationId)) {
      break;
    }
    streamed += chunk;
    emit({ kind: 'delta', conversationId, text: chunk });
    await sleep(16);
  }

  if (streamed) {
    history.push({
      id: newId('msg'),
      role: 'assistant',
      content: streamed,
      createdAt: new Date().toISOString(),
      toolCalls: [{ name: 'list_dir' }]
    });
    messagesByConversation.set(conversationId, history);
  }
  emit({
    kind: 'done',
    conversationId,
    text: streamed,
    usage: { input: 48, output: 132, total: 180, estimated: true }
  });
}

/** Simulate a sequential mission: one step per agent, then `mission:done`. */
function runMission(mission: Mission, task: string): void {
  const team = teams.find((item) => item.id === mission.teamId);
  const agentIds = team && team.agentIds.length > 0 ? team.agentIds : ['assistant'];
  void (async () => {
    let previous = '';
    for (const agentId of agentIds) {
      if (cancelledMissions.has(mission.id)) {
        return;
      }
      const content = previous
        ? `Reprend le travail de ${previous} : ${task.slice(0, 80)}`
        : `Démarre la mission : ${task.slice(0, 80)}`;
      missionEvents.push({
        id: newId('ev'),
        missionId: mission.id,
        agentId,
        content,
        createdAt: new Date().toISOString()
      });
      emit({ kind: 'mission', missionId: mission.id, agentId, content });
      await sleep(900);
      previous = agentId;
    }
    if (cancelledMissions.has(mission.id)) {
      return;
    }
    mission.status = 'done';
    mission.result = 'Mission de démonstration terminée sans erreur.';
    emit({ kind: 'missionDone', missionId: mission.id, status: 'done' });
  })();
}

/** Dispatcher used by `api.ts` when no Tauri runtime is present. */
export async function call(command: string, args?: Record<string, unknown>): Promise<unknown> {
  const argument = <T>(key: string): T | undefined => args?.[key] as T | undefined;

  switch (command) {
    case 'init_app':
      return { version: '0.1.0 — démonstration' };

    case 'get_setting':
      return setting(argument<string>('key') ?? '');

    case 'set_setting':
      storeSetting(argument<string>('key') ?? '', argument<string>('value') ?? '');
      return null;

    case 'list_connections':
      return copy(connections);

    case 'save_connection': {
      const draft = argument<ConnectionDraft>('connection');
      if (!draft) {
        throw new Error('Connexion manquante.');
      }
      if (!draft.name.trim() || !draft.model.trim()) {
        throw new Error('Nom et modèle sont requis.');
      }
      if (draft.type === 'custom' && !draft.baseUrl?.trim()) {
        throw new Error('Base URL requise pour une API personnalisée.');
      }
      const saved: Connection = {
        id: draft.id || newId('conn'),
        name: draft.name.trim(),
        type: draft.type,
        model: draft.model.trim(),
        baseUrl: draft.type === 'custom' ? draft.baseUrl?.trim() ?? null : null
      };
      const index = connections.findIndex((item) => item.id === saved.id);
      if (index >= 0) {
        connections[index] = saved;
      } else {
        connections = [...connections, saved];
      }
      return copy(saved);
    }

    case 'delete_connection': {
      const id = argument<string>('id');
      connections = connections.filter((item) => item.id !== id);
      return null;
    }

    case 'test_connection': {
      const draft = argument<ConnectionDraft>('connection');
      if (!draft) {
        throw new Error('Connexion manquante.');
      }
      await sleep(420);
      if (draft.type === 'custom' && !draft.baseUrl?.trim()) {
        throw new Error('Base URL manquante.');
      }
      return null;
    }

    case 'list_agents':
      return copy(AGENTS);

    case 'save_agent':
      return copy(argument<Agent>('agent'));

    case 'delete_agent':
      return null;

    case 'create_conversation': {
      const conversation: Conversation = {
        id: newId('conv'),
        title: argument<string>('title') ?? 'Nouvelle conversation',
        agentId: argument<string | null>('agentId') ?? null,
        connectionId: argument<string | null>('connectionId') ?? null,
        projectPath: null,
        createdAt: new Date().toISOString()
      };
      conversations.unshift(conversation);
      messagesByConversation.set(conversation.id, []);
      return copy(conversation);
    }

    case 'list_conversations':
      return copy(conversations);

    case 'conversation_messages':
      return copy(messagesByConversation.get(argument<string>('id') ?? '') ?? []);

    case 'rename_conversation': {
      const conversation = findConversation(argument<string>('id') ?? '');
      conversation.title = argument<string>('title') ?? conversation.title;
      return null;
    }

    case 'delete_conversation': {
      const id = argument<string>('id') ?? '';
      const index = conversations.findIndex((item) => item.id === id);
      if (index >= 0) {
        conversations.splice(index, 1);
      }
      messagesByConversation.delete(id);
      return null;
    }

    case 'set_conversation_project': {
      const conversation = findConversation(argument<string>('id') ?? '');
      conversation.projectPath = argument<string | null>('path') ?? null;
      return null;
    }

    case 'pick_project_folder':
      return '/home/utilisateur/projets/openharness';

    case 'list_checkpoints':
      return [];

    case 'revert_checkpoint':
      return 0;

    case 'send_chat':
      await sendChat(
        argument<string>('conversationId') ?? '',
        argument<string>('connectionId') ?? '',
        argument<string>('content') ?? ''
      );
      return null;

    case 'stop_chat': {
      cancelled.add(argument<string>('conversationId') ?? '');
      return null;
    }

    /* -------------------------------- teams -------------------------------- */

    case 'list_teams':
      return copy(teams);

    case 'save_team': {
      const draft = argument<TeamDraft>('team');
      if (!draft) {
        throw new Error('Équipe manquante.');
      }
      if (!draft.name.trim()) {
        throw new Error('Le nom de l’équipe est requis.');
      }
      if (draft.agentIds.length === 0) {
        throw new Error('Sélectionnez au moins un agent.');
      }
      const saved: Team = {
        id: draft.id || newId('team'),
        name: draft.name.trim(),
        agentIds: [...draft.agentIds],
        folders: copy(draft.folders),
        allowRun: draft.allowRun,
        createdAt: new Date().toISOString()
      };
      const index = teams.findIndex((item) => item.id === saved.id);
      if (index >= 0) {
        saved.createdAt = teams[index].createdAt;
        teams[index] = saved;
      } else {
        teams = [...teams, saved];
      }
      return copy(saved);
    }

    case 'delete_team': {
      const id = argument<string>('id') ?? '';
      teams = teams.filter((item) => item.id !== id);
      return null;
    }

    case 'start_mission': {
      const teamId = argument<string>('teamId') ?? '';
      findTeam(teamId);
      const mission: Mission = {
        id: newId('mission'),
        teamId,
        title: argument<string>('title') ?? 'Mission',
        status: 'running',
        result: null,
        createdAt: new Date().toISOString()
      };
      missions.unshift(mission);
      runMission(mission, argument<string>('task') ?? '');
      return copy(mission);
    }

    case 'stop_mission': {
      const id = argument<string>('missionId') ?? '';
      cancelledMissions.add(id);
      const mission = missions.find((item) => item.id === id);
      if (mission) {
        mission.status = 'cancelled';
      }
      emit({ kind: 'missionDone', missionId: id, status: 'cancelled' });
      return null;
    }

    case 'list_missions':
      return copy(missions.filter((mission) => mission.teamId === argument<string>('teamId')));

    case 'mission_events':
      return copy(
        missionEvents.filter((event) => event.missionId === argument<string>('missionId'))
      );

    case 'teamchat_create': {
      const teamId = argument<string>('teamId') ?? '';
      const team = findTeam(teamId);
      const thread: TeamChatThread = {
        id: newId('thread'),
        teamId,
        title: `Fil d’équipe — ${team.name}`,
        createdAt: new Date().toISOString()
      };
      threads.push(thread);
      threadMessages.set(thread.id, []);
      return copy(thread);
    }

    case 'teamchat_list':
      return copy(threads.filter((thread) => thread.teamId === argument<string>('teamId')));

    case 'teamchat_messages':
      return copy(threadMessages.get(argument<string>('threadId') ?? '') ?? []);

    case 'teamchat_send': {
      const threadId = argument<string>('threadId') ?? '';
      const text = (argument<string>('message') ?? '').trim();
      if (!text) {
        throw new Error('Message vide.');
      }
      const history = threadMessages.get(threadId) ?? [];
      history.push({
        id: newId('msg'),
        role: 'user',
        content: text,
        createdAt: new Date().toISOString()
      });
      threadMessages.set(threadId, history);
      const thread = threads.find((item) => item.id === threadId);
      const team = thread ? teams.find((item) => item.id === thread.teamId) : undefined;
      const respondent = team && team.agentIds.length > 0 ? team.agentIds[0] : 'assistant';
      const answer = `Réponse de démonstration de ${respondent} : je prends note de « ${text.slice(0, 60)} ».`;
      history.push({
        id: newId('msg'),
        role: 'assistant',
        content: answer,
        createdAt: new Date().toISOString()
      });
      emit({ kind: 'teamchatTurn', threadId, agentId: respondent, text: answer });
      return null;
    }

    case 'teamchat_stop':
      return null;

    /* --------------------------- virtual machines -------------------------- */

    case 'vme_create':
      return { id: newId('vm'), name: argument<string>('name') ?? 'Machine' };

    case 'vme_list':
      return [];

    case 'vme_delete':
      return null;

    case 'vme_files':
      return [];

    /* --------------------------------- mcp --------------------------------- */

    case 'mcp_list':
      return copy(mcpServers);

    case 'mcp_status':
      return copy(mcpServers);

    case 'mcp_save': {
      const server = argument<McpServer>('server');
      if (!server?.name?.trim()) {
        throw new Error('Le nom du serveur est requis.');
      }
      if (server.transport === 'stdio' && !server.command?.trim()) {
        throw new Error('La commande est requise pour un serveur stdio.');
      }
      if (server.transport === 'http' && !server.url?.trim()) {
        throw new Error('L’URL est requise pour un serveur HTTP.');
      }
      const saved: McpServer = {
        ...copy(server),
        name: server.name.trim(),
        status: server.status === 'connected' ? 'connected' : 'disconnected',
        error: null,
        tools: server.tools ?? []
      };
      const index = mcpServers.findIndex((item) => item.name === saved.name);
      if (index >= 0) {
        mcpServers[index] = saved;
      } else {
        mcpServers = [...mcpServers, saved];
      }
      return copy(saved);
    }

    case 'mcp_delete': {
      const name = argument<string>('name') ?? '';
      mcpServers = mcpServers.filter((item) => item.name !== name);
      return null;
    }

    case 'mcp_connect': {
      const name = argument<string>('name') ?? '';
      const server = mcpServers.find((item) => item.name === name);
      if (!server) {
        throw new Error('Serveur introuvable.');
      }
      await sleep(500);
      server.status = 'connected';
      server.error = null;
      server.tools = ['search', 'read_document'];
      return copy(server);
    }

    case 'mcp_disconnect': {
      const name = argument<string>('name') ?? '';
      const server = mcpServers.find((item) => item.name === name);
      if (server) {
        server.status = 'disconnected';
        server.tools = [];
      }
      return null;
    }

    /* -------------------------------- skills ------------------------------- */

    case 'skills_list':
      return copy(SKILLS);

    case 'skills_reload':
      return copy(SKILLS);

    case 'skills_read': {
      const name = argument<string>('name') ?? '';
      const skill = SKILL_BODIES[name];
      if (!skill) {
        throw new Error('Compétence introuvable.');
      }
      return copy(skill);
    }

    /* ------------------------------ web search ----------------------------- */

    case 'search_config':
      return { provider: 'duckduckgo', hasKey: false };

    case 'search_save':
      return null;

    case 'search_test':
      await sleep(350);
      return null;

    /* ------------------------------ automations ---------------------------- */

    case 'automations_list':
      return copy(automations);

    case 'automations_save': {
      const draft = argument<AutomationDraft>('automation');
      if (!draft) {
        throw new Error('Automatisation manquante.');
      }
      if (!draft.title.trim() || !draft.prompt.trim()) {
        throw new Error('Titre et consigne sont requis.');
      }
      if (draft.schedule.kind === 'daily' && !/^\d{2}:\d{2}$/.test(String(draft.schedule.value ?? ''))) {
        throw new Error('Heure attendue au format HH:MM.');
      }
      const saved: Automation = {
        id: draft.id || newId('auto'),
        title: draft.title.trim(),
        agentId: draft.agentId,
        connectionId: draft.connectionId,
        prompt: draft.prompt.trim(),
        projectPath: draft.projectPath,
        schedule: { ...draft.schedule },
        enabled: draft.enabled,
        nextRunAt: nextRun(draft.schedule.kind, draft.schedule.value),
        lastRunAt: null
      };
      const index = automations.findIndex((item) => item.id === saved.id);
      if (index >= 0) {
        automations[index] = {
          ...automations[index],
          ...saved,
          nextRunAt: automations[index].nextRunAt
        };
      } else {
        automations = [...automations, saved];
      }
      return copy(saved);
    }

    case 'automations_delete': {
      const id = argument<string>('id') ?? '';
      automations = automations.filter((item) => item.id !== id);
      return null;
    }

    case 'automations_runs':
      return copy(
        automationRuns
          .filter((run) => run.automationId === argument<string>('id'))
          .sort((left, right) => right.startedAt.localeCompare(left.startedAt))
      );

    case 'automations_run': {
      const id = argument<string>('id') ?? '';
      const automation = automations.find((item) => item.id === id);
      if (!automation) {
        throw new Error('Automatisation introuvable.');
      }
      const run: AutomationRun = {
        id: newId('run'),
        automationId: id,
        status: 'running',
        message: 'Exécution en cours…',
        startedAt: new Date().toISOString(),
        finishedAt: null
      };
      automationRuns.push(run);
      void (async () => {
        await sleep(900);
        run.status = 'done';
        run.message = 'Exécution de démonstration terminée.';
        run.finishedAt = new Date().toISOString();
        automation.lastRunAt = run.finishedAt;
        automation.nextRunAt = nextRun(automation.schedule.kind, automation.schedule.value);
      })();
      return copy(run);
    }

    /* ------------------------------- approvals ----------------------------- */

    case 'approval_respond':
      return null;

    default:
      throw new Error(`Commande inconnue : ${command}`);
  }
}
