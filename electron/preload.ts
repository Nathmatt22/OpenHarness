import { contextBridge, ipcRenderer } from 'electron';

// This file runs as a **sandboxed** preload: its `require` only resolves
// `electron`, `events`, `timers` and `url`, so it must stay self-contained.
// Importing a local module here makes the whole preload fail and the renderer
// loses `window.openharness` ("aucun pont IPC ici"). The lists below are kept
// in sync with shared/ipc-channels.ts by shared/ipc-channels.test.ts.
const invokeChannels = new Set<string>([
  'app:init',
  'settings:get', 'settings:set',
  'feedback:config', 'feedback:send',
  'connection:save', 'connection:delete', 'connection:test',
  'conversation:create', 'conversation:list', 'conversation:messages',
  'conversation:delete', 'conversation:rename', 'conversation:move',
  'conversation:setProject', 'conversation:setModel', 'conversation:export', 'project:pick',
  'project:files', 'project:read', 'project:run',
  'checkpoints:list', 'checkpoints:revert',
  'search:config', 'search:save', 'search:test',
  'browser:status', 'browser:show', 'browser:hide', 'browser:close',
  'accounts:list', 'accounts:save', 'accounts:delete',
  'approval:respond',
  'debug:explain', 'debug:export', 'usage:summary',
  'chat:interrupted', 'chat:resume',
  'checkpoints:diff', 'checkpoints:revertFile',
  'automations:list', 'automations:runs', 'automations:save', 'automations:delete', 'automations:run',
  'folders:create', 'folders:rename', 'folders:delete',
  'link:open', 'files:pick', 'edits:list', 'edits:undo',
  'chat:send', 'chat:stop',
  'study:generate',
  'artifact:open', 'artifact:save',
  'agent:save', 'agent:delete',
  'team:save', 'team:delete', 'team:pickFolder',
  'workspace:list', 'workspace:read', 'workspace:write',
  'workspace:delete', 'workspace:mkdir', 'workspace:run',
  'vme:create', 'vme:list', 'vme:delete', 'vme:open', 'vme:files',
  'mcp:list', 'mcp:save', 'mcp:delete', 'mcp:connect', 'mcp:disconnect', 'mcp:status',
  'skills:list', 'skills:reload', 'skills:read',
  'teamchat:create', 'teamchat:list', 'teamchat:messages', 'teamchat:send', 'teamchat:stop',
  'mission:start', 'mission:stop', 'mission:events',
  'logs:info', 'logs:tail', 'logs:clear', 'logs:reveal',
  'clipboard:read', 'clipboard:write',
  'update:check', 'update:download', 'update:install'
]);
const eventChannels = new Set<string>([
  'chat:delta', 'chat:error',
  'mission:event', 'mission:done', 'mission:started',
  'agent:activity', 'agent:step',
  'teamchat:turn', 'teamchat:message',
  'conversation:updated',
  'browser:handoff',
  'approval:request',
  'update:progress'
]);

contextBridge.exposeInMainWorld('openharness', {
  invoke: (channel: string, data?: unknown) => { if (!invokeChannels.has(channel)) return Promise.reject(new Error('IPC method not allowed')); return ipcRenderer.invoke(channel, data); },
  on: (channel: string, callback: (data: unknown) => void) => { if (!eventChannels.has(channel)) throw new Error('IPC event not allowed'); const listener = (_: Electron.IpcRendererEvent, data: unknown) => callback(data); ipcRenderer.on(channel, listener); return () => ipcRenderer.removeListener(channel, listener); }
});
