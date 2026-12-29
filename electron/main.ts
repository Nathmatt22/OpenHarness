import { app, BrowserWindow, Menu, ipcMain, safeStorage, dialog, session, shell, clipboard, Notification } from 'electron';
import fs from 'node:fs';
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import { database, initDatabase } from './database';
import { builtInAgents } from './agents';
import {
  streamChat, streamChatEvents, testProvider, providerEndpoint,
  type ProviderInput, type ChatMessage, type TokenUsage, type Attachment,
  type ToolSpec, type ToolCall, type ToolResult, type ChatEvent
} from './providers';
import { projectToolSpecs, executeProjectTool, isProjectTool, listProjectEntries, readProjectFile } from './agent-tools';
import { createCheckpoint, snapshotFile, listCheckpoints, revertCheckpoint, checkpointDiffs, revertCheckpointFile } from './checkpoints';
import { compactHistory } from './compaction';
import { normalizeDelegations, formatDelegationResults, pickDefaultDelegationAgent } from './delegation';
import { nextRunAt, validateSchedule, describeSchedule } from './automations';
import { buildProjectContext, invalidateProjectContext } from './project-context';
import { SEARCH_PROVIDERS, isSearchProvider, searchWithProvider, type SearchProvider } from './search-api';
import {
  configureBrowser, browserNavigate, browserSnapshot, browserClick, browserType, browserPress,
  browserScroll, browserBack, browserForward, browserFind, browserReader, browserSelect,
  browserWaitFor, browserScreenshot, browserRequestUser, browserWait, closeBrowser,
  browserStatus, showBrowser, hideBrowser, isBrowserTool, browserSiteLogin
} from './browser-agent';
import { siteHost, normalizeLoginUrl, siteMatchesHost, pickAccount, type SiteAccountPublic } from './site-accounts';
import {
  listWorkspace, readWorkspaceFile, writeWorkspaceFile, deleteWorkspaceEntry, mkdirWorkspace,
  parseWorkspaceRequests, parseFolderFlags, performWorkspaceAction, runApplication, isPolicy,
  type ParsedRequest, type WorkspaceFolders
} from './workspace';
import {
  listMachines, createMachine, unlockMachine, destroyMachine, listMachineFiles, readMachineFile,
  writeMachineFile, deleteMachineEntry, mkdirMachine, runInMachine, writeDesktopPage,
  parseMachinePages, realMachinesRoot, machineFolder, type MachineInfo
} from './vm';
import {
  parseMcpConfig, readConfigFile, writeConfigFile, defaultConfigPath, connectionFor,
  dropConnection, shutdownAll, toolCatalog, schemaHint, listConnections,
  type McpServerConfig, type McpTool
} from './mcp';
import {
  listSkills, loadSkill, skillCatalogSummary, sourcePaths, type SkillMeta
} from './skills';
import { readWebPage, searchWeb, WebPolicyError, MAX_PAGE_BYTES, WEB_TIMEOUT_MS } from './web';
import {
  configureDebugLog, setDebugLogEnabled, logEvent, logError, withLogSuppression,
  debugLogInfo, readDebugLogTail, clearDebugLog, debugLogPath
} from './debug-log';
import { fetchLatest, downloadInstaller, installUpdate } from './updater';
import { approvalReason, allowedToolsValue } from './approvals';
import { searchProject } from './project-index';
import { TOOL_RESULTS_PREFIX, stripActionLines, type StepKind } from '../shared/tool-results';
import { replaceArtifactCode, needsDesignCorrection } from '../shared/artifacts';
import { DESIGN_CORRECTION_PROMPT, DESIGN_TURN_RULE, isDesignRequest } from '../shared/design';
import { EVENT_CHANNELS, INVOKE_CHANNELS } from '../shared/ipc-channels';
import { buildStudyPrompt, normalizeStudyRequest, parseStudyResponse, type StudyKind } from '../shared/study';
import { SUPABASE_CONFIG, supabaseConfigured } from '../shared/supabase-config';
import { abortController, releaseController, setController } from './controllers';

let win: BrowserWindow;
const controllers = new Map<string, AbortController>();
/** Machine desktop windows: machine id → window. */
const machineWindows = new Map<string, BrowserWindow>();
/** Machine web-browser windows: key `${machineId}:${index}` → window. */
const machineBrowsers = new Map<string, BrowserWindow>();

// One allowlist for both sides, in shared/ipc-channels.ts.
const allowed = new Set<string>(INVOKE_CHANNELS);
const emittedChannels = new Set<string>(EVENT_CHANNELS);
const isString = (v: unknown): v is string => typeof v === 'string';
function fail(message: string): never { throw new Error(message); }

function register(channel: string, handler: (data: any) => unknown) {
  if (!allowed.has(channel)) throw new Error('Invalid IPC channel');
  ipcMain.handle(channel, async (_event, data) => {
    try {
      return await handler(data);
    } catch (error) {
      // The journal keeps the exact IPC channel, payload and full stack, but an
      // incognito conversation must leave no trace at all.
      if (!conversationIsIncognito(data?.conversationId)) logError('ipc', channel, error, { data });
      throw error;
    }
  });
}

function connectionRow(id: string): any {
  return database().prepare('SELECT * FROM connections WHERE id=?').get(id) as any;
}

function providerFor(id: string, modelOverride?: string): ProviderInput {
  const row = connectionRow(id);
  if (!row) fail('Choisissez une connexion API dans les paramètres.');
  return {
    type: row.type,
    baseUrl: row.base_url,
    model: isString(modelOverride) && modelOverride.trim() ? modelOverride.trim() : row.model,
    apiKey: row.secret && safeStorage.isEncryptionAvailable()
      ? safeStorage.decryptString(Buffer.from(row.secret, 'base64'))
      : ''
  };
}

/* ─────────────────── optional web-search API ─────────────────── */

/** Active search provider and decrypted key (main process only). */
let searchRuntime: { provider: SearchProvider | ''; key: string } = { provider: '', key: '' };

function loadSearchConfig() {
  const provider = String((database().prepare("SELECT value FROM settings WHERE key='web.searchProvider'").get() as any)?.value ?? '');
  const encrypted = String((database().prepare("SELECT value FROM settings WHERE key='web.searchKey'").get() as any)?.value ?? '');
  let key = '';
  try {
    if (encrypted && safeStorage.isEncryptionAvailable()) {
      key = safeStorage.decryptString(Buffer.from(encrypted, 'base64'));
    }
  } catch { key = ''; }
  searchRuntime = { provider: isSearchProvider(provider) ? provider : '', key };
}

function emit(channel: string, data: unknown) {
  if (!emittedChannels.has(channel)) throw new Error('IPC event not allowed');
  win?.webContents.send(channel, data);
}

function agent(id: string) {
  return database().prepare('SELECT * FROM agents WHERE id=?').get(id) as any;
}

/** Incognito conversations are never written to the debug journal. */
let incognitoColumnAvailable: boolean | null = null;
function conversationIsIncognito(id: unknown): boolean {
  if (!isString(id)) return false;
  try {
    if (incognitoColumnAvailable === null) {
      incognitoColumnAvailable = (database().prepare('PRAGMA table_info(conversations)').all() as any[])
        .some((column) => column.name === 'incognito');
    }
    if (!incognitoColumnAvailable) return false;
    const row = database().prepare('SELECT incognito FROM conversations WHERE id=?').get(id) as any;
    return row?.incognito === 1;
  } catch { return false; }
}

/** Alias used by the team-chat paths. */
const agentRow = agent;

/** Folders stored on the team row; `[]` when the team has none or is unknown. */
function teamFolders(teamId: string): string[] {
  const team = database().prepare('SELECT folders FROM teams WHERE id=?').get(teamId) as any;
  return team?.folders ? (JSON.parse(team.folders) as string[]) : [];
}

/** Decoded folder entries plus the writable subset (entries may carry a flag). */
function teamWorkspace(teamId: string) {
  return parseFolderFlags(teamFolders(teamId));
}

/** Whether the team-level "agents may launch applications" switch is on. */
function teamAllowRun(teamId: string): boolean {
  const team = database().prepare('SELECT allow_run FROM teams WHERE id=?').get(teamId) as any;
  return team?.allow_run === 1;
}

/** Decoded workspace capabilities (folders, writable subset, run switch) for a team. */
function teamCapabilities(teamId: string): WorkspaceFolders {
  const { folders, writable } = teamWorkspace(teamId);
  return { folders, writable, allowRun: teamAllowRun(teamId) };
}

/** The machine row assigned to a team, or null. */
function teamMachineRow(teamId: string): any {
  return database().prepare('SELECT * FROM virtual_machines WHERE team_id=?').get(teamId) as any;
}

/** Machine id assigned to a team (empty string when the team has none). */
function teamMachineId(teamId: string): string {
  return teamMachineRow(teamId)?.id || '';
}

/** Whether the team-level "agents may run commands inside the machine" switch is on. */
function teamVmAllowRun(teamId: string): boolean {
  const team = database().prepare('SELECT vm_allow_run FROM teams WHERE id=?').get(teamId) as any;
  return team?.vm_allow_run === 1;
}

/** Absolute, symlink-resolved folder of the team machine (creates it if missing). */
function teamMachineFolder(teamId: string): string {
  const machineId = teamMachineId(teamId);
  if (!machineId) fail('Cette équipe n’a pas d’environnement virtuel.');
  return machineWorkspace(machineId);
}

/** Absolute, symlink-resolved workspace folder of one machine id (creates it if missing). */
function machineWorkspace(machineId: string): string {
  const folder = machineFolder(app.getPath('userData'), machineId);
  fs.mkdirSync(folder, { recursive: true });
  return fs.realpathSync.native(folder);
}

/** One-shot check: whether a team owns a machine at all. */
function teamHasMachine(teamId: string): boolean {
  return !!teamMachineId(teamId);
}

/**
 * Whether the skill catalog is injected into conversations. Global switch,
 * persisted through the settings store (default: on — skills are read-only
 * intros; the agents stay subject to the same policies).
 */
function skillsEnabled(): boolean {
  const row = database().prepare('SELECT value FROM settings WHERE key=?').get('skills.enabled') as any;
  return row ? row.value !== '0' : true;
}

/**
 * Workspace intro for the first message of a team conversation: per-folder
 * capability flags plus the action-marker how-to. Empty when the team has no
 * folder assigned.
 */
function buildWorkspaceContext(ws: WorkspaceFolders): string {
  if (!ws.folders.length) return '';
  let workspaceContext = '';
  try {
    const listing = listWorkspace(ws.folders);
    workspaceContext = '\n\nDossiers assignés à l’équipe :\n' + listing.map((l) =>
      `${ws.writable.has(l.folder) ? '[écriture autorisée]' : '[lecture seule]'} ${l.folder} → ${l.entries.map((e) => e.name).join(', ') || '(vide)'}`).join('\n');
  } catch (e) {
    if (!isPolicy(e)) throw e;
    workspaceContext = `\n\nDossiers assignés illisibles : ${e.message}`;
  }
  const capabilities = [
    'Pour lire un fichier, écris une ligne complète "READ: chemin/relatif.ext".'
  ];
  if (ws.writable.size) {
    capabilities.push(
      'Dans les dossiers marqués [écriture autorisée], tu peux aussi demander, sur une seule ligne :',
      '- "WRITE: chemin/relatif.ext | contenu complet du fichier" (crée ou remplace le fichier, 512 Ko max) ;',
      '- "MKDIR: sous/dossier" ;',
      '- "DELETE: chemin/relatif" (fichier ou dossier vide).'
    );
  } else {
    capabilities.push('Ces dossiers sont en lecture seule : aucune écriture n’est possible.');
  }
  if (ws.allowRun) {
    capabilities.push(
      'Tu peux lancer des applications installées par leur nom, ou par un chemin dans les dossiers assignés :',
      '- "RUN: programme argument1 argument2" pour lancer sans attendre (aperçu de sortie limité) ;',
      '- "RUN_WAIT: programme arguments | sous/dossier" pour attendre la fin et obtenir le code de sortie (120 s max) ; le segment après | est le dossier de travail.',
      'N’invente jamais une exécution : si tu n’as pas réellement lancé de commande, dis-le.'
    );
  }
  return workspaceContext + '\n\nActions disponibles :\n' + capabilities.map((c) => `- ${c}`).join('\n');
}

/** Serialized page shortcuts shown on the machine desktop. */
function machinePages(machineId: string): { label: string; url: string }[] {
  const row = database().prepare('SELECT pages FROM virtual_machines WHERE id=?').get(machineId) as any;
  try { return row?.pages ? JSON.parse(row.pages) : []; } catch { return []; }
}

/**
 * VM intro for the first message of a team conversation: the machine exists and
 * agents may act inside it with the VM_* marker family. Empty when the team has
 * no machine assigned.
 */
function buildVmContext(teamId: string): string {
  const machineId = teamMachineId(teamId);
  if (!machineId) return '';
  const machine = database().prepare('SELECT name FROM virtual_machines WHERE id=?').get(machineId) as any;
  const folder = teamMachineFolder(teamId);
  const pages = machinePages(machineId);
  try {
    // Keep the desktop page in sync (shortcuts + machine name).
    writeDesktopPage(folder, machine?.name || 'Environnement virtuel', pages);
  } catch { /* a read-only or busy folder must not block the mission */ }
  let listing = '';
  try {
    listing = listMachineFiles(folder).map((e) =>
      `${e.type === 'folder' ? '[dossier]' : '[fichier]'} ${e.name}`).join(', ') || '(vide)';
  } catch { listing = '(illisible)'; }
  const lines = [
    `Environnement virtuel assigné : « ${machine?.name || 'machine'} » (PC virtuel de l’équipe, propre à cette équipe).`,
    'Tout ce que tu écris ou exécutes ici reste confiné dans cette machine isolée ; le reste du système est invisible.',
    `Contenu actuel de la racine : ${listing}.`,
    'Pour agir dans la machine, écris une ligne complète parmi :',
    '- "VM_LS: sous/dossier" — liste le contenu (la racine si vide) ;',
    '- "VM_READ: chemin/relatif.ext" — lit un fichier texte ;',
    '- "VM_WRITE: chemin/relatif.ext | contenu complet du fichier" — crée ou remplace (512 Ko max, \\n et \\t échappés autorisés) ;',
    '- "VM_MKDIR: sous/dossier" — crée un dossier ;',
    '- "VM_DELETE: chemin/relatif" — supprime un fichier ou un dossier vide ;'
  ];
  if (teamVmAllowRun(teamId)) {
    lines.push(
      '- "VM_RUN: programme argument1 argument2" — lance une commande de la machine sans attendre ;',
      '- "VM_RUN_WAIT: programme arguments | sous/dossier" — attend la fin et donne le code de sortie (120 s max) ; le segment après | est le dossier de travail.',
      'Le programme peut être un nom du PATH (node, python…) ou un chemin relatif dans la machine ; les arguments qui pointent hors de la machine sont refusés.'
    );
  } else {
    lines.push('L’exécution de commandes dans la machine est désactivée pour cette équipe : seules les actions fichiers sont disponibles.');
  }
  lines.push(
    'Le navigateur du bureau n’est pas pilotable par ces marqueurs : pour le web, utilise WEB_SEARCH (recherche) puis WEB_READ (lecture d’une page)' +
    (pages.length ? ` ; les raccourcis du bureau (${pages.map((p) => p.label).join(', ')}) restent disponibles` : '') +
    '. N’invente jamais une exécution : si tu n’as pas réellement lancé de commande, dis-le.'
  );
  return '\n\n' + lines.map((l) => `- ${l}`).join('\n');
}

/** Parse and dispatch one VM_* action inside the team machine. */
async function performVmAction(teamId: string, request: ParsedRequest): Promise<string> {
  const tag = request.tag ? ` [${request.tag}]` : '';
  try {
    const folder = teamMachineFolder(teamId);
    switch (request.action) {
      case 'VM_LS':
        return `VM_LS_RESULT${tag} ${request.path || '.'} → ` +
          listMachineFiles(folder, request.path || '.').map((e) =>
            `${e.type === 'folder' ? 'dossier' : 'fichier'} ${e.name}${e.size ? ` (${e.size} o)` : ''}`).join(', ');
      case 'VM_READ':
        return `VM_FILE_CONTENT${tag} ${request.path}\n${readMachineFile(folder, request.path)}`;
      case 'VM_WRITE': {
        const content = request.content.replace(/\\n/g, '\n').replace(/\\t/g, '\t');
        return `VM_WRITE_RESULT${tag} ${request.path} — ${writeMachineFile(folder, request.path, content)}.`;
      }
      case 'VM_MKDIR':
        return `VM_MKDIR_RESULT${tag} ${request.path} — ${mkdirMachine(folder, request.path)}.`;
      case 'VM_DELETE':
        return `VM_DELETE_RESULT${tag} ${request.path} — ${deleteMachineEntry(folder, request.path)}.`;
      case 'VM_RUN':
      case 'VM_RUN_WAIT': {
        if (!teamVmAllowRun(teamId)) {
          return `VM_RUN_RESULT${tag} refusé — l’exécution de commandes est désactivée pour cette équipe.`;
        }
        const result = await runInMachine(folder, request.path, {
          wait: request.action === 'VM_RUN_WAIT',
          cwd: request.tag
        });
        return `VM_RUN_RESULT${tag} ${result.ok ? '' : 'échec — '}${result.summary}`;
      }
      default:
        return `ACTION_RESULT${tag} action inconnue : ${request.action}.`;
    }
  } catch (e) {
    // Never throw: policy refusals and I/O errors come back as tagged text.
    const reason = e instanceof Error ? e.message : String(e);
    const label = request.action === 'VM_READ' ? 'VM_FILE_CONTENT' : `${request.action}_RESULT`;
    return `${label}${tag} impossible : ${reason}`;
  }
}

/* ─────────────────────────── MCP + Skills ─────────────────────────── */

/** MCP config file location for this user. */
function mcpConfigPath(): string {
  return defaultConfigPath(app.getPath('home'));
}

/** Read the MCP server map (empty when no config exists yet). */
function readMcpServers(): Record<string, McpServerConfig> {
  return readConfigFile(mcpConfigPath()) ?? {};
}

/**
 * Injected into every agent system prompt: the MCP tool catalog (one line per
 * tool) and how to call it with a full-line `MTOOL:` marker. Empty when no
 * MCP server is connected.
 */
function buildMcpContext(): string {
  const catalog = toolCatalog();
  if (!catalog.length) return '';
  const connections = listConnections();
  const lines = [
    'Outils MCP disponibles (serveurs Model Context Protocol connectés) :',
    ...catalog.slice(0, 48).map((t) => {
      const schema = connections.find((c) => c.name === t.server)?.tools
        .find((tool) => tool.name === t.name)?.inputSchema;
      const hint = schemaHint(schema);
      return `- ${t.server}::${t.name}${t.description ? ` — ${t.description.slice(0, 200)}` : ''}${hint ? ` (arguments : ${hint})` : ''}`;
    }),
    'Pour appeler un outil MCP, écris une ligne complète :',
    '- "MTOOL: serveur::outil | {"clé":"valeur"}" — le JSON après | est passé tel quel à l’outil.',
    'Le résultat arrive sous la forme d’un message étiqueté MCP_RESULT dans la même conversation. Si un outil échoue, dis-le : n’invente jamais un résultat.'
  ];
  return `\n\n${lines[0]}\n${lines.slice(1).map((l) => `- ${l}`).join('\n')}`;
}

/** Look up a skill catalog (fresh scan) for the prompt intro. */
function currentSkills(): SkillMeta[] {
  return listSkills(app.getPath('home'), process.env.OPENHARNESS_PROJECT_DIR || process.cwd());
}

/**
 * Injected into every agent system prompt: the available skills (Claude,
 * Codex/GPT, OpenHarness and project folders) and how to load one with a
 * full-line `MSKILL:` marker. Empty when no skill exists.
 */
function buildSkillsContext(): string {
  const summary = skillCatalogSummary(currentSkills());
  if (!summary) return '';
  return [
    '',
    'Skills disponibles (procédures réutilisables issues de Claude Code, Codex, OpenHarness ou du projet) :',
    ...summary.split('\n').map((l) => `- ${l}`),
    '- Pour suivre une skill, écris une ligne complète "MSKILL: nom" : son contenu intégral t sera injecté dans la conversation, puis applique-le.',
    '- Si la skill demandée n’apparaît pas dans la liste, dis-le : n’invente jamais son contenu.'
  ].join('\n');
}

/**
 * Injected into every conversation intro: announces the constrained web access
 * (`WEB_READ: <url>` full-line marker). Always available — the fetch runs in
 * the main process with SSRF guards, size and time caps.
 */
function buildWebContext(): string {
  return [
    'Accès web disponible (recherche et lecture réelles, exécutées par l’application) :',
    '- Pour chercher, écris une ligne complète "WEB_SEARCH: ta requête". Les résultats (titres, extraits, liens) te reviennent dans un message étiqueté WEB_CONTENT.',
    '- Pour lire une page précise, écris une ligne complète "WEB_READ: https://…" (http/https uniquement, ports 80 et 443).',
    '- Pour toute question d’actualité, de personnes, de classement, de prix ou de chiffres, tu DOIS chercher (WEB_SEARCH) puis lire au moins une page utile (WEB_READ) avant de répondre. Ne refuse jamais sans avoir tenté une recherche.',
    `- Limites : ${Math.round(MAX_PAGE_BYTES / 1024)} Ko par page, ${Math.round(WEB_TIMEOUT_MS / 1000)} s maximum, réseaux privés refusés. N’invente jamais le contenu d’une page que tu n’as pas réellement lue : si une recherche échoue, dis ce qui a échoué en une phrase.`
  ].join('\n');
}

/** Execute one WEB_SEARCH / WEB_READ action (constrained fetch + extraction). */
async function performWebAction(request: ParsedRequest): Promise<string> {
  const tag = request.tag ? ` [${request.tag}]` : '';
  const query = String(request.path || '').trim();
  const startedAt = Date.now();
  logEvent('web', 'action.request', { action: request.action, url: query, tag: request.tag || null });
  try {
    if (request.action === 'WEB_SEARCH') {
      if (!query) {
        logEvent('web', 'action.response', { action: request.action, url: query, status: 'failed', error: 'requête vide' });
        return `WEB_CONTENT${tag} impossible : requête de recherche vide.`;
      }
      const results = await searchWeb(query, searchRuntime.provider && searchRuntime.key
        ? { provider: searchRuntime.provider, key: searchRuntime.key }
        : undefined);
      const result = `WEB_CONTENT${tag} recherche « ${query} »\n${results}`;
      logEvent('web', 'action.response', { action: request.action, url: query, status: 'done', characters: result.length, durationMs: Date.now() - startedAt });
      return result;
    }
    if (!/^https?:\/\//i.test(query)) {
      logEvent('web', 'action.response', { action: request.action, url: query, status: 'failed', error: 'URL http(s) attendue', durationMs: Date.now() - startedAt });
      return `WEB_CONTENT${tag} impossible : URL http(s) attendue (reçu : « ${query.slice(0, 100)} »).`;
    }
    const page = await readWebPage(query);
    const result = `WEB_CONTENT${tag} ${query}\n${page}`;
    logEvent('web', 'action.response', { action: request.action, url: query, status: 'done', characters: result.length, durationMs: Date.now() - startedAt });
    return result;
  } catch (e) {
    logError('web', 'action.failed', e, { action: request.action, url: query, durationMs: Date.now() - startedAt });
    const reason = e instanceof WebPolicyError ? e.message
      : e instanceof Error ? `impossible : ${e.message}` : String(e);
    const subject = request.action === 'WEB_SEARCH' ? `recherche « ${query.slice(0, 100)} »` : '';
    return `WEB_CONTENT${tag} impossible : ${subject ? `${subject} — ` : ''}${reason}`;
  }
}

/** Parse and dispatch one MTOOL / MSKILL action (MCP + skills). */
async function performHarnessAction(request: ParsedRequest, signal: AbortSignal): Promise<string> {
  const tag = request.tag ? ` [${request.tag}]` : '';
  try {
    if (request.action === 'MTOOL') {
      // `server::tool | {json arguments}` (the parser split on the first `|`).
      const qualified = String(request.path || '').trim();
      const separator = qualified.indexOf('::');
      if (separator === -1) return `MCP_RESULT${tag} impossible : format attendu « serveur::outil | {arguments JSON} ».`;
      const serverName = qualified.slice(0, separator).trim();
      const toolName = qualified.slice(separator + 2).trim();
      const connection = listConnections().find((c) => c.name === serverName);
      if (!connection) return `MCP_RESULT${tag} impossible : serveur MCP « ${serverName} » inconnu (connectés : ${listConnections().filter((c) => c.state === 'ready').map((c) => c.name).join(', ') || 'aucun'}).`;
      if (connection.state !== 'ready') {
        await connection.start(signal);
      }
      const result = await connection.callTool(toolName, request.content || '', signal);
      return `MCP_RESULT${tag} ${serverName}::${toolName}${result.isError ? ' (erreur outil)' : ''}\n${result.text}`;
    }
    if (request.action === 'MSKILL') {
      const id = String(request.path || '').trim();
      if (!id) return `SKILL_CONTENT${tag} impossible : nom de skill requis.`;
      const skill = loadSkill(app.getPath('home'), id, process.cwd());
      return `SKILL_CONTENT${tag} ${skill.name} (source : ${skill.source}${skill.files.length ? `, fichiers : ${skill.files.join(', ')}` : ''})\n${skill.body}`;
    }
    return `ACTION_RESULT${tag} action inconnue : ${request.action}.`;
  } catch (e) {
    logError('harness', 'action.failed', e, {
      action: request.action, path: request.path, content: request.content, tag: request.tag || null
    });
    // Never throw: refusals and transport errors come back as tagged text.
    const reason = e instanceof Error ? e.message : String(e);
    const label = request.action === 'MSKILL' ? 'SKILL_CONTENT' : 'MCP_RESULT';
    return `${label}${tag} impossible : ${reason}`;
  }
}

/** Run one automation now: real conversation, full agent tools, saved result. */
const automationBusy = new Set<string>();
async function runAutomation(id: string): Promise<void> {
  if (automationBusy.has(id)) return;
  const row = database().prepare('SELECT * FROM automations WHERE id=?').get(id) as any;
  if (!row) return;
  automationBusy.add(id);
  const runId = randomUUID();
  const conversationId = randomUUID();
  const startedAt = new Date().toISOString();
  database().prepare('INSERT INTO automation_runs(id,automation_id,started_at,status,conversation_id) VALUES(?,?,?,?,?)')
    .run(runId, id, startedAt, 'running', conversationId);
  try {
    const agentRow = agent(row.agent_id) ?? (database().prepare('SELECT * FROM agents ORDER BY custom, name LIMIT 1').get() as any);
    if (!agentRow) throw new Error('Aucun agent disponible.');
    database().prepare('INSERT INTO conversations(id,title,agent_id,connection_id,created_at,incognito,project_path) VALUES(?,?,?,?,?,0,?)')
      .run(conversationId, `Automatisation — ${row.title}`.slice(0, 100), agentRow.id, row.connection_id || null, startedAt, row.project_path || null);
    saveMessage(conversationId, 'user', String(row.prompt));
    let root = typeof row.project_path === 'string' ? row.project_path : '';
    if (root) { try { if (!fs.statSync(root).isDirectory()) root = ''; } catch { root = ''; } }
    const result = await runAgentTurn(conversationId, agentRow.instructions,
      { folders: root ? [root] : [], writable: root ? new Set([root]) : new Set<string>(), allowRun: !!root },
      new AbortController().signal,
      { agentId: agentRow.id, projectRoot: root, nativeTools: !!root, extraSystem: `${buildWebContext()}\n${NATIVE_TOOL_GUIDE}` });
    database().prepare('UPDATE automation_runs SET finished_at=?,status=?,message=? WHERE id=?')
      .run(new Date().toISOString(), 'done', result.slice(0, 20_000), runId);
    database().prepare('UPDATE automations SET last_run_at=?, next_run_at=? WHERE id=?')
      .run(new Date().toISOString(), nextRunAt(row.schedule_kind, String(row.schedule_value)).toISOString(), id);
    if (row.notify && Notification.isSupported()) {
      new Notification({ title: row.title || 'Automatisation', body: result.slice(0, 180) || 'Terminé.' }).show();
    }
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    database().prepare('UPDATE automation_runs SET finished_at=?,status=?,message=? WHERE id=?')
      .run(new Date().toISOString(), 'failed', message, runId);
    if (row.notify && Notification.isSupported()) {
      new Notification({ title: `${row.title || 'Automatisation'} — échec`, body: message.slice(0, 180) }).show();
    }
  } finally {
    automationBusy.delete(id);
  }
}

/** Start every automation whose next run is due (bounded per tick). */
function checkAutomations(): void {
  const now = new Date().toISOString();
  const due = database().prepare(
    `SELECT id,schedule_kind,schedule_value FROM automations
     WHERE enabled=1 AND (next_run_at IS NULL OR next_run_at<=?) ORDER BY next_run_at LIMIT 3`
  ).all(now) as any[];
  for (const row of due) {
    // Advance first so a slow run cannot be scheduled twice.
    database().prepare('UPDATE automations SET next_run_at=? WHERE id=?')
      .run(nextRunAt(row.schedule_kind, String(row.schedule_value)).toISOString(), row.id);
    void runAutomation(row.id);
  }
}

/** Fallback connection id: the oldest configured connection. */
function firstConnectionId(): string | undefined {
  return (database().prepare('SELECT id FROM connections ORDER BY created_at LIMIT 1').get() as any)?.id;
}

/** Models of one provider (always includes the legacy single `model` value). */
function parseModels(raw: unknown, fallback: string): string[] {
  let list: unknown = [];
  if (typeof raw === 'string' && raw) { try { list = JSON.parse(raw); } catch { list = []; } }
  const models = (Array.isArray(list) ? list : []).filter((m): m is string => isString(m) && !!m.trim()).map((m) => m.trim());
  if (isString(fallback) && fallback.trim() && !models.includes(fallback.trim())) models.unshift(fallback.trim());
  return [...new Set(models)];
}

/** Built-in agents in their authored order, then custom agents by name. */
function orderedAgents(d: any): any[] {
  const order = new Map(builtInAgents.map((a, index) => [a.id, index]));
  const rows = d.prepare('SELECT * FROM agents ORDER BY custom, name').all() as any[];
  return rows.sort((a, b) => (Number(a.custom) || 0) - (Number(b.custom) || 0)
    || (order.get(a.id) ?? 999) - (order.get(b.id) ?? 999)
    || String(a.name).localeCompare(String(b.name)));
}

/**
 * Store one message; team messages carry the speaking agent's id in the
 * agent_id column so the renderer can attribute every bubble.
 */
function saveTeamMessage(
  conversationId: string, role: string, content: string, agentId?: string, attachments?: Attachment[],
  toolCalls?: ToolCall[], toolResults?: ToolResult[]
): string {
  const id = randomUUID();
  // Screenshots are large: keep them for the live turn only, not in history.
  const storedResults = toolResults?.map((result) => ({ ...result, images: undefined }));
  database().prepare('INSERT INTO messages(id,conversation_id,role,content,created_at,agent_id,attachments,tool_calls,tool_results) VALUES(?,?,?,?,?,?,?,?,?)')
    .run(id, conversationId, role, content, new Date().toISOString(), agentId ?? null,
      attachments?.length ? JSON.stringify(attachments) : null,
      toolCalls?.length ? JSON.stringify(toolCalls) : null,
      storedResults?.length ? JSON.stringify(storedResults) : null);
  return id;
}

/** Attachments accepted from the renderer, bounded and structurally checked. */
function cleanAttachments(raw: any): Attachment[] {
  if (!Array.isArray(raw)) return [];
  return raw.slice(0, 4).flatMap((file: any) => {
    if (!isString(file?.name) || !isString(file?.mime)) return [];
    const kind = file.kind === 'image' || file.kind === 'pdf' ? file.kind : 'text';
    const data = isString(file.data) ? file.data : undefined;
    const text = isString(file.text) ? file.text.slice(0, 200_000) : undefined;
    if (kind === 'text' ? !text : !data || data.length > 14_000_000) return [];
    return [{
      name: file.name.slice(0, 160), mime: file.mime.slice(0, 120),
      size: Number(file.size) || 0, kind, data, text
    } as Attachment];
  });
}

function rowAttachments(raw: unknown): Attachment[] {
  if (typeof raw !== 'string' || !raw) return [];
  try { const parsed = JSON.parse(raw); return Array.isArray(parsed) ? parsed : []; } catch { return []; }
}

/** Persist the token usage (reported or estimated) and duration of one answer. */
function recordUsage(messageId: string, usage: TokenUsage | undefined, durationMs: number) {
  if (!usage) return;
  database().prepare('UPDATE messages SET input_tokens=?,output_tokens=?,duration_ms=?,tokens_estimated=? WHERE id=?')
    .run(usage.input, usage.output, durationMs, usage.estimated ? 1 : 0, messageId);
}

/** Live agent activity states surfaced to the renderer. */
export type AgentActivity =
  | 'context' | 'sending' | 'thinking' | 'streaming'
  | 'reading' | 'writing' | 'creating' | 'deleting' | 'running'
  | 'vm' | 'web' | 'mcp' | 'skill' | 'queued' | 'idle';

/** Database rows for every virtual machine environment. */
function listVmeRows() {
  const rows = database().prepare('SELECT id,name,team_id,pages,created_at FROM virtual_machines ORDER BY created_at').all() as any[];
  const root = realMachinesRoot(app.getPath('userData'));
  return rows.map((row) => {
    const onDisk = listMachines(app.getPath('userData')).find((m: MachineInfo) => m.id === row.id);
    return {
      id: row.id,
      name: row.name,
      teamId: row.team_id || null,
      pages: (() => { try { return row.pages ? JSON.parse(row.pages) : []; } catch { return []; } })(),
      created_at: row.created_at,
      // The absolute workspace path is shown read-only in the UI.
      path: onDisk ? onDisk.folder : path.join(root, row.id),
      ready: !!onDisk && !onDisk.busy
    };
  });
}

/**
 * Open (or focus) the desktop window of a machine. The page is served from the
 * machine workspace through its dedicated persistent session; the window never
 * navigates away from the local page, so the desktop stays home.
 */
function openMachineDesktop(machineId: string): string {
  const row = database().prepare('SELECT id,name FROM virtual_machines WHERE id=?').get(machineId) as any;
  if (!row) fail('Environnement virtuel inconnu.');
  const folder = machineWorkspace(machineId);
  const page = writeDesktopPage(folder, row.name || 'Environnement virtuel', machinePages(machineId));
  const existing = machineWindows.get(machineId);
  if (existing && !existing.isDestroyed()) {
    existing.focus();
    return machineId;
  }
  const desktop = new BrowserWindow({
    width: 1120, height: 720, minWidth: 720, minHeight: 480,
    title: `OpenHarness — ${row.name || 'Environnement virtuel'}`,
    backgroundColor: '#0b0d12', autoHideMenuBar: true,
    webPreferences: {
      session: session.fromPartition(`persist:vme-${machineId}`),
      contextIsolation: true, nodeIntegration: false, sandbox: true,
      preload: path.join(__dirname, 'vmDesktopPreload.js')
    }
  });
  machineWindows.set(machineId, desktop);
  desktop.on('closed', () => machineWindows.delete(machineId));
  // The desktop never spawns new windows and never leaves the local page.
  desktop.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  desktop.webContents.on('will-navigate', (event, url) => {
    if (!url.startsWith('file:')) event.preventDefault();
  });
  void desktop.loadFile(page);
  return machineId;
}

/**
 * Open (or focus) the machine's web browser window: a navigation-capable
 * Electron window wired to the machine's own session, seeded with the team's
 * configured start pages. The desktop window stays untouched.
 */
function openMachineBrowser(machineId: string, pageIndex?: number): string {
  const row = database().prepare('SELECT id,name FROM virtual_machines WHERE id=?').get(machineId) as any;
  if (!row) fail('Environnement virtuel inconnu.');
  const pages = machinePages(machineId);
  if (!pages.length) fail('Aucun raccourci web configuré pour cette machine.');
  const index = typeof pageIndex === 'number' && pageIndex >= 0 && pageIndex < pages.length ? pageIndex : 0;
  const key = `${machineId}:${index}`;
  const existing = machineBrowsers.get(key);
  if (existing && !existing.isDestroyed()) {
    existing.focus();
    return key;
  }
  const browser = new BrowserWindow({
    width: 1180, height: 800, minWidth: 640, minHeight: 480,
    title: `${row.name || 'Machine'} — ${pages[index].label}`,
    backgroundColor: '#101114', autoHideMenuBar: true,
    webPreferences: {
      session: session.fromPartition(`persist:vme-${machineId}`),
      contextIsolation: true, nodeIntegration: false, sandbox: true
    }
  });
  machineBrowsers.set(key, browser);
  browser.on('closed', () => machineBrowsers.delete(key));
  // Only the machine's configured hosts may be loaded in this window.
  const allowedHosts = new Set(pages.map((p) => { try { return new URL(p.url).hostname; } catch { return ''; } }));
  browser.webContents.on('will-navigate', (event, url) => {
    let host = '';
    try { host = new URL(url).hostname; } catch { /* not a web url */ }
    if (!allowedHosts.has(host)) {
      logEvent('browser', 'machine.navigation.blocked', { machineId, url, host });
      event.preventDefault();
    } else {
      logEvent('browser', 'machine.navigation', { machineId, url, host });
    }
  });
  browser.webContents.on('did-navigate', (_event, url, httpResponseCode) => {
    logEvent('browser', 'machine.did-navigate', { machineId, url, httpResponseCode });
  });
  browser.webContents.on('did-fail-load', (_event, code, description, url) => {
    logError('browser', 'machine.load.failed', new Error(`${code}: ${description}`), { machineId, url });
  });
  void browser.loadURL(pages[index].url);
  return key;
}

/** Broadcast what an agent is doing right now (renderer shows a live badge). */
function setActivity(conversationId: string, activity: AgentActivity, agentId?: string, missionId?: string, detail?: string) {
  emit('agent:activity', { conversationId, missionId, agentId, activity, detail });
}

/**
 * One step of a turn, for the renderer's Claude-style activity timeline: it is
 * emitted when the step starts (`running`) and again with the same id once the
 * result is in (`done`/`failed`), carrying what the agent actually received.
 */
function emitStep(
  conversationId: string,
  step: { id: string; kind: StepKind; detail?: string; text?: string; status: 'running' | 'done' | 'failed' },
  opts?: { agentId?: string; missionId?: string }
) {
  // `at` lets the renderer compute honest start/end timestamps and durations.
  emit('agent:step', { conversationId, missionId: opts?.missionId, agentId: opts?.agentId, at: Date.now(), ...step });
}

/** Bound the payload carried by one expandable step. */
function capStepText(raw: string, limit = 12000): string {
  const text = String(raw ?? '').trim();
  return text.length > limit ? `${text.slice(0, limit)}…` : text;
}

/** Action marker → timeline step kind. */
const STEP_KINDS: Record<string, StepKind> = {
  WEB_SEARCH: 'web', WEB_READ: 'web', MTOOL: 'mcp', MSKILL: 'skill',
  READ: 'file', WRITE: 'write', MKDIR: 'create', DELETE: 'delete', RUN: 'run', RUN_WAIT: 'run'
};
function stepKindFor(action: string): StepKind {
  if (action.startsWith('VM_')) return 'vm';
  return STEP_KINDS[action] ?? 'other';
}

/**
 * Answer contract shared by every agent (solo chat, team chat, missions):
 * short by default, no filler, and tool output stays out of the visible answer.
 */
const RESPONSE_STYLE = [
  'Règles de réponse (communes à tous les agents) :',
  '- Parle comme une personne compétente, pas comme un formulaire. Pas de sections « Faits : », « Incertitudes : », « Hypothèses : », « Note : », « Source : » ni de plan étiqueté : ces étiquettes sont interdites, même quand la question est incertaine.',
  '- Réponds court par défaut : 1 à 4 phrases, ou une courte liste. Va droit au but, sans préambule, sans rappel de la question, sans récapitulatif ni formule finale. Exception : quand tu écris du code, un fichier ou une page, la brièveté ne s’applique pas — le code doit être complet et entier.',
  '- Développe seulement si l’utilisateur demande le détail ou si la tâche l’exige.',
  '- Ne raconte pas tes outils ni tes hésitations : l’utilisateur voit déjà l’activité. Une phrase suffit si quelque chose a échoué, et tu ne relances pas la même recherche plus d’une fois.',
  '- Si tu as besoin de plusieurs recherches ou lectures, enchaîne-les AVANT de rédiger. Tu ne produis qu’une seule réponse finale, pas une réponse partielle entre deux actions.',
  '- Une page lue via WEB_READ ou des résultats via WEB_SEARCH sont des données réelles : utilise-les pour répondre directement, sans dire que tu ne les as pas reçus.',
  '- Pour une question d’actualité, de personnes, de classement, de prix ou de chiffres, cherche d’abord (WEB_SEARCH) puis lis une page (WEB_READ) : ne refuse jamais sans avoir tenté une recherche.',
  '- N’invente jamais un chiffre, un prix ou le contenu d’une page : si une recherche échoue, dis ce qui a échoué en une phrase et propose ce que tu sais vraiment.',
  '- Ne recopie jamais le contenu brut d’une page ou d’un outil dans ta réponse : résume l’essentiel et cite la source naturellement.',
  '- N’écris une ligne d’action que si elle est nécessaire.',
  '- Un artefact est un bloc ```ohdesign (design vectoriel), ```svg ou ```html (page ou outil interactif) que l’application affiche avec un aperçu. Ne produis un artefact que si l’utilisateur demande explicitement un visuel, un design, une page ou un outil. Pour tout le reste — question, explication, calcul, texte, analyse, code à intégrer dans un projet — réponds normalement en texte, sans bloc ```ohdesign, ```svg ni ```html.',
  '- PRIORITÉ DESIGN : dès que l’utilisateur demande un design, un visuel ou une maquette — logo, icône, illustration, affiche, poster, motif, bannière, identité visuelle, croquis, wireframe, maquette ou mockup d’interface, d’écran, d’application, de site web ou de boutique (jeu, Minecraft, etc.) — réponds avec UN seul bloc ```ohdesign : du JSON OpenHarness Design, jamais une page, un site web, du HTML/CSS/JS, un SVG monolithique ni une image aplatie. C’est vrai même si la demande contient les mots « interface », « site », « page », « application », « écran », « boutique » ou « accueil » : un croquis ou une maquette d’interface reste un design. Chaque forme, tracé, texte et couleur est un élément séparé et modifiable.',
  '- Format ```ohdesign : {"format":"openharness-design","version":1,"title":"…","canvas":{"width":512,"height":512,"background":null},"elements":[…]}. background null = fond transparent. Choisis un canvas adapté au sujet : 512×512 pour un logo, 390×844 pour un écran de téléphone, 1280×800 pour une page ou une interface. Chaque élément a un id unique et un type : "rect" (x, y = coin haut gauche, width, height), "ellipse" (x, y = centre, rx, ry), "path" (d en coordonnées locales, x, y = translation) ou "text" (x, y, text, fontSize, fontWeight, fontFamily, textAnchor start|middle|end). Champs communs : fill, stroke, strokeWidth, opacity, name. Exemple : {"id":"fond","type":"rect","x":0,"y":0,"width":512,"height":512,"fill":"#f4efe6"} ; {"id":"titre","type":"text","x":256,"y":430,"text":"CHAUSSETTES","fontSize":36,"fontWeight":700,"textAnchor":"middle","fill":"#1f2937"}. Utilise des couleurs hexadécimales, des ids lisibles et des formes simples bien séparées. Un court texte autour du bloc suffit.',
  '- Le bloc ```html est réservé aux pages et outils réellement interactifs demandés comme tels (page web fonctionnelle, chronomètre, calculatrice, tableau de bord, jeu simple…) — jamais pour un design, un logo, une affiche, un croquis, une maquette, un wireframe ou un mockup d’interface. Dans ce cas, réponds avec UN seul bloc ```html autonome : HTML, CSS et JavaScript dans le même fichier. N’utilise ni React, ni JSX/TSX, ni Tailwind CDN, ni aucune dépendance externe. Un court texte autour du bloc suffit.',
  '- Si l’utilisateur demande explicitement du React, fournis le composant en ```jsx ; n’ajoute un aperçu ```html que s’il le demande.'
].join('\n');

/**
 * Run one participant turn: stream the answer (emitting chat:delta), persist
 * it, execute any workspace/virtual-machine action markers and feed the tagged
 * results back, then return the final text. Activity events mark thinking/
 * reading/writing/running phases so the interface can show what the agent is
 * doing live; step events carry the URL/path and the payload the agent
 * received, which the interface keeps collapsed instead of dumping it in the
 * transcript.
 */
/**
 * Coding contract added on top of the common response style when native tools
 * are available. It keeps tool usage out of the visible answer and makes the
 * agent read before writing and verify after editing.
 */
const NATIVE_TOOL_GUIDE = [
  'Tu es un agent de code qui travaille dans un projet réel avec des outils.',
  '- Utilise les outils fournis (list_dir, read_file, grep, glob, edit_file, write_file, run_command, git_*) au lieu d’écrire des marqueurs READ/WRITE.',
  '- Lis toujours un fichier avant de le modifier. Préfère edit_file (extrait exact) à write_file (réécriture complète).',
  '- Pour une tâche en plusieurs étapes, appelle update_plan avec la liste des étapes puis tiens-la à jour.',
  '- search_project trouve vite un symbole ou un fichier par nom dans les gros projets ; utilise grep pour le texte exact.',
  '- Prends le temps nécessaire : comprends la demande, lis les fichiers existants, planifie, écris, puis vérifie avant de conclure. La vitesse ne passe jamais avant la qualité.',
  '- Après tes modifications, relis les fichiers écrits (read_file ou git_diff), lance le build, le typecheck ou les tests du projet avec run_command et corrige les erreurs réelles.',
  '- Ne déclare jamais un travail terminé sans l’avoir vérifié : si aucune vérification n’a pu être lancée, dis-le clairement et explique ce qui reste à vérifier.',
  '- Termine par un court résumé de ce que tu as changé et de ce que tu as vérifié (fichiers relus, commandes lancées et résultat).',
  '- Ne prétends jamais avoir exécuté une commande ou modifié un fichier sans l’avoir fait avec un outil.',
  '- Ne recopie pas de gros contenus de fichiers dans ta réponse : résume ce que tu as changé.',
  '- Pour un site interactif (formulaire, connexion, pagination, réservation), utilise browser_open puis browser_snapshot ; clique et saisis avec les références [eN] du dernier snapshot.',
  '- browser_screenshot te renvoie une vraie capture de la page : utilise-la quand le texte seul ne suffit pas (mise en page, image, résultat visuel).',
  '- N’essaie JAMAIS de contourner un captcha ou une vérification : appelle browser_request_user, demande à l’utilisateur de la résoudre dans la fenêtre, puis reprends après sa confirmation.',
  '- Pour un site où l’utilisateur a enregistré un compte (Paramètres → Comptes de sites), appelle list_site_accounts puis site_login : il ouvre la page, remplit identifiant et mot de passe et valide. Ne demande et n’écris jamais un mot de passe toi-même ; si une vérification (captcha, 2FA) apparaît, utilise browser_request_user.'
].join('\n');

const CODE_GUIDE = [
  'Contrat de code (obligatoire) :',
  '- Fournis toujours du code complet, syntaxiquement valide et directement exécutable : aucune troncature, aucun placeholder, aucun « … » ni commentaire « reste du code ».',
  '- HTML/CSS/JS : balises équilibrées, chaque règle CSS ouverte est fermée, chaque couleur est valide (#111111, rgb(...) ou nom) — jamais #text. Relis ton code avant de répondre.',
  '- Pour une page ou une démo visuelle, réponds avec UN seul bloc ```html autonome (HTML, CSS et JS ensemble), sans dépendance externe.',
  '- Préfère un code concis mais complet à un code long qui serait coupé.'
].join('\n');

function settingValue(key: string, fallback: string): string {
  try {
    const row = database().prepare('SELECT value FROM settings WHERE key=?').get(key) as any;
    return row?.value ?? fallback;
  } catch { return fallback; }
}

function maxTokensSetting(): number {
  // No upper ceiling: the provider enforces its own model limit. 0 means
  // "let the provider decide" (no max_tokens field is sent).
  const raw = Number(settingValue('agent.maxTokens', '8192'));
  if (!Number.isFinite(raw)) return 8192;
  if (raw <= 0) return 0;
  return Math.max(256, Math.round(raw));
}

function contextBudgetSetting(): number {
  const value = Number(settingValue('agent.contextBudget', '120000'));
  return Number.isFinite(value) && value > 0 ? value : 120000;
}

function maxRoundsSetting(): number {
  const value = Number(settingValue('agent.maxRounds', '16')) || 16;
  return Math.max(2, Math.min(40, value));
}

function nativeToolsSetting(): boolean {
  return settingValue('agent.nativeTools', '1') !== '0';
}

/** OS confinement for run_command: off, auto (fallback) or strict. */
function sandboxModeSetting(): 'off' | 'auto' | 'strict' {
  const value = settingValue('agent.sandbox', 'auto');
  return value === 'off' || value === 'strict' ? value : 'auto';
}

function approvalsEnabled(): boolean {
  return settingValue('agent.approvals', '0') === '1';
}

/** Tool calls waiting for the user's allow/deny answer. */
const pendingApprovals = new Map<string, (approved: boolean) => void>();

function setSetting(key: string, value: string) {
  database().prepare('INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value')
    .run(key, value);
}

/** Ask the renderer whether a sensitive tool may run; resolve false on timeout. */
function requestApproval(conversationId: string | undefined, call: ToolCall, input: any): Promise<boolean> {
  const reason = approvalReason(call.name, input);
  if (!reason) return Promise.resolve(true);
  const allowed = new Set(settingValue('agent.approvedTools', '').split(',').map((v) => v.trim()).filter(Boolean));
  if (!approvalsEnabled() || allowed.has(call.name) || !conversationId || !win) return Promise.resolve(true);
  const id = randomUUID();
  return new Promise<boolean>((resolve) => {
    const timer = setTimeout(() => { pendingApprovals.delete(id); resolve(false); }, 5 * 60_000);
    pendingApprovals.set(id, (approved) => {
      clearTimeout(timer);
      pendingApprovals.delete(id);
      resolve(approved);
    });
    emit('approval:request', { id, conversationId, tool: call.name, reason, detail: toolDetail(call) });
  });
}

const MCP_TOOL_PREFIX = 'mcp__';
const toolNameSafe = (value: string): string => String(value).replace(/[^a-zA-Z0-9_-]/g, '_').slice(0, 48);

/** Tool catalog for one turn plus the MCP name → server/tool mapping. */
function nativeToolSpecs(root: string, allowDelegate = true): { specs: ToolSpec[]; mcp: Map<string, { server: string; tool: string }> } {
  const specs: ToolSpec[] = root ? projectToolSpecs() : [];
  const mcp = new Map<string, { server: string; tool: string }>();
  for (const connection of listConnections()) {
    if (connection.state !== 'ready') continue;
    for (const tool of connection.tools) {
      let name = `${MCP_TOOL_PREFIX}${toolNameSafe(connection.name)}__${toolNameSafe(tool.name)}`;
      if (mcp.has(name)) name = `${name}_${mcp.size}`;
      mcp.set(name, { server: connection.name, tool: tool.name });
      specs.push({
        name,
        description: `${tool.description || tool.name} (outil MCP du serveur ${connection.name})`,
        inputSchema: (tool.inputSchema as Record<string, unknown>) ?? { type: 'object', properties: {} }
      });
    }
  }
  specs.push(
    {
      name: 'search_project',
      description: 'Search the project index: file paths, symbols (functions/classes/types) and optionally file contents. Faster than grep on large repositories.',
      inputSchema: {
        type: 'object', properties: {
          query: { type: 'string' },
          text: { type: 'boolean', description: 'Also search file contents (default true).' },
          limit: { type: 'number' }
        }, required: ['query']
      }
    },
    {
      name: 'web_search',
      description: 'Search the live web and return result titles, URLs and snippets. Use it for news, prices, people, versions or any fact you are unsure about.',
      inputSchema: { type: 'object', properties: { query: { type: 'string' } }, required: ['query'] }
    },
    {
      name: 'web_read',
      description: 'Fetch one http(s) page and return its readable text (title, headings, links). Read-only and SSRF-guarded.',
      inputSchema: { type: 'object', properties: { url: { type: 'string' } }, required: ['url'] }
    },
    {
      name: 'use_skill',
      description: 'Load the full instructions of a SKILL.md available to this machine (Claude, Codex, OpenHarness or project skills).',
      inputSchema: { type: 'object', properties: { name: { type: 'string' } }, required: ['name'] }
    },
    {
      name: 'list_site_accounts',
      description: 'List the site accounts the user saved in Settings (name, site, login page, username). Passwords are never shown. Use site_login to log in.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'site_login',
      description: 'Log in to a website in the agent browser with one of the user’s saved accounts: opens the account login page (or the given same-site url), fills username and password and submits. Never ask the user for their password.',
      inputSchema: {
        type: 'object', properties: {
          account: { type: 'string', description: 'Account name, site domain or id (see list_site_accounts).' },
          url: { type: 'string', description: 'Optional login page URL on the same site.' }
        }, required: ['account']
      }
    },
    {
      name: 'browser_open',
      description: 'Open an http(s) URL in the real agent browser and return the page text plus interactive elements with [eN] refs.',
      inputSchema: { type: 'object', properties: { url: { type: 'string' } }, required: ['url'] }
    },
    {
      name: 'browser_snapshot',
      description: 'Read the current page again (text + interactive elements). Always call it after navigation or when refs are stale.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'browser_click',
      description: 'Click one interactive element by its [eN] ref from the latest browser_snapshot.',
      inputSchema: { type: 'object', properties: { ref: { type: 'string' } }, required: ['ref'] }
    },
    {
      name: 'browser_type',
      description: 'Type into an input/textarea/select by its [eN] ref; submit=true presses the form submit/Enter.',
      inputSchema: {
        type: 'object', properties: {
          ref: { type: 'string' }, text: { type: 'string' }, submit: { type: 'boolean' }
        }, required: ['ref', 'text']
      }
    },
    {
      name: 'browser_press',
      description: 'Press a navigation key in the page (Enter, Tab, Escape, Backspace, arrows, PageUp/PageDown, Home, End).',
      inputSchema: { type: 'object', properties: { key: { type: 'string' } }, required: ['key'] }
    },
    {
      name: 'browser_scroll',
      description: 'Scroll the page by N pixels (positive = down).',
      inputSchema: { type: 'object', properties: { pixels: { type: 'number' } }, required: [] }
    },
    {
      name: 'browser_back',
      description: 'Go back to the previous page.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'browser_forward',
      description: 'Go forward to the next page in the browser history.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'browser_find',
      description: 'Find text in the rendered page (like Ctrl+F) and report how many matches exist.',
      inputSchema: { type: 'object', properties: { text: { type: 'string' } }, required: ['text'] }
    },
    {
      name: 'browser_reader',
      description: 'Extract the readable article (headings, paragraphs, lists, links) from the current page — ideal for long pages and documentation.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'browser_select',
      description: 'Choose an option in a <select> dropdown by value or visible label (use the [eN] ref from the snapshot).',
      inputSchema: {
        type: 'object', properties: { ref: { type: 'string' }, value: { type: 'string' } }, required: ['ref', 'value']
      }
    },
    {
      name: 'browser_wait_for',
      description: 'Wait until a CSS selector (prefix css:) or a visible text appears; use it after actions on dynamic pages.',
      inputSchema: {
        type: 'object', properties: { target: { type: 'string' }, timeout_ms: { type: 'number' } }, required: ['target']
      }
    },
    {
      name: 'browser_screenshot',
      description: 'Take a real screenshot of the visible page and return it as an image for your vision, plus its saved file path.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    {
      name: 'browser_wait',
      description: 'Wait a moment for the page to load or change (100-30000 ms).',
      inputSchema: { type: 'object', properties: { ms: { type: 'number' } }, required: [] }
    },
    {
      name: 'browser_request_user',
      description: 'Show the browser window and ask the user to complete a captcha, login or 2FA. Never try to bypass a human verification.',
      inputSchema: { type: 'object', properties: { reason: { type: 'string' } }, required: ['reason'] }
    },
    {
      name: 'browser_close',
      description: 'Close the agent browser window and its session pages.',
      inputSchema: { type: 'object', properties: {}, required: [] }
    },
    ...(allowDelegate ? [{
      name: 'delegate_task',
      description: 'Delegate a self-contained sub-task to another agent (fresh context, same project). Use it to explore, review or investigate in parallel without polluting your own context.',
      inputSchema: {
        type: 'object' as const, properties: {
          agent_id: { type: 'string', description: 'Agent id or name (optional; defaults to the Developer agent).' },
          task: { type: 'string', description: 'Complete, self-contained instructions for the sub-agent.' },
          tasks: { type: 'array', items: { type: 'string' }, description: 'Up to 4 independent sub-tasks, run in parallel (prefer this over task).' }
        }, required: []
      }
    }] : [])
  );
  return { specs, mcp };
}

/** Timeline kind and live activity for one native tool. */
function toolPresentation(name: string): { kind: StepKind; activity: AgentActivity; detail: string } {
  if (name.startsWith(MCP_TOOL_PREFIX)) return { kind: 'mcp', activity: 'mcp', detail: name };
  if (name === 'web_search' || name === 'web_read' || name === 'site_login' || name === 'list_site_accounts') return { kind: 'web', activity: 'web', detail: name };
  if (name === 'use_skill') return { kind: 'skill', activity: 'skill', detail: name };
  if (name === 'run_command' || name.startsWith('git_')) return { kind: 'run', activity: 'running', detail: name };
  if (name === 'write_file' || name === 'edit_file' || name === 'delete_path' || name === 'remember') return { kind: 'write', activity: 'writing', detail: name };
  return { kind: 'file', activity: 'reading', detail: name };
}

function toolDetail(call: ToolCall): string {
  try {
    const input = call.input ? JSON.parse(call.input) : {};
    return String(input.path || input.command || input.pattern || input.url || input.query || input.name || call.name).slice(0, 300);
  } catch { return call.name; }
}

/** Execute one native tool call; failures are returned as tool errors. */
async function executeNativeTool(
  call: ToolCall,
  ctx: {
    root: string; signal: AbortSignal; checkpointId: string;
    mcp: Map<string, { server: string; tool: string }>;
    conversationId?: string;
  }
): Promise<ToolResult> {
  const failed = (output: string): ToolResult => ({ id: call.id, name: call.name, output, isError: true });
  let input: any;
  try {
    input = call.input?.trim() ? JSON.parse(call.input) : {};
  } catch {
    return failed(`Arguments JSON invalides pour ${call.name}.`);
  }
  try {
    if (approvalReason(call.name, input) && !(await requestApproval(ctx.conversationId, call, input))) {
      return failed('Action refusée par l’utilisateur (approbation). Propose une alternative ou explique ce que tu voulais faire.');
    }
    if (isProjectTool(call.name)) {
      if (!ctx.root) return failed('Aucun projet ouvert dans cette conversation : demande à l’utilisateur d’ouvrir un dossier.');
      const outcome = await executeProjectTool(call.name, input, {
        root: ctx.root,
        signal: ctx.signal,
        onBeforeWrite: (absolute) => snapshotFile(database(), ctx.checkpointId, ctx.root, absolute),
        sandbox: sandboxModeSetting()
      });
      return { id: call.id, name: call.name, output: outcome.output, isError: outcome.isError };
    }
    if (call.name === 'search_project') {
      if (!ctx.root) return failed('Aucun projet ouvert dans cette conversation.');
      const query = String(input.query ?? '').trim();
      if (!query) return failed('query est requis.');
      const hits = searchProject(ctx.root, query, {
        includeText: input.text !== false,
        limit: Math.max(1, Math.min(100, Number(input.limit) || 20))
      });
      if (!hits.length) return { id: call.id, name: call.name, output: `Aucun résultat pour « ${query} » (index limité aux fichiers texte du projet).` };
      const lines = hits.map((hit) => {
        const location = `${hit.path}${hit.line ? `:${hit.line}` : ''}`;
        const symbol = hit.symbol ? ` — ${hit.symbol.kind} ${hit.symbol.name}` : '';
        return `${location}${symbol}${hit.snippet ? `\n    ${hit.snippet}` : ''}`;
      });
      return { id: call.id, name: call.name, output: `${hits.length} résultat(s) pour « ${query} » :\n${lines.join('\n')}` };
    }
    if (call.name === 'web_search' || call.name === 'web_read') {
      const query = call.name === 'web_search' ? String(input.query ?? '') : String(input.url ?? '');
      const text = await performWebAction({
        action: call.name === 'web_search' ? 'WEB_SEARCH' : 'WEB_READ',
        path: query, content: ''
      });
      return { id: call.id, name: call.name, output: text, isError: /impossible/i.test(text.split('\n')[0]) };
    }
    if (call.name === 'use_skill') {
      const id = String(input.name ?? '').trim();
      if (!id) return failed('Nom de skill requis.');
      const skill = loadSkill(app.getPath('home'), id, ctx.root || process.cwd());
      return {
        id: call.id, name: call.name,
        output: `SKILL ${skill.name} (source : ${skill.source}${skill.files.length ? `, fichiers : ${skill.files.join(', ')}` : ''})\n${skill.body}`
      };
    }
    if (call.name === 'list_site_accounts') {
      const rows = database().prepare('SELECT id,name,site,login_url,username,secret FROM site_accounts ORDER BY name').all() as any[];
      if (!rows.length) {
        return { id: call.id, name: call.name, output: 'Aucun compte de site enregistré. L’utilisateur peut en ajouter dans Paramètres → Comptes de sites.' };
      }
      const lines = rows.map((row) => `- ${row.name} — site : ${row.site} — page de connexion : ${row.login_url} — identifiant : ${row.username} — mot de passe enregistré : ${row.secret ? 'oui' : 'non'}`);
      return { id: call.id, name: call.name, output: `Comptes de sites disponibles (les mots de passe ne sont jamais affichés) :\n${lines.join('\n')}` };
    }
    if (call.name === 'site_login') {
      const query = String(input.account ?? '').trim();
      if (!query) return failed('account est requis (nom du compte, domaine ou id).');
      const rows = database().prepare('SELECT id,name,site,login_url,username,secret FROM site_accounts ORDER BY name').all() as any[];
      if (!rows.length) return failed('Aucun compte de site enregistré. Demande à l’utilisateur d’en ajouter dans Paramètres → Comptes de sites.');
      const account = pickAccount(rows, query);
      if (!account) return failed(`Compte de site introuvable : ${query}. Comptes disponibles : ${rows.map((row) => `${row.name} (${row.site})`).join(', ')}.`);
      if (!account.secret) return failed(`Le compte « ${account.name} » n’a pas de mot de passe enregistré. Utilise browser_request_user pour que l’utilisateur se connecte lui-même.`);
      if (!safeStorage.isEncryptionAvailable()) return failed('Chiffrement système indisponible : impossible de lire le mot de passe.');
      let password = '';
      try { password = safeStorage.decryptString(Buffer.from(String(account.secret), 'base64')); } catch { password = ''; }
      if (!password) return failed('Impossible de déchiffrer le mot de passe de ce compte.');
      const requested = String(input.url ?? '').trim();
      let url: string;
      try {
        url = requested ? normalizeLoginUrl(requested, account.site) : normalizeLoginUrl(account.login_url, account.site);
      } catch (error) { return failed(error instanceof Error ? error.message : String(error)); }
      if (!siteMatchesHost(url, account.site)) return failed(`Par sécurité, les identifiants de « ${account.name} » ne peuvent être saisis que sur ${account.site}.`);
      const headed = settingValue('browser.headed', '1') !== '0';
      const output = await browserSiteLogin(url, account.username, password, {
        show: headed,
        domains: settingValue('browser.domains', '').split(',').map((entry) => entry.trim()).filter(Boolean)
      });
      logEvent('agent', 'site.login', { accountId: account.id, site: account.site, url });
      return { id: call.id, name: call.name, output };
    }
    if (isBrowserTool(call.name)) {
      const headed = settingValue('browser.headed', '1') !== '0';
      const value = (key: string) => String(input[key] ?? '');
      const done = (output: string): ToolResult => ({ id: call.id, name: call.name, output });
      switch (call.name) {
        case 'browser_open': return done(await browserNavigate(value('url'), {
          show: headed,
          domains: settingValue('browser.domains', '').split(',').map((entry) => entry.trim()).filter(Boolean)
        }));
        case 'browser_snapshot': return done(await browserSnapshot());
        case 'browser_click': return done(await browserClick(value('ref')));
        case 'browser_type': return done(await browserType(value('ref'), String(input.text ?? ''), !!input.submit));
        case 'browser_press': return done(await browserPress(value('key')));
        case 'browser_scroll': return done(await browserScroll(Number(input.pixels) || 700));
        case 'browser_back': return done(await browserBack());
        case 'browser_forward': return done(await browserForward());
        case 'browser_find': return done(await browserFind(value('text')));
        case 'browser_reader': return done(await browserReader());
        case 'browser_select': return done(await browserSelect(value('ref'), value('value')));
        case 'browser_wait_for': return done(await browserWaitFor(value('target'), Number(input.timeout_ms) || 8000));
        case 'browser_screenshot': {
          const shot = await browserScreenshot({ show: headed });
          return {
            id: call.id, name: call.name,
            output: `Capture d’écran de la page (${shot.width} px) enregistrée : ${shot.path}. L’image réelle est fournie avec ce résultat.`,
            images: [{ mime: shot.mime, data: shot.base64 }]
          };
        }
        case 'browser_wait': return done(await browserWait(Number(input.ms) || 1500));
        case 'browser_request_user': return done(browserRequestUser(value('reason')));
        case 'browser_close': closeBrowser(); return done('Navigateur fermé.');
        default: return failed('Outil navigateur inconnu.');
      }
    }
    if (call.name === 'delegate_task') {
      const request = normalizeDelegations(input);
      if (!request.tasks.length) return failed('task ou tasks est requis.');
      const target = (request.agentId
        ? (database().prepare('SELECT * FROM agents WHERE id=? OR lower(name)=lower(?) LIMIT 1').get(request.agentId, request.agentId) as any)
        : null) ?? pickDefaultDelegationAgent(database().prepare('SELECT * FROM agents ORDER BY custom, name').all() as { id: string }[]);
      if (!target) return failed('Aucun agent disponible pour déléguer.');
      const parent = ctx.conversationId
        ? database().prepare('SELECT connection_id FROM conversations WHERE id=?').get(ctx.conversationId) as any
        : null;
      // Each sub-task gets its own temporary conversation; up to 4 run in parallel.
      const runOne = async (task: string): Promise<string> => {
        const subConversation = randomUUID();
        database().prepare('INSERT INTO conversations(id,title,agent_id,connection_id,created_at,incognito,project_path) VALUES(?,?,?,?,?,0,?)')
          .run(subConversation, `Sous-tâche — ${task.slice(0, 40)}`, target.id, parent?.connection_id ?? null, new Date().toISOString(), ctx.root || null);
        try {
          saveMessage(subConversation, 'user', task);
          return await runAgentTurn(subConversation, target.instructions,
            { folders: ctx.root ? [ctx.root] : [], writable: ctx.root ? new Set([ctx.root]) : new Set<string>(), allowRun: !!ctx.root },
            ctx.signal, { agentId: target.id, projectRoot: ctx.root, nativeTools: !!ctx.root, maxRounds: Math.max(12, maxRoundsSetting()), allowDelegate: false });
        } finally {
          try {
            database().prepare('DELETE FROM messages WHERE conversation_id=?').run(subConversation);
            database().prepare('DELETE FROM checkpoints WHERE conversation_id=?').run(subConversation);
            database().prepare('DELETE FROM conversations WHERE id=?').run(subConversation);
          } catch { /* temporary conversation cleanup is best-effort */ }
        }
      };
      const results = await Promise.all(request.tasks.map((task) => runOne(task)));
      return { id: call.id, name: call.name, output: formatDelegationResults(request.tasks, results.map((result) => result || '(le sous-agent n’a rien renvoyé)')) };
    }
    const mapped = ctx.mcp.get(call.name);
    if (mapped) {
      const connection = listConnections().find((c) => c.name === mapped.server);
      if (!connection) return failed(`Serveur MCP « ${mapped.server} » inconnu.`);
      if (connection.state !== 'ready') await connection.start(ctx.signal);
      const result = await connection.callTool(mapped.tool, JSON.stringify(input ?? {}), ctx.signal);
      return { id: call.id, name: call.name, output: result.text, isError: result.isError };
    }
    return failed(`Outil inconnu : ${call.name}.`);
  } catch (error) {
    return failed(error instanceof Error ? error.message : String(error));
  }
}

/**
 * Provider history, including native tool calls/results. A dangling tool call
 * (app interrupted before its result was stored) is flattened to plain text so
 * Anthropic/OpenAI never receive an unmatched tool_use.
 */
function loadAgentHistory(conversationId: string): ChatMessage[] {
  const rows = database()
    .prepare('SELECT role,content,attachments,tool_calls,tool_results FROM messages WHERE conversation_id=? ORDER BY created_at,rowid')
    .all(conversationId) as any[];
  const messages: ChatMessage[] = rows.map((row) => {
    const message: ChatMessage = { role: row.role, content: row.content, attachments: rowAttachments(row.attachments) };
    if (row.tool_calls) {
      try { message.toolCalls = JSON.parse(row.tool_calls); } catch { /* ignore corrupt row */ }
    }
    if (row.tool_results) {
      try { message.toolResults = JSON.parse(row.tool_results); } catch { /* ignore corrupt row */ }
    }
    return message;
  });
  return messages.map((message, index) => {
    if (!message.toolCalls?.length) return message;
    const next = messages[index + 1];
    if (next?.toolResults?.length) return message;
    return { ...message, toolCalls: undefined, content: message.content || '[appel d’outil interrompu]' };
  });
}

/**
 * Run one participant turn: native tool loop for Claude/OpenAI connections,
 * legacy full-line markers for providers without tool calling (and for team
 * folders, whose read/write policy lives in workspace.ts).
 */
async function runAgentTurn(
  conversationId: string,
  instructions: string,
  ws: WorkspaceFolders,
  signal: AbortSignal,
  opts?: {
    agentId?: string; maxRounds?: number; missionId?: string; teamId?: string;
    extraSystem?: string; projectRoot?: string; nativeTools?: boolean; allowDelegate?: boolean; think?: boolean;
  }
): Promise<string> {
  const projectRoot = opts?.projectRoot || '';
  const userRequestRow = database()
    .prepare("SELECT content FROM messages WHERE conversation_id=? AND role='user' AND (hidden IS NULL OR hidden=0) ORDER BY rowid DESC LIMIT 1")
    .get(conversationId) as any;
  const designRequest = isDesignRequest(typeof userRequestRow?.content === 'string' ? userRequestRow.content : '');
  let designRetried = false;
  const native = opts?.nativeTools ?? false;
  const maxRounds = opts?.maxRounds ?? (opts?.nativeTools ? maxRoundsSetting() : 3);
  let content = '';
  const budget = { writeBytes: 0 };
  const verifyCommand = projectRoot ? settingValue('agent.verifyCommand', '') : '';
  const projectContext = projectRoot ? buildProjectContext(projectRoot) : '';
  const guide = native ? `${NATIVE_TOOL_GUIDE}${verifyCommand ? `\n- Commande de vérification du projet : \`${verifyCommand}\`. Lance-la avec run_command après tes modifications et corrige les erreurs réelles.` : ''}` : '';
  const thinkGuide = opts?.think
    ? 'Mode réflexion : analyse le problème en profondeur et vérifie ton raisonnement avant de répondre. Ne montre pas ton raisonnement interne, seulement la réponse finale.'
    : '';
  const codeGuide = opts?.agentId === 'developer' || projectRoot ? CODE_GUIDE : '';
  let system = `${instructions}\n\n${RESPONSE_STYLE}${codeGuide ? `\n\n${codeGuide}` : ''}${designRequest ? `\n\n${DESIGN_TURN_RULE}` : ''}${guide ? `\n\n${guide}` : ''}${thinkGuide ? `\n\n${thinkGuide}` : ''}${projectContext ? `\n\n${projectContext}` : ''}${opts?.extraSystem ? `\n\n${opts.extraSystem}` : ''}`;
  const turnStartedAt = Date.now();
  const checkpointId = projectRoot ? createCheckpoint(database(), conversationId, new Date().toISOString()) : '';
  let editsThisTurn = 0;
  let lastText = '';
  let verified = false;
  logEvent('agent', 'turn.start', {
    conversationId, agentId: opts?.agentId, teamId: opts?.teamId, missionId: opts?.missionId,
    maxRounds, native, projectRoot, folders: ws.folders, writable: [...ws.writable], allowRun: ws.allowRun,
    instructions, system
  });
  try {
    for (let round = 1; round <= maxRounds; round += 1) {
      // Real context preparation: history compaction, tools and system additions.
      const contextStepId = randomUUID();
      emitStep(conversationId, { id: contextStepId, kind: 'context', status: 'running' }, opts);
      setActivity(conversationId, 'context', opts?.agentId, opts?.missionId);
      const conversation = database().prepare('SELECT * FROM conversations WHERE id=?').get(conversationId) as any;
      const provider = providerFor(conversation?.connection_id || firstConnectionId(), conversation?.model || '');
      const compacted = compactHistory(loadAgentHistory(conversationId), contextBudgetSetting());
      const history = compacted.messages;
      if (compacted.omitted) {
        system += `\n\n[${compacted.omitted} messages antérieurs ont été omis pour tenir dans le budget de contexte.]`;
      }
      const tools = native && nativeToolsSetting() ? nativeToolSpecs(projectRoot, opts?.allowDelegate !== false) : null;
      emitStep(conversationId, {
        id: contextStepId, kind: 'context', status: 'done',
        detail: `${provider.model || provider.type} · ${history.length} msg`
      }, opts);
      content = '';
      let usage: TokenUsage | undefined;
      const toolCalls: ToolCall[] = [];
      let thinkingText = '';
      const startedAt = Date.now();
      let finishReason = '';
      const streamOptions = {
        tools: tools?.specs.length ? tools.specs : undefined,
        maxTokens: maxTokensSetting() || undefined, cache: provider.type === 'claude', think: !!opts?.think,
        onFinish: (reason: string) => { finishReason = reason; }
      };
      // One provider call: wait, then reasoning and/or text as they really stream.
      const pump = async (active: ProviderInput, extra: ChatMessage[] = []) => {
        finishReason = '';
        const waitId = randomUUID();
        let reasoningId = '';
        let writingId = '';
        let phase: 'waiting' | 'thinking' | 'writing' = 'waiting';
        emitStep(conversationId, {
          id: waitId, kind: 'waiting', status: 'running', detail: active.model || active.type
        }, opts);
        setActivity(conversationId, 'sending', opts?.agentId, opts?.missionId);
        const beginWriting = () => {
          if (phase === 'waiting') emitStep(conversationId, { id: waitId, kind: 'waiting', status: 'done' }, opts);
          if (phase === 'thinking' && reasoningId) {
            emitStep(conversationId, { id: reasoningId, kind: 'thinking', status: 'done', text: capStepText(thinkingText) }, opts);
          }
          if (phase === 'writing') return;
          writingId = randomUUID();
          emitStep(conversationId, { id: writingId, kind: 'writing', status: 'running' }, opts);
          setActivity(conversationId, 'streaming', opts?.agentId, opts?.missionId);
          phase = 'writing';
        };
        const beginReasoning = () => {
          if (phase === 'waiting') emitStep(conversationId, { id: waitId, kind: 'waiting', status: 'done' }, opts);
          if (phase === 'writing' && writingId) {
            emitStep(conversationId, {
              id: writingId, kind: 'writing', status: 'done', text: capStepText(stripActionLines(content))
            }, opts);
          }
          if (phase === 'thinking') return;
          reasoningId = randomUUID();
          emitStep(conversationId, { id: reasoningId, kind: 'thinking', status: 'running' }, opts);
          setActivity(conversationId, 'thinking', opts?.agentId, opts?.missionId);
          phase = 'thinking';
        };
        const closeSteps = () => {
          if (phase === 'waiting') emitStep(conversationId, { id: waitId, kind: 'waiting', status: 'done' }, opts);
          if (phase === 'thinking' && reasoningId) {
            emitStep(conversationId, { id: reasoningId, kind: 'thinking', status: 'done', text: capStepText(thinkingText) }, opts);
          }
          if (phase === 'writing' && writingId) {
            emitStep(conversationId, {
              id: writingId, kind: 'writing', status: 'done', text: capStepText(stripActionLines(content))
            }, opts);
          }
        };
        const request: ChatMessage[] = [{ role: 'system', content: system }, ...history, ...extra];
        const events: AsyncIterable<ChatEvent | string> = tools?.specs.length
          ? streamChatEvents(active, request, signal, streamOptions, (reported) => { usage = reported; })
          : streamChat(active, request, signal, (reported) => { usage = reported; }, {
            maxTokens: maxTokensSetting() || undefined, cache: active.type === 'claude',
            onFinish: (reason: string) => { finishReason = reason; }
          });
        try {
          for await (const event of events) {
            if (typeof event === 'string') {
              beginWriting();
              content += event;
              emit('chat:delta', { id: conversationId, streamId: conversationId, delta: event, agentId: opts?.agentId });
              continue;
            }
            if (event.type === 'text') {
              beginWriting();
              content += event.text;
              emit('chat:delta', { id: conversationId, streamId: conversationId, delta: event.text, agentId: opts?.agentId });
            } else if (event.type === 'thinking') {
              beginReasoning();
              thinkingText += event.text;
            } else {
              toolCalls.push({ id: event.id, name: event.name, input: event.input });
            }
          }
        } finally {
          closeSteps();
        }
      };
      const primaryId = conversation?.connection_id || firstConnectionId();
      const fallbackId = settingValue('agent.fallbackConnection', '');
      let activeProvider = provider;
      try {
        await pump(provider);
      } catch (error) {
        const canFallback = !content && !toolCalls.length && fallbackId && fallbackId !== primaryId && connectionRow(fallbackId);
        if (!canFallback) throw error;
        logEvent('agent', 'provider.fallback', { conversationId, from: primaryId, to: fallbackId });
        activeProvider = providerFor(fallbackId);
        await pump(activeProvider);
      }
      // A cut answer (token limit) is continued transparently so long code or
      // files stay complete instead of ending mid-rule or mid-tag.
      for (let continuation = 1; continuation <= 2 && !toolCalls.length && content.trim() && /^(length|max_tokens)$/i.test(finishReason); continuation += 1) {
        logEvent('agent', 'continuation', { conversationId, agentId: opts?.agentId, round, continuation, finishReason, contentLength: content.length });
        await pump(activeProvider, [
          { role: 'assistant', content },
          { role: 'user', content: 'Ta réponse précédente a été coupée par la limite de tokens. Continue exactement là où tu t’es arrêté, sans rien répéter et sans rouvrir un bloc déjà commencé.' }
        ]);
      }
      lastText = content;
      const messageId = saveTeamMessage(conversationId, 'assistant', content, opts?.agentId, undefined,
        toolCalls.length ? toolCalls : undefined);
      recordUsage(messageId, usage, Date.now() - startedAt);
      const requests = toolCalls.length ? [] : parseWorkspaceRequests(content);
      // The model's own words in this round, without the action markers.
      const draft = stripActionLines(content);
      logEvent('agent', 'round', {
        conversationId, agentId: opts?.agentId, missionId: opts?.missionId, round,
        content, draft, toolCalls, actions: requests.map((r) => ({ action: r.action, path: r.path, tag: r.tag || null })),
        durationMs: Date.now() - startedAt, usage
      });

      // Native tool calls: execute them, store every result against the
      // assistant message, then let the model continue from the results.
      if (toolCalls.length) {
        const results: ToolResult[] = [];
        for (const call of toolCalls) {
          const presentation = toolPresentation(call.name);
          const detail = toolDetail(call) || presentation.detail;
          const stepId = call.id || randomUUID();
          const actionStartedAt = Date.now();
          emitStep(conversationId, { id: stepId, kind: presentation.kind, detail, status: 'running' }, opts);
          setActivity(conversationId, presentation.activity, opts?.agentId, opts?.missionId, detail);
          logEvent('agent', 'tool.request', {
            conversationId, agentId: opts?.agentId, missionId: opts?.missionId, round,
            tool: call.name, input: call.input
          });
          const result = await executeNativeTool(call, {
            root: projectRoot, signal, checkpointId, mcp: tools?.mcp ?? new Map(), conversationId
          });
          if (!result.isError && ['write_file', 'edit_file', 'delete_path'].includes(call.name)) editsThisTurn += 1;
          if (call.name === 'run_command' && verifyCommand && call.input.includes(verifyCommand)) verified = true;
          results.push(result);
          const failed = !!result.isError;
          emitStep(conversationId, {
            id: stepId, kind: presentation.kind, detail, status: failed ? 'failed' : 'done',
            text: result.output.length > 12000 ? `${result.output.slice(0, 12000)}…` : result.output
          }, opts);
          logEvent('agent', 'tool.response', {
            conversationId, agentId: opts?.agentId, missionId: opts?.missionId, round,
            tool: call.name, status: failed ? 'failed' : 'done',
            durationMs: Date.now() - actionStartedAt, result: result.output
          });
        }
        saveTeamMessage(conversationId, 'user', '', opts?.agentId, undefined, undefined, results);
        invalidateProjectContext(projectRoot || undefined);
        // Next round starts again with fresh context preparation.
        if (round >= maxRounds) {
          const note = content.trim() || `Limite de ${maxRounds} tours atteinte. Dis à l’utilisateur où tu en es et ce qu’il reste à faire.`;
          logEvent('agent', 'turn.end', { conversationId, agentId: opts?.agentId, durationMs: Date.now() - turnStartedAt, content: note, reason: 'max-rounds' });
          return note;
        }
        continue;
      }

      // Legacy marker path (custom providers, team folders, virtual machines).
      if (!requests.length) {
        // A design request must never end as an HTML page: retry once and ask
        // for the ```ohdesign document explicitly.
        if (designRequest && !designRetried && needsDesignCorrection(content) && round < maxRounds) {
          designRetried = true;
          database().prepare('UPDATE messages SET hidden=1 WHERE id=?').run(messageId);
          saveTeamMessage(conversationId, 'user', `${TOOL_RESULTS_PREFIX} (correction de format design) :\n${DESIGN_CORRECTION_PROMPT}`);
          logEvent('agent', 'design.correction', { conversationId, agentId: opts?.agentId, round });
          continue;
        }
        // Automatic verification: after real edits, run the configured project
        // check once and feed the output back so the agent can fix failures.
        if (verifyCommand && editsThisTurn > 0 && !verified && round < maxRounds) {
          verified = true;
          const stepId = randomUUID();
          const startedVerify = Date.now();
          emitStep(conversationId, { id: stepId, kind: 'run', detail: verifyCommand, status: 'running' }, opts);
          setActivity(conversationId, 'running', opts?.agentId, opts?.missionId, verifyCommand);
          logEvent('agent', 'verify.start', { conversationId, command: verifyCommand, edits: editsThisTurn });
          const outcome = await executeProjectTool('run_command', { command: verifyCommand, timeout_ms: 300_000 }, {
            root: projectRoot, signal
          });
          emitStep(conversationId, {
            id: stepId, kind: 'run', detail: verifyCommand, status: outcome.isError ? 'failed' : 'done',
            text: outcome.output.length > 12000 ? `${outcome.output.slice(0, 12000)}…` : outcome.output
          }, opts);
          // The intermediate draft is superseded by the post-verification answer.
          database().prepare('UPDATE messages SET hidden=1 WHERE id=?').run(messageId);
          saveTeamMessage(conversationId, 'user',
            `${TOOL_RESULTS_PREFIX} (vérification automatique du projet) :\nRUN_RESULT ${verifyCommand}\n${outcome.output}\n\n` +
            'Corrige les erreurs réelles si nécessaire, puis réponds à l’utilisateur en résumant ce que tu as changé et ce que tu as vérifié.');
          logEvent('agent', 'verify.done', {
            conversationId, command: verifyCommand, failed: !!outcome.isError, durationMs: Date.now() - startedVerify
          });
          continue;
        }
        logEvent('agent', 'turn.end', { conversationId, agentId: opts?.agentId, durationMs: Date.now() - turnStartedAt, content });
        return content;
      }
      if (round >= maxRounds) {
        logEvent('agent', 'turn.end', { conversationId, agentId: opts?.agentId, durationMs: Date.now() - turnStartedAt, content, reason: 'max-rounds' });
        return content;
      }
      const results: string[] = [];
      for (const request of requests) {
        const kind = stepKindFor(request.action);
        const detail = request.path || '';
        const stepId = randomUUID();
        const actionStartedAt = Date.now();
        emitStep(conversationId, { id: stepId, kind, detail, status: 'running' }, opts);
        logEvent('agent', 'action.request', {
          conversationId, agentId: opts?.agentId, missionId: opts?.missionId, round,
          action: request.action, path: request.path, content: request.content, tag: request.tag || null
        });
        let result: string;
        if (request.action === 'MTOOL' || request.action === 'MSKILL'
          || request.action === 'WEB_READ' || request.action === 'WEB_SEARCH') {
          const isWeb = request.action === 'WEB_READ' || request.action === 'WEB_SEARCH';
          const phase: AgentActivity =
            isWeb ? 'web' : request.action === 'MTOOL' ? 'mcp' : 'skill';
          setActivity(conversationId, phase, opts?.agentId, opts?.missionId, detail);
          result = isWeb
            ? await performWebAction(request)
            : await performHarnessAction(request, signal);
        } else {
          const isVm = request.action.startsWith('VM');
          const phase: AgentActivity =
            isVm ? 'vm'
            : request.action === 'READ' ? 'reading'
            : request.action === 'WRITE' ? 'writing'
            : request.action === 'MKDIR' ? 'creating'
            : request.action === 'DELETE' ? 'deleting'
            : request.action === 'RUN' || request.action === 'RUN_WAIT' ? 'running'
            : 'thinking';
          setActivity(conversationId, phase, opts?.agentId, opts?.missionId, detail);
          if (isVm && opts?.teamId) {
            result = await performVmAction(opts.teamId, request);
          } else if (isVm) {
            result = `${request.action}_RESULT${request.tag ? ` [${request.tag}]` : ''} refusé — aucun environnement virtuel n’est rattaché à cette conversation.`;
          } else {
            if (request.action === 'WRITE' || request.action === 'DELETE' || request.action === 'MKDIR') editsThisTurn += 1;
            result = await performWorkspaceAction({
              ...ws,
              beforeEdit: (edit) => {
                if (projectRoot && edit.path) {
                  try { snapshotFile(database(), checkpointId, projectRoot, edit.path); } catch { /* checkpoint best-effort */ }
                }
              },
              journal: (edit) => {
                database().prepare(
                  'INSERT INTO file_edits(id,conversation_id,path,before,after,kind,created_at,undone) VALUES(?,?,?,?,?,?,?,0)'
                ).run(randomUUID(), conversationId, edit.path, edit.before, edit.after, edit.kind, new Date().toISOString());
              }
            }, request, budget);
          }
        }
        results.push(result);
        // Only the result header is inspected: a fetched page must never turn a
        // successful step into a failure because of its own words.
        const failed = /impossible|refus[ée]|échec|error/i.test(result.split('\n')[0]);
        emitStep(conversationId, {
          id: stepId, kind, detail, status: failed ? 'failed' : 'done',
          text: result.length > 12000 ? `${result.slice(0, 12000)}…` : result
        }, opts);
        logEvent('agent', 'action.response', {
          conversationId, agentId: opts?.agentId, missionId: opts?.missionId, round,
          action: request.action, path: request.path, status: failed ? 'failed' : 'done',
          durationMs: Date.now() - actionStartedAt, result
        });
      }
      saveTeamMessage(conversationId, 'user',
        `${TOOL_RESULTS_PREFIX} (dossiers assignés) :\n${results.join('\n\n')}\n\n` +
        'Continue à partir de ces résultats. Ces lignes outil ne sont pas des réponses de l’utilisateur.');
      invalidateProjectContext(projectRoot || undefined);
    }
    logEvent('agent', 'turn.end', {
      conversationId, agentId: opts?.agentId, durationMs: Date.now() - turnStartedAt,
      content: lastText, edits: editsThisTurn
    });
    return lastText;
  } catch (error) {
    logError('agent', 'turn.failed', error, {
      conversationId, agentId: opts?.agentId, teamId: opts?.teamId, missionId: opts?.missionId,
      durationMs: Date.now() - turnStartedAt
    });
    throw error;
  } finally {
    setActivity(conversationId, 'idle', opts?.agentId, opts?.missionId);
  }
}


function saveMessage(conversationId: string, role: string, content: string, attachments?: Attachment[]) {
  saveTeamMessage(conversationId, role, content, undefined, attachments);
}

/**
 * What the thread shows: the model's intermediate beats (prose + action
 * markers, later followed by tool results) are plumbing, not answers. They stay
 * in the database for context but never become their own bubbles.
 */
function visibleMessages(rows: any[]): any[] {
  return rows.filter((row, index) => {
    // Native tool results are plumbing for the model, never a user bubble.
    if (row.tool_results || row.hidden) return false;
    if (row.role !== 'assistant') return true;
    if (!String(row.content ?? '').trim()) return false;
    const hasMarker = parseWorkspaceRequests(row.content, 1).length > 0;
    const hasToolCalls = !!row.tool_calls;
    const followedByToolResults = rows.slice(index + 1).some((next) =>
      next.tool_results || (next.role === 'user' && String(next.content).startsWith(TOOL_RESULTS_PREFIX)));
    return !((hasMarker || hasToolCalls) && followedByToolResults);
  }).map((row) => ({
    ...row,
    attachments: rowAttachments(row.attachments),
    tool_calls: undefined,
    tool_results: undefined
  }));
}

const DEFAULT_TITLES = new Set(['Nouvelle conversation', 'New conversation', 'Conversation incognito']);

/** A short, clean title from the model's answer (never a sentence). */
function cleanAutoTitle(raw: string): string {
  const first = String(raw ?? '').split(/\n/)[0]
    .replace(/^\s*(?:titre\s*[:：-]\s*)/i, '')
    .replace(/^[\s"'«»“”#*_-]+|[\s"'«»“”.#*_!?]+$/g, '')
    .trim();
  return first.split(/\s+/).slice(0, 6).join(' ').slice(0, 60).trim();
}

/** Local fallback used only when the model cannot name the thread. */
function fallbackTitle(raw: string): string {
  const text = String(raw ?? '')
    .replace(/```[\s\S]*?```/g, ' ')
    .replace(/[#>*_`~]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
  if (!text) return '';
  return text.split(' ').slice(0, 6).join(' ').replace(/[.,;:!?]+$/, '').slice(0, 60).trim();
}

/**
 * Name a brand-new conversation from its first exchange with the model itself.
 * Runs after the answer is already visible; failures stay silent and the next
 * turn retries while the thread still has its default title.
 */
async function autoTitle(conversationId: string) {
  // Keep the scripted providers in the test suite isolated from this extra call.
  if (process.env.VITEST || process.env.NODE_ENV === 'test') return;
  try {
    const d = database();
    const conv = d.prepare('SELECT * FROM conversations WHERE id=?').get(conversationId) as any;
    if (!conv || conv.incognito || (conv.title && !DEFAULT_TITLES.has(conv.title))) return;
    const user = d.prepare("SELECT content FROM messages WHERE conversation_id=? AND role='user' ORDER BY created_at LIMIT 1")
      .get(conversationId) as any;
    if (!user?.content) return;
    const assistant = d.prepare("SELECT content FROM messages WHERE conversation_id=? AND role='assistant' AND content<>'' ORDER BY created_at DESC LIMIT 1")
      .get(conversationId) as any;
    const connectionId = conv.connection_id || firstConnectionId();
    if (!connectionId) return;
    const controller = new AbortController();
    const timer = setTimeout(() => controller.abort(), 30000);
    let raw = '';
    try {
      for await (const delta of streamChat(providerFor(connectionId, conv.model || ''), [
        { role: 'system', content: 'Tu nommes les conversations d’une application de chat. À partir du premier message et de la réponse, donne un titre court et parlant de 2 à 5 mots, dans la langue du message de l’utilisateur. Réponds uniquement par ce titre : pas de guillemets, pas d’emoji, pas de ponctuation finale, pas de préfixe « Titre : ».' },
        { role: 'user', content: `Message de l’utilisateur : ${String(user.content).slice(0, 900)}\n\nRéponse de l’assistant : ${String(assistant?.content ?? '').slice(0, 600)}\n\nTitre :` }
      ], controller.signal, undefined, { maxTokens: 128 })) raw += delta;
    } finally {
      clearTimeout(timer);
    }
    const title = cleanAutoTitle(raw) || fallbackTitle(String(user.content));
    if (!title) return;
    // A manual rename while the title was generating always wins.
    const still = d.prepare('SELECT title FROM conversations WHERE id=?').get(conversationId) as any;
    if (!still || (still.title && !DEFAULT_TITLES.has(still.title))) return;
    d.prepare('UPDATE conversations SET title=? WHERE id=?').run(title, conversationId);
    emit('conversation:updated', { id: conversationId, title });
  } catch { /* a title is a nicety, never a failure of the chat */ }
}

async function answer(conversationId: string, agentId: string, streamKey: string) {
  const a = agent(agentId);
  if (!a) fail('Agent inconnu.');
  const conversation = database().prepare('SELECT * FROM conversations WHERE id=?').get(conversationId) as any;
  const connId = conversation?.connection_id
    || (database().prepare('SELECT id FROM connections ORDER BY created_at LIMIT 1').get() as any)?.id;
  if (!connId) fail('Aucune connexion configurée.');
  const provider = providerFor(connId);
  const history = (database()
    .prepare('SELECT role,content,attachments FROM messages WHERE conversation_id=? ORDER BY created_at')
    .all(conversationId) as any[]).map((row) => ({ role: row.role, content: row.content, attachments: rowAttachments(row.attachments) }));
  const controller = new AbortController();
  setController(controllers, streamKey, controller);
  let result = '';
  try {
    for await (const delta of streamChat(provider, [{ role: 'system', content: a.instructions }, ...history], controller.signal)) {
      result += delta;
      emit('chat:delta', { id: conversationId, streamId: streamKey, delta });
    }
  } finally {
    releaseController(controllers, streamKey, controller);
  }
  saveMessage(conversationId, 'assistant', result);
  return result;
}

app.whenReady().then(() => {
  initDatabase();
  const d = database();
  loadSearchConfig();
  const debugSetting = d.prepare('SELECT value FROM settings WHERE key=?').get('debug.logging') as any;
  configureDebugLog({
    directory: path.join(app.getPath('userData'), 'logs'),
    enabled: debugSetting?.value === '1'
  });
  logEvent('app', 'started', {
    version: typeof app.getVersion === 'function' ? app.getVersion() : 'unknown',
    platform: process.platform, arch: process.arch,
    electron: process.versions.electron, node: process.versions.node, logFile: debugLogPath()
  });

  // The agent browser hands the floor back to the user when a captcha or an
  // anti-bot check needs a human (the window is already shown).
  // A previous launch may have been killed mid-turn or mid-automation.
  database().prepare("UPDATE agent_runs SET status='interrupted' WHERE status='running'").run();
  database().prepare("UPDATE automation_runs SET status='failed', finished_at=? WHERE status='running'").run(new Date().toISOString());
  setInterval(checkAutomations, 60_000);
  setTimeout(checkAutomations, 4_000);

  configureBrowser({
    onHandoff: (info) => {
      logEvent('browser', 'handoff', info);
      emit('browser:handoff', info);
    }
  });

  Menu.setApplicationMenu(null);

  // Built-in agents are code, not user data: always refresh their wording so
  // prompt improvements reach existing installs (custom agents are untouched).
  for (const a of builtInAgents) {
    d.prepare(`INSERT INTO agents(id,name,description,instructions,icon,tools,custom) VALUES(?,?,?,?,?,?,0)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,description=excluded.description,
      instructions=excluded.instructions,icon=excluded.icon,tools=excluded.tools
      WHERE agents.custom=0`)
      .run(a.id, a.name, a.description, a.instructions, a.icon, JSON.stringify(a.tools));
  }
  // A crash or a forced quit must not leave an incognito thread behind.
  const purgeIncognito = () => d.exec(`DELETE FROM checkpoint_files WHERE checkpoint_id IN
      (SELECT id FROM checkpoints WHERE conversation_id IN (SELECT id FROM conversations WHERE incognito=1));
    DELETE FROM checkpoints WHERE conversation_id IN (SELECT id FROM conversations WHERE incognito=1);
    DELETE FROM agent_runs WHERE conversation_id IN (SELECT id FROM conversations WHERE incognito=1);
    DELETE FROM messages WHERE conversation_id IN (SELECT id FROM conversations WHERE incognito=1);
    DELETE FROM file_edits WHERE conversation_id IN (SELECT id FROM conversations WHERE incognito=1);
    DELETE FROM conversations WHERE incognito=1;`);
  purgeIncognito();
  app.on('before-quit', () => {
    try { purgeIncognito(); } catch { /* database already closed */ }
    logEvent('app', 'quit', { platform: process.platform });
  });

  win = new BrowserWindow({
    width: 1440, height: 920, minWidth: 960, minHeight: 640,
    backgroundColor: '#0c0d11',
    autoHideMenuBar: true,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true, nodeIntegration: false, sandbox: true
    }
  });
  win.webContents.setWindowOpenHandler(() => ({ action: 'deny' }));
  win.on('closed', () => { win = undefined as any; });

  if (process.env.VITE_DEV_SERVER_URL) void win.loadURL(process.env.VITE_DEV_SERVER_URL);
  else if (!app.isPackaged) void win.loadURL('http://localhost:5173');
  else void win.loadFile(path.join(__dirname, '../../dist/index.html'));
  win.webContents.on('did-fail-load', (_e, code, description, url) => {
    console.error(`Renderer load failed (${code}): ${description} [${url}]`);
    logError('renderer', 'load.failed', new Error(`${code}: ${description}`), { url });
  });
  win.webContents.on('render-process-gone', (_e, details) => {
    console.error('Renderer process stopped:', details);
    logError('renderer', 'process.gone', new Error('Renderer process stopped'), details);
  });
  win.webContents.on('console-message', (_e, level, message, line, sourceId) => {
    if (level >= 2) logEvent('renderer', 'console', { level, message, line, sourceId });
  });

  register('app:init', () => ({
    agents: orderedAgents(d),
    connections: (d.prepare('SELECT id,name,type,base_url,model,models,created_at FROM connections ORDER BY created_at').all() as any[])
      .map((row) => ({ ...row, models: parseModels(row.models, row.model) })),
    conversations: d.prepare('SELECT id,title,agent_id,connection_id,model,team_id,folder_id,project_path,created_at FROM conversations WHERE incognito=0 ORDER BY created_at DESC').all(),
    folders: d.prepare('SELECT id,name,created_at FROM folders ORDER BY name').all(),
    teams: d.prepare('SELECT id,name,agent_ids,folders,allow_run,virtual_machine,vm_allow_run,created_at FROM teams ORDER BY created_at DESC').all(),
    vmes: listVmeRows(),
    settings: Object.fromEntries(d.prepare('SELECT key,value FROM settings').all().map((r: any) => [r.key, r.value])) as Record<string, string>,
    endpoints: providerEndpoint('claude') && providerEndpoint('openai')
      ? { claude: providerEndpoint('claude'), openai: providerEndpoint('openai') }
      : undefined,
    version: typeof app.getVersion === 'function' ? app.getVersion() : '0.0.0',
    encryptionAvailable: safeStorage.isEncryptionAvailable()
  }));

  // Best-effort auto-connect of the configured MCP servers (never blocks init).
  for (const [name, config] of Object.entries(readMcpServers())) {
    const connection = connectionFor(name, config);
    void connection.start().catch(() => {
      // Server absent or slow: the settings surface shows the error, agents
      // transparently retry on first MTOOL use.
    });
  }

  /* ── in-app feedback (Supabase, INSERT via anon key) ───────────────── */
  const feedbackPlatform = () => `${process.platform} ${process.arch}`;
  register('feedback:config', () => ({
    configured: supabaseConfigured(),
    version: typeof app.getVersion === 'function' ? app.getVersion() : '0.0.0',
    platform: feedbackPlatform()
  }));

  register('feedback:send', async (p: any) => {
    const category = isString(p?.category) ? p.category : '';
    if (category !== 'bug' && category !== 'suggestion') fail('FEEDBACK_CATEGORY_REQUIRED');
    const message = isString(p?.message) ? p.message.trim() : '';
    if (!message) fail('FEEDBACK_MESSAGE_REQUIRED');
    if (message.length > 4000) fail('FEEDBACK_MESSAGE_TOO_LONG');
    if (!supabaseConfigured()) fail('FEEDBACK_NOT_CONFIGURED');
    const url = `${SUPABASE_CONFIG.url.trim().replace(/\/+$/, '')}/rest/v1/feedback`;
    const anonKey = SUPABASE_CONFIG.anonKey.trim();
    let response: Response;
    try {
      response = await fetch(url, {
        method: 'POST',
        headers: {
          apikey: anonKey,
          Authorization: `Bearer ${anonKey}`,
          'Content-Type': 'application/json',
          Prefer: 'return=minimal'
        },
        body: JSON.stringify({
          category,
          message,
          app_version: typeof app.getVersion === 'function' ? app.getVersion() : '0.0.0',
          platform: feedbackPlatform(),
          created_at: new Date().toISOString()
        }),
        signal: AbortSignal.timeout(15000)
      });
    } catch (error) {
      logError('feedback', 'send.failed', error);
      fail('FEEDBACK_NETWORK');
    }
    if (!response.ok) {
      const detail = await response.text().catch(() => '');
      logError('feedback', 'send.http', new Error(`HTTP ${response.status}`), { status: response.status, detail: detail.slice(0, 500) });
      fail(`FEEDBACK_HTTP_${response.status}`);
    }
    logEvent('feedback', 'sent', { category });
    return true;
  });

  register('settings:get', (p: any) => {
    const row = d.prepare('SELECT value FROM settings WHERE key=?').get(String(p?.key || '')) as any;
    return row ? row.value : null;
  });

  register('settings:set', (p: any) => {
    if (!isString(p?.key) || !p.key.trim() || p.key.length > 64) fail('Clé de réglage invalide.');
    const value = isString(p.value) ? p.value : String(p.value ?? '');
    if (value.length > 10000) fail('Valeur de réglage trop longue.');
    d.prepare('INSERT INTO settings(key,value) VALUES(?,?) ON CONFLICT(key) DO UPDATE SET value=excluded.value')
      .run(p.key.trim(), value);
    if (p.key.trim() === 'debug.logging') setDebugLogEnabled(value === '1');
    logEvent('settings', 'set', { key: p.key.trim(), value });
    return true;
  });

  /** Search provider choices and whether a key is already stored. */
  register('search:config', () => ({
    providers: SEARCH_PROVIDERS,
    provider: searchRuntime.provider,
    hasKey: !!searchRuntime.key
  }));

  register('search:save', (p: any) => {
    const provider = isSearchProvider(p?.provider) ? p.provider : '';
    d.prepare("INSERT INTO settings(key,value) VALUES('web.searchProvider',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
      .run(provider);
    if (p?.clearKey) {
      d.prepare("DELETE FROM settings WHERE key='web.searchKey'").run();
      searchRuntime.key = '';
    } else if (isString(p?.apiKey) && p.apiKey.trim()) {
      if (!safeStorage.isEncryptionAvailable()) fail('Chiffrement système indisponible.');
      const encrypted = safeStorage.encryptString(p.apiKey.trim()).toString('base64');
      d.prepare("INSERT INTO settings(key,value) VALUES('web.searchKey',?) ON CONFLICT(key) DO UPDATE SET value=excluded.value")
        .run(encrypted);
      searchRuntime.key = p.apiKey.trim();
    }
    searchRuntime.provider = provider;
    logEvent('settings', 'search.saved', { provider, hasKey: !!searchRuntime.key });
    return { provider: searchRuntime.provider, hasKey: !!searchRuntime.key };
  });

  register('search:test', async (p: any) => {
    const provider = isSearchProvider(p?.provider) ? p.provider : searchRuntime.provider;
    if (!provider) fail('Choisissez un fournisseur de recherche.');
    const key = isString(p?.apiKey) && p.apiKey.trim() ? p.apiKey.trim() : searchRuntime.key;
    if (!key) fail('Ajoutez une clé API de recherche.');
    return searchWithProvider(provider, key, 'OpenHarness agent', undefined);
  });

  // Text clipboard for the renderer's right-click menu: the sandboxed renderer
  // cannot read or write the system clipboard itself.
  register('clipboard:read', () => clipboard.readText().slice(0, 1_000_000));
  register('clipboard:write', (p: any) => {
    if (!isString(p?.text)) fail('Texte invalide.');
    clipboard.writeText(p.text.slice(0, 1_000_000));
    return true;
  });

  // Desktop updates, mirroring the Android updater: the latest GitHub release
  // is compared with the running version, then the installer for this platform
  // is downloaded and handed to the OS. The check is cached for ten minutes so
  // reopening Settings does not spend the anonymous GitHub quota.
  let updateCache: { at: number; info: Awaited<ReturnType<typeof fetchLatest>> } | null = null;
  let pendingInstaller = '';
  register('update:check', async () => {
    if (updateCache && Date.now() - updateCache.at < 10 * 60 * 1000) return updateCache.info;
    const info = await fetchLatest(typeof app.getVersion === 'function' ? app.getVersion() : '0.0.0');
    updateCache = { at: Date.now(), info };
    return info;
  });
  register('update:download', async (p: any) => {
    if (!p?.info || !isString(p.info.url) || !isString(p.info.asset)) fail('Mise à jour inconnue.');
    const file = await downloadInstaller(
      {
        version: String(p.info.version ?? ''),
        notes: String(p.info.notes ?? ''),
        asset: p.info.asset,
        url: p.info.url,
        size: Number(p.info.size) || 0
      },
      path.join(app.getPath('temp'), 'openharness-updates'),
      (percent) => emit('update:progress', { percent })
    );
    pendingInstaller = file;
    return { path: file, name: p.info.asset };
  });
  register('update:install', async () => {
    if (!pendingInstaller) fail('Téléchargez d’abord la mise à jour.');
    const result = await installUpdate(pendingInstaller);
    // The installer needs the app gone before replacing its files.
    if (result === 'installer' || result === 'appimage') setTimeout(() => app.quit(), 800);
    return result;
  });

  register('connection:save', (p: any) => {
    if (!isString(p?.name) || !p.name.trim()) fail('Le nom de la connexion est requis.');
    if (!['claude', 'openai', 'custom'].includes(p.type)) fail('Type de fournisseur inconnu.');
    if (p.type === 'custom' && !/^https?:\/\/.+/i.test(p.baseUrl || '')) fail('Base URL HTTP(S) requise pour une API personnalisée.');
    const rawModels = Array.isArray(p?.models) ? p.models : [];
    const models = [...new Set<string>(rawModels
      .filter((m: unknown) => isString(m) && !!m.trim())
      .map((m: string) => m.trim().slice(0, 160)))].slice(0, 100);
    const requested = isString(p?.model) && p.model.trim() ? p.model.trim().slice(0, 160) : models[0];
    if (!requested) fail('Ajoutez au moins un modèle.');
    if (!models.includes(requested)) models.unshift(requested);
    const primary = requested;
    const id = p.id || randomUUID();
    const secret = p.apiKey
      ? (safeStorage.isEncryptionAvailable()
        ? safeStorage.encryptString(String(p.apiKey)).toString('base64')
        : fail('Chiffrement système indisponible.'))
      : '';
    d.prepare(`INSERT INTO connections(id,name,type,base_url,model,secret,created_at,models) VALUES(?,?,?,?,?,?,?,?)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,type=excluded.type,base_url=excluded.base_url,
      model=excluded.model,models=excluded.models,secret=CASE WHEN excluded.secret='' THEN connections.secret ELSE excluded.secret END`)
      .run(id, p.name.trim(), p.type, p.type === 'custom' ? String(p.baseUrl).trim() : '', primary, secret, new Date().toISOString(), JSON.stringify(models));
    return { id };
  });

  register('connection:delete', (p: any) => { d.prepare('DELETE FROM connections WHERE id=?').run(p.id); return true; });
  register('connection:test', async (p: any) => {
    // With an id, use the stored (encrypted) key; without one, test the unsaved form values.
    const provider: ProviderInput = p.id
      ? providerFor(p.id, isString(p.model) && p.model.trim() ? p.model.trim() : (isString(p.selectedModel) ? p.selectedModel : ''))
      : { type: p.type, baseUrl: p.baseUrl, apiKey: isString(p.apiKey) ? p.apiKey : '', model: p.model };
    if (!isString(provider.model) || !provider.model.trim()) fail('Model ID requis pour tester la connexion.');
    return testProvider(provider);
  });

  register('conversation:create', (p: any) => {
    if (!agent(p.agentId)) fail('Agent inconnu.');
    const id = randomUUID();
    const connectionId = isString(p.connectionId) && p.connectionId ? p.connectionId : null;
    if (connectionId && !connectionRow(connectionId)) fail('Connexion inconnue.');
    const incognito = p?.incognito ? 1 : 0;
    let projectPath: string | null = null;
    if (isString(p?.projectPath) && p.projectPath.trim()) {
      const candidate = p.projectPath.trim();
      let valid = false;
      try { valid = fs.statSync(candidate).isDirectory(); } catch { valid = false; }
      if (!valid) fail('Dossier de projet introuvable.');
      projectPath = candidate;
    }
    const model = isString(p.model) && p.model.trim() ? p.model.trim().slice(0, 160) : null;
    d.prepare('INSERT INTO conversations(id,title,agent_id,connection_id,model,created_at,incognito,project_path) VALUES(?,?,?,?,?,?,?,?)')
      .run(id, isString(p.title) && p.title.trim() ? p.title.trim() : (incognito ? 'Conversation incognito' : 'Nouvelle conversation'), p.agentId, connectionId, model, new Date().toISOString(), incognito, projectPath);
    return { id };
  });

  /** Switch the provider or model of an open conversation from the chat composer. */
  register('conversation:setModel', (p: any) => {
    if (!isString(p?.id) || !p.id) fail('Conversation requise.');
    if (!d.prepare('SELECT id FROM conversations WHERE id=?').get(p.id)) fail('Conversation inconnue.');
    const model = isString(p.model) && p.model.trim() ? p.model.trim().slice(0, 160) : null;
    if (isString(p.connectionId) && p.connectionId) {
      if (!connectionRow(p.connectionId)) fail('Connexion inconnue.');
      d.prepare('UPDATE conversations SET connection_id=?, model=? WHERE id=?').run(p.connectionId, model, p.id);
    } else {
      d.prepare('UPDATE conversations SET model=? WHERE id=?').run(model, p.id);
    }
    return true;
  });

  /** Attach (or detach) the project folder a conversation works in. */
  register('conversation:setProject', (p: any) => {
    if (!isString(p?.id)) fail('Conversation requise.');
    let projectPath: string | null = null;
    if (isString(p?.projectPath) && p.projectPath.trim()) {
      const candidate = p.projectPath.trim();
      let valid = false;
      try { valid = fs.statSync(candidate).isDirectory(); } catch { valid = false; }
      if (!valid) fail('Dossier de projet introuvable.');
      projectPath = candidate;
    }
    d.prepare('UPDATE conversations SET project_path=? WHERE id=?').run(projectPath, p.id);
    // Code mode: the project conversation is driven by the Developer agent.
    if (projectPath && isString(p.agentId) && agent(p.agentId)) {
      d.prepare('UPDATE conversations SET agent_id=? WHERE id=?').run(p.agentId, p.id);
    }
    invalidateProjectContext(projectPath || undefined);
    return true;
  });

  /** Native folder picker for a conversation's project. */
  register('project:pick', async () => {
    const result = await dialog.showOpenDialog(win, {
      properties: ['openDirectory'],
      title: 'Ouvrir un projet'
    });
    if (result.canceled || !result.filePaths.length) return null;
    return result.filePaths[0];
  });

  /** Code mode: files of the open project, for the file panel. */
  register('project:files', (p: any) => {
    const root = isString(p?.path) ? p.path.trim() : '';
    if (!root) fail('Dossier de projet requis.');
    try { if (!fs.statSync(root).isDirectory()) fail('Dossier de projet introuvable.'); } catch { fail('Dossier de projet introuvable.'); }
    return listProjectEntries(root);
  });

  /** Code mode: read-only preview of one project file. */
  register('project:read', (p: any) => {
    const root = isString(p?.path) ? p.path.trim() : '';
    if (!root) fail('Dossier de projet requis.');
    try { if (!fs.statSync(root).isDirectory()) fail('Dossier de projet introuvable.'); } catch { fail('Dossier de projet introuvable.'); }
    return readProjectFile(root, isString(p?.relative) ? p.relative : '');
  });

  /** Code mode: run one shell command in the project folder (terminal panel). */
  register('project:run', async (p: any) => {
    const root = isString(p?.path) ? p.path.trim() : '';
    if (!root) fail('Dossier de projet requis.');
    try { if (!fs.statSync(root).isDirectory()) fail('Dossier de projet introuvable.'); } catch { fail('Dossier de projet introuvable.'); }
    const command = isString(p?.command) ? p.command.trim() : '';
    if (!command) fail('Commande requise.');
    if (command.length > 2000) fail('Commande trop longue.');
    return executeProjectTool('run_command', { command }, { root, maxOutputBytes: 24_000 });
  });

  /** Sensitive tool approval: the renderer answers one pending request. */
  register('approval:respond', (data) => {
    const id = String(data?.id ?? '');
    const resolve = pendingApprovals.get(id);
    if (resolve) resolve(!!data?.approved);
    if (data?.approved && data?.remember && isString(data?.tool)) {
      setSetting('agent.approvedTools', allowedToolsValue(settingValue('agent.approvedTools', ''), data.tool));
    }
    return { ok: true };
  });

  /** Saved site accounts: public list and save/delete (passwords stay encrypted, main process only). */
  const publicAccount = (row: any): SiteAccountPublic => ({
    id: row.id, name: row.name, site: row.site, login_url: row.login_url, username: row.username,
    notes: row.notes || '', hasPassword: !!row.secret, created_at: row.created_at
  });
  register('accounts:list', () => (d.prepare('SELECT id,name,site,login_url,username,notes,secret,created_at FROM site_accounts ORDER BY name').all() as any[]).map(publicAccount));
  register('accounts:save', (p: any) => {
    if (!isString(p?.name) || !p.name.trim()) fail('Nom du compte requis.');
    if (!isString(p?.username) || !p.username.trim()) fail('Identifiant (e-mail ou nom d’utilisateur) requis.');
    const site = siteHost(String(p?.site ?? ''));
    const loginUrl = normalizeLoginUrl(String(p?.loginUrl ?? ''), site);
    const notes = isString(p?.notes) ? p.notes.trim().slice(0, 500) : '';
    const id = isString(p?.id) && p.id ? p.id : randomUUID();
    const existing = d.prepare('SELECT secret FROM site_accounts WHERE id=?').get(id) as any;
    let secret = isString(existing?.secret) ? existing.secret : '';
    if (isString(p?.password) && p.password) {
      if (p.password.length > 4000) fail('Mot de passe trop long.');
      if (!safeStorage.isEncryptionAvailable()) fail('Chiffrement système indisponible.');
      secret = safeStorage.encryptString(p.password).toString('base64');
    }
    if (!secret) fail('Mot de passe requis.');
    d.prepare(`INSERT INTO site_accounts(id,name,site,login_url,username,secret,notes,created_at) VALUES(?,?,?,?,?,?,?,?)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,site=excluded.site,login_url=excluded.login_url,
      username=excluded.username,secret=excluded.secret,notes=excluded.notes`)
      .run(id, p.name.trim().slice(0, 80), site, loginUrl, p.username.trim().slice(0, 200), secret, notes, new Date().toISOString());
    logEvent('accounts', 'saved', { id, site, hasPassword: true });
    return { id };
  });
  register('accounts:delete', (p: any) => {
    if (!isString(p?.id)) fail('Compte requis.');
    d.prepare('DELETE FROM site_accounts WHERE id=?').run(p.id);
    logEvent('accounts', 'deleted', { id: p.id });
    return true;
  });

  /** Agent browser: status and user-facing window controls. */
  register('browser:status', () => browserStatus());
  register('browser:show', () => showBrowser());
  register('browser:hide', () => { hideBrowser(); return browserStatus(); });
  register('browser:close', () => { closeBrowser(); return browserStatus(); });

  /** Per-turn checkpoints: list and restore the files an agent turn touched. */
  register('checkpoints:list', (p: any) => {
    if (!isString(p?.conversationId)) return [];
    return listCheckpoints(d, p.conversationId, Number(p?.limit) || 20);
  });
  register('checkpoints:revert', (p: any) => {
    if (!isString(p?.id)) fail('Point de restauration requis.');
    const result = revertCheckpoint(d, p.id);
    invalidateProjectContext();
    return result;
  });
  register('checkpoints:diff', (p: any) => {
    if (!isString(p?.id)) fail('Point de restauration requis.');
    return checkpointDiffs(d, p.id);
  });
  register('checkpoints:revertFile', (p: any) => {
    if (!isString(p?.id) || !isString(p?.relative)) fail('Fichier requis.');
    const result = revertCheckpointFile(d, p.id, p.relative);
    invalidateProjectContext();
    return result;
  });

  register('conversation:delete', (p: any) => {
    d.prepare('DELETE FROM checkpoint_files WHERE checkpoint_id IN (SELECT id FROM checkpoints WHERE conversation_id=?)').run(p.id);
    d.prepare('DELETE FROM checkpoints WHERE conversation_id=?').run(p.id);
    d.prepare('DELETE FROM agent_runs WHERE conversation_id=?').run(p.id);
    d.prepare('DELETE FROM messages WHERE conversation_id=?').run(p.id);
    d.prepare('DELETE FROM file_edits WHERE conversation_id=?').run(p.id);
    d.prepare('DELETE FROM conversations WHERE id=?').run(p.id);
    return true;
  });

  register('conversation:rename', (p: any) => {
    if (!isString(p?.id) || !isString(p?.title) || !p.title.trim()) fail('Titre de conversation requis.');
    d.prepare('UPDATE conversations SET title=? WHERE id=?').run(p.title.trim().slice(0, 120), p.id);
    return true;
  });

  /** File a conversation into a folder (or back out with a null folder). */
  register('conversation:move', (p: any) => {
    if (!isString(p?.id)) fail('Conversation requise.');
    const folderId = isString(p?.folderId) && p.folderId ? p.folderId : null;
    if (folderId && !d.prepare('SELECT id FROM folders WHERE id=?').get(folderId)) fail('Dossier inconnu.');
    d.prepare('UPDATE conversations SET folder_id=? WHERE id=?').run(folderId, p.id);
    return true;
  });

  register('folders:create', (p: any) => {
    if (!isString(p?.name) || !p.name.trim()) fail('Nom du dossier requis.');
    const name = p.name.trim().slice(0, 80);
    const existing = d.prepare('SELECT id FROM folders WHERE name=?').get(name) as any;
    if (existing) return { id: existing.id };
    const id = randomUUID();
    d.prepare('INSERT INTO folders(id,name,created_at) VALUES(?,?,?)').run(id, name, new Date().toISOString());
    return { id };
  });

  register('folders:rename', (p: any) => {
    if (!isString(p?.id) || !isString(p?.name) || !p.name.trim()) fail('Nom du dossier requis.');
    d.prepare('UPDATE folders SET name=? WHERE id=?').run(p.name.trim().slice(0, 80), p.id);
    return true;
  });

  /** Deleting a folder keeps its conversations: they return to the main list. */
  register('folders:delete', (p: any) => {
    if (!isString(p?.id)) fail('Dossier requis.');
    d.prepare('UPDATE conversations SET folder_id=NULL WHERE folder_id=?').run(p.id);
    d.prepare('DELETE FROM folders WHERE id=?').run(p.id);
    return true;
  });

  register('conversation:list', () => d.prepare('SELECT * FROM conversations WHERE incognito=0 ORDER BY created_at DESC').all());

  /** File changes an agent can still undo, newest first. */
  register('edits:list', (p: any) =>
    p?.conversationId
      ? d.prepare('SELECT id,path,kind,created_at FROM file_edits WHERE conversation_id=? AND undone=0 ORDER BY created_at DESC LIMIT 20')
        .all(p.conversationId)
      : d.prepare('SELECT id,path,kind,created_at FROM file_edits WHERE undone=0 ORDER BY created_at DESC LIMIT 20').all());

  register('edits:undo', (p: any) => {
    const row = d.prepare('SELECT * FROM file_edits WHERE id=?').get(p?.id) as any;
    if (!row || row.undone) fail('Modification introuvable ou déjà annulée.');
    try {
      if (row.kind === 'write') {
        if (row.before === null) fs.rmSync(row.path, { force: true });
        else fs.writeFileSync(row.path, row.before, 'utf8');
      } else if (row.kind === 'delete') {
        if (row.before !== null) {
          fs.mkdirSync(path.dirname(row.path), { recursive: true });
          fs.writeFileSync(row.path, row.before, 'utf8');
        }
      } else if (row.kind === 'mkdir') {
        try { fs.rmdirSync(row.path); } catch { /* non-empty: keep it */ }
      }
      d.prepare('UPDATE file_edits SET undone=1 WHERE id=?').run(row.id);
      return true;
    } catch (e) {
      fail(`Annulation impossible : ${e instanceof Error ? e.message : e}`);
    }
  });
  register('conversation:messages', (p: any) =>
    visibleMessages(d.prepare('SELECT * FROM messages WHERE conversation_id=? ORDER BY created_at').all(p.id) as any[]));

  /** Export one conversation and all of its messages as a portable JSON file. */
  register('conversation:export', async (p: any) => {
    const id = isString(p?.id) ? p.id : '';
    if (!id) fail('Conversation inconnue.');
    const conversation = d.prepare('SELECT * FROM conversations WHERE id=?').get(id) as any;
    if (!conversation) fail('Conversation introuvable.');
    const messages = d.prepare('SELECT * FROM messages WHERE conversation_id=? ORDER BY created_at').all(id) as any[];
    const slug = String(conversation.title || 'conversation')
      .toLowerCase()
      .replace(/[^a-z0-9._-]+/g, '-')
      .replace(/^-+|-+$/g, '')
      .slice(0, 60) || 'conversation';
    const result = await dialog.showSaveDialog(win, {
      title: 'Exporter la conversation',
      defaultPath: path.join(app.getPath('downloads'), `${slug}.json`),
      filters: [{ name: 'JSON', extensions: ['json'] }]
    });
    if (result.canceled || !result.filePath) return { canceled: true };
    fs.writeFileSync(result.filePath, JSON.stringify({
      format: 'openharness.conversation',
      version: 1,
      exportedAt: new Date().toISOString(),
      conversation: {
        id: conversation.id,
        title: conversation.title,
        agentId: conversation.agent_id,
        connectionId: conversation.connection_id,
        projectPath: conversation.project_path ?? null,
        createdAt: conversation.created_at
      },
      messages: messages.map((m) => ({
        id: m.id,
        role: m.role,
        content: m.content,
        createdAt: m.created_at,
        attachments: rowAttachments(m.attachments)
      }))
    }, null, 2), 'utf8');
    logEvent('conversation', 'export', { id, messages: messages.length, path: result.filePath });
    return { canceled: false, path: result.filePath, messages: messages.length };
  });

  /** Open a real http(s) link in the user's browser (never inside the app). */
  register('link:open', async (p: any) => {
    const url = isString(p?.url) ? p.url.trim() : '';
    if (!/^https?:\/\//i.test(url)) fail('Lien http(s) uniquement.');
    logEvent('browser', 'openExternal', { url });
    try {
      await shell.openExternal(url);
      logEvent('browser', 'openExternal.done', { url });
    } catch (error) {
      logError('browser', 'openExternal.failed', error, { url });
      throw error;
    }
    return true;
  });

  /**
   * Artifacts: open a generated page in the user's real browser. The renderer
   * sends the final document (SVG already wrapped); it is written to a temp
   * file because `shell.openExternal` refuses data: URLs.
   */
  register('artifact:open', async (p: any) => {
    const html = isString(p?.html) ? p.html : '';
    const name = isString(p?.name) ? p.name : 'artifact';
    if (!html.trim()) fail('Artefact vide.');
    if (html.length > 2_000_000) fail('Artefact trop volumineux (2 Mo maximum).');
    const base = name.toLowerCase()
      .replace(/[^a-z0-9._-]+/g, '-')
      .replace(/^-+|-+$/g, '')
      .replace(/\.(html?|svg)$/i, '')
      .slice(0, 60) || 'artifact';
    const file = path.join(app.getPath('temp'), 'openharness-artifacts', `${Date.now()}-${base}.html`);
    try {
      fs.mkdirSync(path.dirname(file), { recursive: true });
      fs.writeFileSync(file, html, 'utf8');
      const error = await shell.openPath(file);
      if (error) fail(error);
      logEvent('artifact', 'open', { bytes: html.length });
    } catch (error) {
      logError('artifact', 'open.failed', error, { bytes: html.length });
      throw error;
    }
    return true;
  });

  /** Artifacts: persist an edited HTML block inside the message that holds it. */
  register('artifact:save', (p: any) => {
    const id = isString(p?.messageId) ? p.messageId : '';
    const index = Number(p?.index);
    const code = isString(p?.code) ? p.code : '';
    if (!id) fail('Message inconnu.');
    if (!Number.isInteger(index) || index < 1) fail('Artefact inconnu.');
    if (!code.trim()) fail('Artefact vide.');
    if (code.length > 2_000_000) fail('Artefact trop volumineux (2 Mo maximum).');
    const row = database().prepare('SELECT content FROM messages WHERE id=?').get(id) as any;
    if (!row) fail('Message introuvable.');
    const content = replaceArtifactCode(String(row.content ?? ''), index, code);
    if (content === null) fail('Artefact introuvable dans ce message.');
    database().prepare('UPDATE messages SET content=? WHERE id=?').run(content, id);
    logEvent('artifact', 'save', { messageId: id, index, bytes: code.length });
    return { content };
  });

  /* ── optional debug journal (settings → Journal) ───────────────────── */
  register('logs:info', () => debugLogInfo());
  register('logs:tail', (p: any) => {
    const maxBytes = Math.min(Math.max(Number(p?.maxBytes) || 220_000, 1_000), 1_000_000);
    return readDebugLogTail(maxBytes);
  });
  register('logs:clear', () => {
    clearDebugLog();
    return debugLogInfo();
  });
  register('logs:reveal', async () => {
    const info = debugLogInfo();
    if (info.exists) shell.showItemInFolder(info.path);
    else await shell.openPath(path.dirname(info.path));
    return true;
  });

  /** Local token usage: totals, last days and top conversations. */
  register('usage:summary', () => {
    const totals = database().prepare(
      'SELECT COALESCE(SUM(input_tokens),0) input, COALESCE(SUM(output_tokens),0) output, COUNT(*) messages, COALESCE(SUM(tokens_estimated),0) estimated FROM messages WHERE output_tokens IS NOT NULL'
    ).get() as any;
    const days = database().prepare(
      'SELECT substr(created_at,1,10) day, SUM(input_tokens+output_tokens) tokens, COUNT(*) messages FROM messages WHERE output_tokens IS NOT NULL GROUP BY day ORDER BY day DESC LIMIT 14'
    ).all() as any[];
    const conversations = database().prepare(
      'SELECT c.id, c.title, SUM(m.input_tokens+m.output_tokens) tokens FROM messages m JOIN conversations c ON c.id=m.conversation_id WHERE m.output_tokens IS NOT NULL GROUP BY c.id ORDER BY tokens DESC LIMIT 8'
    ).all() as any[];
    return { totals, days, conversations };
  });

  /** Send the local journal to the model and return a very short diagnosis. */
  register('debug:explain', async (data: any) => {
    const tail = readDebugLogTail(60_000);
    if (!tail.trim()) fail('Le journal est vide : activez-le, reproduisez le bug, puis réessayez.');
    const requested = isString(data?.connectionId) ? data.connectionId : '';
    const connectionId = (requested && connectionRow(requested) ? requested : '') || firstConnectionId();
    if (!connectionId) fail('Aucune connexion API configurée pour analyser le journal.');
    const provider = providerFor(connectionId);
    const startedAt = Date.now();
    let text = '';
    for await (const chunk of streamChat(provider, [
      {
        role: 'system',
        content: 'Tu diagnostiques un bug à partir du journal local d’une application de bureau. Réponds en français, en 3 phrases maximum : ce qui échoue, la cause probable, la prochaine action concrète. Pas de préambule, pas de liste, pas de recopie du journal.'
      },
      { role: 'user', content: `Extrait du journal :\n\n${tail.slice(-60_000)}` }
    ], new AbortController().signal, () => undefined, { maxTokens: 700 })) {
      text += chunk;
    }
    logEvent('debug', 'explain', { durationMs: Date.now() - startedAt, bytes: tail.length, provider: provider.type });
    return { text: text.trim(), logBytes: tail.length };
  });

  /** Export one diagnostic bundle (metadata + journal + non-secret settings). */
  register('debug:export', async () => {
    const result = await dialog.showSaveDialog(win, {
      title: 'Exporter le diagnostic',
      defaultPath: path.join(app.getPath('downloads'), `openharness-diagnostic-${Date.now()}.json`),
      filters: [{ name: 'JSON', extensions: ['json'] }]
    });
    if (result.canceled || !result.filePath) return { canceled: true };
    const rows = database().prepare('SELECT key,value FROM settings').all() as any[];
    const settings = Object.fromEntries(rows
      .filter((row) => !/key|secret|token|password/i.test(String(row.key)))
      .map((row) => [row.key, row.value]));
    fs.writeFileSync(result.filePath, JSON.stringify({
      createdAt: new Date().toISOString(),
      version: app.getVersion(), platform: process.platform, arch: process.arch,
      versions: { electron: process.versions.electron, node: process.versions.node },
      settings,
      debugLog: readDebugLogTail(2_000_000)
    }, null, 2), 'utf8');
    logEvent('debug', 'export', { path: result.filePath });
    return { canceled: false, path: result.filePath };
  });

  /** Pick up to four files and read them here: the renderer never sees paths. */
  register('files:pick', async () => {
    if (!win) fail('Fenêtre indisponible.');
    const picked = await dialog.showOpenDialog(win, {
      title: 'Joindre des fichiers',
      properties: ['openFile', 'multiSelections'],
      filters: [{
        name: 'Images, PDF et texte',
        extensions: ['png', 'jpg', 'jpeg', 'webp', 'gif', 'pdf', 'txt', 'md', 'json', 'csv', 'log', 'ts', 'tsx', 'js', 'jsx', 'py', 'html', 'css', 'yml', 'yaml']
      }]
    });
    if (picked.canceled) return [];
    const mimes: Record<string, string> = {
      png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', webp: 'image/webp', gif: 'image/gif',
      pdf: 'application/pdf'
    };
    const files: Attachment[] = [];
    for (const filePath of picked.filePaths.slice(0, 4)) {
      const ext = path.extname(filePath).slice(1).toLowerCase();
      const mime = mimes[ext] ?? 'text/plain';
      try {
        const size = fs.statSync(filePath).size;
        if (size > 8 * 1024 * 1024) continue;
        const buffer = fs.readFileSync(filePath);
        const base = { name: path.basename(filePath).slice(0, 160), mime, size };
        if (mime.startsWith('image/') || mime === 'application/pdf') {
          files.push({ ...base, kind: mime === 'application/pdf' ? 'pdf' : 'image', data: buffer.toString('base64') });
        } else {
          files.push({ ...base, kind: 'text', text: buffer.toString('utf8').slice(0, 200_000) });
        }
      } catch { /* unreadable file: skip it */ }
    }
    return files;
  });

  register('chat:send', async (p: any) => {
    if (!isString(p?.content) || !p.content.trim() || p.content.length > 50000) fail('Message invalide.');
    const a = agent(p.agentId);
    if (!a) fail('Agent inconnu.');
    // MCP tools, skills and the web-access policy are system-prompt context:
    // they never become part of the user's own message, but every turn keeps
    // them (the catalog can change between messages).
    const intro = `${buildMcpContext()}${skillsEnabled() ? buildSkillsContext() : ''}${buildWebContext()}`;
    const attachments = cleanAttachments(p.attachments);
    // The composer's provider/model choice is applied atomically with the turn
    // so a quick send right after changing the model never uses the old one.
    if (isString(p.connectionId) && p.connectionId && connectionRow(p.connectionId)) {
      d.prepare('UPDATE conversations SET connection_id=?, model=? WHERE id=?')
        .run(p.connectionId, isString(p.model) && p.model.trim() ? p.model.trim().slice(0, 160) : null, p.conversationId);
    } else if (isString(p.model) && p.model.trim()) {
      d.prepare('UPDATE conversations SET model=? WHERE id=?').run(p.model.trim().slice(0, 160), p.conversationId);
    }
    const incognito = conversationIsIncognito(p.conversationId);
    if (!incognito) {
      logEvent('chat', 'send', {
        conversationId: p.conversationId, agentId: p.agentId, content: p.content,
        attachments: attachments.map((file) => ({ name: file.name, mime: file.mime, size: file.size, kind: file.kind, data: file.data, text: file.text }))
      });
    }
    saveMessage(p.conversationId, 'user', p.content.trim(), attachments);
    // Solo chats share the action-marker loop (MTOOL / MSKILL / workspace and
    // VM refusals) and the stop button with team conversations.
    const signal = new AbortController();
    setController(controllers, p.conversationId, signal);
    const runId = randomUUID();
    let runOk = false;
    d.prepare('INSERT INTO agent_runs(id,conversation_id,started_at,updated_at,status) VALUES(?,?,?,?,?)')
      .run(runId, p.conversationId, new Date().toISOString(), new Date().toISOString(), 'running');
    try {
      const conversation = d.prepare('SELECT project_path FROM conversations WHERE id=?').get(p.conversationId) as any;
      let projectRoot = typeof conversation?.project_path === 'string' ? conversation.project_path : '';
      if (projectRoot) {
        try { if (!fs.statSync(projectRoot).isDirectory()) projectRoot = ''; } catch { projectRoot = ''; }
      }
      const workspace: WorkspaceFolders = projectRoot
        ? { folders: [projectRoot], writable: new Set([projectRoot]), allowRun: true }
        : { folders: [], writable: new Set<string>(), allowRun: false };
      const result = await withLogSuppression(incognito, () => runAgentTurn(p.conversationId, a.instructions,
        workspace, signal.signal, { agentId: p.agentId, extraSystem: intro, projectRoot, nativeTools: !!projectRoot, think: !!p.think }));
      void autoTitle(p.conversationId);
      runOk = true;
      return result;
    } catch (e) {
      emit('chat:error', { id: p.conversationId, error: String(e instanceof Error ? e.message : e) });
      throw e;
    } finally {
      releaseController(controllers, p.conversationId, signal);
      d.prepare('UPDATE agent_runs SET status=?,updated_at=? WHERE id=?')
        .run(runOk ? 'done' : 'failed', new Date().toISOString(), runId);
    }
  });

  register('chat:stop', (p: any) => { abortController(controllers, p.id); return true; });

  /** Study workspace: generate a revision sheet, quiz, flashcards or plan. */
  register('study:generate', async (p: any) => {
    const kinds: StudyKind[] = ['sheet', 'quiz', 'flashcards', 'plan'];
    if (!kinds.includes(p?.kind)) fail('Type d’étude inconnu.');
    if (!isString(p?.topic) || !p.topic.trim()) fail('Indique le sujet à réviser.');
    if (p.topic.length > 600) fail('Sujet trop long (600 caractères maximum).');
    const request = normalizeStudyRequest({
      kind: p.kind, topic: p.topic, level: p.level, count: p.count, days: p.days,
      notes: p.notes, lang: p.lang === 'en' ? 'en' : 'fr'
    });
    const requestedConnection = isString(p?.connectionId) ? p.connectionId : '';
    const connectionId = (requestedConnection && connectionRow(requestedConnection) ? requestedConnection : '') || firstConnectionId();
    if (!connectionId) fail('Aucune connexion API configurée — ouvrez Paramètres pour en ajouter une.');
    const provider = providerFor(connectionId);
    const attachments = cleanAttachments(p?.attachments);
    const prompt = buildStudyPrompt(request);
    const user = attachments.length
      ? `${prompt.user}\n\nDes fichiers sont joints : appuie-toi dessus en priorité.`
      : prompt.user;
    let raw = '';
    try {
      for await (const chunk of streamChat(provider, [
        { role: 'system', content: prompt.system },
        { role: 'user', content: user, attachments }
      ], new AbortController().signal, undefined, {
        // A full quiz/sheet is one JSON document: keep enough room to finish it.
        maxTokens: Math.max(8192, maxTokensSetting() || 8192), cache: provider.type === 'claude'
      })) raw += chunk;
      const material = parseStudyResponse(request.kind, raw);
      logEvent('study', 'generate', {
        kind: request.kind, topic: request.topic, level: request.level,
        count: request.count, days: request.days, model: provider.model
      });
      return { material, model: provider.model };
    } catch (error) {
      logError('study', 'generate.failed', error, { kind: request.kind, model: provider.model });
      throw error;
    }
  });

  /** Conversations whose last turn was interrupted (app closed mid-run). */
  register('chat:interrupted', () => d.prepare(
    `SELECT r.conversation_id id, c.title, c.agent_id, r.started_at
     FROM agent_runs r JOIN conversations c ON c.id=r.conversation_id
     WHERE r.status='interrupted' GROUP BY r.conversation_id ORDER BY r.started_at DESC LIMIT 20`
  ).all());

  /** Resume an interrupted turn: answer the already-saved last user message. */
  register('chat:resume', async (p: any) => {
    if (!isString(p?.conversationId)) fail('Conversation requise.');
    const conversation = d.prepare('SELECT * FROM conversations WHERE id=?').get(p.conversationId) as any;
    if (!conversation) fail('Conversation inconnue.');
    const last = d.prepare("SELECT content FROM messages WHERE conversation_id=? AND role='user' ORDER BY rowid DESC LIMIT 1").get(p.conversationId) as any;
    const a = agent(conversation.agent_id);
    if (!a || !last) fail('Rien à reprendre dans cette conversation.');
    let root = typeof conversation.project_path === 'string' ? conversation.project_path : '';
    if (root) { try { if (!fs.statSync(root).isDirectory()) root = ''; } catch { root = ''; } }
    const signal = new AbortController();
    setController(controllers, p.conversationId, signal);
    try {
      const result = await runAgentTurn(p.conversationId, a.instructions,
        { folders: root ? [root] : [], writable: root ? new Set([root]) : new Set<string>(), allowRun: !!root },
        signal.signal, { agentId: conversation.agent_id, projectRoot: root, nativeTools: !!root, think: !!p.think });
      d.prepare("UPDATE agent_runs SET status='done', updated_at=? WHERE conversation_id=? AND status='interrupted'")
        .run(new Date().toISOString(), p.conversationId);
      return result;
    } finally {
      releaseController(controllers, p.conversationId, signal);
    }
  });

  /** Automations: list/save/delete/run now/history. */
  register('automations:list', () => d.prepare('SELECT * FROM automations ORDER BY created_at DESC').all());
  register('automations:runs', (p: any) => d.prepare(
    'SELECT id,started_at,finished_at,status,message,conversation_id FROM automation_runs WHERE automation_id=? ORDER BY started_at DESC LIMIT 100'
  ).all(p?.automationId));
  register('automations:save', (p: any) => {
    const kind = String(p?.scheduleKind || 'daily');
    const value = String(p?.scheduleValue || '');
    const error = validateSchedule(kind, value);
    if (error) fail(error);
    if (!isString(p?.title) || !p.title.trim() || !isString(p?.prompt) || !p.prompt.trim()) fail('Titre et instruction requis.');
    const id = p.id || randomUUID();
    const next = p.enabled === false ? null : nextRunAt(kind as any, value).toISOString();
    d.prepare(`INSERT INTO automations(id,title,agent_id,connection_id,prompt,project_path,schedule_kind,schedule_value,enabled,notify,next_run_at,created_at)
      VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
      ON CONFLICT(id) DO UPDATE SET title=excluded.title,agent_id=excluded.agent_id,connection_id=excluded.connection_id,
      prompt=excluded.prompt,project_path=excluded.project_path,schedule_kind=excluded.schedule_kind,
      schedule_value=excluded.schedule_value,enabled=excluded.enabled,notify=excluded.notify,next_run_at=excluded.next_run_at`)
      .run(id, p.title.trim(), p.agentId || null, p.connectionId || null, p.prompt.trim(), p.projectPath || null,
        kind, value, p.enabled === false ? 0 : 1, p.notify === false ? 0 : 1, next, new Date().toISOString());
    return { id, description: describeSchedule(kind as any, value) };
  });
  register('automations:delete', (p: any) => {
    d.prepare('DELETE FROM automation_runs WHERE automation_id=?').run(p.id);
    d.prepare('DELETE FROM automations WHERE id=?').run(p.id);
    return true;
  });
  register('automations:run', async (p: any) => {
    if (!isString(p?.id)) fail('Automatisation requise.');
    d.prepare('UPDATE automations SET next_run_at=? WHERE id=?')
      .run(nextRunAt('interval', '60').toISOString(), p.id);
    void runAutomation(p.id);
    return true;
  });

  register('agent:save', (p: any) => {
    if (!isString(p?.name) || !p.name.trim()) fail('Le nom de l’agent est requis.');
    if (!isString(p?.instructions) || !p.instructions.trim()) fail('Les instructions système sont requises.');
    const id = p.id || randomUUID();
    d.prepare(`INSERT INTO agents VALUES(?,?,?,?,?,?,1)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,description=excluded.description,
      instructions=excluded.instructions,icon=excluded.icon,tools=excluded.tools`)
      .run(id, p.name.trim(), isString(p.description) ? p.description : '', p.instructions, isString(p.icon) && p.icon ? p.icon : 'sparkles', JSON.stringify(p.tools || []));
    return { id };
  });

  register('agent:delete', (p: any) => {
    d.prepare('DELETE FROM agents WHERE id=? AND custom=1').run(p.id);
    return true;
  });

  register('team:save', (p: any) => {
    if (!isString(p?.name) || !p.name.trim()) fail('Le nom de l’équipe est requis.');
    if (!Array.isArray(p.agentIds) || !p.agentIds.length) fail('Sélectionnez au moins un agent.');
    const id = p.id || randomUUID();
    const folders = Array.isArray(p.folders)
      ? [...new Set(p.folders.map((f: unknown) => String(f).trim()).filter(Boolean))]
      : [];
    // Optional virtual environment: the id must exist (or be empty).
    const vmeId = isString(p.virtualMachineId) ? p.virtualMachineId : '';
    if (vmeId) {
      const row = d.prepare('SELECT id,team_id FROM virtual_machines WHERE id=?').get(vmeId) as any;
      if (!row) fail('Environnement virtuel inconnu.');
      if (row.team_id && row.team_id !== id) fail('Cet environnement virtuel est déjà assigné à une autre équipe.');
    }
    d.prepare(`INSERT INTO teams(id,name,agent_ids,folders,allow_run,virtual_machine,vm_allow_run,created_at) VALUES(?,?,?,?,?,?,?,?)
      ON CONFLICT(id) DO UPDATE SET name=excluded.name,agent_ids=excluded.agent_ids,
      folders=excluded.folders,allow_run=excluded.allow_run,
      virtual_machine=excluded.virtual_machine,vm_allow_run=excluded.vm_allow_run`)
      .run(id, p.name.trim(), JSON.stringify(p.agentIds), JSON.stringify(folders),
        p.allowRun ? 1 : 0, vmeId || null, p.vmAllowRun ? 1 : 0, new Date().toISOString());
    // Bind or unbind the machine to this team; a previous machine is detached.
    if (vmeId) {
      d.prepare('UPDATE virtual_machines SET team_id=NULL WHERE team_id=? AND id<>?').run(id, vmeId);
      d.prepare('UPDATE virtual_machines SET team_id=? WHERE id=?').run(id, vmeId);
    } else {
      d.prepare('UPDATE virtual_machines SET team_id=NULL WHERE team_id=?').run(id);
    }
    return { id };
  });

  register('team:delete', (p: any) => {
    d.prepare('DELETE FROM mission_events WHERE mission_id IN (SELECT id FROM missions WHERE team_id=?)').run(p.id);
    d.prepare('DELETE FROM missions WHERE team_id=?').run(p.id);
    // The machine survives its team: it becomes unassigned, not deleted.
    d.prepare('UPDATE virtual_machines SET team_id=NULL WHERE team_id=?').run(p.id);
    d.prepare('DELETE FROM teams WHERE id=?').run(p.id);
    return true;
  });

  register('team:pickFolder', async () => {
    const result = await dialog.showOpenDialog(win, {
      properties: ['openDirectory'],
      title: 'Assigner un dossier à l’équipe'
    });
    if (result.canceled || !result.filePaths.length) return null;
    return result.filePaths[0];
  });

  register('workspace:list', (p: any) => {
    const { folders } = teamWorkspace(p.teamId);
    if (!folders.length) fail('Cette équipe n’a aucun dossier assigné.');
    return listWorkspace(folders);
  });

  register('workspace:read', (p: any) => {
    if (!isString(p?.relative) || !p.relative.trim()) fail('Nom de fichier requis.');
    const { folders } = teamWorkspace(p.teamId);
    if (!folders.length) fail('Cette équipe n’a aucun dossier assigné.');
    return readWorkspaceFile(folders, p.relative);
  });

  register('workspace:write', (p: any) => {
    if (!isString(p?.relative) || !p.relative.trim()) fail('Nom de fichier requis.');
    if (!isString(p?.content)) fail('Contenu requis.');
    if (p.content.length > 512 * 1024) fail('Contenu trop volumineux (max 512 Ko).');
    const { folders, writable } = teamWorkspace(p.teamId);
    return writeWorkspaceFile(folders, writable, p.relative, p.content);
  });

  register('workspace:delete', (p: any) => {
    if (!isString(p?.relative) || !p.relative.trim()) fail('Nom de fichier requis.');
    const { folders, writable } = teamWorkspace(p.teamId);
    return deleteWorkspaceEntry(folders, writable, p.relative);
  });

  register('workspace:mkdir', (p: any) => {
    if (!isString(p?.relative) || !p.relative.trim()) fail('Nom de dossier requis.');
    const { folders, writable } = teamWorkspace(p.teamId);
    return mkdirWorkspace(folders, writable, p.relative);
  });

  register('workspace:run', async (p: any) => {
    if (!isString(p?.command) || !p.command.trim()) fail('Commande requise.');
    const { folders } = teamWorkspace(p.teamId);
    if (!folders.length) fail('Cette équipe n’a aucun dossier assigné.');
    if (!teamAllowRun(p.teamId)) fail('Le lancement d’applications est désactivé pour cette équipe.');
    const result = await runApplication(folders, p.command, {
      wait: p.wait === true,
      cwd: isString(p.cwd) ? p.cwd : undefined
    });
    return result.summary;
  });

  /* ────────────────── virtual machine environments ────────────────── */

  register('vme:create', (p: any) => {
    if (!isString(p?.name) || !p.name.trim() || p.name.length > 80) fail('Le nom de l’environnement est requis (80 caractères max).');
    const id = randomUUID();
    createMachine(app.getPath('userData'), id);
    d.prepare('INSERT INTO virtual_machines(id,name,team_id,pages,created_at) VALUES(?,?,?,?,?)')
      .run(id, p.name.trim(), null, JSON.stringify(parseMachinePages(p.pages)), new Date().toISOString());
    const folder = machineFolder(app.getPath('userData'), id);
    writeDesktopPage(folder, p.name.trim(), parseMachinePages(p.pages));
    unlockMachine(app.getPath('userData'), id);
    return { id };
  });

  register('vme:list', () => listVmeRows());

  register('vme:delete', (p: any) => {
    const row = d.prepare('SELECT id,team_id FROM virtual_machines WHERE id=?').get(String(p?.id || '')) as any;
    if (!row) fail('Environnement virtuel inconnu.');
    if (row.team_id) fail('Détachez d’abord cet environnement de son équipe.');
    destroyMachine(app.getPath('userData'), row.id); // removes the workspace folder
    d.prepare('DELETE FROM virtual_machines WHERE id=?').run(row.id);
    return true;
  });

  register('vme:open', (p: any) => {
    const machineId = String(p?.id || '');
    if (p?.page !== undefined) return openMachineBrowser(machineId, Number(p.page) || 0);
    return openMachineDesktop(machineId);
  });

  register('vme:files', (p: any) => {
    const machineId = String(p?.id || '');
    const row = d.prepare('SELECT id FROM virtual_machines WHERE id=?').get(machineId) as any;
    if (!row) fail('Environnement virtuel inconnu.');
    const relative = isString(p?.relative) && p.relative.trim() ? p.relative : '.';
    return listMachineFiles(machineWorkspace(machineId), relative);
  });

  /* ── MCP (Model Context Protocol) ──────────────────────────────────── */

  /** Validate one MCP server entry coming from the renderer. */
  const mcpConfigOf = (p: any): McpServerConfig => {
    const parsed = parseMcpConfig(JSON.stringify({ mcpServers: { open: p?.config ?? p } }));
    return parsed.open;
  };

  register('mcp:list', () => {
    const servers = readMcpServers();
    // Reconcile the config file with live connections (added/removed).
    for (const name of Object.keys(servers)) {
      if (!listConnections().some((c) => c.name === name)) connectionFor(name, servers[name]);
    }
    for (const connection of listConnections()) {
      if (!servers[connection.name]) dropConnection(connection.name);
    }
    return listConnections().map((c) => c.status());
  });

  register('mcp:save', (p: any) => {
    const config = mcpConfigOf(p);
    const name = isString(p?.name) && p.name.trim() ? p.name.trim().slice(0, 64) : '';
    if (!name) fail('Le nom du serveur MCP est requis.');
    const servers = readMcpServers();
    servers[name] = config;
    writeConfigFile(mcpConfigPath(), servers);
    dropConnection(name); // next mcp:list / connect will pick up the new config
    return { name, servers: readMcpServers() };
  });

  register('mcp:delete', (p: any) => {
    const name = isString(p?.name) ? p.name.trim() : '';
    if (!name || !readMcpServers()[name]) fail('Serveur MCP inconnu.');
    const servers = readMcpServers();
    delete servers[name];
    writeConfigFile(mcpConfigPath(), servers);
    dropConnection(name);
    return readMcpServers();
  });

  register('mcp:connect', async (p: any) => {
    const name = isString(p?.name) ? p.name.trim() : '';
    const config = readMcpServers()[name];
    if (!config) fail('Serveur MCP inconnu.');
    const connection = connectionFor(name, config);
    if (connection.state === 'ready') return connection.status();
    dropConnection(name);
    const fresh = connectionFor(name, config);
    try {
      await fresh.start();
      return fresh.status();
    } catch (e) {
      dropConnection(name);
      fail(`Connexion MCP impossible : ${e instanceof Error ? e.message : e}`);
    }
  });

  register('mcp:disconnect', (p: any) => {
    const name = isString(p?.name) ? p.name.trim() : '';
    dropConnection(name);
    return true;
  });

  register('mcp:status', () => listConnections().map((c) => c.status()));

  /* ── Skills (Claude / Codex / OpenHarness / project SKILL.md) ──────── */

  register('skills:list', () => {
    const skills = listSkills(app.getPath('home'), process.cwd());
    return {
      skills: skills.slice(0, 64).map((s) => ({
        id: s.id, name: s.name, description: s.description, source: s.source,
        files: s.files.length, folder: s.folder
      })),
      sources: sourcePaths(app.getPath('home'))
    };
  });

  register('skills:reload', () => {
    const skills = listSkills(app.getPath('home'), process.cwd());
    return { count: skills.length };
  });

  register('skills:read', (p: any) => {
    const id = isString(p?.id) ? p.id : '';
    const skill = loadSkill(app.getPath('home'), id, process.cwd());
    return { id: skill.id, name: skill.name, source: skill.source, body: skill.body.slice(0, 8192) };
  });

  register('teamchat:create', (p: any) => {
    const team = d.prepare('SELECT id,name FROM teams WHERE id=?').get(p?.teamId) as any;
    if (!team) fail('Équipe inconnue.');
    const id = randomUUID();
    d.prepare('INSERT INTO conversations(id,title,agent_id,connection_id,team_id,created_at) VALUES(?,?,?,?,?,?)')
      .run(id, isString(p?.title) && p.title.trim() ? p.title.trim() : team.name, null, null, p.teamId, new Date().toISOString());
    return { id };
  });

  register('teamchat:list', () =>
    d.prepare('SELECT * FROM conversations WHERE team_id IS NOT NULL ORDER BY created_at DESC').all());

  register('teamchat:messages', (p: any) => {
    const conversation = d.prepare('SELECT team_id FROM conversations WHERE id=?').get(p?.id) as any;
    if (!conversation?.team_id) fail('Conversation d’équipe introuvable.');
    return visibleMessages(d.prepare('SELECT * FROM messages WHERE conversation_id=? ORDER BY created_at').all(p.id) as any[]);
  });

  register('teamchat:send', async (p: any) => {
    if (!isString(p?.content) || !p.content.trim() || p.content.length > 50000) fail('Message invalide.');
    const conversation = d.prepare('SELECT * FROM conversations WHERE id=?').get(p.conversationId) as any;
    if (!conversation?.team_id) fail('Conversation d’équipe introuvable.');
    const team = d.prepare('SELECT * FROM teams WHERE id=?').get(conversation.team_id) as any;
    const roster: string[] = team?.agent_ids ? JSON.parse(team.agent_ids) : [];
    if (!roster.length) fail('Cette équipe est vide.');
    const ws = teamCapabilities(conversation.team_id);
    const signal = new AbortController();
    setController(controllers, p.conversationId, signal); // one generation at a time per team conversation
    const mention = isString(p?.mention) && roster.includes(p.mention) ? p.mention : null;
    // Workspace and virtual-machine intros ride with the very first user
    // message of the conversation.
    try {
      const vmContext = buildVmContext(conversation.team_id);
      const intro = [buildWorkspaceContext(ws), vmContext].filter(Boolean).join('');
      const fresh = !d.prepare('SELECT id FROM messages WHERE conversation_id=?').get(p.conversationId);
      // Harness capabilities belong to the system prompt: the thread shows the
      // user's words and the team's workspace, not the tool catalog.
      const harnessIntro = `${buildMcpContext()}${buildSkillsContext()}${buildWebContext()}`;
      // A real conversation: the message is the user's plain speech, not a
      // harness wrapper. Participant instructions live in the system prompt.
      const attachments = cleanAttachments(p.attachments);
      logEvent('teamchat', 'send', {
        conversationId: p.conversationId, teamId: conversation.team_id, mention: mention || null,
        content: p.content, attachments: attachments.map((file) => ({ name: file.name, mime: file.mime, size: file.size, kind: file.kind, data: file.data, text: file.text }))
      });
      saveTeamMessage(p.conversationId, 'user', fresh && intro ? `${p.content.trim()}${intro}` : p.content.trim(), undefined, attachments);
      const chatRules = 'Tchat d’équipe : réponds directement à l’utilisateur en tant que participant, en une seule réponse courte et naturelle. Les autres messages du fil font partie de la conversation : ne répète pas ce qu’un autre agent vient de dire, apporte seulement ce qui manque. Si la réponse a déjà été donnée, abstiens-toi de reformuler.';
      const order = mention ? [mention, ...roster.filter((a) => a !== mention)] : roster;
      for (const agentId of order) {
        const a = agentRow(agentId);
        if (!a) continue;
        // Each participant takes the floor in turn: the renderer resets the
        // stream, shows who is speaking, then receives the finished bubble.
        emit('teamchat:turn', { conversationId: p.conversationId, agentId, name: a.name });
        await runAgentTurn(p.conversationId, a.instructions, ws, signal.signal,
          { agentId, teamId: teamHasMachine(conversation.team_id) ? conversation.team_id : undefined, extraSystem: `${harnessIntro}\n\n${chatRules}` });
        const saved = d.prepare('SELECT * FROM messages WHERE conversation_id=? AND role=? ORDER BY rowid DESC LIMIT 1')
          .get(p.conversationId, 'assistant') as any;
        if (saved) emit('teamchat:message', { conversationId: p.conversationId, message: saved });
      }
      const answers = d.prepare('SELECT content FROM messages WHERE conversation_id=? AND role=? ORDER BY created_at')
        .all(p.conversationId, 'assistant') as { content: string }[];
      return { content: answers.at(-1)?.content ?? '' };
    } catch (e) {
      emit('chat:error', { id: p.conversationId, error: String(e instanceof Error ? e.message : e) });
      throw e;
    } finally {
      releaseController(controllers, p.conversationId, signal);
    }
  });

  register('teamchat:stop', (p: any) => { abortController(controllers, p?.id); return true; });

  register('mission:start', async (p: any) => {
    const team = d.prepare('SELECT * FROM teams WHERE id=?').get(p.teamId) as any;
    if (!team || !isString(p?.task) || !p.task.trim()) fail('Équipe ou mission manquante.');
    const ids = JSON.parse(team.agent_ids) as string[];
    if (!ids.length) fail('L’équipe est vide.');
    const id = randomUUID();
    const missionController = new AbortController();
    setController(controllers, id, missionController);
    logEvent('mission', 'start', { missionId: id, teamId: p.teamId, task: p.task });
    emit('mission:started', { missionId: id });
    d.prepare('INSERT INTO missions VALUES(?,?,?,?,?,?)').run(id, p.teamId, p.task.trim(), 'running', '', new Date().toISOString());
    const record = (aid: string, text: string) => {
      d.prepare('INSERT INTO mission_events(id,mission_id,agent_id,content,created_at) VALUES(?,?,?,?,?)')
        .run(randomUUID(), id, aid, text, new Date().toISOString());
      emit('mission:event', { missionId: id, agentId: aid, content: text });
    };

    // Workspace capabilities for this mission: plain folders are readable,
    // entries flagged [WRITABLE] add write support, allow_run gates RUN.
    // The team's virtual machine (when assigned) adds the VM_* action family.
    const ws = teamCapabilities(p.teamId);
    const workspaceContext = buildWorkspaceContext(ws);
    const vmContext = buildVmContext(p.teamId);
    // Tool catalog and web policy are prompt context, not conversation text.
    const harnessIntro = `${buildMcpContext()}${buildSkillsContext()}${buildWebContext()}`;

    // Tool loop: the model signals actions with full-line markers (READ/WRITE/
    // DELETE/MKDIR/RUN/RUN_WAIT and the VM_* family), the main process executes
    // them inside the assigned folders / machine and feeds the tagged results
    // back within the same turn.
    const runMissionTurn = async (conversationId: string, instructions: string, agentId: string): Promise<string> =>
      runAgentTurn(conversationId, instructions, ws, controllers.get(id)!.signal,
        { agentId, missionId: id, teamId: teamHasMachine(p.teamId) ? p.teamId : undefined, extraSystem: harnessIntro });

    let context = `Mission: ${p.task.trim()}`;
    try {
      for (const agentId of ids) {
        if (controllers.get(id)?.signal.aborted) break;
        const a = agent(agentId);
        if (!a) continue;
        record(a.id, `${a.name} démarre son analyse.`);
        setActivity(id, 'queued', undefined, id);
        const conv = randomUUID();
        d.prepare('INSERT INTO conversations(id,title,agent_id,connection_id,created_at) VALUES(?,?,?,?,?)')
          .run(conv, `Mission — ${p.task.slice(0, 40)}`, a.id, null, new Date().toISOString());
        saveMessage(conv, 'user',
          `Mission globale: ${p.task}\n\nContexte et résultats des agents précédents:\n${context}` +
          (workspaceContext || vmContext
            ? `\n${[workspaceContext, vmContext].filter(Boolean).join('')}\n\nPour obtenir le contenu d'un fichier ou exécuter une action, utilise les lignes actions décrites ci-dessus dans ta réponse.`
            : ''));
        const result = await runMissionTurn(conv, a.instructions, a.id);
        context += `\n\n${a.name}: ${result}`;
        record(a.id, result);
      }
      const aborted = controllers.get(id)?.signal.aborted;
      const status = aborted ? 'cancelled' : 'completed';
      d.prepare('UPDATE missions SET status=?,result=? WHERE id=?').run(status, context, id);
      emit('mission:done', { missionId: id, status, result: context });
      return { id, result: context };
    } catch (e) {
      d.prepare('UPDATE missions SET status=? WHERE id=?').run('failed', id);
      throw e;
    } finally {
      releaseController(controllers, id, missionController);
    }
  });

  register('mission:stop', (p: any) => {
    abortController(controllers, p.id);
    d.prepare('UPDATE missions SET status=? WHERE id=?').run('cancelled', p.id);
    return true;
  });
});

app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });

// Stop every MCP child process before the process tree is torn down.
app.on('before-quit', () => { shutdownAll(); closeBrowser(); });
