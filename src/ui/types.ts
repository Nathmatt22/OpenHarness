import type { StudyKind, StudyMaterial } from '../../shared/study';
export type { StudyKind, StudyMaterial } from '../../shared/study';

export interface Agent { id: string; name: string; description: string; instructions: string; icon: string; tools: string; custom: number; }
export interface Connection { id: string; name: string; type: string; base_url: string; model: string; models?: string[]; created_at: string; }
export interface Conversation { id: string; title: string; agent_id: string; connection_id: string | null; model?: string | null; team_id?: string | null; folder_id?: string | null; project_path?: string | null; created_at: string; }
/** Optional web-search API configured in Settings. */
export interface SearchProviderInfo { id: string; label: string; endpoint: string; keyHint: string; docs: string; }
export interface SearchConfig { providers: SearchProviderInfo[]; provider: string; hasKey: boolean; }
/** One per-turn file checkpoint shown in a chat. */
export interface CheckpointInfo { id: string; label: string; created_at: string; files: number; skipped: number; reverted: boolean; }
/** A saved site login the agent may use (the password never leaves the main process). */
export interface SiteAccount { id: string; name: string; site: string; login_url: string; username: string; notes: string; hasPassword: boolean; created_at: string; }
/** Agent browser window state. */
export interface BrowserStatus { open: boolean; visible: boolean; url: string; title: string; }
/** Human handoff requested by the agent browser (captcha, login…). */
export interface BrowserHandoff { reason: string; url: string; }
/** One file's diff inside a checkpoint. */
export interface CheckpointDiff { relative: string; skipped: boolean; deleted?: boolean; added: number; removed: number; diff: string; }
/** A scheduled agent run. */
export interface Automation {
  id: string; title: string; agent_id: string | null; connection_id: string | null; prompt: string;
  project_path: string | null; schedule_kind: 'daily' | 'interval' | 'hourly'; schedule_value: string;
  enabled: number; notify: number; next_run_at: string | null; last_run_at: string | null; created_at: string;
}
export interface AutomationRun { id: string; started_at: string; finished_at: string | null; status: string; message: string | null; conversation_id: string | null; }

/** Local token consumption aggregate (no provider call). */
export interface UsageSummary {
  totals: { input: number; output: number; messages: number; estimated: number };
  days: { day: string; tokens: number; messages: number }[];
  conversations: { id: string; title: string; tokens: number }[];
}

/** Sensitive tool waiting for the user's approval. */
export interface ApprovalRequest { id: string; conversationId: string; tool: string; reason: string; detail: string; }
/** A discussion folder shown in the sidebar. */
export interface Folder { id: string; name: string; created_at: string; }
/** A file the user attached to a message (payload kept inline). */
export interface Attachment { name: string; mime: string; size: number; kind: 'image' | 'pdf' | 'text'; data?: string; text?: string; }
export interface ChatMessage {
  id: string; role: string; content: string; agent_id?: string | null; created_at?: string;
  attachments?: Attachment[];
  /** Token usage and generation time of one assistant answer (optional). */
  input_tokens?: number | null; output_tokens?: number | null;
  duration_ms?: number | null; tokens_estimated?: number | null;
}
/** One live step of an agent turn (thinking, web page, tool call…). */
export interface AgentStep {
  id: string; kind: import('../../shared/tool-results').StepKind; detail?: string; text?: string; status: 'running' | 'done' | 'failed';
  /** Epoch milliseconds when the step started and finished (when observed). */
  startedAt?: number; endedAt?: number;
}
export interface Team { id: string; name: string; agent_ids: string; folders: string | null; allow_run?: number; virtual_machine?: string | null; vm_allow_run?: number; created_at: string; }
export interface WorkspaceEntry { name: string; type: 'file' | 'folder'; size?: number; }
export interface WorkspaceListing { folder: string; entries: WorkspaceEntry[]; }
export interface VmPage { label: string; url: string; }
/** A virtual machine environment (PC virtuel) usable by one team. */
export interface Vme { id: string; name: string; teamId: string | null; pages: VmPage[]; created_at: string; path: string; ready: boolean; }
export interface MissionEvent { missionId: string; agentId: string; content: string; created_at?: string; }
export interface Endpoints { claude: string; openai: string; }

/** Latest desktop release offered by the in-app updater. */
export interface DesktopUpdate { version: string; notes: string; asset: string; url: string; size: number; }

/** One MCP server exposed to agents (Model Context Protocol over stdio). */
export interface McpStatus {
  name: string;
  config: { command: string; args?: string[]; env?: Record<string, string>; cwd?: string };
  state: 'stopped' | 'starting' | 'ready' | 'error';
  tools: { name: string; description?: string }[];
  error?: string;
}

/** One skill discovered on disk (Claude, Codex/GPT, OpenHarness or project). */
export interface SkillInfo {
  id: string;
  name: string;
  description: string;
  source: string;
  folder: string;
  files: number;
}

export interface SkillSource { source: string; dir: string; exists: boolean; }
/** One entry of the code-mode file panel. */
export interface ProjectEntry { path: string; folder: boolean; }
/** One command run in the code-mode terminal. */
export interface TerminalRun { command: string; output: string; isError: boolean; }

/** Local debug journal exposed in settings. */
export interface DebugLogInfo { enabled: boolean; path: string; exists: boolean; size: number; }

export interface AppData {
  agents: Agent[];
  connections: Connection[];
  conversations: Conversation[];
  folders?: Folder[];
  teams: Team[];
  vmes?: Vme[];
  settings: Record<string, string>;
  endpoints?: Endpoints;
  /** Running desktop version, shown by the update card. */
  version?: string;
  encryptionAvailable?: boolean;
}

export interface Invoke {
  (channel: 'app:init'): Promise<AppData>;
  (channel: 'settings:get', data: { key: string }): Promise<string | null>;
  (channel: 'settings:set', data: { key: string; value: string }): Promise<boolean>;
  (channel: 'connection:save', data: { id?: string; name: string; type: string; baseUrl?: string; apiKey?: string; model: string; models?: string[] }): Promise<{ id: string }>;
  (channel: 'connection:delete', data: { id: string }): Promise<boolean>;
  (channel: 'connection:test', data: { id?: string; type?: string; baseUrl?: string; apiKey?: string; model?: string }): Promise<boolean>;
  (channel: 'conversation:create', data: { agentId: string; connectionId?: string | null; model?: string | null; title?: string; incognito?: boolean; projectPath?: string | null }): Promise<{ id: string }>;
  (channel: 'conversation:setProject', data: { id: string; projectPath: string | null; agentId?: string }): Promise<boolean>;
  (channel: 'conversation:setModel', data: { id: string; connectionId?: string | null; model?: string | null }): Promise<boolean>;
  (channel: 'project:pick'): Promise<string | null>;
  (channel: 'project:files', data: { path: string }): Promise<ProjectEntry[]>;
  (channel: 'project:read', data: { path: string; relative: string }): Promise<string>;
  (channel: 'project:run', data: { path: string; command: string }): Promise<{ output: string; isError: boolean }>;
  (channel: 'checkpoints:list', data: { conversationId: string }): Promise<CheckpointInfo[]>;
  (channel: 'checkpoints:revert', data: { id: string }): Promise<{ restored: number; deleted: number; skipped: number }>;
  (channel: 'search:config'): Promise<SearchConfig>;
  (channel: 'search:save', data: { provider: string; apiKey?: string; clearKey?: boolean }): Promise<{ provider: string; hasKey: boolean }>;
  (channel: 'search:test', data: { provider: string; apiKey?: string }): Promise<string>;
  (channel: 'accounts:list'): Promise<SiteAccount[]>;
  (channel: 'accounts:save', data: { id?: string; name: string; site: string; loginUrl?: string; username: string; password?: string; notes?: string }): Promise<{ id: string }>;
  (channel: 'accounts:delete', data: { id: string }): Promise<boolean>;
  (channel: 'browser:status'): Promise<BrowserStatus>;
  (channel: 'browser:show'): Promise<BrowserStatus>;
  (channel: 'browser:hide'): Promise<BrowserStatus>;
  (channel: 'browser:close'): Promise<BrowserStatus>;
  (channel: 'approval:respond', data: { id: string; approved: boolean; tool?: string; remember?: boolean }): Promise<{ ok: boolean }>;
  (channel: 'debug:explain', data?: { connectionId?: string }): Promise<{ text: string; logBytes: number }>;
  (channel: 'debug:export'): Promise<{ canceled: boolean; path?: string }>;
  (channel: 'usage:summary'): Promise<UsageSummary>;
  (channel: 'chat:interrupted'): Promise<{ id: string; title: string; agent_id: string; started_at: string }[]>;
  (channel: 'chat:resume', data: { conversationId: string; think?: boolean }): Promise<string>;
  (channel: 'checkpoints:diff', data: { id: string }): Promise<CheckpointDiff[]>;
  (channel: 'checkpoints:revertFile', data: { id: string; relative: string }): Promise<string>;
  (channel: 'automations:list'): Promise<Automation[]>;
  (channel: 'automations:runs', data: { automationId: string }): Promise<AutomationRun[]>;
  (channel: 'automations:save', data: Partial<Automation> & { title: string; prompt: string; scheduleKind: string; scheduleValue: string }): Promise<{ id: string; description: string }>;
  (channel: 'automations:delete', data: { id: string }): Promise<boolean>;
  (channel: 'automations:run', data: { id: string }): Promise<boolean>;
  (channel: 'conversation:delete', data: { id: string }): Promise<boolean>;
  (channel: 'conversation:rename', data: { id: string; title: string }): Promise<boolean>;
  (channel: 'conversation:move', data: { id: string; folderId: string | null }): Promise<boolean>;
  (channel: 'link:open', data: { url: string }): Promise<boolean>;
  (channel: 'edits:list', data: { conversationId: string }): Promise<{ id: string; path: string; kind: string; created_at: string }[]>;
  (channel: 'edits:undo', data: { id: string }): Promise<boolean>;
  (channel: 'files:pick'): Promise<Attachment[]>;
  (channel: 'folders:create', data: { name: string }): Promise<{ id: string }>;
  (channel: 'folders:rename', data: { id: string; name: string }): Promise<boolean>;
  (channel: 'folders:delete', data: { id: string }): Promise<boolean>;
  (channel: 'conversation:messages', data: { id: string }): Promise<ChatMessage[]>;
  (channel: 'chat:send', data: { conversationId: string; agentId: string; content: string; attachments?: Attachment[]; think?: boolean; connectionId?: string | null; model?: string | null }): Promise<{ content: string }>;
  (channel: 'study:generate', data: { kind: StudyKind; topic: string; level?: string; count?: number; days?: number; notes?: string; attachments?: Attachment[]; connectionId?: string | null; lang?: 'fr' | 'en' }): Promise<{ material: StudyMaterial; model: string }>;
  (channel: 'chat:stop', data: { id: string }): Promise<boolean>;
  (channel: 'agent:save', data: { id?: string; name: string; description?: string; instructions: string }): Promise<{ id: string }>;
  (channel: 'agent:delete', data: { id: string }): Promise<boolean>;
  (channel: 'team:save', data: { id?: string; name: string; agentIds: string[]; folders?: string[]; allowRun?: boolean; virtualMachineId?: string; vmAllowRun?: boolean }): Promise<{ id: string }>;
  (channel: 'team:delete', data: { id: string }): Promise<boolean>;
  (channel: 'team:pickFolder'): Promise<string | null>;
  (channel: 'workspace:list', data: { teamId: string }): Promise<WorkspaceListing[]>;
  (channel: 'workspace:read', data: { teamId: string; relative: string }): Promise<string>;
  (channel: 'workspace:write', data: { teamId: string; relative: string; content: string }): Promise<string>;
  (channel: 'workspace:delete', data: { teamId: string; relative: string }): Promise<string>;
  (channel: 'workspace:mkdir', data: { teamId: string; relative: string }): Promise<string>;
  (channel: 'workspace:run', data: { teamId: string; command: string; wait?: boolean; cwd?: string }): Promise<string>;
  (channel: 'vme:create', data: { name: string; pages?: string[] }): Promise<{ id: string }>;
  (channel: 'vme:list'): Promise<Vme[]>;
  (channel: 'vme:delete', data: { id: string }): Promise<boolean>;
  (channel: 'vme:open', data: { id: string; page?: number }): Promise<string>;
  (channel: 'vme:files', data: { id: string; relative?: string }): Promise<WorkspaceEntry[]>;
  (channel: 'mcp:list'): Promise<McpStatus[]>;
  (channel: 'mcp:save', data: { name: string; config: { command: string; args?: string[]; env?: Record<string, string>; cwd?: string } }): Promise<{ name: string }>;
  (channel: 'mcp:delete', data: { name: string }): Promise<Record<string, unknown>>;
  (channel: 'mcp:connect', data: { name: string }): Promise<McpStatus>;
  (channel: 'mcp:disconnect', data: { name: string }): Promise<boolean>;
  (channel: 'mcp:status'): Promise<McpStatus[]>;
  (channel: 'skills:list'): Promise<{ skills: SkillInfo[]; sources: SkillSource[] }>;
  (channel: 'skills:reload'): Promise<{ count: number }>;
  (channel: 'skills:read', data: { id: string }): Promise<{ id: string; name: string; source: string; body: string }>;
  (channel: 'teamchat:create', data: { teamId: string; title?: string }): Promise<{ id: string }>;
  (channel: 'teamchat:list'): Promise<Conversation[]>;
  (channel: 'teamchat:messages', data: { id: string }): Promise<ChatMessage[]>;
  (channel: 'teamchat:send', data: { conversationId: string; content: string; mention?: string | null; attachments?: Attachment[] }): Promise<{ content: string }>;
  (channel: 'teamchat:stop', data: { id: string }): Promise<boolean>;
  (channel: 'mission:start', data: { teamId: string; task: string }): Promise<{ id: string; result: string }>;
  (channel: 'mission:stop', data: { id: string }): Promise<boolean>;
  (channel: 'mission:events', data: { id: string }): Promise<MissionEvent[]>;
  (channel: 'logs:info'): Promise<DebugLogInfo>;
  (channel: 'logs:tail', data?: { maxBytes?: number }): Promise<string>;
  (channel: 'logs:clear'): Promise<DebugLogInfo>;
  (channel: 'logs:reveal'): Promise<boolean>;
  (channel: 'clipboard:read'): Promise<string>;
  (channel: 'clipboard:write', data: { text: string }): Promise<boolean>;
  (channel: 'artifact:open', data: { name: string; html: string }): Promise<boolean>;
  (channel: 'artifact:save', data: { messageId: string; index: number; code: string }): Promise<{ content: string }>;
  (channel: 'update:check'): Promise<DesktopUpdate | null>;
  (channel: 'update:download', data: { info: DesktopUpdate }): Promise<{ path: string; name: string }>;
  (channel: 'update:install'): Promise<'installer' | 'appimage' | 'dmg' | 'folder'>;
  (channel: string, data?: any): Promise<any>;
  on(channel: string, callback: (data: any) => void): () => void;
}

export type Api = Invoke & { on: (channel: string, callback: (data: any) => void) => () => void };

export function api(): Api {
  const bridge = (window as any).openharness;
  if (!bridge) {
    // No Electron bridge (e.g. the Android companion build): fail with a clear,
    // localized-later message instead of a TypeError deep in the bridge call.
    const call = ((_channel: string) =>
      Promise.reject(new Error('Cette action nécessite l’application de bureau OpenHarness (aucun pont IPC ici).'))) as Api;
    call.on = () => () => undefined;
    return call;
  }
  const call = ((channel: string, data?: unknown) => bridge.invoke(channel, data)) as Api;
  call.on = (channel: string, callback: (data: any) => void) => bridge.on(channel, callback);
  return call;
}
