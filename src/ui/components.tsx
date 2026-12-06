import { Fragment } from 'react';
import { PapIcon } from './icons';
import { renderMarkdown } from './markdown';
import { Agent, ChatMessage, Connection, Conversation, type AgentStep } from './types';
import { ActivityBadge, ActivitySteps, stepsFromToolMessage } from './ActivitySteps';
import { isToolResultsMessage, stripActionLines } from '../../shared/tool-results';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';

type Space = 'solo' | 'team' | 'teamchat';

export function Sidebar({ data, agentId, conversationId, mode, onAgent, onNewChat, onOpenConversation, onDeleteConversation, onMode, onPage, onThemeToggle, light, connectionLabel, open, onClose, t } : {
  data: any; agentId: string; conversationId: string; mode: string;
  onAgent: (id: string) => void; onNewChat: () => void; onOpenConversation: (id: string) => void;
  onDeleteConversation: (id: string) => void; onMode: (m: Space) => void; onPage: (p: 'chat' | 'settings') => void;
  onThemeToggle: () => void; light: boolean; connectionLabel: string;
  open?: boolean; onClose?: () => void; t: TFunction;
}) {
  const spaces: { id: Space; icon: string; label: string; hint: string }[] = [
    { id: 'solo', icon: 'chat', label: t('side.solo'), hint: t('side.soloHint') },
    { id: 'teamchat', icon: 'users', label: t('side.teamChat'), hint: t('side.teamChatHint') },
    { id: 'team', icon: 'workflow', label: t('side.team'), hint: t('side.teamHint') }
  ];
  const hasConnection = connectionLabel !== t('side.noConnection');

  return (
    <aside className={`sidebar ${open ? 'open' : ''}`}>
      <div className="brand">
        <div className="brand-mark"><Logo size={16} /></div>
        <div className="brand-text">
          <div className="brand-name">OpenHarness</div>
          <div className="brand-tagline">One platform · multiple agents</div>
        </div>
        <button className="icon-btn side-close" title={t('side.closeMenu')} onClick={onClose}>
          <PapIcon name="stop" size={12} />
        </button>
      </div>

      <button className="btn btn-primary btn-block new-chat" onClick={onNewChat}>
        <PapIcon name="plus" size={15} /> {t('side.newChat')}
      </button>

      <div className="side-group">
        <div className="side-section">{t('side.spaces')}</div>
        <nav className="side-nav">
          {spaces.map((s) => (
            <button
              key={s.id}
              className={`side-nav-item ${mode === s.id ? 'active' : ''}`}
              onClick={() => onMode(s.id)}
              aria-current={mode === s.id ? 'page' : undefined}
            >
              <span className="side-nav-icon"><PapIcon name={s.icon} size={15} /></span>
              <span className="side-nav-text">
                <span className="side-nav-label">{s.label}</span>
                <span className="side-nav-hint">{s.hint}</span>
              </span>
              {mode === s.id && <span className="side-nav-dot" />}
            </button>
          ))}
        </nav>
      </div>

      <div className="side-group">
        <div className="side-section">{t('side.agents')}</div>
        <div className="agent-list">
          {data.agents.map((a: Agent) => (
            <button
              key={a.id}
              className={`agent-row ${agentId === a.id && mode === 'solo' ? 'active' : ''}`}
              onClick={() => onAgent(a.id)}
              title={a.description || a.name}
            >
              <PapIcon name={a.icon} size={15} />
              <span className="name">{a.name}</span>
              {a.custom === 1 && <span className="badge-custom">{t('common.bespoke')}</span>}
            </button>
          ))}
        </div>
      </div>

      <div className="side-group side-group-grow">
        <div className="side-section">
          {t('side.recent')}
          {data.conversations.length > 0 && <span className="side-count">{data.conversations.length}</span>}
        </div>
        <div className="history">
          {data.conversations.length === 0 && <div className="history-empty">{t('side.noConversations')}</div>}
          {data.conversations.slice(0, 30).map((c: Conversation) => (
            <button
              key={c.id}
              className={`history-item ${conversationId === c.id && mode !== 'teamchat' ? 'active' : ''}`}
              onClick={() => onOpenConversation(c.id)}
              title={c.team_id ? t('side.teamChat') : t('side.historyTitle')}
              onContextMenu={(e) => { e.preventDefault(); onDeleteConversation(c.id); }}
            >
              <PapIcon name={c.team_id ? 'users' : 'chat'} size={12} />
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
      </div>

      <div className="side-footer">
        <button className="side-link" onClick={() => onPage('settings')}>
          <PapIcon name="settings" size={15} />
          <span>{t('side.settings')}</span>
        </button>
        <button className="side-link" onClick={onThemeToggle}>
          <PapIcon name="sparkles" size={15} />
          <span>{light ? t('side.darkTheme') : t('side.lightTheme')}</span>
        </button>
        <div className="side-status" title={connectionLabel}>
          <span className={`dot ${hasConnection ? 'ok' : 'err'}`} />
          <span>{connectionLabel}</span>
        </div>
      </div>
    </aside>
  );
}

export function Topbar({ agent, connection, page, mode, onMenu, onNewChat, onSettings, onThemeToggle, light, t } : {
  agent?: Agent; connection?: Connection; page: string; mode?: string;
  onMenu: () => void; onNewChat: () => void; onSettings: () => void; onThemeToggle: () => void; light: boolean;
  t: TFunction;
}) {
  const title = page === 'settings'
    ? t('top.settings')
    : page === 'team'
      ? t('top.team')
      : mode === 'teamchat'
        ? t('tchat.title')
        : agent?.name || 'OpenHarness';
  const subtitle = page === 'settings'
    ? t('set.lede')
    : page === 'team'
      ? t('team.lede')
      : mode === 'teamchat'
        ? t('tchat.lede')
        : connection
          ? `${connection.name} · ${connection.model}`
          : t('top.noConnectionApi');
  return (
    <header className="topbar">
      <button className="icon-btn topbar-menu" title={t('side.spaces')} onClick={onMenu}>
        <PapIcon name="layers" size={16} />
      </button>
      <div className="topbar-title">
        <span className="title">{title}</span>
        <span className="topbar-sub">{subtitle}</span>
      </div>
      <div className="topbar-meta">
        <span className={`topbar-status ${connection ? 'ok' : 'off'}`}>
          <span className={`dot ${connection ? 'ok' : 'err'}`} />
          {connection ? t('side.statusOk') : t('top.noConnectionApi')}
        </span>
        {page === 'chat' && (
          <button className="icon-btn" title={t('side.newChat')} onClick={onNewChat}>
            <PapIcon name="plus" size={16} />
          </button>
        )}
        <button className="icon-btn" title={light ? t('side.darkTheme') : t('side.lightTheme')} onClick={onThemeToggle}>
          <PapIcon name="sparkles" size={16} />
        </button>
        <button className="icon-btn" title={t('side.settings')} onClick={onSettings}>
          <PapIcon name="settings" size={16} />
        </button>
      </div>
    </header>
  );
}

export function ChatView({ agent, messages, streaming, busy, error, text, setText, onSend, onStop, connections, connectionId, onConnectionChange, hasConnections, scrollRef, activity, steps, t } : {
  agent?: Agent; messages: ChatMessage[]; streaming: string; busy: boolean; error: string;
  text: string; setText: (t: string) => void; onSend: () => void; onStop: () => void;
  connections: Connection[]; connectionId: string; onConnectionChange: (id: string) => void; hasConnections: boolean;
  scrollRef?: React.RefObject<HTMLElement>;
  activity?: { agentId?: string; activity: Activity };
  steps?: AgentStep[];
  t: TFunction;
}) {
  // The in-flight assistant answer is the streaming text itself, rendered as the
  // last bubble. No separate placeholder bubble and no extra streaming bubble:
  // a response can physically appear only once.
  // Action markers (WEB_READ:/READ:/…) are internal requests: they stay out of
  // the visible answer and live in the activity steps instead.
  const cleaned: ChatMessage[] = messages.map((m) =>
    m.role === 'assistant' ? { ...m, content: stripActionLines(m.content) } : m);
  const live = steps ?? [];
  const visible: ChatMessage[] = streaming
    ? [...cleaned.filter((m) => !(m.role === 'assistant' && m.content === '')),
       { id: 'streaming', role: 'assistant', content: stripActionLines(streaming) }]
    : cleaned.filter((m) => m.role !== 'assistant' || m.content !== '');
  const empty = !visible.length;
  const selectedConnection = connections.find((c) => c.id === connectionId) ?? connections[0];

  return (
    <section className="chat-view" ref={scrollRef}>
      <div className="messages">
        {empty ? (
          <Welcome t={t} onSuggestion={(prompt) => setText(prompt)} />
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
                  <article className={`message ${m.role === 'user' ? 'user' : 'assistant'}`}>
                    <div className="avatar">{m.role === 'user' ? <PapIcon name="users" size={13} /> : <PapIcon name={agent?.icon || 'sparkles'} size={13} />}</div>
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
                <PapIcon name="layers" size={12} />
                <select className="select mini" value={connectionId} onChange={(e) => onConnectionChange(e.target.value)}>
                  {connections.map((c) => <option key={c.id} value={c.id}>{c.name} · {c.model}</option>)}
                </select>
              </label>
            ) : (
              <span className="composer-context muted">{t('top.noConnectionApi')}</span>
            )}
            {selectedConnection && connections.length > 0 && (
              <span className="composer-tag">{t('chat.model')} · {selectedConnection.model}</span>
            )}
            <div className="composer-actions">
              <span className="composer-key">{t('chat.enterHintShort')}</span>
              {busy
                ? <button className="composer-send stop" title={t('chat.stop')} onClick={onStop}><PapIcon name="stop" size={15} /></button>
                : <button className="composer-send" disabled={!text.trim()} title={t('chat.send')} onClick={onSend}><PapIcon name="send" size={15} /></button>}
            </div>
          </div>
        </div>
        <div className="composer-hint">{t('chat.enterHint')}</div>
      </div>
    </section>
  );
}

function Welcome({ t, onSuggestion }: { t: TFunction; onSuggestion: (prompt: string) => void }) {
  const suggestions = [
    { icon: 'edit', title: t('chat.suggestion1'), desc: t('chat.suggestion1Desc'), prompt: t('chat.suggestion1Prompt') },
    { icon: 'workflow', title: t('chat.suggestion2'), desc: t('chat.suggestion2Desc'), prompt: t('chat.suggestion2Prompt') },
    { icon: 'code', title: t('chat.suggestion3'), desc: t('chat.suggestion3Desc'), prompt: t('chat.suggestion3Prompt') }
  ];
  return (
    <div className="welcome">
      <div className="welcome-mark"><Logo size={22} /></div>
      <h1>{t('chat.welcomeTitle')}</h1>
      <p>{t('chat.welcomeSub')}</p>
      <div className="suggestions">
        <div className="suggestions-title">{t('chat.suggestionsTitle')}</div>
        <div className="suggestion-grid">
          {suggestions.map((s) => (
            <button key={s.title} className="suggestion-card" onClick={() => onSuggestion(s.prompt)}>
              <span className="suggestion-icon"><PapIcon name={s.icon} size={15} /></span>
              <span className="suggestion-title">{s.title}</span>
              <span className="suggestion-desc">{s.desc}</span>
            </button>
          ))}
        </div>
      </div>
    </div>
  );
}

export function Logo({ size = 18 }: { size?: number }) {
  return (
    <svg width={size} height={size} viewBox="0 0 24 24" fill="none" aria-hidden="true">
      <path d="M7 5v14M17 5v14M7 12h10" stroke="#fff" strokeWidth="2.3" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  );
}
