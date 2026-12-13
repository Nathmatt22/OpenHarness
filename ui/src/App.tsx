import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import AutomationsPanel from './AutomationsPanel';
import McpPanel from './McpPanel';
import SkillsPanel from './SkillsPanel';
import TeamsPanel from './TeamsPanel';
import {
  approvalRespond,
  conversationMessages,
  createConversation,
  deleteConnection,
  deleteConversation,
  getSetting,
  initApp,
  listAgents,
  listCheckpoints,
  listConnections,
  listConversations,
  onChatEvent,
  pickProjectFolder,
  revertCheckpoint,
  saveConnection,
  sendChat,
  setConversationProject,
  setSetting,
  stopChat,
  testConnection
} from './api';
import type {
  Agent,
  ChatEvent,
  Checkpoint,
  Connection,
  ConnectionDraft,
  Conversation,
  Message,
  ProviderKind,
  TokenUsage,
  ToolState,
  Unsubscribe
} from './types';

type View = 'chat' | 'settings' | 'agents' | 'teams' | 'automations' | 'mcp' | 'skills';
type Lang = 'fr' | 'en';

interface ToolActivity {
  name: string;
  state: ToolState;
  output?: string;
}

const STRINGS = {
  fr: {
    newConversation: 'Nouvelle conversation',
    conversations: 'Conversations',
    settings: 'Réglages',
    agents: 'Agents',
    teams: 'Équipes',
    automations: 'Automatisations',
    mcp: 'MCP',
    skills: 'Compétences',
    allow: 'Autoriser',
    deny: 'Refuser',
    noConnection: 'Aucune connexion configurée',
    chooseFolder: 'Choisir un dossier',
    project: 'Projet',
    send: 'Générer',
    stop: 'Arrêter',
    placeholder: 'Décris ce que tu veux faire…',
    hint: 'Entrée pour envoyer · Maj+Entrée pour un retour à la ligne',
    thinking: 'Réflexion',
    lastAnswer: 'Dernière réponse',
    tokens: 'jetons',
    estimated: 'estimés',
    restored: 'restauré',
    toolRunning: 'en cours',
    toolDone: 'terminé',
    toolFailed: 'échec',
    pickConversation: 'Choisis une conversation ou crée-en une nouvelle.',
    firstQuestion: 'Pose ta première question.',
    connection: 'Connexion',
    checkpoints: 'Points de restauration',
    noCheckpoints: 'Aucun point de restauration pour cette conversation.',
    restore: 'Restaurer',
    language: 'Langue',
    french: 'Français',
    english: 'Anglais',
    providerConnections: 'Connexions fournisseur',
    name: 'Nom',
    type: 'Type',
    baseUrl: 'Base URL',
    model: 'Modèle',
    apiKey: 'Clé API',
    apiKeyHint: 'Stockée par le cœur Rust, jamais réaffichée.',
    add: 'Ajouter',
    test: 'Tester',
    delete: 'Supprimer',
    testing: 'Test en cours…',
    testOk: 'Connexion réussie',
    testFailed: 'Échec du test',
    noConnections: 'Aucune connexion. Ajoute-en une pour discuter.',
    customNeedsUrl: 'Base URL requise pour une API personnalisée.',
    nameAndModel: 'Nom et modèle sont requis.',
    agentHint: 'L’agent choisi est utilisé par les nouvelles conversations.',
    selected: 'Sélectionné',
    working: 'Génération en cours',
    demoMode: 'Mode démonstration',
    version: 'Version',
    loading: 'Chargement…'
  },
  en: {
    newConversation: 'New conversation',
    conversations: 'Conversations',
    settings: 'Settings',
    agents: 'Agents',
    teams: 'Teams',
    automations: 'Automations',
    mcp: 'MCP',
    skills: 'Skills',
    allow: 'Allow',
    deny: 'Deny',
    noConnection: 'No connection configured',
    chooseFolder: 'Choose a folder',
    project: 'Project',
    send: 'Generate',
    stop: 'Stop',
    placeholder: 'Describe what you want to do…',
    hint: 'Enter to send · Shift+Enter for a new line',
    thinking: 'Thinking',
    lastAnswer: 'Last answer',
    tokens: 'tokens',
    estimated: 'estimated',
    restored: 'restored',
    toolRunning: 'running',
    toolDone: 'done',
    toolFailed: 'failed',
    pickConversation: 'Pick a conversation or create a new one.',
    firstQuestion: 'Ask your first question.',
    connection: 'Connection',
    checkpoints: 'Restore points',
    noCheckpoints: 'No restore point for this conversation.',
    restore: 'Restore',
    language: 'Language',
    french: 'French',
    english: 'English',
    providerConnections: 'Provider connections',
    name: 'Name',
    type: 'Type',
    baseUrl: 'Base URL',
    model: 'Model',
    apiKey: 'API key',
    apiKeyHint: 'Held by the Rust core, never shown again.',
    add: 'Add',
    test: 'Test',
    delete: 'Delete',
    testing: 'Testing…',
    testOk: 'Connection succeeded',
    testFailed: 'Test failed',
    noConnections: 'No connection yet. Add one to start chatting.',
    customNeedsUrl: 'Base URL is required for a custom API.',
    nameAndModel: 'Name and model are required.',
    agentHint: 'The selected agent is used by new conversations.',
    selected: 'Selected',
    working: 'Generating',
    demoMode: 'Demo mode',
    version: 'Version',
    loading: 'Loading…'
  }
};

type Strings = (typeof STRINGS)['fr'];

function messageOf(error: unknown): string {
  if (error instanceof Error) {
    return error.message;
  }
  return String(error);
}

function formatTime(iso: string, lang: Lang): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) {
    return '';
  }
  return date.toLocaleTimeString(lang === 'fr' ? 'fr-FR' : 'en-US', {
    hour: '2-digit',
    minute: '2-digit'
  });
}

function basename(path: string): string {
  const parts = path.split(/[\\/]/).filter(Boolean);
  return parts[parts.length - 1] ?? path;
}

function glyph(icon: string): string {
  const glyphs: Record<string, string> = {
    sparkles: '✦',
    code: '</>',
    search: '⌕',
    check: '✓',
    globe: '◎',
    edit: '✎',
    shield: '⛨',
    layers: '▤',
    chart: '▥',
    workflow: '⟳'
  };
  return glyphs[icon] ?? '•';
}

/** Split an answer on ``` fences and render code blocks as `<pre>`. */
function MessageBody({ content }: { content: string }) {
  const parts = content.split('```');
  return (
    <>
      {parts.map((part, index) => {
        if (index % 2 === 1) {
          const body = part.replace(/^[a-zA-Z0-9+#.-]*\n/, '');
          return (
            <pre key={index}>
              <code>{body.replace(/\n$/, '')}</code>
            </pre>
          );
        }
        if (!part.trim()) {
          return null;
        }
        return (
          <p className="text" key={index}>
            {part.trim()}
          </p>
        );
      })}
    </>
  );
}

interface ToolLabels {
  running: string;
  done: string;
  failed: string;
}

function ToolRow({ tool, labels }: { tool: ToolActivity; labels: ToolLabels }) {
  const label =
    tool.state === 'running' ? labels.running : tool.state === 'failed' ? labels.failed : labels.done;
  return (
    <details className={`tool tool-${tool.state}`}>
      <summary>
        <span className="tool-name">{tool.name}</span>
        <span className="tool-state">{label}</span>
      </summary>
      {tool.output ? <pre className="tool-output">{tool.output}</pre> : null}
    </details>
  );
}

interface SettingsPanelProps {
  t: Strings;
  lang: Lang;
  connections: Connection[];
  checkpoints: Checkpoint[];
  conversation: Conversation | null;
  onLanguage: (lang: Lang) => void;
  onSaved: (connection: Connection) => void;
  onDeleted: (id: string) => void;
  onRestore: (id: string) => Promise<void>;
}

function SettingsPanel({
  t,
  lang,
  connections,
  checkpoints,
  conversation,
  onLanguage,
  onSaved,
  onDeleted,
  onRestore
}: SettingsPanelProps) {
  const [name, setName] = useState('');
  const [type, setType] = useState<ProviderKind>('claude');
  const [baseUrl, setBaseUrl] = useState('');
  const [model, setModel] = useState('claude-sonnet-4-5');
  const [apiKey, setApiKey] = useState('');
  const [status, setStatus] = useState<{ kind: 'idle' | 'testing' | 'ok' | 'error'; message?: string }>({
    kind: 'idle'
  });
  const [busy, setBusy] = useState(false);

  const draft = (): ConnectionDraft => ({
    id: '',
    name: name.trim(),
    type,
    baseUrl: type === 'custom' ? baseUrl.trim() : null,
    model: model.trim(),
    apiKey: apiKey.trim() || undefined
  });

  const valid = Boolean(name.trim() && model.trim() && (type !== 'custom' || baseUrl.trim()));

  const submit = async () => {
    if (!valid) {
      setStatus({ kind: 'error', message: t.nameAndModel });
      return;
    }
    setBusy(true);
    try {
      const saved = await saveConnection(draft());
      onSaved(saved);
      setName('');
      setApiKey('');
      setStatus({ kind: 'idle' });
    } catch (error) {
      setStatus({ kind: 'error', message: messageOf(error) });
    } finally {
      setBusy(false);
    }
  };

  const runTest = async () => {
    setStatus({ kind: 'testing' });
    try {
      await testConnection(draft());
      setStatus({ kind: 'ok', message: t.testOk });
    } catch (error) {
      setStatus({ kind: 'error', message: messageOf(error) });
    }
  };

  const changeType = (value: ProviderKind) => {
    setType(value);
    if (value === 'claude' && model === '') {
      setModel('claude-sonnet-4-5');
    }
  };

  return (
    <div className="panel">
      <section className="card">
        <h2>{t.providerConnections}</h2>
        {connections.length === 0 ? (
          <p className="muted">{t.noConnections}</p>
        ) : (
          <ul className="rows">
            {connections.map((connection) => (
              <li key={connection.id}>
                <div>
                  <strong>{connection.name}</strong>
                  <span className="muted">
                    {connection.type} · {connection.model}
                    {connection.baseUrl ? ` · ${connection.baseUrl}` : ''}
                  </span>
                </div>
                <button
                  type="button"
                  className="ghost danger"
                  onClick={async () => {
                    await deleteConnection(connection.id);
                    onDeleted(connection.id);
                  }}
                >
                  {t.delete}
                </button>
              </li>
            ))}
          </ul>
        )}

        <div className="form">
          <label>
            <span>{t.name}</span>
            <input value={name} onChange={(event) => setName(event.target.value)} placeholder="Mon fournisseur" />
          </label>
          <label>
            <span>{t.type}</span>
            <select value={type} onChange={(event) => changeType(event.target.value as ProviderKind)}>
              <option value="claude">Claude</option>
              <option value="openai">OpenAI</option>
              <option value="custom">API personnalisée</option>
            </select>
          </label>
          {type === 'custom' ? (
            <label>
              <span>{t.baseUrl}</span>
              <input
                value={baseUrl}
                onChange={(event) => setBaseUrl(event.target.value)}
                placeholder="http://localhost:11434/v1"
              />
            </label>
          ) : null}
          <label>
            <span>{t.model}</span>
            <input value={model} onChange={(event) => setModel(event.target.value)} />
          </label>
          <label>
            <span>{t.apiKey}</span>
            <input
              type="password"
              value={apiKey}
              autoComplete="off"
              onChange={(event) => setApiKey(event.target.value)}
              placeholder="sk-…"
            />
          </label>
          <p className="muted small">{t.apiKeyHint}</p>
          <div className="actions">
            <button type="button" className="primary" onClick={submit} disabled={busy || !valid}>
              {t.add}
            </button>
            <button type="button" className="ghost" onClick={runTest} disabled={!valid}>
              {t.test}
            </button>
          </div>
          {status.kind !== 'idle' ? (
            <p className={status.kind === 'ok' ? 'ok small' : status.kind === 'error' ? 'error small' : 'muted small'}>
              {status.kind === 'testing' ? t.testing : status.message}
            </p>
          ) : null}
        </div>
      </section>

      <section className="card">
        <h2>{t.language}</h2>
        <select value={lang} onChange={(event) => onLanguage(event.target.value as Lang)}>
          <option value="fr">{t.french}</option>
          <option value="en">{t.english}</option>
        </select>
      </section>

      <section className="card">
        <h2>{t.checkpoints}</h2>
        {!conversation ? (
          <p className="muted">{t.pickConversation}</p>
        ) : checkpoints.length === 0 ? (
          <p className="muted">{t.noCheckpoints}</p>
        ) : (
          <ul className="rows">
            {checkpoints.map((checkpoint) => (
              <li key={checkpoint.id}>
                <div>
                  <strong>{checkpoint.label}</strong>
                  <span className="muted">
                    {formatTime(checkpoint.createdAt, lang)}
                    {checkpoint.reverted ? ` · ${t.restored}` : ''}
                  </span>
                </div>
                <button
                  type="button"
                  className="ghost"
                  disabled={checkpoint.reverted}
                  onClick={() => void onRestore(checkpoint.id)}
                >
                  {t.restore}
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}

interface AgentsPanelProps {
  t: Strings;
  agents: Agent[];
  selectedId: string;
  onSelect: (id: string) => void;
}

function AgentsPanel({ t, agents, selectedId, onSelect }: AgentsPanelProps) {
  return (
    <div className="panel">
      <section className="card">
        <h2>{t.agents}</h2>
        <p className="muted small">{t.agentHint}</p>
        <ul className="agent-grid">
          {agents.map((agent) => (
            <li key={agent.id}>
              <button
                type="button"
                className={`agent-card${agent.id === selectedId ? ' is-selected' : ''}`}
                onClick={() => onSelect(agent.id)}
                aria-pressed={agent.id === selectedId}
              >
                <span className="agent-glyph">{glyph(agent.icon)}</span>
                <span className="agent-name">{agent.name}</span>
                <span className="agent-description">{agent.description}</span>
                <span className="agent-tools">
                  {agent.tools.length > 0 ? agent.tools.join(' · ') : '—'}
                </span>
              </button>
            </li>
          ))}
        </ul>
      </section>
    </div>
  );
}

export default function App() {
  const [view, setView] = useState<View>('chat');
  const [lang, setLang] = useState<Lang>('fr');
  const [version, setVersion] = useState('');
  const [ready, setReady] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const [agents, setAgents] = useState<Agent[]>([]);
  const [agentId, setAgentId] = useState('assistant');
  const [connections, setConnections] = useState<Connection[]>([]);
  const [conversations, setConversations] = useState<Conversation[]>([]);
  const [activeId, setActiveId] = useState<string | null>(null);
  const [messages, setMessages] = useState<Message[]>([]);
  const [checkpoints, setCheckpoints] = useState<Checkpoint[]>([]);
  const [refreshKey, setRefreshKey] = useState(0);

  const [input, setInput] = useState('');
  const [running, setRunning] = useState(false);
  const [streamedText, setStreamedText] = useState('');
  const [thinkingText, setThinkingText] = useState('');
  const [tools, setTools] = useState<ToolActivity[]>([]);
  const [lastUsage, setLastUsage] = useState<TokenUsage | null>(null);
  const [approval, setApproval] = useState<{
    id: string;
    tool: string;
    detail: string;
    reason: string;
  } | null>(null);

  const activeIdRef = useRef<string | null>(null);
  const stoppingRef = useRef(false);
  const composerRef = useRef<HTMLTextAreaElement | null>(null);

  const t = STRINGS[lang];
  const activeConversation = useMemo(
    () => conversations.find((conversation) => conversation.id === activeId) ?? null,
    [conversations, activeId]
  );
  const connection = useMemo(() => {
    const wanted = activeConversation?.connectionId;
    return connections.find((item) => item.id === wanted) ?? connections[0] ?? null;
  }, [connections, activeConversation]);
  const activeAgent = agents.find((agent) => agent.id === (activeConversation?.agentId ?? agentId)) ?? null;

  useEffect(() => {
    activeIdRef.current = activeId;
  }, [activeId]);

  useEffect(() => {
    let disposed = false;
    (async () => {
      try {
        const [info, savedLang, savedAgent, connectionList, agentList, conversationList] = await Promise.all([
          initApp(),
          getSetting('lang'),
          getSetting('agent'),
          listConnections(),
          listAgents(),
          listConversations()
        ]);
        if (disposed) {
          return;
        }
        setVersion(info.version);
        setLang(savedLang === 'en' ? 'en' : 'fr');
        setAgents(agentList);
        setConnections(connectionList);
        setConversations(conversationList);
        setAgentId(
          savedAgent && agentList.some((agent) => agent.id === savedAgent)
            ? savedAgent
            : agentList[0]?.id ?? 'assistant'
        );
        setActiveId(conversationList[0]?.id ?? null);
      } catch (caught) {
        if (!disposed) {
          setError(messageOf(caught));
        }
      } finally {
        if (!disposed) {
          setReady(true);
        }
      }
    })();
    return () => {
      disposed = true;
    };
  }, []);

  useEffect(() => {
    if (!activeId) {
      setMessages([]);
      setCheckpoints([]);
      return;
    }
    let disposed = false;
    (async () => {
      try {
        const [loadedMessages, points] = await Promise.all([
          conversationMessages(activeId),
          listCheckpoints(activeId)
        ]);
        if (disposed) {
          return;
        }
        setMessages(loadedMessages);
        setCheckpoints(points);
        setStreamedText('');
        setThinkingText('');
        setTools([]);
      } catch (caught) {
        if (!disposed) {
          setError(messageOf(caught));
        }
      }
    })();
    return () => {
      disposed = true;
    };
  }, [activeId, refreshKey]);

  useEffect(() => {
    let disposed = false;
    let unsubscribe: Unsubscribe | undefined;
    onChatEvent((event: ChatEvent) => {
      if (event.kind === 'approval') {
        setApproval(event);
        return;
      }
      if (event.kind === 'mission' || event.kind === 'missionDone' || event.kind === 'teamchatTurn') {
        return;
      }
      if (event.conversationId !== activeIdRef.current) {
        return;
      }
      if (event.kind === 'delta') {
        setStreamedText((previous) => previous + event.text);
      } else if (event.kind === 'thinking') {
        setThinkingText((previous) => previous + event.text);
      } else if (event.kind === 'tool') {
        setTools((previous) => upsertTool(previous, event));
      } else if (event.kind === 'done') {
        setLastUsage(event.usage ?? null);
      } else if (event.kind === 'error') {
        setError(event.message);
      }
    })
      .then((unlisten) => {
        if (disposed) {
          unlisten();
        } else {
          unsubscribe = unlisten;
        }
      })
      .catch((caught) => setError(messageOf(caught)));
    return () => {
      disposed = true;
      unsubscribe?.();
    };
  }, []);

  const refreshConversations = useCallback(async () => {
    try {
      setConversations(await listConversations());
    } catch (caught) {
      setError(messageOf(caught));
    }
  }, []);

  const startConversation = async () => {
    try {
      const conversation = await createConversation(
        t.newConversation,
        agentId,
        connection?.id ?? null
      );
      setConversations((previous) => [conversation, ...previous]);
      setActiveId(conversation.id);
      setView('chat');
      composerRef.current?.focus();
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const removeConversation = async (id: string) => {
    try {
      await deleteConversation(id);
      setConversations((previous) => previous.filter((conversation) => conversation.id !== id));
      if (activeId === id) {
        const next = conversations.find((conversation) => conversation.id !== id) ?? null;
        setActiveId(next?.id ?? null);
      }
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const chooseFolder = async () => {
    if (!activeConversation) {
      return;
    }
    try {
      const path = await pickProjectFolder();
      if (path) {
        await setConversationProject(activeConversation.id, path);
        await refreshConversations();
      }
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const send = async () => {
    const text = input.trim();
    if (!activeConversation || !connection || !text || running) {
      return;
    }
    stoppingRef.current = false;
    setInput('');
    setRunning(true);
    setError(null);
    setStreamedText('');
    setThinkingText('');
    setTools([]);
    setLastUsage(null);
    setMessages((previous) => [
      ...previous,
      {
        id: `local-${Date.now()}`,
        role: 'user',
        content: text,
        createdAt: new Date().toISOString()
      }
    ]);
    try {
      await sendChat(activeConversation.id, connection.id, text);
    } catch (caught) {
      if (!stoppingRef.current) {
        setError(messageOf(caught));
      }
    } finally {
      setRunning(false);
      setRefreshKey((key) => key + 1);
      void refreshConversations();
    }
  };

  const stop = async () => {
    if (!activeConversation) {
      return;
    }
    stoppingRef.current = true;
    try {
      await stopChat(activeConversation.id);
    } catch (caught) {
      setError(messageOf(caught));
    } finally {
      setRunning(false);
      setRefreshKey((key) => key + 1);
    }
  };

  const changeLanguage = (value: Lang) => {
    setLang(value);
    void setSetting('lang', value);
  };

  const selectAgent = (id: string) => {
    setAgentId(id);
    void setSetting('agent', id);
  };

  const restore = async (id: string) => {
    try {
      await revertCheckpoint(id);
      setRefreshKey((key) => key + 1);
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const answerApproval = async (approved: boolean) => {
    if (!approval) {
      return;
    }
    try {
      await approvalRespond(approval.id, approved);
    } catch (caught) {
      setError(messageOf(caught));
    } finally {
      setApproval(null);
    }
  };

  if (!ready) {
    return <div className="boot">{t.loading}</div>;
  }

  return (
    <div className="app">
      <aside className="sidebar">
        <header className="brand">
          <span className="brand-mark">OH</span>
          <span>
            <strong>OpenHarness</strong>
            <small className="muted">Multi-agents · Rust</small>
          </span>
        </header>

        <button type="button" className="primary block" onClick={() => void startConversation()}>
          + {t.newConversation}
        </button>

        <nav className="conversation-list" aria-label={t.conversations}>
          {conversations.length === 0 ? <p className="muted small">{t.firstQuestion}</p> : null}
          {conversations.map((conversation) => (
            <button
              type="button"
              key={conversation.id}
              className={`conversation${conversation.id === activeId ? ' is-active' : ''}`}
              onClick={() => {
                setActiveId(conversation.id);
                setView('chat');
              }}
            >
              <span className="conversation-title">{conversation.title}</span>
              <span
                role="button"
                tabIndex={0}
                aria-label={t.delete}
                className="conversation-delete"
                onClick={(event) => {
                  event.stopPropagation();
                  void removeConversation(conversation.id);
                }}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' || event.key === ' ') {
                    event.stopPropagation();
                    void removeConversation(conversation.id);
                  }
                }}
              >
                ×
              </span>
            </button>
          ))}
        </nav>

        <footer className="sidebar-footer">
          <button type="button" className="chip" onClick={() => void chooseFolder()} disabled={!activeConversation}>
            {activeConversation?.projectPath ? `📁 ${basename(activeConversation.projectPath)}` : `📁 ${t.chooseFolder}`}
          </button>
          <div className="sidebar-nav">
            <button
              type="button"
              className={`ghost${view === 'teams' ? ' is-active' : ''}`}
              onClick={() => setView('teams')}
            >
              {t.teams}
            </button>
            <button
              type="button"
              className={`ghost${view === 'automations' ? ' is-active' : ''}`}
              onClick={() => setView('automations')}
            >
              {t.automations}
            </button>
            <button
              type="button"
              className={`ghost${view === 'mcp' ? ' is-active' : ''}`}
              onClick={() => setView('mcp')}
            >
              {t.mcp}
            </button>
            <button
              type="button"
              className={`ghost${view === 'skills' ? ' is-active' : ''}`}
              onClick={() => setView('skills')}
            >
              {t.skills}
            </button>
            <button
              type="button"
              className={`ghost${view === 'agents' ? ' is-active' : ''}`}
              onClick={() => setView('agents')}
            >
              {t.agents}
            </button>
            <button
              type="button"
              className={`ghost${view === 'settings' ? ' is-active' : ''}`}
              onClick={() => setView('settings')}
            >
              {t.settings}
            </button>
          </div>
          <p className="muted small">
            {t.version} {version}
          </p>
        </footer>
      </aside>

      <main className="main">
        {view === 'chat' ? (
          <div className="chat">
            <header className="chat-header">
              <div>
                <h1>{activeConversation?.title ?? 'OpenHarness'}</h1>
                <p className="muted small">
                  {activeAgent ? activeAgent.name : '—'}
                  {connection ? ` · ${connection.name}` : ` · ${t.noConnection}`}
                </p>
              </div>
              {running ? (
                <button type="button" className="ghost" onClick={() => void stop()}>
                  {t.stop}
                </button>
              ) : null}
            </header>

            <div className="messages" aria-live="polite">
              {!activeConversation ? (
                <p className="empty">{t.pickConversation}</p>
              ) : messages.length === 0 && !running ? (
                <p className="empty">{t.firstQuestion}</p>
              ) : null}

              {messages.map((message) => (
                <article key={message.id} className={`bubble ${message.role}`}>
                  <MessageBody content={message.content} />
                  {message.toolCalls?.length ? (
                    <p className="muted small">
                      {message.toolCalls.map((call) => call.name).join(' · ')}
                    </p>
                  ) : null}
                  <time className="muted small">{formatTime(message.createdAt, lang)}</time>
                </article>
              ))}

              {running ? (
                <article className="bubble assistant live">
                  {thinkingText ? (
                    <div className="thinking">
                      <span className="thinking-title">{t.thinking}</span>
                      <p className="text">{thinkingText}</p>
                    </div>
                  ) : null}
                  {tools.length > 0 ? (
                    <div className="tools">
                      {tools.map((tool, index) => (
                        <ToolRow
                          tool={tool}
                          key={`${tool.name}-${index}`}
                          labels={{ running: t.toolRunning, done: t.toolDone, failed: t.toolFailed }}
                        />
                      ))}
                    </div>
                  ) : null}
                  {streamedText ? <MessageBody content={streamedText} /> : null}
                  {!thinkingText && !streamedText && tools.length === 0 ? (
                    <p className="muted small">{t.working}…</p>
                  ) : null}
                </article>
              ) : lastUsage ? (
                <p className="muted small usage">
                  {t.lastAnswer} · {lastUsage.output} {t.tokens}
                  {lastUsage.estimated ? ` (${t.estimated})` : ''}
                </p>
              ) : null}
            </div>

            <div className="composer">
              {approval ? (
                <div className="approval">
                  <div>
                    <strong>{approval.tool}</strong>
                    <p className="muted small">
                      {approval.reason}
                      {approval.detail ? ` — ${approval.detail}` : ''}
                    </p>
                  </div>
                  <div className="actions">
                    <button type="button" className="ghost" onClick={() => void answerApproval(false)}>
                      {t.deny}
                    </button>
                    <button type="button" className="primary" onClick={() => void answerApproval(true)}>
                      {t.allow}
                    </button>
                  </div>
                </div>
              ) : null}
              {error ? <p className="error small">{error}</p> : null}
              <textarea
                ref={composerRef}
                value={input}
                rows={3}
                placeholder={connection ? t.placeholder : t.noConnection}
                disabled={!connection}
                onChange={(event) => setInput(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' && !event.shiftKey) {
                    event.preventDefault();
                    void send();
                  }
                }}
              />
              <div className="composer-actions">
                <span className="muted small">
                  {connection ? t.hint : `${t.noConnection} — ${t.settings}`}
                </span>
                <div className="actions">
                  {!connection ? (
                    <button type="button" className="ghost" onClick={() => setView('settings')}>
                      {t.settings}
                    </button>
                  ) : null}
                  <button
                    type="button"
                    className="primary"
                    onClick={() => void send()}
                    disabled={!connection || running || !input.trim()}
                  >
                    {running ? t.working : t.send}
                  </button>
                </div>
              </div>
            </div>
          </div>
        ) : view === 'settings' ? (
          <SettingsPanel
            t={t}
            lang={lang}
            connections={connections}
            checkpoints={checkpoints}
            conversation={activeConversation}
            onLanguage={changeLanguage}
            onSaved={(saved) => {
              setConnections((previous) => {
                const index = previous.findIndex((item) => item.id === saved.id);
                if (index < 0) {
                  return [...previous, saved];
                }
                const next = [...previous];
                next[index] = saved;
                return next;
              });
            }}
            onDeleted={(id) => setConnections((previous) => previous.filter((item) => item.id !== id))}
            onRestore={restore}
          />
        ) : view === 'agents' ? (
          <AgentsPanel t={t} agents={agents} selectedId={agentId} onSelect={selectAgent} />
        ) : view === 'teams' ? (
          <TeamsPanel agents={agents} />
        ) : view === 'automations' ? (
          <AutomationsPanel agents={agents} connections={connections} />
        ) : view === 'mcp' ? (
          <McpPanel />
        ) : (
          <SkillsPanel />
        )}
      </main>
    </div>
  );
}

function upsertTool(list: ToolActivity[], event: Extract<ChatEvent, { kind: 'tool' }>): ToolActivity[] {
  const index = list.map((tool) => tool.name).lastIndexOf(event.name);
  if (event.state === 'running' || index < 0) {
    return [...list, { name: event.name, state: event.state, output: event.output }];
  }
  const next = [...list];
  next[index] = {
    name: event.name,
    state: event.state,
    output: event.output ?? next[index].output
  };
  return next;
}
