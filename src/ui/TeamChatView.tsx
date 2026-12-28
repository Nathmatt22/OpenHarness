import { useEffect, useRef, useState } from 'react';
import { PapIcon } from './icons';
import { ArtifactPanel, MessageContent, type OpenArtifact } from './ArtifactPanel';
import { Agent, ChatMessage, Conversation, Team, Vme, api, type AgentStep, type Attachment } from './types';
import { AttachmentList } from './components';
import { parseFolderFlags } from '../../shared/workspace-flags';
import { parseStringList, resolveTeamChatTeamId } from './team-chat';
import { isToolResultsMessage, stripActionLines } from '../../shared/tool-results';
import { useSmoothStream } from './useSmoothStream';
import { stripHarnessIntro } from '../../shared/harness-intro';
import { ActivityBadge, ActivitySteps, stepsFromToolMessage } from './ActivitySteps';
import { ConversationUsage, UsageNote } from './Usage';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';

/**
 * Live team conversation: one shared thread where every roster agent answers
 * in turn. Persisted messages carry `agent_id`, so each bubble is attributed;
 * in-flight answers stream in like solo chat (the App-level chat:delta
 * subscription feeds the streaming text for the active conversation).
 */
export function TeamChatView({ teams, agents, vmes, teamConversations, activeId, onActive, onStarted, onSend, onStop, streaming, streamingAgent, busy, activity, steps, showUsage, sentTick, error, onClearError, t } : {
  teams: Team[]; agents: Agent[]; vmes?: Vme[]; teamConversations: Conversation[];
  activeId: string; onActive: (id: string) => void; onStarted: () => void;
  onSend: (convId: string, content: string, mention: string | null, attachments?: Attachment[]) => Promise<void>;
  onStop: () => void;
  streaming: string; streamingAgent?: string; busy: boolean;
  activity?: { agentId?: string; activity: Activity };
  steps?: AgentStep[];
  showUsage?: boolean;
  /** Incremented when the user sends: pin their message at the top. */
  sentTick?: number;
  error: string; onClearError: () => void; t: TFunction;
}) {
  const [teamId, setTeamId] = useState('');
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [text, setText] = useState('');
  const [attachments, setAttachments] = useState<Attachment[]>([]);
  const [mention, setMention] = useState('');
  const [localError, setLocalError] = useState('');
  const scrollRef = useRef<HTMLDivElement>(null);
  // Artifact preview: one open at a time, closed when the thread changes.
  const [artifact, setArtifact] = useState<OpenArtifact | null>(null);
  useEffect(() => { setArtifact(null); }, [activeId]);
  const lastUserRef = useRef<HTMLElement>(null);
  const activeIdRef = useRef(activeId);
  activeIdRef.current = activeId;

  const selectedTeamId = resolveTeamChatTeamId(teams, teamConversations, activeId, teamId);
  const selectedTeam = teams.find((t_) => t_.id === selectedTeamId) || teams[0];
  const roster = parseStringList(selectedTeam?.agent_ids);
  const rosterAgents = roster
    .map((id) => agents.find((a: Agent) => a.id === id))
    .filter(Boolean) as Agent[];
  const { folders, writable } = parseFolderFlags(parseStringList(selectedTeam?.folders));
  const agentBy = (id?: string | null) => agents.find((a: Agent) => a.id === id);
  const speaker = (m: ChatMessage) =>
    m.role === 'user' ? t('chat.you') : agentBy(m.agent_id)?.name || t('team.orchestrator');

  // Each finished answer arrives as soon as its participant is done, so the
  // thread fills bubble by bubble instead of waiting for the whole roster.
  useEffect(() => {
    if (!activeId) return;
    return api().on('teamchat:message', (payload: any) => {
      const message = payload?.message as ChatMessage | undefined;
      if (!message || payload.conversationId !== activeId) return;
      setMessages((prev) => prev.some((m) => m.id === message.id) ? prev : [...prev, message]);
    });
  }, [activeId]);

  useEffect(() => {
    let cancelled = false;
    if (!activeId) { setMessages([]); return; }
    api()('teamchat:messages', { id: activeId })
      .then((rows: ChatMessage[]) => { if (!cancelled) setMessages(rows); })
      .catch(() => { if (!cancelled) setMessages([]); });
    return () => { cancelled = true; };
  }, [activeId]);

  const smoothStream = useSmoothStream(stripActionLines(streaming));
  // File changes made by the agents in this thread, with one-click undo.
  const [edits, setEdits] = useState<{ id: string; path: string; kind: string }[]>([]);
  const loadEdits = async (id = activeId) => {
    if (!id) { setEdits([]); return; }
    try { setEdits(await api()('edits:list', { conversationId: id })); }
    catch { setEdits([]); }
  };
  useEffect(() => { void loadEdits(); }, [activeId]);
  useEffect(() => { if (!busy) void loadEdits(); }, [busy]);

  useEffect(() => {
    const el = scrollRef.current;
    if (el) el.scrollTop = el.scrollHeight;
  }, [messages, streaming]);

  let lastUserId = '';
  for (let i = messages.length - 1; i >= 0; i -= 1) {
    if (messages[i].role === 'user') { lastUserId = messages[i].id; break; }
  }
  // A send pins the user's own message at the top; answers grow below it.
  useEffect(() => {
    const box = scrollRef.current;
    const el = lastUserRef.current;
    if (!box || !el || !sentTick) return;
    box.scrollTo({ top: box.scrollTop + el.getBoundingClientRect().top - box.getBoundingClientRect().top - 8, behavior: 'smooth' });
  }, [sentTick]);

  /** One team turn: used by the composer and by an artifact revision request. */
  const runTurn = async (content: string, files: Attachment[]) => {
    if ((!content && !files.length) || busy || !selectedTeam) return;
    setLocalError('');
    onClearError();
    let convId = activeId;
    try {
      if (!convId) {
        const created = await api()('teamchat:create', { teamId: selectedTeam.id });
        convId = created.id;
        onActive(convId);
        onStarted();
      }
      setMessages((prev) => [...prev, { id: 'local', role: 'user', content, attachments: files }]);
      await onSend(convId, content, mention || null, files);
      if (activeIdRef.current && activeIdRef.current !== convId) return;
      setMessages(await api()('teamchat:messages', { id: convId }));
    } catch (e) {
      if (activeIdRef.current && activeIdRef.current !== convId) return;
      setLocalError(String(e instanceof Error ? e.message : e));
      if (convId) setMessages(await api()('teamchat:messages', { id: convId }).catch(() => []));
    }
  };

  const send = async () => {
    const content = text.trim();
    const files = attachments;
    if ((!content && !files.length) || busy || !selectedTeam) return;
    setText(''); setAttachments([]);
    await runTurn(content, files);
  };

  /** Artifact panel: ask the team to rewrite the page it just produced. */
  const reviseArtifact = async (instruction: string, lang?: string) => {
    await runTurn(t(lang === 'design' ? 'design.revisePrompt' : 'artifact.revisePrompt', { instruction }), []);
  };

  const stop = () => onStop();

  // Internal tool-result rounds are persisted as user messages (shown as compact
  // activity steps, never as a raw user bubble) and action markers are plumbing
  // (kept in the steps, not in the answer).
  const cleaned = messages.map((m) => {
    if (m.role === 'assistant') return { ...m, content: stripActionLines(m.content) };
    if (m.role === 'user') return { ...m, content: stripHarnessIntro(m.content) };
    return m;
  });
  const visible = cleaned.filter((m) => isToolResultsMessage(m.content) || m.content.trim() !== '');
  const showStream = busy && activeId && streaming;
  const live = steps ?? [];

  return (
    <section className="team-chat-view">
      <div className="team-chat-layout">
        <div className="team-chat-side">
          {teams.length === 0 ? (
            <p className="lede" style={{ color: 'var(--danger)' }}>{t('tchat.noTeams')}</p>
          ) : (
            <>
              <div>
                <span className="field-label">{t('team.label')}</span>
                <select
                  className="field"
                  value={selectedTeam?.id ?? ''}
                  onChange={(e) => { setTeamId(e.target.value); setMention(''); onActive(''); }}
                >
                  {teams.map((t_) => <option key={t_.id} value={t_.id}>{t_.name}</option>)}
                </select>
                <div className="tchat-roster">
                  {rosterAgents.map((a) => (
                    <span className="tchat-agent-chip" key={a.id}>
                      <PapIcon name={a.icon || 'sparkles'} size={12} /> {a.name}
                    </span>
                  ))}
                </div>
              </div>
              {folders.length > 0 && (
                <div className="workspace-box">
                  <div className="workspace-title" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                    <PapIcon name="layers" size={12} /> {t('team.foldersTitle')}
                  </div>
                  <div className="workspace-list">
                    {folders.map((f) => (
                      <div key={f}>
                        <span className="f">{writable.has(f) ? `[${t('set.writableOn')}] ` : ''}{f}</span>
                      </div>
                    ))}
                  </div>
                </div>
              )}
              {selectedTeam?.virtual_machine && (
                <div className="workspace-box">
                  <div className="workspace-title" style={{ display: 'flex', alignItems: 'center', gap: 6 }}>
                    <PapIcon name="monitor" size={12} /> {t('team.vmTitle')}
                  </div>
                  <div className="workspace-list">
                    <div>
                      <span className="f">
                        {(vmes || []).find((v) => v.id === selectedTeam.virtual_machine)?.name || '…'}
                      </span>
                    </div>
                    <div style={{ display: 'flex', gap: 8, marginTop: 6 }}>
                      <button
                        className="btn btn-ghost"
                        style={{ padding: '5px 10px', fontSize: 12 }}
                        onClick={() => { const id = selectedTeam.virtual_machine; if (id) api()('vme:open', { id }).catch((e) => setLocalError(String(e instanceof Error ? e.message : e))); }}
                      >
                        <PapIcon name="monitor" size={13} /> {t('team.vmOpen')}
                      </button>
                    </div>
                    <div style={{ marginTop: 6, fontSize: 10.5, color: 'var(--text-3)' }}>{t('team.vmHint')}</div>
                  </div>
                </div>
              )}
              <p className="tchat-tool-hint">{t('tchat.toolHint')}</p>
              {teamConversations.length > 0 && (
                <div className="tchat-threads">
                  <div className="field-label">{t('side.history')}</div>
                  {teamConversations.slice(0, 12).map((c) => (
                    <button
                      key={c.id}
                      className={`tchat-thread ${activeId === c.id ? 'active' : ''}`}
                      onClick={() => onActive(c.id)}
                    >
                      <PapIcon name="users" size={12} />
                      <span className="label">{c.title}</span>
                    </button>
                  ))}
                </div>
              )}
            </>
          )}
        </div>

        <div className="team-chat-main">
          <div className="messages" ref={scrollRef}>
            {showUsage && <ConversationUsage messages={messages} t={t} />}
            {visible.length === 0 && !showStream ? (
              <div className="thread-empty">
                <h2>{selectedTeam?.name || t('tchat.title')}</h2>
                <p>{t('tchat.lede')}</p>
                <span>{t('chat.emptyHint')}</span>
              </div>
            ) : (
              <>
                {visible.map((m, i) => isToolResultsMessage(m.content) ? (
                  <ActivitySteps
                    key={m.id || `tm-tool-${i}`}
                    steps={stepsFromToolMessage(m.id || `tm-tool-${i}`, m.content)}
                    label={agentBy(m.agent_id)?.name}
                    t={t}
                  />
                ) : (
                  <article
                    key={m.id || `tm-${i}`}
                    className={`message ${m.role === 'user' ? 'user' : 'assistant'}`}
                    ref={m.role === 'user' && m.id === lastUserId ? lastUserRef : undefined}
                  >
                    <div className="avatar">
                      {m.role === 'user'
                        ? <PapIcon name="users" size={14} />
                        : <PapIcon name={agentBy(m.agent_id)?.icon || 'sparkles'} size={14} />}
                    </div>
                    <div className="message-body">
                      <div className="message-author">{speaker(m)}</div>
                      <AttachmentList files={m.attachments} />
                      <MessageContent
                        content={m.content}
                        idPrefix={m.id || `tm-${i}`}
                        messageId={m.id && m.id !== 'local' ? m.id : ''}
                        onOpenArtifact={setArtifact}
                        t={t}
                      />
                      {showUsage && m.role === 'assistant' && <UsageNote message={m} t={t} />}
                    </div>
                  </article>
                ))}
                {showStream && (
                  <>
                    {live.length > 0 && <ActivitySteps steps={live} live t={t} />}
                    <article className="message assistant streaming">
                      <div className="avatar"><PapIcon name={agentBy(streamingAgent)?.icon || 'sparkles'} size={14} /></div>
                      <div className="message-body">
                        <div className="message-author">
                          {agentBy(streamingAgent)?.name || t('team.orchestrator')}
                          {activity && <ActivityBadge activity={activity.activity} agent={agentBy(activity.agentId)} t={t} />}
                        </div>
                        <MessageContent
                          content={smoothStream}
                          idPrefix="team-streaming"
                          messageId=""
                          onOpenArtifact={setArtifact}
                          t={t}
                        />
                      </div>
                    </article>
                  </>
                )}
                {busy && !showStream && live.length > 0 && <ActivitySteps steps={live} live t={t} />}
                {busy && !showStream && activity && (
                  <div className="activity-strip">
                    <ActivityBadge activity={activity.activity} agent={agentBy(activity.agentId)} t={t} />
                  </div>
                )}
                {busy && !showStream && !activity && (
                  <div className="activity-strip"><span className="activity-badge queued"><span className="pulse" /><span className="label">{t('act.waiting')}</span></span></div>
                )}
              </>
            )}
          </div>

          {edits.length > 0 && (
            <div className="edits-bar">
              <span className="edits-label">{t('edits.title')}</span>
              {edits.slice(0, 3).map((edit) => (
                <button
                  key={edit.id}
                  className="edits-action"
                  title={`${edit.path} — ${t('edits.undo')}`}
                  onClick={async () => {
                    try { await api()('edits:undo', { id: edit.id }); await loadEdits(); }
                    catch (e) { setLocalError(String(e instanceof Error ? e.message : e)); }
                  }}
                >
                  ↺ {edit.path.split(/[\\/]/).pop()}
                  <span className="edits-kind">{t(`edits.${edit.kind}`)}</span>
                </button>
              ))}
            </div>
          )}

          {(localError || error) && (
            <div className="composer-wrap" style={{ paddingTop: 0 }}>
              <div className="banner"><PapIcon name="shield" size={13} /> {localError || error}</div>
            </div>
          )}

          <div className="composer-wrap">
            {teams.length > 0 && (
              <>
                <div className="composer">
                  <AttachmentList files={attachments} onRemove={(index) => setAttachments((current) => current.filter((_, i) => i !== index))} />
                  <textarea
                    value={text}
                    rows={1}
                    placeholder={t('tchat.placeholder')}
                    onChange={(e) => setText(e.target.value)}
                    onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); void send(); } }}
                  />
                  <div className="composer-tools">
                    <button
                      type="button"
                      className="composer-attach"
                      title={t('chat.attach')}
                      aria-label={t('chat.attach')}
                      onClick={async () => {
                        try { const picked = await api()('files:pick'); setAttachments((current) => [...current, ...picked].slice(0, 4)); }
                        catch (e) { setLocalError(String(e instanceof Error ? e.message : e)); }
                      }}
                    >
                      <svg width="15" height="15" viewBox="0 0 24 24" fill="none" aria-hidden="true">
                        <path d="M8.5 12.5l6.2-6.2a3.4 3.4 0 014.8 4.8l-8 8a5.4 5.4 0 01-7.6-7.6l7.4-7.4" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
                      </svg>
                    </button>
                    <label className="composer-context" title={t('tchat.mention')}>
                      <PapIcon name="users" size={12} />
                      <select className="select mini" value={mention} onChange={(e) => setMention(e.target.value)}>
                        <option value="">{t('tchat.everyone')}</option>
                        {rosterAgents.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
                      </select>
                    </label>
                    <div className="composer-actions">
                      <span className="composer-key">{t('chat.enterHintShort')}</span>
                      {busy
                        ? <button className="composer-send stop" title={t('chat.stop')} onClick={stop}><PapIcon name="stop" size={15} /></button>
                        : <button className="composer-send" disabled={!text.trim() && !attachments.length} title={t('chat.send')} onClick={() => void send()}><PapIcon name="send" size={15} /></button>}
                    </div>
                  </div>
                </div>
                <div className="composer-hint">{t('chat.enterHint')}</div>
              </>
            )}
          </div>
        </div>
      </div>

      {artifact && (
        <ArtifactPanel
          part={artifact.part}
          initialTab={artifact.tab}
          onClose={() => setArtifact(null)}
          onSave={artifact.messageId ? async (code) => {
            await api()('artifact:save', { messageId: artifact.messageId, index: artifact.part.index, code });
            setMessages(await api()('teamchat:messages', { id: activeId }));
          } : undefined}
          onRegenerate={(instruction, lang) => { setArtifact(null); void reviseArtifact(instruction, lang); }}
          t={t}
        />
      )}
    </section>
  );
}
