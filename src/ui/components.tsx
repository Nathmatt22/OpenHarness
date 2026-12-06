import { Fragment, useEffect, useRef } from 'react';
import { PapIcon } from './icons';
import { renderMarkdown } from './markdown';
import { Agent, ChatMessage, Connection, Conversation, type AgentStep } from './types';
import { ActivityBadge, ActivitySteps, stepsFromToolMessage } from './ActivitySteps';
import { isToolResultsMessage, stripActionLines } from '../../shared/tool-results';
import { stripHarnessIntro } from '../../shared/harness-intro';
import { ConversationUsage, UsageNote } from './Usage';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';

export type Space = 'solo' | 'team' | 'teamchat';
export type Nav = 'chat' | 'team' | 'agents' | 'connections' | '';

/** Per-agent identity colours (letter avatars), as in the reference design. */
const AGENT_COLORS = ['#4fd8bf', '#5b8cf0', '#9d7bf0', '#e05fb0', '#ef6b6b', '#e8934a', '#b8c94a', '#5ec46a', '#4fbf9f'];

function colorFor(name: string, index?: number) {
  if (typeof index === 'number') return AGENT_COLORS[index % AGENT_COLORS.length];
  let hash = 0;
  for (let i = 0; i < name.length; i++) hash = (hash * 31 + name.charCodeAt(i)) >>> 0;
  return AGENT_COLORS[hash % AGENT_COLORS.length];
}

export function AgentAvatar({ name, index, size = 28 }: { name: string; index?: number; size?: number }) {
  return (
    <span
      className="agent-avatar"
      style={{ background: colorFor(name, index), width: size, height: size, fontSize: Math.round(size * 0.44) }}
      aria-hidden="true"
    >
      {name.trim().charAt(0).toUpperCase()}
    </span>
  );
}

export function Sidebar({ data, nav, connectionLabel, connected, light, open, onClose, onNewChat, onOpenConversation, onDeleteConversation, onChat, onTeams, onAgents, onConnections, onThemeToggle, t } : {
  data: any; nav: Nav; connectionLabel: string; connected: boolean; light: boolean;
  open?: boolean; onClose?: () => void; onNewChat: () => void;
  onOpenConversation: (id: string) => void; onDeleteConversation: (id: string) => void;
  onChat: () => void; onTeams: () => void; onAgents: () => void; onConnections: () => void;
  onThemeToggle: () => void; t: TFunction;
}) {
  return (
    <aside className={`sidebar ${open ? 'open' : ''}`}>
      <div className="brand">
        <span className="brand-word">OpenHarness</span>
        <button className="icon-btn side-close" title={t('side.closeMenu')} onClick={onClose}>
          <PapIcon name="stop" size={12} />
        </button>
      </div>

      <button className="btn btn-primary btn-block new-chat" onClick={onNewChat}>
        {t('side.newChat')}
      </button>

      <nav className="side-nav">
        <NavItem icon="chat" label={t('side.chat')} active={nav === 'chat'} onClick={onChat} />
        <NavItem icon="users" label={t('side.team')} active={nav === 'team'} onClick={onTeams} />
        <NavItem icon="sparkles" label={t('side.agents')} active={nav === 'agents'} onClick={onAgents} />
        <NavItem icon="settings" label={t('side.connectionsNav')} active={nav === 'connections'} onClick={onConnections} />
      </nav>

      <div className="side-section">{t('side.recent')}</div>
      <div className="history">
        {data.conversations.length === 0 && <div className="history-empty">{t('side.noConversations')}</div>}
        {data.conversations.slice(0, 30).map((c: Conversation) => (
          <button
            key={c.id}
            className="history-item"
            onClick={() => onOpenConversation(c.id)}
            title={c.team_id ? t('side.teamChat') : t('side.historyTitle')}
            onContextMenu={(e) => { e.preventDefault(); onDeleteConversation(c.id); }}
          >
            <span className="label">{c.title || t('side.newChat')}</span>
            <span
              className="history-delete"
              role="button"
              title={t('set.delete')}
              onClick={(e) => { e.stopPropagation(); onDeleteConversation(c.id); }}
            >
              <PapIcon name="stop" size={9} />
            </span>
          </button>
        ))}
        {data.conversations.length > 30 && <div className="history-empty">+ {data.conversations.length - 30} {t('side.olderConversations')}</div>}
      </div>

      <div className="side-footer">
        <div className="side-status" title={connectionLabel}>
          <span className={`dot ${connected ? 'ok' : 'err'}`} />
          <span>{connectionLabel}</span>
        </div>
        <button className="side-theme" onClick={onThemeToggle}>
          {light ? t('side.darkTheme') : t('side.changeTheme')}
        </button>
      </div>
    </aside>
  );
}

function NavItem({ icon, label, active, onClick }: { icon: string; label: string; active: boolean; onClick: () => void }) {
  return (
    <button className={`nav-item ${active ? 'active' : ''}`} onClick={onClick} aria-current={active ? 'page' : undefined}>
      <PapIcon name={icon} size={18} />
      <span>{label}</span>
    </button>
  );
}

export function PageHead({ title, subtitle, menuLabel, onMenu }: { title: string; subtitle?: string; menuLabel: string; onMenu: () => void }) {
  return (
    <header className="page-head">
      <button className="icon-btn page-menu" title={menuLabel} onClick={onMenu}>
        <PapIcon name="layers" size={18} />
      </button>
      <div className="page-head-text">
        <h1>{title}</h1>
        {subtitle && <p>{subtitle}</p>}
      </div>
    </header>
  );
}

export function ChatView({ agent, agents, onAgent, messages, streaming, busy, error, text, setText, onSend, onStop, connections, connectionId, onConnectionChange, hasConnections, activity, steps, showUsage, sentTick, t } : {
  agent?: Agent; agents: Agent[]; onAgent: (id: string) => void;
  messages: ChatMessage[]; streaming: string; busy: boolean; error: string;
  text: string; setText: (t: string) => void; onSend: () => void; onStop: () => void;
  connections: Connection[]; connectionId: string; onConnectionChange: (id: string) => void; hasConnections: boolean;
  activity?: { agentId?: string; activity: Activity };
  steps?: AgentStep[];
  showUsage?: boolean;
  /** Incremented when the user sends: pin their message at the top. */
  sentTick?: number;
  t: TFunction;
}) {
  // The in-flight assistant answer is the streaming text itself, rendered as the
  // last bubble. No separate placeholder bubble and no extra streaming bubble:
  // a response can physically appear only once. Action markers (WEB_READ:/READ:/…)
  // are internal requests: they stay out of the visible answer and live in the
  // activity steps instead.
  const cleaned: ChatMessage[] = messages.map((m) => {
    if (m.role === 'assistant') return { ...m, content: stripActionLines(m.content) };
    // Legacy messages stored the harness capability blurb as the user's words.
    if (m.role === 'user') return { ...m, content: stripHarnessIntro(m.content) };
    return m;
  });
  const live = steps ?? [];
  const visible: ChatMessage[] = streaming
    ? [...cleaned.filter((m) => m.content.trim() !== ''),
       { id: 'streaming', role: 'assistant', content: stripActionLines(streaming) }]
    : cleaned.filter((m) => m.content.trim() !== '');
  const empty = !visible.length;
  const messagesRef = useRef<HTMLDivElement>(null);
  const lastUserRef = useRef<HTMLElement>(null);
  let lastUserId = '';
  for (let i = messages.length - 1; i >= 0; i -= 1) {
    if (messages[i].role === 'user') { lastUserId = messages[i].id; break; }
  }
  // A send pins the user's own message at the top; the answer grows below it.
  useEffect(() => {
    const box = messagesRef.current;
    const el = lastUserRef.current;
    if (!box || !el || !sentTick) return;
    box.scrollTo({ top: box.scrollTop + el.getBoundingClientRect().top - box.getBoundingClientRect().top - 8, behavior: 'smooth' });
  }, [sentTick]);
  // Opening a thread (or switching conversation) shows the latest messages;
  // appending to the open thread leaves the position to the send/stream logic.
  useEffect(() => {
    const box = messagesRef.current;
    if (box && messages.length) box.scrollTop = box.scrollHeight;
  }, [messages[0]?.id]);

  return (
    <section className="chat-view">
      <div className="agent-bar">
        {agents.map((a, i) => (
          <button
            key={a.id}
            className={`agent-pill ${a.id === agent?.id ? 'selected' : ''}`}
            onClick={() => onAgent(a.id)}
            title={a.description || a.name}
          >
            <AgentAvatar name={a.name} index={i} size={22} />
            <span>{a.name}</span>
          </button>
        ))}
      </div>

      <div className="messages" ref={messagesRef}>
        {showUsage && <ConversationUsage messages={messages} t={t} />}
        {empty ? (
          <div className="thread-empty">
            <h2>{agent?.name || 'OpenHarness'}</h2>
            <p>{agent?.description || t('chat.welcomeSub')}</p>
            <span>{t('chat.emptyHint')}</span>
          </div>
        ) : (
          <div className="message-row">
            {visible.map((m, i) => {
              // Action results are plumbing for the agent: a compact, expandable
              // step instead of the raw page/file text in a user bubble.
              if (isToolResultsMessage(m.content)) {
                return (
                  <ActivitySteps
                    key={m.id || `tool-${i}`}
                    steps={stepsFromToolMessage(m.id || `tool-${i}`, m.content)}
                    t={t}
                  />
                );
              }
              const streamingBubble = m.id === 'streaming';
              return (
                <Fragment key={m.id || `msg-${i}`}>
                  {streamingBubble && live.length > 0 && <ActivitySteps steps={live} live t={t} />}
                  <article
                    className={`message ${m.role === 'user' ? 'user' : 'assistant'}`}
                    ref={m.role === 'user' && m.id === lastUserId ? lastUserRef : undefined}
                  >
                    <div className="avatar">
                      {m.role === 'user'
                        ? <PapIcon name="users" size={13} />
                        : <AgentAvatar name={agent?.name || 'OpenHarness'} size={26} />}
                    </div>
                    <div className="message-body">
                      <div className="message-author">
                        {m.role === 'user' ? t('chat.you') : agent?.name}
                        {streamingBubble && activity && <ActivityBadge activity={activity.activity} agent={agent} t={t} />}
                      </div>
                      {m.content ? (
                        // Model output is markdown; the renderer is injection-safe
                        // (escape-first, whitelist of tags, no dangerous URLs).
                        <div className="message-text markdown" dangerouslySetInnerHTML={{ __html: renderMarkdown(m.content) }} />
                      ) : busy && i === visible.length - 1 ? (
                        <div className="typing"><span /><span /><span /></div>
                      ) : null}
                      {showUsage && m.role === 'assistant' && !streamingBubble && <UsageNote message={m} t={t} />}
                    </div>
                  </article>
                </Fragment>
              );
            })}
            {busy && !streaming && live.length > 0 && <ActivitySteps steps={live} live t={t} />}
          </div>
        )}
      </div>

      <div className="composer-wrap">
        {error && (
          <div className="banner"><PapIcon name="shield" size={13} /> <span>{error}</span></div>
        )}
        {!hasConnections && (
          <div className="banner info"><PapIcon name="settings" size={13} /> <span>{t('chat.noConnectionBanner')}</span></div>
        )}
        <div className="composer">
          <textarea
            value={text}
            rows={1}
            placeholder={agent ? t('chat.placeholderAgent', { agent: agent.name }) : t('chat.placeholder')}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); onSend(); } }}
          />
          <div className="composer-tools">
            {connections.length > 0 ? (
              <label className="composer-context" title={t('chat.connection')}>
                <select className="select mini" value={connectionId} onChange={(e) => onConnectionChange(e.target.value)}>
                  {connections.map((c) => <option key={c.id} value={c.id}>{c.name} · {c.model}</option>)}
                </select>
              </label>
            ) : (
              <span className="composer-context muted">{t('top.noConnectionApi')}</span>
            )}
            {busy
              ? <button className="composer-send stop" onClick={onStop}>{t('chat.stopShort')}</button>
              : <button className="composer-send" disabled={!text.trim()} onClick={onSend}>{t('chat.send')}</button>}
          </div>
        </div>
        <div className="composer-hint">{t('chat.enterHint')}</div>
      </div>
    </section>
  );
}

export function Logo({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <path d="M7 5v14M17 5v14M7 12h10" stroke="#fff" strokeWidth="2.3" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}
