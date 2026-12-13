/**
 * Typed client for the Rust shell.
 *
 * Inside Tauri every call maps to a `#[tauri::command]` with the same name.
 * In a plain browser (`npm run dev` without the shell) the mock adapter keeps
 * the interface usable for design review.
 *
 * Arguments use camelCase keys, which Tauri maps to the snake_case command
 * parameters.
 */

import { invoke } from '@tauri-apps/api/core';
import { listen, type UnlistenFn } from '@tauri-apps/api/event';
import * as mock from './mock';
import type {
  Agent,
  AppInfo,
  Automation,
  AutomationDraft,
  AutomationRun,
  ChatEvent,
  Checkpoint,
  Connection,
  ConnectionDraft,
  Conversation,
  McpServer,
  Message,
  Mission,
  MissionEvent,
  MissionStatus,
  Skill,
  SkillBody,
  Team,
  TeamChatThread,
  TeamDraft,
  TokenUsage,
  Unsubscribe
} from './types';

/** True when the page runs inside the Tauri webview. */
export const isTauri: boolean =
  typeof window !== 'undefined' && '__TAURI_INTERNALS__' in window;

async function call<T>(command: string, args?: Record<string, unknown>): Promise<T> {
  if (!isTauri) {
    return (await mock.call(command, args)) as T;
  }
  return invoke<T>(command, args);
}

export function initApp(): Promise<AppInfo> {
  return call<AppInfo>('init_app');
}

export function getSetting(key: string): Promise<string | null> {
  return call<string | null>('get_setting', { key });
}

export function setSetting(key: string, value: string): Promise<void> {
  return call<void>('set_setting', { key, value });
}

export function listConnections(): Promise<Connection[]> {
  return call<Connection[]>('list_connections');
}

export function saveConnection(connection: ConnectionDraft): Promise<Connection> {
  return call<Connection>('save_connection', { connection });
}

export function deleteConnection(id: string): Promise<void> {
  return call<void>('delete_connection', { id });
}

export function testConnection(connection: ConnectionDraft): Promise<void> {
  return call<void>('test_connection', { connection });
}

export function listAgents(): Promise<Agent[]> {
  return call<Agent[]>('list_agents');
}

export function saveAgent(agent: Agent): Promise<Agent> {
  return call<Agent>('save_agent', { agent });
}

export function deleteAgent(id: string): Promise<void> {
  return call<void>('delete_agent', { id });
}

export function createConversation(
  title: string,
  agentId?: string | null,
  connectionId?: string | null
): Promise<Conversation> {
  return call<Conversation>('create_conversation', { title, agentId, connectionId });
}

export function listConversations(): Promise<Conversation[]> {
  return call<Conversation[]>('list_conversations');
}

export function conversationMessages(id: string): Promise<Message[]> {
  return call<Message[]>('conversation_messages', { id });
}

export function renameConversation(id: string, title: string): Promise<void> {
  return call<void>('rename_conversation', { id, title });
}

export function deleteConversation(id: string): Promise<void> {
  return call<void>('delete_conversation', { id });
}

export function setConversationProject(id: string, path: string | null): Promise<void> {
  return call<void>('set_conversation_project', { id, path });
}

export function pickProjectFolder(): Promise<string | null> {
  return call<string | null>('pick_project_folder');
}

export function listCheckpoints(conversationId: string): Promise<Checkpoint[]> {
  return call<Checkpoint[]>('list_checkpoints', { conversationId });
}

export function revertCheckpoint(id: string): Promise<number> {
  return call<number>('revert_checkpoint', { id });
}

export function sendChat(
  conversationId: string,
  connectionId: string,
  content: string
): Promise<void> {
  return call<void>('send_chat', { conversationId, connectionId, content });
}

export function stopChat(conversationId: string): Promise<void> {
  return call<void>('stop_chat', { conversationId });
}

/* ---------------------------------- teams --------------------------------- */

export function listTeams(): Promise<Team[]> {
  return call<Team[]>('list_teams');
}

export function saveTeam(team: TeamDraft): Promise<Team> {
  return call<Team>('save_team', { team });
}

export function deleteTeam(id: string): Promise<void> {
  return call<void>('delete_team', { id });
}

export function startMission(teamId: string, title: string, task: string): Promise<Mission> {
  return call<Mission>('start_mission', { teamId, title, task });
}

export function stopMission(missionId: string): Promise<void> {
  return call<void>('stop_mission', { missionId });
}

export function listMissions(teamId: string): Promise<Mission[]> {
  return call<Mission[]>('list_missions', { teamId });
}

export function missionEvents(missionId: string): Promise<MissionEvent[]> {
  return call<MissionEvent[]>('mission_events', { missionId });
}

export function teamchatCreate(teamId: string): Promise<TeamChatThread> {
  return call<TeamChatThread>('teamchat_create', { teamId });
}

export function teamchatList(teamId: string): Promise<TeamChatThread[]> {
  return call<TeamChatThread[]>('teamchat_list', { teamId });
}

export function teamchatMessages(threadId: string): Promise<Message[]> {
  return call<Message[]>('teamchat_messages', { threadId });
}

export function teamchatSend(threadId: string, message: string): Promise<void> {
  return call<void>('teamchat_send', { threadId, message });
}

export function teamchatStop(threadId: string): Promise<void> {
  return call<void>('teamchat_stop', { threadId });
}

/* ------------------------------ virtual machines --------------------------- */

export function vmeCreate(name: string, teamId: string): Promise<{ id: string; name: string }> {
  return call<{ id: string; name: string }>('vme_create', { name, teamId });
}

export function vmeList(): Promise<{ id: string; name: string; teamId: string }[]> {
  return call<{ id: string; name: string; teamId: string }[]>('vme_list');
}

export function vmeDelete(id: string): Promise<void> {
  return call<void>('vme_delete', { id });
}

export function vmeFiles(id: string): Promise<{ name: string; type: string; size?: number }[]> {
  return call<{ name: string; type: string; size?: number }[]>('vme_files', { id });
}

/* ----------------------------------- mcp ---------------------------------- */

export function mcpList(): Promise<McpServer[]> {
  return call<McpServer[]>('mcp_list');
}

export function mcpSave(server: McpServer): Promise<McpServer> {
  return call<McpServer>('mcp_save', { server });
}

export function mcpDelete(name: string): Promise<void> {
  return call<void>('mcp_delete', { name });
}

export function mcpConnect(name: string): Promise<McpServer> {
  return call<McpServer>('mcp_connect', { name });
}

export function mcpDisconnect(name: string): Promise<void> {
  return call<void>('mcp_disconnect', { name });
}

export function mcpStatus(): Promise<McpServer[]> {
  return call<McpServer[]>('mcp_status');
}

/* --------------------------------- skills --------------------------------- */

export function skillsList(): Promise<Skill[]> {
  return call<Skill[]>('skills_list');
}

export function skillsRead(name: string): Promise<SkillBody> {
  return call<SkillBody>('skills_read', { name });
}

export function skillsReload(): Promise<Skill[]> {
  return call<Skill[]>('skills_reload');
}

/* -------------------------------- web search ------------------------------- */

export function searchConfig(): Promise<Record<string, unknown>> {
  return call<Record<string, unknown>>('search_config');
}

export function searchSave(config: Record<string, unknown>): Promise<void> {
  return call<void>('search_save', { config });
}

export function searchTest(): Promise<void> {
  return call<void>('search_test');
}

/* ------------------------------- automations ------------------------------ */

export function automationsList(): Promise<Automation[]> {
  return call<Automation[]>('automations_list');
}

export function automationsSave(automation: AutomationDraft): Promise<Automation> {
  return call<Automation>('automations_save', { automation });
}

export function automationsDelete(id: string): Promise<void> {
  return call<void>('automations_delete', { id });
}

export function automationsRuns(id: string): Promise<AutomationRun[]> {
  return call<AutomationRun[]>('automations_runs', { id });
}

export function automationsRun(id: string): Promise<AutomationRun> {
  return call<AutomationRun>('automations_run', { id });
}

/* -------------------------------- approvals ------------------------------- */

export function approvalRespond(id: string, approved: boolean): Promise<void> {
  return call<void>('approval_respond', { id, approved });
}

/* ---------------------------------- events -------------------------------- */

interface ChatDeltaPayload {
  conversationId: string;
  text?: string;
}

interface ChatToolPayload {
  conversationId: string;
  name: string;
  state: 'running' | 'done' | 'failed';
  output?: string;
  isError?: boolean;
}

interface ChatDonePayload {
  conversationId: string;
  text?: string;
  usage?: TokenUsage;
}

interface ChatErrorPayload {
  conversationId: string;
  message?: string;
}

interface MissionEventPayload {
  missionId: string;
  agentId: string;
  content: string;
}

interface MissionDonePayload {
  missionId: string;
  status: MissionStatus;
}

interface TeamChatTurnPayload {
  threadId: string;
  agentId: string;
  text: string;
}

interface ApprovalPayload {
  id: string;
  tool: string;
  detail: string;
  reason: string;
}

/**
 * Subscribe to every chat, mission, team-chat and approval event. Resolves
 * with an unsubscribe function, which also works when the subscription is
 * disposed before `listen` settles.
 */
export async function onChatEvent(handler: (event: ChatEvent) => void): Promise<Unsubscribe> {
  if (!isTauri) {
    return mock.onChatEvent(handler);
  }
  const unlisteners: UnlistenFn[] = await Promise.all([
    listen<ChatDeltaPayload>('chat:delta', (event) =>
      handler({
        kind: 'delta',
        conversationId: event.payload.conversationId,
        text: event.payload.text ?? ''
      })
    ),
    listen<ChatDeltaPayload>('chat:thinking', (event) =>
      handler({
        kind: 'thinking',
        conversationId: event.payload.conversationId,
        text: event.payload.text ?? ''
      })
    ),
    listen<ChatToolPayload>('chat:tool', (event) =>
      handler({
        kind: 'tool',
        conversationId: event.payload.conversationId,
        name: event.payload.name,
        state: event.payload.state,
        output: event.payload.output,
        isError: event.payload.isError
      })
    ),
    listen<ChatDonePayload>('chat:done', (event) =>
      handler({
        kind: 'done',
        conversationId: event.payload.conversationId,
        text: event.payload.text ?? '',
        usage: event.payload.usage
      })
    ),
    listen<ChatErrorPayload>('chat:error', (event) =>
      handler({
        kind: 'error',
        conversationId: event.payload.conversationId,
        message: event.payload.message ?? 'Erreur du fournisseur.'
      })
    ),
    listen<MissionEventPayload>('mission:event', (event) =>
      handler({
        kind: 'mission',
        missionId: event.payload.missionId,
        agentId: event.payload.agentId,
        content: event.payload.content
      })
    ),
    listen<MissionDonePayload>('mission:done', (event) =>
      handler({
        kind: 'missionDone',
        missionId: event.payload.missionId,
        status: event.payload.status
      })
    ),
    listen<TeamChatTurnPayload>('teamchat:turn', (event) =>
      handler({
        kind: 'teamchatTurn',
        threadId: event.payload.threadId,
        agentId: event.payload.agentId,
        text: event.payload.text
      })
    ),
    listen<ApprovalPayload>('approval:request', (event) =>
      handler({
        kind: 'approval',
        id: event.payload.id,
        tool: event.payload.tool,
        detail: event.payload.detail,
        reason: event.payload.reason
      })
    )
  ]);
  return () => {
    for (const unlisten of unlisteners) {
      unlisten();
    }
  };
}
