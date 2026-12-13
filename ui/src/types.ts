/** Data shapes shared by the Tauri shell, the mock adapter and the views. */

export type ProviderKind = 'claude' | 'openai' | 'custom';

/** A saved provider connection. The API key never comes back from the shell. */
export interface Connection {
  id: string;
  name: string;
  type: ProviderKind;
  baseUrl?: string | null;
  model: string;
}

/** A connection being created or edited, with its secret. */
export interface ConnectionDraft extends Connection {
  apiKey?: string;
}

export interface Conversation {
  id: string;
  title: string;
  agentId: string | null;
  connectionId: string | null;
  projectPath: string | null;
  createdAt: string;
}

export interface ToolCallView {
  name: string;
}

export interface Message {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  createdAt: string;
  toolCalls?: ToolCallView[];
}

export interface Agent {
  id: string;
  name: string;
  description: string;
  icon: string;
  tools: string[];
}

export interface Checkpoint {
  id: string;
  label: string;
  createdAt: string;
  reverted: boolean;
}

export interface AppInfo {
  version: string;
}

export interface TokenUsage {
  input: number;
  output: number;
  total: number;
  estimated: boolean;
}

/* ---------------------------------- teams --------------------------------- */

export interface TeamFolder {
  path: string;
  writable: boolean;
}

export interface Team {
  id: string;
  name: string;
  agentIds: string[];
  folders: TeamFolder[];
  allowRun: boolean;
  createdAt: string;
}

export interface TeamDraft {
  id?: string;
  name: string;
  agentIds: string[];
  folders: TeamFolder[];
  allowRun: boolean;
}

export interface Mission {
  id: string;
  teamId: string;
  title: string;
  status: string;
  result: string | null;
  createdAt: string;
}

export interface MissionEvent {
  id: string;
  missionId: string;
  agentId: string;
  content: string;
  createdAt: string;
}

export type MissionStatus = 'running' | 'done' | 'failed' | 'cancelled';

export interface TeamChatThread {
  id: string;
  teamId: string;
  title: string;
  createdAt: string;
}

/* ------------------------------- automations ------------------------------ */

export type ScheduleKind = 'hourly' | 'daily' | 'interval';

export interface AutomationSchedule {
  kind: ScheduleKind;
  /** `HH:MM` for daily, minutes for interval. */
  value?: string | number;
}

export interface Automation {
  id: string;
  title: string;
  agentId: string;
  connectionId: string;
  prompt: string;
  projectPath: string | null;
  schedule: AutomationSchedule;
  enabled: boolean;
  nextRunAt: string | null;
  lastRunAt: string | null;
}

export interface AutomationDraft {
  id?: string;
  title: string;
  agentId: string;
  connectionId: string;
  prompt: string;
  projectPath: string | null;
  schedule: AutomationSchedule;
  enabled: boolean;
}

export type AutomationRunStatus = 'running' | 'done' | 'failed' | 'cancelled';

export interface AutomationRun {
  id: string;
  automationId: string;
  status: AutomationRunStatus;
  message: string;
  startedAt: string;
  finishedAt: string | null;
}

/* ----------------------------------- mcp ---------------------------------- */

export type McpTransport = 'stdio' | 'http';
export type McpStatus = 'disconnected' | 'connected' | 'error';

export interface McpServer {
  name: string;
  transport: McpTransport;
  command?: string;
  args?: string[];
  url?: string;
  status: McpStatus;
  error?: string | null;
  tools?: string[];
}

/* --------------------------------- skills --------------------------------- */

export interface Skill {
  name: string;
  description: string;
  source: string;
}

export interface SkillBody extends Skill {
  body: string;
}

/* ---------------------------------- state --------------------------------- */

export type ToolState = 'running' | 'done' | 'failed';

/** One normalised chat event, whatever the transport. */
export type ChatEvent =
  | { kind: 'delta'; conversationId: string; text: string }
  | { kind: 'thinking'; conversationId: string; text: string }
  | {
      kind: 'tool';
      conversationId: string;
      name: string;
      state: ToolState;
      output?: string;
      isError?: boolean;
    }
  | { kind: 'done'; conversationId: string; text: string; usage?: TokenUsage }
  | { kind: 'error'; conversationId: string; message: string }
  | { kind: 'mission'; missionId: string; agentId: string; content: string }
  | { kind: 'missionDone'; missionId: string; status: MissionStatus }
  | { kind: 'teamchatTurn'; threadId: string; agentId: string; text: string }
  | { kind: 'approval'; id: string; tool: string; detail: string; reason: string };

export type Unsubscribe = () => void;
