/**
 * IPC allowlists shared by the Electron main process and the preload bridge.
 *
 * Both sides used to carry their own copy, and a channel added to one list but
 * not the other is rejected in the renderer with "IPC method not allowed"
 * (this is how `files:pick` broke). There is now a single source of truth.
 */
export const INVOKE_CHANNELS = [
  // application
  'app:init',
  'settings:get', 'settings:set',
  // in-app feedback (Supabase)
  'feedback:config', 'feedback:send',
  // connections
  'connection:save', 'connection:delete', 'connection:test',
  // conversations and folders
  'conversation:create', 'conversation:list', 'conversation:messages',
  'conversation:delete', 'conversation:rename', 'conversation:move',
  'conversation:setProject', 'conversation:setModel', 'conversation:export', 'project:pick',
  'project:files', 'project:read', 'project:run',
  'checkpoints:list', 'checkpoints:revert',
  'search:config', 'search:save', 'search:test',
  'browser:status', 'browser:show', 'browser:hide', 'browser:close',
  // saved site accounts the agent may use to log in
  'accounts:list', 'accounts:save', 'accounts:delete',
  'approval:respond',
  'debug:explain', 'debug:export', 'usage:summary',
  'chat:interrupted', 'chat:resume',
  'checkpoints:diff', 'checkpoints:revertFile',
  'automations:list', 'automations:runs', 'automations:save', 'automations:delete', 'automations:run',
  'folders:create', 'folders:rename', 'folders:delete',
  // chat turns and attachments
  'link:open', 'files:pick', 'edits:list', 'edits:undo',
  'chat:send', 'chat:stop',
  // study workspace (revision sheets, quizzes, flashcards, plans)
  'study:generate',
  // artifacts (interactive HTML previews)
  'artifact:open', 'artifact:save',
  // agents and teams
  'agent:save', 'agent:delete',
  'team:save', 'team:delete', 'team:pickFolder',
  'workspace:list', 'workspace:read', 'workspace:write',
  'workspace:delete', 'workspace:mkdir', 'workspace:run',
  // virtual machines
  'vme:create', 'vme:list', 'vme:delete', 'vme:open', 'vme:files',
  // MCP servers and skills
  'mcp:list', 'mcp:save', 'mcp:delete', 'mcp:connect', 'mcp:disconnect', 'mcp:status',
  'skills:list', 'skills:reload', 'skills:read',
  // team chat and missions
  'teamchat:create', 'teamchat:list', 'teamchat:messages', 'teamchat:send', 'teamchat:stop',
  'mission:start', 'mission:stop', 'mission:events',
  // diagnostics, clipboard, updates
  'logs:info', 'logs:tail', 'logs:clear', 'logs:reveal',
  'clipboard:read', 'clipboard:write',
  'update:check', 'update:download', 'update:install'
] as const;

export const EVENT_CHANNELS = [
  'chat:delta', 'chat:error',
  'mission:event', 'mission:done', 'mission:started',
  'agent:activity', 'agent:step',
  'teamchat:turn', 'teamchat:message',
  'conversation:updated',
  'browser:handoff',
  'approval:request',
  'update:progress'
] as const;
