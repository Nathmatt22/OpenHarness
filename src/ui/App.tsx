import { useEffect, useMemo, useRef, useState } from 'react';
import { Sidebar, ChatView, type Nav } from './components';
import { GlobalContextMenu } from './ContextMenu';
import { SettingsPage } from './Settings';
import { AutomationsPage } from './Automations';
import { StudyPage } from './StudyPage';
import { CodePage } from './CodePage';
import { PapIcon } from './icons';
import { TeamView } from './TeamView';
import { TeamChatView } from './TeamChatView';
import { createLatestGuard } from './latest';
import { StartupOverlay } from './StartupOverlay';
import { useAmoled, useAppData, useLang, useRealtime, useTheme, type Page } from './hooks';
import { api, type Agent, type ApprovalRequest, type Attachment, type BrowserHandoff, type ChatMessage, type Connection } from './types';

export default function App() {
  const { data, loadError, refresh } = useAppData();
  const { amoled, setAmoled } = useAmoled(data);
  const { theme, setTheme, light, materialColor, setMaterialColor } = useTheme(data, amoled);
  const { lang, setLang, t } = useLang(data);
  // Le Pont startup overlay: mounted once, never replayed on theme/route changes.
  const [appReady, setAppReady] = useState(false);
  const [startupDone, setStartupDone] = useState(false);
  useEffect(() => {
    const raf = requestAnimationFrame(() => setAppReady(true));
    return () => cancelAnimationFrame(raf);
  }, []);
  // Optional readout: tokens and generation time per answer and per thread.
  const [showUsage, setShowUsage] = useState(false);
  useEffect(() => {
    setShowUsage(data?.settings?.['ui.showUsage'] === '1');
  }, [data?.settings?.['ui.showUsage']]);
  // Optional “think before answering” mode, remembered between launches.
  const [think, setThink] = useState(false);
  useEffect(() => {
    setThink(data?.settings?.['ui.think'] === '1');
  }, [data?.settings?.['ui.think']]);
  const toggleThink = async (next: boolean) => {
    setThink(next);
    try { await api()('settings:set', { key: 'ui.think', value: next ? '1' : '0' }); } catch { /* keep in-memory value */ }
  };
  // Markdown links and consulted pages open in the real browser, never inside
  // the sandboxed renderer (window.open is denied by the main process).
  // Auto-titles arrive asynchronously from the main process: refresh the list.
  useEffect(() => api().on('conversation:updated', () => { void refresh(); }), []);
  // The agent browser needs a human (captcha, login, 2FA): show a banner.
  const [handoff, setHandoff] = useState<BrowserHandoff | null>(null);
  useEffect(() => api().on('browser:handoff', (info) => setHandoff(info as BrowserHandoff)), []);
  // Sensitive tool approval (dangerous shell command, deletion, commit).
  const [approval, setApproval] = useState<ApprovalRequest | null>(null);
  useEffect(() => api().on('approval:request', (req) => setApproval(req as ApprovalRequest)), []);
  const respondApproval = async (approved: boolean, remember: boolean) => {
    const current = approval;
    setApproval(null);
    if (!current) return;
    try { await api()('approval:respond', { id: current.id, approved, remember, tool: current.tool }); } catch { /* turn already gone */ }
  };
  useEffect(() => {
    const onClick = (event: MouseEvent) => {
      const anchor = (event.target as HTMLElement | null)?.closest?.('a[href]') as HTMLAnchorElement | null;
      const href = anchor?.getAttribute('href') ?? '';
      if (!/^https?:\/\//i.test(href)) return;
      event.preventDefault();
      void api()('link:open', { url: href });
    };
    document.addEventListener('click', onClick);
    return () => document.removeEventListener('click', onClick);
  }, []);
  const toggleUsage = async (next: boolean) => {
    setShowUsage(next);
    try { await api()('settings:set', { key: 'ui.showUsage', value: next ? '1' : '0' }); } catch { /* keep in-memory value */ }
  };
  const [page, setPage] = useState<Page>('chat');
  const [settingsAnchor, setSettingsAnchor] = useState('');
  const [mode, setMode] = useState<'solo' | 'team' | 'teamchat'>('solo');
  const [agentId, setAgentId] = useState('');
  const [conversationId, setConversationId] = useState('');
  const [teamConvId, setTeamConvId] = useState('');
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [text, setText] = useState('');
  const [attachments, setAttachments] = useState<Attachment[]>([]);
  // Incognito: a normal chat that is wiped as soon as it is left.
  const [incognito, setIncognito] = useState(false);
  const [streaming, setStreaming] = useState('');
  const [streamAgent, setStreamAgent] = useState('');
  const [teamBusy, setTeamBusy] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [notice, setNotice] = useState('');
  const [connectionId, setConnectionId] = useState('');
  // Model picked in the composer (belongs to the selected provider).
  const [model, setModel] = useState('');
  // Project folder the current solo conversation works in (coding agent).
  const [projectPath, setProjectPath] = useState('');
  const [sidebarOpen, setSidebarOpen] = useState(false);
  // Desktop: the sidebar can be folded away behind the floating hamburger.
  const [sidebarCollapsed, setSidebarCollapsed] = useState(false);
  // Where the user was before opening Settings (the back button returns there).
  const settingsReturn = useRef<{ page: Page; mode: 'solo' | 'team' | 'teamchat'; conversationId: string; teamConvId: string } | null>(null);
  // Incremented on every send: the view pins the user's message at the top.
  const [sentTick, setSentTick] = useState(0);
  // Latest active ids in refs so event handlers never read stale closures.
  const activeConversation = useRef('');
  const turnGuard = useRef(createLatestGuard()).current;
  const streamingRef = useRef('');
  activeConversation.current = mode === 'teamchat' ? teamConvId : conversationId;
  const appendStream = (delta: string, agentId?: string) => {
    streamingRef.current += delta;
    setStreaming(streamingRef.current);
    setStreamAgent(agentId ?? '');
  };
  const resetStream = () => { streamingRef.current = ''; setStreaming(''); setStreamAgent(''); };

  const currentAgent: Agent | undefined = useMemo(
    () => data.agents.find((a: Agent) => a.id === agentId) ?? data.agents[0],
    [data.agents, agentId]
  );
  const currentConnection: Connection | undefined = useMemo(
    () => data.connections.find((c: Connection) => c.id === connectionId) ?? data.connections[0],
    [data.connections, connectionId]
  );
  const teamConversations = useMemo(
    () => (data.conversations as any[]).filter((c) => c.team_id),
    [data.conversations]
  );

  const realtime = useRealtime(
    (d) => { if (d.streamId === activeConversation.current) appendStream(d.delta, d.agentId); },
    (e) => { if (e.id === activeConversation.current) { setBusy(false); setTeamBusy(false); setError(e.error); resetStream(); } },
    // Team chat: a new participant takes the floor, then each finished answer
    // replaces its live stream with the persisted bubble.
    (x) => {
      if (x?.conversationId !== activeConversation.current) return;
      resetStream();
      setStreamAgent(x.agentId ?? '');
    },
    (x) => {
      if (x?.conversationId !== activeConversation.current) return;
      resetStream();
    }
  );

  // Live activity for the open team chat thread (what the agents are doing).
  const teamActivity = realtime.activities[teamConvId || ''];
  // Steps of the in-flight turn for the open thread (thinking, web page…).
  const liveSteps = realtime.steps[mode === 'teamchat' ? teamConvId : conversationId] || [];

  useEffect(() => {
    if (!agentId && data.agents.length) {
      const preferred = data.agents.find((a: Agent) => a.id === 'assistant') ?? data.agents[0];
      setAgentId(preferred.id);
    }
  }, [data.agents, agentId]);

  useEffect(() => {
    if (page !== 'chat') return;
    if (mode !== 'solo') { setError(''); return; }
    if (!conversationId && messages.length) { setMessages([]); setStreaming(''); }
  }, [page, mode, conversationId, messages.length]);

  const activateTeamConv = (id: string) => {
    turnGuard.begin();
    setTeamBusy(false);
    activeConversation.current = id;
    setTeamConvId(id);
    resetStream();
  };

  const openConversation = async (id: string) => {
    turnGuard.begin();
    setBusy(false);
    await leaveIncognito();
    const conv = data.conversations.find((c: any) => c.id === id);
    if (conv?.team_id) { setMode('teamchat'); setPage('chat'); activateTeamConv(id); return; }
    const project = (conv as any)?.project_path || '';
    setPage(project ? 'code' : 'chat'); setMode('solo');
    setConversationId(id); resetStream(); setError('');
    setProjectPath(project);
    if (conv) {
      setConnectionId(conv.connection_id || '');
      setModel((conv as any).model || '');
      // Code mode always runs on the Developer agent.
      setAgentId(project ? 'developer' : conv.agent_id);
    }
    setMessages(await api()('conversation:messages', { id }));
  };

  const newChat = async () => {
    if (!currentAgent) return;
    turnGuard.begin();
    setBusy(false);
    await leaveIncognito();
    setMode('solo'); setPage('chat');
    setConversationId(''); setMessages([]); resetStream(); setError('');
    setProjectPath(''); setModel('');
    setAgentId(currentAgent.id);
  };

  /** Pick a project folder; applies immediately to an open conversation. */
  const pickProject = async () => {
    try {
      const chosen = await api()('project:pick');
      if (!chosen) return;
      // Code mode always runs on the Developer agent, never on the previous one.
      const codeAgent = data.agents.some((a: Agent) => a.id === 'developer') ? 'developer' : currentAgent?.id;
      if (conversationId) await api()('conversation:setProject', { id: conversationId, projectPath: chosen, agentId: codeAgent });
      setProjectPath(chosen);
      if (codeAgent) setAgentId(codeAgent);
      await refresh();
    } catch (e) { setError(String(e instanceof Error ? e.message : e)); }
  };

  /** Code mode: create a project conversation bound to a local folder. */
  const createCodeProject = async (name: string, path: string) => {
    if (!currentAgent) throw new Error(t('code.noAgent'));
    if (!path || !name.trim()) throw new Error(t('code.nameMissing'));
    const codeAgentId = data.agents.some((a: Agent) => a.id === 'developer') ? 'developer' : currentAgent.id;
    const r = await api()('conversation:create', {
      agentId: codeAgentId, connectionId: currentConnection?.id ?? null, model: model || null, title: name.trim(), projectPath: path
    });
    turnGuard.begin();
    setBusy(false);
    await leaveIncognito();
    setPage('code'); setMode('solo');
    setConversationId(r.id); setMessages([]); resetStream(); setError('');
    setProjectPath(path); setAgentId(codeAgentId);
    activeConversation.current = r.id;
    await refresh();
  };

  /** One solo turn: used by the composer and by an artifact revision request. */
  const runTurn = async (content: string, files: Attachment[]) => {
    if ((!content && !files.length) || busy || !currentAgent) return;
    const token = turnGuard.begin();
    setError(''); setHandoff(null);
    let convId = conversationId;
    if (!convId) {
      try {
        const r = await api()('conversation:create', { agentId: currentAgent.id, connectionId: currentConnection?.id ?? null, model: model || null, incognito, projectPath: projectPath || null });
        if (!turnGuard.isCurrent(token)) return;
        convId = r.id;
        setConversationId(convId);
        activeConversation.current = convId;
      } catch (e) { setError(String(e instanceof Error ? e.message : e)); return; }
    }
    setMessages(m => [...m, { id: 'local', role: 'user', content, attachments: files }, { id: 'local', role: 'assistant', content: '' }]);
    setSentTick((value) => value + 1);
    resetStream(); setBusy(true); realtime.clearSteps(convId);
    try {
      await api()('chat:send', { conversationId: convId, agentId: currentAgent.id, content: content || t('chat.attachmentOnly'), attachments: files, think, connectionId: currentConnection?.id ?? null, model: model || null });
      if (!turnGuard.isCurrent(token) || activeConversation.current !== convId) return;
      // The reloaded history carries the persisted steps; drop the live copy.
      setMessages(await api()('conversation:messages', { id: convId }));
      resetStream();
    } catch (e) {
      if (!turnGuard.isCurrent(token) || activeConversation.current !== convId) return;
      setError(String(e instanceof Error ? e.message : e));
      resetStream();
    } finally {
      if (turnGuard.isCurrent(token) && activeConversation.current === convId) {
        setBusy(false); realtime.clearSteps(convId);
      }
      // A new conversation only reaches the sidebar once the list is reloaded.
      void refresh();
    }
  };

  const send = async () => {
    const content = text.trim();
    const files = attachments;
    if ((!content && !files.length) || busy || !currentAgent) return;
    setText(''); setAttachments([]);
    await runTurn(content, files);
  };

  /** Artifact panel: ask the agent to rewrite the page it just produced. */
  const reviseArtifact = async (instruction: string, lang?: string) => {
    await runTurn(t(lang === 'design' ? 'design.revisePrompt' : 'artifact.revisePrompt', { instruction }), []);
  };

  const stop = async () => {
    const id = conversationId;
    if (!id) return;
    try { await api()('chat:stop', { id }); } catch { /* aborted */ }
  };

  /** Team chat: the thread view creates the conversation, App runs the turn. */
  const sendTeam = async (convId: string, content: string, mention: string | null, files: Attachment[] = []) => {
    const token = turnGuard.begin();
    setError('');
    activeConversation.current = convId;
    setSentTick((value) => value + 1);
    resetStream(); setTeamBusy(true); realtime.clearSteps(convId);
    try {
      await api()('teamchat:send', { conversationId: convId, content: content || t('chat.attachmentOnly'), mention, attachments: files });
    } catch (e) {
      if (turnGuard.isCurrent(token) && activeConversation.current === convId) setError(String(e instanceof Error ? e.message : e));
    } finally {
      if (turnGuard.isCurrent(token) && activeConversation.current === convId) {
        setTeamBusy(false); resetStream(); realtime.clearSteps(convId);
      }
    }
  };

  const stopTeam = async () => {
    if (!teamConvId) return;
    try { await api()('teamchat:stop', { id: teamConvId }); } catch { /* aborted */ }
  };

  /** Delete the ephemeral thread (if any) and leave incognito for good. */
  const leaveIncognito = async () => {
    if (!incognito) return;
    const id = conversationId;
    setIncognito(false);
    if (id && busy) { try { await api()('chat:stop', { id }); } catch { /* not running */ } }
    if (id) { try { await api()('conversation:delete', { id }); } catch { /* already gone */ } }
    setConversationId(''); setMessages([]); resetStream(); setError(''); setAttachments([]); setProjectPath('');
    await refresh();
  };

  const startIncognito = async () => {
    turnGuard.begin();
    setBusy(false);
    // Starting again from an incognito thread discards the previous one.
    if (incognito && conversationId) {
      try { await api()('conversation:delete', { id: conversationId }); } catch { /* already gone */ }
    }
    setIncognito(true); setMode('solo'); setPage('chat');
    setConversationId(''); setMessages([]); setText(''); setAttachments([]); setProjectPath('');
    resetStream(); setError(''); setSidebarOpen(false);
    if (currentAgent) setAgentId(currentAgent.id);
  };

  const deleteConversation = async (id: string) => {
    await api()('conversation:delete', { id });
    if (conversationId === id) { setConversationId(''); setMessages([]); }
    if (teamConvId === id) activateTeamConv('');
    await refresh();
  };

  const renameConversation = async (id: string, title: string) => {
    await api()('conversation:rename', { id, title });
    await refresh();
  };

  const moveConversation = async (id: string, folderId: string | null) => {
    await api()('conversation:move', { id, folderId });
    await refresh();
  };

  /** Create a folder, optionally filing the conversation that asked for it. */
  const createFolder = async (name: string, conversationId?: string) => {
    const folder = await api()('folders:create', { name });
    if (conversationId) await api()('conversation:move', { id: conversationId, folderId: folder.id });
    await refresh();
  };

  const renameFolder = async (id: string, name: string) => {
    await api()('folders:rename', { id, name });
    await refresh();
  };

  const deleteFolder = async (id: string) => {
    await api()('folders:delete', { id });
    await refresh();
  };

  const connectionLabel = currentConnection
    ? `${currentConnection.name} ${t('side.connected')}`
    : t('side.notConnected');
  const nav: Nav = page === 'automations'
    ? 'automations'
    : page === 'code'
    ? 'code'
    : page === 'study'
    ? 'study'
    : page === 'settings'
      ? 'connections'
      : page === 'team' || (page === 'chat' && mode === 'teamchat')
        ? 'team'
        : 'chat';
  const selectAgent = (id: string) => {
    void leaveIncognito();
    setAgentId(id); setMode('solo'); setPage('chat'); setConversationId('');
    setMessages([]); resetStream(); setError(''); setSidebarOpen(false); setProjectPath('');
  };
  const goSettings = (anchor: string) => {
    settingsReturn.current = { page, mode, conversationId, teamConvId };
    void leaveIncognito();
    setPage('settings'); setSettingsAnchor(anchor); setSidebarOpen(false);
  };
  /** Back from Settings: reopen exactly the view the user left. */
  const backFromSettings = async () => {
    const back = settingsReturn.current;
    settingsReturn.current = null;
    if (!back || back.page === 'settings') {
      setPage('chat');
      return;
    }
    if ((back.page === 'chat' || back.page === 'code') && back.mode === 'solo' && back.conversationId) {
      setMode('solo');
      await openConversation(back.conversationId);
      return;
    }
    setPage(back.page);
    setMode(back.mode);
    if (back.mode === 'teamchat' && back.teamConvId) activateTeamConv(back.teamConvId);
  };
  /** Floating hamburger: opens the drawer on small screens, folds the column on desktop. */
  const toggleSidebar = () => {
    if (typeof window !== 'undefined' && window.matchMedia('(max-width: 900px)').matches) {
      setSidebarOpen((open) => !open);
    } else {
      setSidebarCollapsed((collapsed) => !collapsed);
      setSidebarOpen(false);
    }
  };
  /** Model change from the composer: applies to the open conversation right away. */
  const changeModel = (nextConnectionId: string, nextModel: string) => {
    setConnectionId(nextConnectionId);
    setModel(nextModel);
    if (conversationId) {
      void api()('conversation:setModel', { id: conversationId, connectionId: nextConnectionId, model: nextModel || null });
    }
  };

  const soloChat = (
    <div className="chat-outer" style={{ display: 'contents' }}>
      <ChatView
        key={currentAgent?.id || 'none'}
        agent={currentAgent}
        agents={data.agents}
        onAgent={(id) => { if (!projectPath) selectAgent(id); }}
        conversationId={conversationId}
        projectPath={projectPath}
        onPickProject={() => { void pickProject(); }}
        messages={messages}
        streaming={streaming}
        busy={busy}
        activity={realtime.activities[conversationId]}
        steps={liveSteps}
        showUsage={showUsage}
        sentTick={sentTick}
        error={error}
        text={text}
        setText={setText}
        onSend={send}
        onStop={stop}
        onReloadMessages={async () => {
          if (conversationId) setMessages(await api()('conversation:messages', { id: conversationId }));
        }}
        onReviseArtifact={(instruction, lang) => { void reviseArtifact(instruction, lang); }}
        connections={data.connections}
        connectionId={currentConnection?.id ?? ''}
        model={model}
        onModelChange={changeModel}
        hasConnections={data.connections.length > 0}
        attachments={attachments}
        think={think}
        onThinkChange={(next) => { void toggleThink(next); }}
        handoff={handoff}
        onShowBrowser={() => { void api()('browser:show'); }}
        onDismissHandoff={() => setHandoff(null)}
        approval={approval}
        onApproval={(approved, remember) => { void respondApproval(approved, remember); }}
        onPickFiles={async () => {
          try { const picked = await api()('files:pick'); setAttachments((current) => [...current, ...picked].slice(0, 4)); }
          catch (e) { setError(String(e instanceof Error ? e.message : e)); }
        }}
        onRemoveAttachment={(index) => setAttachments((current) => current.filter((_, i) => i !== index))}
        t={t}
      />
    </div>
  );

  return (
    <div className="app-root">
    <div className={`app ${light ? 'light' : ''} ${theme.startsWith('claude') ? 'claude' : ''} ${theme.startsWith('gpt') ? 'gpt' : ''} ${theme.startsWith('material') ? 'material' : ''} ${amoled ? 'amoled' : ''} ${sidebarCollapsed ? 'side-collapsed' : ''}`}>
      <GlobalContextMenu t={t} />
      <Sidebar
        data={data}
        nav={nav}
        connectionLabel={connectionLabel}
        connected={!!currentConnection}
        light={light}
        open={sidebarOpen}
        onClose={() => setSidebarOpen(false)}
        t={t}
        onChat={() => { void leaveIncognito(); setMode('solo'); setPage('chat'); setConversationId(''); setMessages([]); resetStream(); setProjectPath(''); setSidebarOpen(false); }}
        onCode={() => { void leaveIncognito(); setMode('solo'); setConversationId(''); setMessages([]); resetStream(); setProjectPath(''); setPage('code'); setSidebarOpen(false); }}
        onTeams={() => { void leaveIncognito(); setMode('team'); setPage('team'); setSidebarOpen(false); }}
        onAutomations={() => { void leaveIncognito(); setPage('automations'); setSidebarOpen(false); }}
        onStudy={() => { void leaveIncognito(); setPage('study'); setSidebarOpen(false); }}
        onSettings={() => goSettings('connections')}
        incognito={incognito}
        onIncognito={() => { void startIncognito(); }}
        onNewChat={() => { void newChat(); setSidebarOpen(false); }}
        onOpenConversation={async (id) => { await openConversation(id); setSidebarOpen(false); }}
        onDeleteConversation={deleteConversation}
        onRenameConversation={renameConversation}
        onMoveConversation={moveConversation}
        onCreateFolder={createFolder}
        onRenameFolder={renameFolder}
        onDeleteFolder={deleteFolder}
        onThemeToggle={() => setTheme(light ? 'dark' : 'light')}
      />
      <div className={`sidebar-scrim ${sidebarOpen ? 'show' : ''}`} onClick={() => setSidebarOpen(false)} />
      <button
        type="button"
        className={`menu-fab ${sidebarOpen ? 'pressed' : ''}`}
        title={t('side.menu')}
        aria-label={t('side.menu')}
        aria-expanded={sidebarOpen || !sidebarCollapsed}
        onClick={toggleSidebar}
      >
        <span className="menu-fab-lines" aria-hidden="true"><span /><span /><span /></span>
      </button>
      <main className="main">

        {incognito && (
          <div className="incognito-banner">
            <PapIcon name="ghost" size={16} />
            <span>{t('incognito.banner')}</span>
          </div>
        )}

        {loadError && (
          <div style={{ padding: 20 }}>
            <div className="notice error">{t('chat.loadError', { error: loadError })}</div>
          </div>
        )}

        {page === 'settings' && (
          <SettingsPage data={data} refresh={refresh} notice={notice} setNotice={setNotice} lang={lang} onLangChange={setLang} t={t} theme={theme} onThemeChange={setTheme} showUsage={showUsage} onShowUsageChange={(next) => { void toggleUsage(next); }} amoled={amoled} onAmoledChange={(next) => { void setAmoled(next); }} materialColor={materialColor} onMaterialColorChange={(next) => { void setMaterialColor(next); }} anchor={settingsAnchor} onBack={() => { void backFromSettings(); }} />
        )}

        {page === 'automations' && (
          <AutomationsPage agents={data.agents} connections={data.connections} t={t} />
        )}

        {page === 'study' && (
          <StudyPage connections={data.connections} lang={lang} t={t} onSettings={() => goSettings('set-connections')} />
        )}

        {page === 'team' && (
          <TeamView
            teams={data.teams}
            agents={data.agents}
            vmes={data.vmes}
            missionRunning={realtime.missionRunning}
            events={realtime.events}
            setEvents={realtime.setEvents}
            missionDone={realtime.missionDone}
            missionId={realtime.missionId}
            activities={realtime.activities}
            onRefresh={refresh}
            onSettings={() => goSettings('set-teams')}
            t={t}
          />
        )}

        {page === 'chat' && mode === 'teamchat' && (
          <TeamChatView
            teams={data.teams}
            agents={data.agents}
            vmes={data.vmes}
            teamConversations={teamConversations}
            activeId={teamConvId}
            onActive={activateTeamConv}
            onStarted={refresh}
            streaming={streaming}
            streamingAgent={streamAgent}
            busy={teamBusy}
            activity={teamActivity}
            steps={liveSteps}
            showUsage={showUsage}
            sentTick={sentTick}
            error={error}
            onClearError={() => setError('')}
            onSend={sendTeam}
            onStop={stopTeam}
            t={t}
          />
        )}

        {page === 'chat' && mode === 'solo' && soloChat}

        {page === 'code' && (
          <CodePage
            conversations={data.conversations}
            t={t}
            projectPath={projectPath}
            conversationId={conversationId}
            onOpenConversation={(id) => { void openConversation(id); }}
            onCreateProject={createCodeProject}
          >
            {soloChat}
          </CodePage>
        )}
      </main>
    </div>
    {!startupDone && (
      <StartupOverlay appReady={appReady} onFinished={() => setStartupDone(true)} />
    )}
    </div>
  );
}

