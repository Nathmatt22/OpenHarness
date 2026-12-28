import { Fragment, useEffect, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import { createPortal } from 'react-dom';
import { PapIcon } from './icons';
import { ArtifactPanel, MessageContent, type OpenArtifact } from './ArtifactPanel';
import { Agent, ChatMessage, Connection, Conversation, Folder, api, type AgentStep, type Attachment, type CheckpointInfo, type CheckpointDiff, type BrowserHandoff, type ApprovalRequest } from './types';
import { ActivityBadge, ActivitySteps, stepsFromToolMessage } from './ActivitySteps';
import { isToolResultsMessage, stripActionLines } from '../../shared/tool-results';
import { stripHarnessIntro } from '../../shared/harness-intro';
import { ConversationUsage, UsageNote } from './Usage';
import { useSmoothStream } from './useSmoothStream';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';
import './wordmark.css';

export type Space = 'solo' | 'team' | 'teamchat';
export type Nav = 'chat' | 'code' | 'team' | 'agents' | 'automations' | 'study' | 'connections' | '';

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

export function Sidebar({ data, nav, connectionLabel, connected, light, open, onClose, onNewChat, onOpenConversation, onDeleteConversation, onRenameConversation, onMoveConversation, onCreateFolder, onRenameFolder, onDeleteFolder, onChat, onCode, onTeams, onAutomations, onStudy, onSettings, incognito, onIncognito, onThemeToggle, t } : {
  data: any; nav: Nav; connectionLabel: string; connected: boolean; light: boolean;
  open?: boolean; onClose?: () => void; onNewChat: () => void;
  onOpenConversation: (id: string) => void; onDeleteConversation: (id: string) => void;
  onRenameConversation: (id: string, title: string) => Promise<void>;
  onMoveConversation: (id: string, folderId: string | null) => Promise<void>;
  onCreateFolder: (name: string, conversationId?: string) => Promise<void>;
  onRenameFolder: (id: string, name: string) => Promise<void>;
  onDeleteFolder: (id: string) => Promise<void>;
  onChat: () => void; onCode: () => void; onTeams: () => void; onAutomations: () => void; onStudy: () => void; onSettings: () => void;
  incognito?: boolean; onIncognito: () => void;
  onThemeToggle: () => void; t: TFunction;
}) {
  const folders: Folder[] = data.folders ?? [];
  const conversations: Conversation[] = data.conversations ?? [];
  const [closed, setClosed] = useState<Set<string>>(new Set());
  const [menu, setMenu] = useState<{ x: number; y: number; conv?: Conversation; folder?: Folder } | null>(null);
  const [dialog, setDialog] = useState<
    | { mode: 'folder' | 'move' | 'rename' | 'delete'; conv: Conversation }
    | { mode: 'renameFolder' | 'deleteFolder'; folder: Folder }
    | null>(null);
  const [value, setValue] = useState('');
  const [dialogError, setDialogError] = useState('');
  // Touch/pen long press on a conversation opens its context menu.
  const press = useRef<{ timer: ReturnType<typeof setTimeout>; x: number; y: number } | null>(null);
  const suppressClick = useRef(0);
  const cancelPress = () => {
    if (press.current) clearTimeout(press.current.timer);
    press.current = null;
  };
  useEffect(() => cancelPress, []);
  const startPress = (event: ReactPointerEvent<HTMLButtonElement>, conv: Conversation) => {
    if (event.pointerType === 'mouse') return;
    cancelPress();
    const x = event.clientX;
    const y = event.clientY;
    press.current = {
      x,
      y,
      timer: setTimeout(() => {
        press.current = null;
        suppressClick.current = Date.now();
        setMenu({
          x: Math.min(x, Math.max(12, window.innerWidth - 224)),
          y: Math.min(y, Math.max(12, window.innerHeight - 196)),
          conv
        });
      }, 520)
    };
  };
  const movePress = (event: ReactPointerEvent<HTMLButtonElement>) => {
    const current = press.current;
    if (current && Math.hypot(event.clientX - current.x, event.clientY - current.y) > 10) cancelPress();
  };

  useEffect(() => {
    if (!menu) return;
    const close = () => setMenu(null);
    const escape = (e: KeyboardEvent) => { if (e.key === 'Escape') { setMenu(null); setDialog(null); } };
    window.addEventListener('click', close);
    window.addEventListener('scroll', close, true);
    window.addEventListener('keydown', escape);
    return () => {
      window.removeEventListener('click', close);
      window.removeEventListener('scroll', close, true);
      window.removeEventListener('keydown', escape);
    };
  }, [menu]);

  const toggleFolder = (id: string) => setClosed((prev) => {
    const next = new Set(prev);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });

  const openConvDialog = (mode: 'folder' | 'move' | 'rename' | 'delete', conv: Conversation) => {
    setDialog({ mode, conv });
    setValue(mode === 'rename' ? conv.title : '');
    setDialogError('');
    setMenu(null);
  };

  const openFolderDialog = (mode: 'renameFolder' | 'deleteFolder', folder: Folder) => {
    setDialog({ mode, folder });
    setValue(mode === 'renameFolder' ? folder.name : '');
    setDialogError('');
    setMenu(null);
  };

  const submitDialog = async () => {
    if (!dialog) return;
    try {
      if (dialog.mode === 'folder') {
        const name = value.trim();
        if (!name) return;
        await onCreateFolder(name, dialog.conv.id);
      } else if (dialog.mode === 'rename') {
        const title = value.trim();
        if (!title) return;
        await onRenameConversation(dialog.conv.id, title);
      } else if (dialog.mode === 'delete') {
        await onDeleteConversation(dialog.conv.id);
      } else if (dialog.mode === 'renameFolder') {
        const name = value.trim();
        if (!name) return;
        await onRenameFolder(dialog.folder.id, name);
      } else if (dialog.mode === 'deleteFolder') {
        await onDeleteFolder(dialog.folder.id);
      }
      setDialog(null);
    } catch (e) {
      setDialogError(String(e instanceof Error ? e.message : e));
    }
  };

  const moveTo = async (folderId: string | null) => {
    if (!dialog || dialog.mode !== 'move') return;
    try {
      await onMoveConversation(dialog.conv.id, folderId);
      setDialog(null);
    } catch (e) {
      setDialogError(String(e instanceof Error ? e.message : e));
    }
  };

  const isCodeProject = (c: Conversation) => !!c.project_path && !c.team_id;
  const codeProjects = conversations.filter(isCodeProject);

  const conversationRow = (c: Conversation) => (
    <button
      key={c.id}
      className={`history-item ${isCodeProject(c) ? 'code-item' : ''}`}
      onClick={() => {
        // A long press already opened the menu: do not also open the thread.
        if (Date.now() - suppressClick.current < 800) return;
        onOpenConversation(c.id);
      }}
      onPointerDown={(e) => startPress(e, c)}
      onPointerUp={cancelPress}
      onPointerLeave={cancelPress}
      onPointerCancel={cancelPress}
      onPointerMove={movePress}
      title={isCodeProject(c) ? c.project_path || t('side.code') : c.team_id ? t('side.teamChat') : t('side.historyTitle')}
      onContextMenu={(e) => {
        e.preventDefault();
        setMenu({
          x: Math.min(e.clientX, Math.max(12, window.innerWidth - 224)),
          y: Math.min(e.clientY, Math.max(12, window.innerHeight - 196)),
          conv: c
        });
      }}
    >
      {isCodeProject(c) && <PapIcon name="code" size={13} className="code-item-icon" />}
      <span className="label">{c.title || t('side.newChat')}</span>
      {isCodeProject(c) && <span className="code-tag">{t('code.tag')}</span>}
    </button>
  );

  const unfiled = conversations.filter((c) => !c.folder_id && !isCodeProject(c));

  return (
    <aside className={`sidebar ${open ? 'open' : ''}`}>
      <div className="brand">
        <span className="oh-wordmark oh-wordmark--sidebar brand-word" role="img" aria-label="OpenHarness">
          <span className="oh-wordmark__open">Open</span><span className="oh-wordmark__harness">Harness</span>
        </span>
        <button type="button" className="icon-btn side-close" title={t('side.closeMenu')} aria-label={t('side.closeMenu')} onClick={onClose}>
          <svg width="12" height="12" viewBox="0 0 12 12" fill="none" aria-hidden="true">
            <path d="M2 2l8 8M10 2l-8 8" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
          </svg>
        </button>
      </div>

      <button className="btn btn-primary btn-block new-chat" onClick={onNewChat}>
        {t('side.newChat')}
      </button>
      <button className={`incognito-btn ${incognito ? 'active' : ''}`} onClick={onIncognito} aria-pressed={incognito}>
        <PapIcon name="ghost" size={16} />
        <span>{t('side.incognito')}</span>
        {incognito && <span className="incognito-dot" />}
      </button>

      <nav className="side-nav">
        <NavItem icon="chat" label={t('side.chat')} active={nav === 'chat'} onClick={onChat} />
        <NavItem icon="code" label={t('side.code')} active={nav === 'code'} onClick={onCode} />
        <NavItem icon="study" label={t('side.study')} active={nav === 'study'} onClick={onStudy} />
        <NavItem icon="users" label={t('side.team')} active={nav === 'team'} onClick={onTeams} />
        <NavItem icon="clock" label={t('side.automations')} active={nav === 'automations'} onClick={onAutomations} />
        <NavItem icon="settings" label={t('side.settings')} active={nav === 'connections'} onClick={onSettings} />
      </nav>

      {codeProjects.length > 0 && (
        <>
          <div className="side-section side-section-code">
            <span>{t('code.projectsTitle')}</span>
            <span className="code-section-count">{codeProjects.length}</span>
          </div>
          <div className="history code-projects-nav">
            {codeProjects.slice(0, 12).map(conversationRow)}
          </div>
        </>
      )}

      <div className="side-section">
        <span>{t('side.recent')}</span>
      </div>
      <div className="history">
        {folders.map((folder) => {
          const items = conversations.filter((c) => c.folder_id === folder.id);
          const collapsed = closed.has(folder.id);
          return (
            <div className="history-folder" key={folder.id}>
              <button
                className="folder-head"
                onClick={() => toggleFolder(folder.id)}
                aria-expanded={!collapsed}
                onContextMenu={(e) => {
                  e.preventDefault();
                  setMenu({
                    x: Math.min(e.clientX, Math.max(12, window.innerWidth - 224)),
                    y: Math.min(e.clientY, Math.max(12, window.innerHeight - 128)),
                    folder
                  });
                }}
              >
                <span className="folder-caret">{collapsed ? '▸' : '▾'}</span>
                <PapIcon name="layers" size={13} />
                <span className="label">{folder.name}</span>
                <span className="count">{items.length}</span>
              </button>
              {!collapsed && items.map(conversationRow)}
            </div>
          );
        })}
        {unfiled.slice(0, 30).map(conversationRow)}
        {conversations.length === 0 && <div className="history-empty">{t('side.noConversations')}</div>}
        {conversations.length > 30 && <div className="history-empty">+ {conversations.length - 30} {t('side.olderConversations')}</div>}
      </div>

      {menu && createPortal(
        <div
          className="context-menu"
          style={{ left: menu.x, top: menu.y }}
          onClick={(e) => e.stopPropagation()}
          role="menu"
        >
          {menu.conv ? (
            <>
              <button className="context-item" role="menuitem" onClick={() => openConvDialog('folder', menu.conv!)}>
                <PapIcon name="plus" size={13} /> {t('side.createFolder')}
              </button>
              <button
                className="context-item"
                role="menuitem"
                disabled={!folders.length}
                onClick={() => openConvDialog('move', menu.conv!)}
              >
                <PapIcon name="layers" size={13} /> {t('side.moveToFolder')}
              </button>
              <button className="context-item" role="menuitem" onClick={() => openConvDialog('rename', menu.conv!)}>
                <PapIcon name="edit" size={13} /> {t('side.rename')}
              </button>
              <div className="context-sep" />
              <button className="context-item danger" role="menuitem" onClick={() => openConvDialog('delete', menu.conv!)}>
                <PapIcon name="stop" size={13} /> {t('side.delete')}
              </button>
            </>
          ) : menu.folder ? (
            <>
              <button className="context-item" role="menuitem" onClick={() => openFolderDialog('renameFolder', menu.folder!)}>
                <PapIcon name="edit" size={13} /> {t('side.renameFolder')}
              </button>
              <div className="context-sep" />
              <button className="context-item danger" role="menuitem" onClick={() => openFolderDialog('deleteFolder', menu.folder!)}>
                <PapIcon name="stop" size={13} /> {t('side.deleteFolder')}
              </button>
            </>
          ) : null}
        </div>,
        document.body
      )}

      {dialog && createPortal(
        <div className="modal-scrim" onClick={() => setDialog(null)}>
          <div className="modal" role="dialog" aria-modal="true" onClick={(e) => e.stopPropagation()}>
            <h3>
              {dialog.mode === 'folder' ? t('side.createFolder')
                : dialog.mode === 'move' ? t('side.moveToFolder')
                : dialog.mode === 'rename' ? t('side.rename')
                : dialog.mode === 'renameFolder' ? t('side.renameFolder')
                : dialog.mode === 'deleteFolder' ? t('side.deleteFolder')
                : t('side.delete')}
            </h3>
            {dialog.mode === 'move' ? (
              <div className="modal-list">
                {folders.map((folder) => (
                  <button key={folder.id} className="modal-option" onClick={() => { void moveTo(folder.id); }}>
                    <PapIcon name="layers" size={13} /> {folder.name}
                  </button>
                ))}
                <button className="modal-option" onClick={() => { void moveTo(null); }}>
                  {t('side.noFolder')}
                </button>
              </div>
            ) : dialog.mode === 'delete' ? (
              <p className="modal-text">{t('side.deleteBody', { title: dialog.conv.title })}</p>
            ) : dialog.mode === 'deleteFolder' ? (
              <p className="modal-text">{t('side.deleteFolderBody', { name: dialog.folder.name })}</p>
            ) : (
              <input
                className="field"
                autoFocus
                value={value}
                onChange={(e) => setValue(e.target.value)}
                onKeyDown={(e) => { if (e.key === 'Enter') void submitDialog(); }}
                placeholder={dialog.mode === 'rename' ? t('side.renamePlaceholder') : t('side.folderName')}
              />
            )}
            {dialogError && <div className="modal-error">{dialogError}</div>}
            <div className="form-actions">
              {dialog.mode !== 'move' && (
                <button
                  className={`btn ${dialog.mode === 'delete' || dialog.mode === 'deleteFolder' ? 'btn-danger' : 'btn-primary'}`}
                  onClick={() => { void submitDialog(); }}
                >
                  {dialog.mode === 'delete' || dialog.mode === 'deleteFolder' ? t('side.delete') : t('set.save')}
                </button>
              )}
              <button className="btn btn-ghost" onClick={() => setDialog(null)}>{t('set.cancel')}</button>
            </div>
          </div>
        </div>,
        document.body
      )}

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

export function AttachmentList({ files, onRemove }: { files?: Attachment[]; onRemove?: (index: number) => void }) {
  if (!files?.length) return null;
  return (
    <div className="attachments">
      {files.map((file, index) => (
        file.kind === 'image' && file.data ? (
          <span className="attachment-thumb" key={`${file.name}-${index}`}>
            <img src={`data:${file.mime};base64,${file.data}`} alt={file.name} />
            {onRemove && <button type="button" className="attachment-remove" title={file.name} onClick={() => onRemove(index)}>×</button>}
          </span>
        ) : (
          <span className="attachment-file" key={`${file.name}-${index}`} title={`${file.name} · ${Math.max(1, Math.round(file.size / 1024))} Ko`}>
            <PapIcon name="layers" size={11} /> {file.name}
            {onRemove && <button type="button" className="attachment-remove" title={file.name} onClick={() => onRemove(index)}>×</button>}
          </span>
        )
      ))}
    </div>
  );
}

export function ChatView({ agent, agents, onAgent, messages, streaming, busy, error, text, setText, onSend, onStop, onReloadMessages, onReviseArtifact, connections, connectionId, model, onModelChange, hasConnections, activity, steps, showUsage, sentTick, attachments, onPickFiles, onRemoveAttachment, conversationId, projectPath, onPickProject, think, onThinkChange, handoff, onShowBrowser, onDismissHandoff, approval, onApproval, t } : {
  agent?: Agent; agents: Agent[]; onAgent: (id: string) => void;
  /** Open solo conversation (for per-turn checkpoints). */
  conversationId?: string;
  /** Project folder the agent can read/write/run in. */
  projectPath?: string;
  onPickProject?: () => void;
  /** Optional reasoning mode (extended thinking / reasoning effort). */
  think?: boolean;
  onThinkChange?: (next: boolean) => void;
  /** Agent browser waiting for a human action (captcha, login…). */
  handoff?: BrowserHandoff | null;
  onShowBrowser?: () => void;
  onDismissHandoff?: () => void;
  /** Sensitive tool waiting for allow/deny. */
  approval?: ApprovalRequest | null;
  onApproval?: (approved: boolean, remember: boolean) => void;
  messages: ChatMessage[]; streaming: string; busy: boolean; error: string;
  text: string; setText: (t: string) => void; onSend: () => void; onStop: () => void;
  /** Reload the persisted messages after an artifact edit. */
  onReloadMessages?: () => Promise<void>;
  /** Ask the agent for a revised artifact page. */
  onReviseArtifact?: (instruction: string, lang?: string) => void;
  connections: Connection[]; connectionId: string; model?: string;
  /** Provider + model picked in the composer for the next turns. */
  onModelChange?: (connectionId: string, model: string) => void;
  hasConnections: boolean;
  activity?: { agentId?: string; activity: Activity };
  steps?: AgentStep[];
  showUsage?: boolean;
  /** Files staged for the next message. */
  attachments?: Attachment[];
  onPickFiles?: () => void;
  onRemoveAttachment?: (index: number) => void;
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
  // Artifact preview: one open at a time, closed when the thread changes.
  const [artifact, setArtifact] = useState<OpenArtifact | null>(null);
  useEffect(() => { setArtifact(null); }, [messages[0]?.id]);
  // Per-turn checkpoints (restore the files an agent turn touched).
  const [points, setPoints] = useState<CheckpointInfo[] | null>(null);
  const [diffs, setDiffs] = useState<CheckpointDiff[] | null>(null);
  const [diffPoint, setDiffPoint] = useState('');
  const [interrupted, setInterrupted] = useState(false);
  const [resuming, setResuming] = useState(false);
  useEffect(() => {
    if (!conversationId) { setInterrupted(false); return; }
    void api()('chat:interrupted')
      .then((rows) => setInterrupted(rows.some((row) => row.id === conversationId)))
      .catch(() => setInterrupted(false));
  }, [conversationId, messages.length]);

  const loadDiff = async (id: string) => {
    setDiffPoint(id);
    try { setDiffs(await api()('checkpoints:diff', { id })); } catch { setDiffs([]); }
  };

  const resumeTurn = async () => {
    if (!conversationId || resuming) return;
    setResuming(true);
    try { await api()('chat:resume', { conversationId }); } catch { /* shown by chat error */ }
    setResuming(false);
    setInterrupted(false);
    onReloadMessages?.();
  };
  const [pointsOpen, setPointsOpen] = useState(false);
  const [pointsBusy, setPointsBusy] = useState('');
  useEffect(() => { setPoints(null); setPointsOpen(false); }, [conversationId]);
  const loadPoints = async () => {
    if (!conversationId) return;
    try { setPoints(await api()('checkpoints:list', { conversationId })); } catch { setPoints([]); }
  };
  const togglePoints = async () => {
    if (!pointsOpen) await loadPoints();
    setPointsOpen((value) => !value);
  };
  const restorePoint = async (id: string) => {
    setPointsBusy(id);
    try {
      await api()('checkpoints:revert', { id });
      await onReloadMessages?.();
      await loadPoints();
    } finally { setPointsBusy(''); }
  };
  // Reveal tokens at a steady pace: the answer flows instead of popping in chunks.
  const smoothStream = useSmoothStream(stripActionLines(streaming));
  const visible: ChatMessage[] = streaming
    ? [...cleaned.filter((m) => m.content.trim() !== ''),
       { id: 'streaming', role: 'assistant', content: smoothStream }]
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
      <div className="agent-bar" style={projectPath ? { display: 'none' } : undefined}>
        {agents.map((a, i) => (
          <button
            key={a.id}
            className={`agent-pill ${a.id === agent?.id ? 'selected' : ''}`}
            style={{ animationDelay: `${Math.min(i, 12) * 28}ms` }}
            onClick={() => { if (a.id !== agent?.id) onAgent(a.id); }}
            title={a.description || a.name}
            aria-pressed={a.id === agent?.id}
          >
            <AgentAvatar name={a.name} index={i} size={22} />
            <span>{a.name}</span>
          </button>
        ))}
      </div>

      <div className="project-bar">
        <PapIcon name="code" size={13} />
        <span className="project-path" title={projectPath || t('chat.noProject')}>{projectPath || t('chat.noProject')}</span>
        <button type="button" className="project-btn" onClick={onPickProject}>
          {projectPath ? t('chat.changeProject') : t('chat.openProject')}
        </button>
        {projectPath && conversationId && (
          <div className="checkpoint-menu">
            <button type="button" className="project-btn" onClick={() => { void togglePoints(); }}>
              {t('chat.restore')}
            </button>
            {pointsOpen && (
              <div className="checkpoint-pop">
                <div className="checkpoint-title">{t('chat.checkpoints')}</div>
                {!points?.length && <div className="muted">{t('chat.noCheckpoints')}</div>}
                {points?.map((point) => (
                  <div key={point.id} style={{ display: 'flex', gap: 4, alignItems: 'center' }}>
                    <button
                      type="button"
                      style={{ flex: 1 }}
                      disabled={point.reverted || pointsBusy === point.id}
                      onClick={() => { void restorePoint(point.id); }}
                    >
                      {new Date(point.created_at).toLocaleString()} · {point.files} {t('chat.files')}
                      {point.skipped ? ` (${point.skipped} ${t('chat.skipped')})` : ''}
                      {point.reverted ? ` · ${t('chat.restored')}` : ''}
                    </button>
                    <button type="button" onClick={() => { void loadDiff(point.id); }}>{t('chat.diff')}</button>
                  </div>
                ))}
              </div>
            )}
          </div>
        )}
      </div>

      {diffs && (
        <div className="card" style={{ margin: '8px 18px 0', maxHeight: 320, overflow: 'auto' }}>
          <div className="form-actions" style={{ justifyContent: 'space-between' }}>
            <strong>{t('chat.diffTitle')}</strong>
            <button type="button" className="text-btn" onClick={() => setDiffs(null)}>{t('chat.diffClose')}</button>
          </div>
          {!diffs.length && <p className="card-sub">{t('chat.diffEmpty')}</p>}
          {diffs.map((file) => (
            <details key={file.relative} style={{ marginTop: 6 }}>
              <summary>{file.relative} (+{file.added} / −{file.removed})</summary>
              <pre className="skill-preview log-preview">{file.diff}</pre>
              <button type="button" className="btn" onClick={() => { void api()('checkpoints:revertFile', { id: diffPoint, relative: file.relative }).then(() => { setDiffs(null); onReloadMessages?.(); }); }}>{t('chat.revertFile')}</button>
            </details>
          ))}
        </div>
      )}

      {interrupted && (
        <div className="banner info" style={{ margin: '8px 18px 0' }}>
          <span>{t('chat.interrupted')}</span>
          <button type="button" className="btn" disabled={resuming} onClick={() => { void resumeTurn(); }}>{t('chat.resume')}</button>
        </div>
      )}

      <div className="messages" ref={messagesRef}>
        {showUsage && <ConversationUsage messages={messages} t={t} />}
        {empty ? (
          <div className="thread-empty" key={agent?.id || 'none'}>
            <AgentAvatar name={agent?.name || 'OpenHarness'} size={54} />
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
                    className={`message ${m.role === 'user' ? 'user' : 'assistant'} ${streamingBubble ? 'streaming' : ''}`}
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
                      <AttachmentList files={m.attachments} />
                      {m.content ? (
                        // Model output is markdown; artifacts (```html) become
                        // previewable cards instead of raw code dumps.
                        <MessageContent
                          content={m.content}
                          idPrefix={m.id || `msg-${i}`}
                          messageId={m.id && m.id !== 'local' && m.id !== 'streaming' ? m.id : ''}
                          onOpenArtifact={setArtifact}
                          t={t}
                        />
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
        {approval && (
          <div className="approval-card" role="alertdialog" aria-label={t('approval.title')}>
            <strong>{t('approval.title')}</strong>
            <p>{t('approval.body', { tool: approval.tool, reason: approval.reason })}</p>
            <code>{approval.detail}</code>
            <div className="form-actions">
              <button type="button" className="btn btn-primary" onClick={() => onApproval?.(true, false)}>{t('approval.allow')}</button>
              <button type="button" className="btn" onClick={() => onApproval?.(true, true)}>{t('approval.always')}</button>
              <button type="button" className="btn" onClick={() => onApproval?.(false, false)}>{t('approval.deny')}</button>
            </div>
          </div>
        )}
        {handoff && (
          <div className="banner info browser-handoff">
            <PapIcon name="globe" size={13} />
            <span>{t('browser.handoff', { reason: handoff.reason })}</span>
            <button type="button" className="btn" onClick={onShowBrowser}>{t('browser.show')}</button>
            <button type="button" className="btn" onClick={onDismissHandoff}>{t('browser.dismiss')}</button>
          </div>
        )}
        {error && (
          <div className="banner"><PapIcon name="shield" size={13} /> <span>{error}</span></div>
        )}
        {!hasConnections && (
          <div className="banner info"><PapIcon name="settings" size={13} /> <span>{t('chat.noConnectionBanner')}</span></div>
        )}
        <div className="composer">
          <AttachmentList files={attachments} onRemove={onRemoveAttachment} />
          <textarea
            value={text}
            rows={1}
            placeholder={agent ? t('chat.placeholderAgent', { agent: agent.name }) : t('chat.placeholder')}
            onChange={(e) => setText(e.target.value)}
            onKeyDown={(e) => { if (e.key === 'Enter' && !e.shiftKey) { e.preventDefault(); onSend(); } }}
          />
          <div className="composer-tools">
            <button type="button" className="composer-attach" title={t('chat.attach')} aria-label={t('chat.attach')} onClick={onPickFiles}>
              <svg width="15" height="15" viewBox="0 0 24 24" fill="none" aria-hidden="true">
                <path d="M8.5 12.5l6.2-6.2a3.4 3.4 0 014.8 4.8l-8 8a5.4 5.4 0 01-7.6-7.6l7.4-7.4" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
              </svg>
            </button>
            <button
              type="button"
              className={`composer-think ${think ? 'active' : ''}`}
              title={t('chat.thinkHint')}
              aria-pressed={!!think}
              onClick={() => onThinkChange?.(!think)}
            >
              <PapIcon name="sparkles" size={13} />
              <span>{t('chat.think')}</span>
            </button>
            {connections.length > 0 ? (() => {
              const active = connections.find((c) => c.id === connectionId) ?? connections[0];
              const activeModels = active ? (active.models?.length ? active.models : [active.model]) : [];
              const activeModel = model && activeModels.includes(model) ? model : activeModels[0] || active?.model || '';
              return (
                <label className="composer-context" title={t('chat.connection')}>
                  <select
                    className="select mini"
                    value={`${active?.id ?? ''}::${activeModel}`}
                    onChange={(e) => {
                      const raw = e.target.value;
                      const cut = raw.indexOf('::');
                      const nextConnection = cut === -1 ? raw : raw.slice(0, cut);
                      const nextModel = cut === -1 ? '' : raw.slice(cut + 2);
                      onModelChange?.(nextConnection, nextModel);
                    }}
                  >
                    {connections.map((c) => {
                      const list = c.models?.length ? c.models : [c.model];
                      return (
                        <optgroup key={c.id} label={c.name}>
                          {list.map((m) => <option key={`${c.id}:${m}`} value={`${c.id}::${m}`}>{c.name} · {m}</option>)}
                        </optgroup>
                      );
                    })}
                  </select>
                </label>
              );
            })() : (
              <span className="composer-context muted">{t('top.noConnectionApi')}</span>
            )}
            {busy
              ? <button className="composer-send stop" onClick={onStop}>{t('chat.stopShort')}</button>
              : <button className="composer-send" disabled={!text.trim() && !attachments?.length} onClick={onSend}>{t('chat.send')}</button>}
          </div>
        </div>
        <div className="composer-hint">{t('chat.enterHint')}</div>
      </div>

      {artifact && (
        <ArtifactPanel
          part={artifact.part}
          initialTab={artifact.tab}
          onClose={() => setArtifact(null)}
          onSave={artifact.messageId ? async (code) => {
            await api()('artifact:save', { messageId: artifact.messageId, index: artifact.part.index, code });
            await onReloadMessages?.();
          } : undefined}
          onRegenerate={onReviseArtifact ? (instruction, lang) => { setArtifact(null); onReviseArtifact(instruction, lang); } : undefined}
          t={t}
        />
      )}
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
