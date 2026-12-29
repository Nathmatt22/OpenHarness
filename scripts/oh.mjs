#!/usr/bin/env node
/**
 * OpenHarness headless agent — zero dependency, Node 20+.
 *
 *   node scripts/oh.mjs "corrige les tests" --project ./mon-projet
 *
 * One instruction, one bounded tool-calling loop (OpenAI-compatible Chat
 * Completions or Anthropic Messages), final text on stdout.
 *
 * Limits (deliberate, this is not the desktop app):
 *   - no SQLite, no conversation history, no titles, no checkpoints/undo;
 *   - no streaming and no UI: tool activity is silent unless it fails;
 *   - no MCP, skills, teams, missions, browser or image attachments;
 *   - tools are confined to the project *path*, but `run_command` is a real
 *     shell: there is no OS sandbox;
 *   - writes are immediate and not backed up;
 *   - the API key is read from the environment only, never from a flag.
 */

import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { pathToFileURL } from 'node:url';

const VERSION = '0.1.0';
const MAX_TOOL_CALLS = 48;
const MAX_READ_BYTES = 2 * 1024 * 1024;
const MAX_WRITE_BYTES = 512 * 1024;
const MAX_TOOL_OUTPUT = 30_000;
const DEFAULT_TIMEOUT = 120_000;
const IGNORED_DIRS = new Set([
  '.git', '.hg', '.svn', 'node_modules', 'dist', 'dist-electron', 'build', 'release',
  'out', '.next', '.nuxt', 'coverage', '.cache', '.turbo', 'target', 'vendor',
  '__pycache__', '.venv', 'venv', '.mypy_cache', '.idea', '.vscode'
]);

const USAGE = `OpenHarness headless ${VERSION}

Usage :
  node scripts/oh.mjs "instruction" [options]

Options :
  -p, --project <dir>       Dossier du projet (défaut : dossier courant)
  -c, --connection <name>   openai | claude | custom (défaut : déduit des clés)
  -m, --model <name>        Modèle (défaut : gpt-4o-mini ou claude-sonnet-4-5)
      --max-steps <n>       Appels modèle maximum, 1–50 (défaut : 12)
      --base-url <url>      Base API (custom/Ollama : inclure /v1 si nécessaire)
  -h, --help                Affiche cette aide

Clés et variables d'environnement :
  OPENAI_API_KEY | ANTHROPIC_API_KEY | OPENHARNESS_API_KEY
  OPENHARNESS_BASE_URL, OPENHARNESS_MODEL, OPENHARNESS_CONNECTION

Exemples :
  node scripts/oh.mjs "résume l'architecture du projet" --project .
  OPENAI_API_KEY=… node scripts/oh.mjs "corrige le typecheck" -p . --max-steps 16
  node scripts/oh.mjs "explique ce bug" -p . -c custom --base-url http://localhost:11434/v1 -m llama3.2

Outils : read_file, write_file, list_dir, grep, run_command (confinés au projet).

Limites : pas de base SQLite ni d'historique, pas de checkpoints/annulation,
pas de streaming ni d'UI, pas de MCP/skills/équipes/navigateur, pas de bac à
sable OS (run_command est un vrai shell), écritures immédiates sans sauvegarde.
Sortie : réponse finale sur stdout ; code 0 succès, 1 échec, 2 usage incorrect.`;

class UsageError extends Error {}

function stripSlash(value) {
  return String(value || '').replace(/\/+$/, '');
}

function parseArgs(argv) {
  const options = { maxSteps: 12, project: '', connection: '', model: '', baseUrl: '', help: false, version: false };
  const positional = [];
  for (let index = 0; index < argv.length; index += 1) {
    const arg = argv[index];
    const value = (flag) => {
      if (arg.startsWith(`${flag}=`)) return arg.slice(flag.length + 1);
      const next = argv[index + 1];
      if (next === undefined) throw new UsageError(`${flag} attend une valeur.`);
      index += 1;
      return next;
    };
    if (arg === '--help' || arg === '-h') options.help = true;
    else if (arg === '--version') options.version = true;
    else if (arg === '--project' || arg === '-p' || arg.startsWith('--project=')) options.project = value('--project');
    else if (arg === '--connection' || arg === '-c' || arg.startsWith('--connection=')) options.connection = value('--connection');
    else if (arg === '--model' || arg === '-m' || arg.startsWith('--model=')) options.model = value('--model');
    else if (arg === '--base-url' || arg.startsWith('--base-url=')) options.baseUrl = value('--base-url');
    else if (arg === '--max-steps' || arg.startsWith('--max-steps=')) {
      const parsed = Number(value('--max-steps'));
      if (!Number.isInteger(parsed) || parsed < 1 || parsed > 50) throw new UsageError('--max-steps doit être un entier entre 1 et 50.');
      options.maxSteps = parsed;
    } else if (arg.startsWith('-')) throw new UsageError(`Option inconnue : ${arg}. Voir --help.`);
    else positional.push(arg);
  }
  options.instruction = positional.join(' ').trim();
  return options;
}

function projectRoot(value) {
  const target = path.resolve(value || process.cwd());
  let stat;
  try { stat = fs.statSync(target); } catch { throw new UsageError(`Projet introuvable : ${target}`); }
  if (!stat.isDirectory()) throw new UsageError(`--project n'est pas un dossier : ${target}`);
  return fs.realpathSync.native(target);
}

export function resolveConfig(options) {
  const env = process.env;
  const requested = String(options.connection || env.OPENHARNESS_CONNECTION || '').toLowerCase();
  const connection = requested || (env.OPENAI_API_KEY ? 'openai' : env.ANTHROPIC_API_KEY ? 'claude' : 'openai');
  if (!['openai', 'claude', 'custom'].includes(connection)) {
    throw new UsageError(`Connexion inconnue : ${connection} (openai, claude ou custom).`);
  }
  const key = (connection === 'claude'
    ? env.ANTHROPIC_API_KEY || env.OPENHARNESS_API_KEY
    : env.OPENAI_API_KEY || env.OPENHARNESS_API_KEY) || '';
  if (!key && connection !== 'custom') {
    throw new UsageError(`Clé API manquante : définissez ${connection === 'claude' ? 'ANTHROPIC_API_KEY' : 'OPENAI_API_KEY'} ou OPENHARNESS_API_KEY.`);
  }
  const explicitBase = options.baseUrl || env.OPENHARNESS_BASE_URL
    || (connection === 'claude' ? env.ANTHROPIC_BASE_URL : env.OPENAI_BASE_URL) || '';
  if (connection === 'custom' && !explicitBase) {
    throw new UsageError('--connection custom exige --base-url (ou OPENHARNESS_BASE_URL).');
  }
  const baseUrl = stripSlash(explicitBase || (connection === 'claude' ? 'https://api.anthropic.com' : 'https://api.openai.com/v1'));
  const model = options.model || env.OPENHARNESS_MODEL || (connection === 'claude' ? 'claude-sonnet-4-5' : 'gpt-4o-mini');
  return { connection, key, baseUrl, model };
}

/* ─────────────────────────── tools ─────────────────────────── */

const TOOL_SPECS = [
  {
    name: 'read_file',
    description: 'Lire un fichier texte du projet (offset 1-based, limit de lignes).',
    parameters: {
      type: 'object',
      properties: { path: { type: 'string' }, offset: { type: 'integer' }, limit: { type: 'integer' } },
      required: ['path']
    }
  },
  {
    name: 'write_file',
    description: 'Créer ou remplacer un fichier texte du projet (512 Ko max).',
    parameters: {
      type: 'object',
      properties: { path: { type: 'string' }, content: { type: 'string' } },
      required: ['path', 'content']
    }
  },
  {
    name: 'list_dir',
    description: 'Lister un dossier du projet (400 entrées max).',
    parameters: { type: 'object', properties: { path: { type: 'string' } }, required: [] }
  },
  {
    name: 'grep',
    description: 'Chercher une expression régulière dans les fichiers texte du projet (100 résultats max).',
    parameters: {
      type: 'object',
      properties: { pattern: { type: 'string' }, path: { type: 'string' } },
      required: ['pattern']
    }
  },
  {
    name: 'run_command',
    description: 'Exécuter une commande shell dans le projet (timeout 120 s par défaut).',
    parameters: {
      type: 'object',
      properties: { command: { type: 'string' }, cwd: { type: 'string' }, timeout_ms: { type: 'number' } },
      required: ['command']
    }
  }
];

function resolveInside(root, target = '.') {
  const raw = String(target ?? '.').trim() || '.';
  if (raw.includes('\0')) throw new Error('chemin invalide.');
  const lexicalRoot = path.resolve(root);
  const absolute = path.resolve(root, raw);
  if (absolute !== lexicalRoot && !absolute.startsWith(lexicalRoot + path.sep)) throw new Error('chemin hors du projet.');
  let probe = absolute;
  while (!fs.existsSync(probe) && probe !== lexicalRoot) probe = path.dirname(probe);
  const real = fs.realpathSync.native(probe);
  const realRoot = fs.realpathSync.native(root);
  if (real !== realRoot && !real.startsWith(realRoot + path.sep)) throw new Error('chemin hors du projet (lien symbolique).');
  return absolute;
}

function clip(value, max = MAX_TOOL_OUTPUT) {
  const text = String(value ?? '');
  return text.length > max ? `${text.slice(0, max)}\n… (${text.length - max} caractères tronqués)` : text;
}

function walkTextFiles(root, directory, files, limit) {
  if (files.length >= limit) return;
  let entries;
  try { entries = fs.readdirSync(directory, { withFileTypes: true }); } catch { return; }
  for (const entry of entries) {
    if (files.length >= limit) return;
    if (entry.isSymbolicLink()) continue;
    if (IGNORED_DIRS.has(entry.name) || entry.name.startsWith('.')) continue;
    const absolute = path.join(directory, entry.name);
    if (entry.isDirectory()) { walkTextFiles(root, absolute, files, limit); continue; }
    if (!entry.isFile()) continue;
    try { if (fs.statSync(absolute).size > 400_000) continue; } catch { continue; }
    files.push(absolute);
  }
}

function readFileTool(root, args) {
  const absolute = resolveInside(root, args.path);
  const stat = fs.statSync(absolute);
  if (!stat.isFile()) throw new Error('ce n’est pas un fichier.');
  if (stat.size > MAX_READ_BYTES) throw new Error(`fichier trop gros (${stat.size} octets, max ${MAX_READ_BYTES}).`);
  const content = fs.readFileSync(absolute, 'utf8');
  if (content.includes('\0')) throw new Error('fichier binaire.');
  const lines = content.split(/\r?\n/);
  const offset = Math.max(1, Number(args.offset) || 1);
  const limit = Math.max(1, Math.min(2000, Number(args.limit) || 400));
  const slice = lines.slice(offset - 1, offset - 1 + limit);
  return `${path.relative(root, absolute) || '.'} (lignes ${offset}–${offset + slice.length - 1} / ${lines.length})\n` +
    slice.map((line, index) => `${offset + index}\t${line}`).join('\n');
}

function writeFileTool(root, args) {
  const content = String(args.content ?? '');
  if (Buffer.byteLength(content, 'utf8') > MAX_WRITE_BYTES) throw new Error('contenu trop gros (512 Ko max).');
  const absolute = resolveInside(root, args.path);
  fs.mkdirSync(path.dirname(absolute), { recursive: true });
  fs.writeFileSync(absolute, content);
  return `${path.relative(root, absolute)} écrit (${Buffer.byteLength(content, 'utf8')} octets).`;
}

function listDirTool(root, args) {
  const absolute = resolveInside(root, args.path || '.');
  if (!fs.statSync(absolute).isDirectory()) throw new Error('ce n’est pas un dossier.');
  const entries = fs.readdirSync(absolute, { withFileTypes: true })
    .sort((a, b) => Number(b.isDirectory()) - Number(a.isDirectory()) || a.name.localeCompare(b.name))
    .slice(0, 400)
    .map((entry) => `${entry.isDirectory() ? '[dossier]' : '[fichier]'} ${entry.name}`);
  return `${path.relative(root, absolute) || '.'}\n${entries.join('\n') || '(vide)'}`;
}

export function requestHeaders(connection, key) {
  if (connection === 'claude') {
    const headers = { 'anthropic-version': '2023-06-01' };
    if (key) headers['x-api-key'] = key;
    return headers;
  }
  return key ? { authorization: `Bearer ${key}` } : {};
}

/** Environment for the shell tool: never leak API keys, tokens or secrets. */
export function buildChildEnv(env = process.env) {
  const sensitive = /(?:^|_)(?:API_?KEY|TOKEN|SECRET|PASSWORD|PASSWD|CREDENTIALS?)(?:_|$)/i;
  const output = {};
  for (const [name, value] of Object.entries(env)) {
    if (typeof value !== 'string' || sensitive.test(name)) continue;
    output[name] = value;
  }
  return output;
}

function grepTool(root, args) {
  const pattern = String(args.pattern ?? '');
  if (!pattern || pattern.length > 300) throw new Error('pattern requis (300 caractères max).');
  let regex;
  try { regex = new RegExp(pattern, 'i'); } catch { throw new Error('expression régulière invalide.'); }
  const start = resolveInside(root, args.path || '.');
  const files = [];
  if (fs.statSync(start).isFile()) files.push(start);
  else walkTextFiles(root, start, files, 2000);
  const matches = [];
  for (const file of files) {
    if (matches.length >= 100) break;
    try { if (fs.statSync(file).size > 400_000) continue; } catch { continue; }
    let content;
    try { content = fs.readFileSync(file, 'utf8'); } catch { continue; }
    if (content.includes('\0')) continue;
    const lines = content.split(/\r?\n/);
    for (let index = 0; index < lines.length && matches.length < 100; index += 1) {
      if (!regex.test(lines[index])) continue;
      matches.push(`${path.relative(root, file)}:${index + 1}: ${lines[index].trim().slice(0, 300)}`);
    }
  }
  return matches.length ? matches.join('\n') : 'Aucun résultat.';
}

function runCommandTool(root, args) {
  const command = String(args.command ?? '').trim();
  if (!command) throw new Error('command est requis.');
  const cwd = resolveInside(root, args.cwd || '.');
  if (!fs.statSync(cwd).isDirectory()) throw new Error('cwd doit être un dossier.');
  const timeout = Math.max(1000, Math.min(600_000, Number(args.timeout_ms) || DEFAULT_TIMEOUT));
  return new Promise((resolve) => {
    const detached = process.platform !== 'win32';
    const child = spawn(command, {
      cwd, shell: true, windowsHide: true, detached,
      env: { ...buildChildEnv(process.env), PWD: cwd }
    });
    let stdout = '';
    let stderr = '';
    let timedOut = false;
    const killTree = () => {
      if (!child.pid) { child.kill(); return; }
      if (process.platform === 'win32') {
        try { spawn('taskkill', ['/pid', String(child.pid), '/T', '/F'], { windowsHide: true }); } catch { child.kill(); }
      } else {
        try { process.kill(-child.pid, 'SIGKILL'); } catch { child.kill('SIGKILL'); }
      }
    };
    const timer = setTimeout(() => { timedOut = true; killTree(); }, timeout);
    child.stdout.on('data', (chunk) => { if (stdout.length < MAX_TOOL_OUTPUT) stdout += chunk.toString(); });
    child.stderr.on('data', (chunk) => { if (stderr.length < MAX_TOOL_OUTPUT) stderr += chunk.toString(); });
    child.on('error', (error) => {
      clearTimeout(timer);
      resolve(`Échec du lancement : ${error.message}`);
    });
    child.on('close', (code, signal) => {
      clearTimeout(timer);
      const parts = [`${timedOut ? `Délai de ${timeout} ms dépassé` : `Code de sortie : ${code ?? signal ?? 'inconnu'}`}`];
      if (stdout.trim()) parts.push(`stdout:\n${clip(stdout)}`);
      if (stderr.trim()) parts.push(`stderr:\n${clip(stderr)}`);
      resolve(parts.join('\n\n'));
    });
  });
}

export function executeTool(root, name, rawArguments) {
  let args;
  try { args = rawArguments?.trim() ? JSON.parse(rawArguments) : {}; } catch { return 'ERROR: arguments JSON invalides.'; }
  try {
    switch (name) {
      case 'read_file': return readFileTool(root, args);
      case 'write_file': return writeFileTool(root, args);
      case 'list_dir': return listDirTool(root, args);
      case 'grep': return grepTool(root, args);
      case 'run_command': return runCommandTool(root, args);
      default: return `ERROR: outil inconnu « ${name} ».`;
    }
  } catch (error) {
    return `ERROR: ${error instanceof Error ? error.message : String(error)}`;
  }
}

/* ─────────────────────────── providers ─────────────────────────── */

async function postJson(url, headers, body) {
  let response;
  try {
    response = await fetch(url, {
      method: 'POST',
      headers: { 'content-type': 'application/json', ...headers },
      body: JSON.stringify(body),
      signal: AbortSignal.timeout(180_000)
    });
  } catch (error) {
    throw new Error(`Requête API impossible (${url}) : ${error instanceof Error ? error.message : String(error)}`);
  }
  const text = await response.text();
  if (!response.ok) {
    const hint = response.status === 401 || response.status === 403 ? ' Vérifiez la clé API et l’URL de base.' : '';
    throw new Error(`API ${response.status} ${response.statusText}.${hint} ${text.slice(0, 500)}`);
  }
  try { return JSON.parse(text); } catch { throw new Error('Réponse API non JSON.'); }
}

async function openAiCall(config, messages) {
  const data = await postJson(`${config.baseUrl}/chat/completions`, requestHeaders('openai', config.key), {
    model: config.model,
    messages,
    tools: TOOL_SPECS.map((tool) => ({ type: 'function', function: { name: tool.name, description: tool.description, parameters: tool.parameters } })),
    tool_choice: 'auto'
  });
  const message = data?.choices?.[0]?.message;
  if (!message) throw new Error('Réponse API sans message (vérifiez le modèle et l’URL).');
  const toolCalls = Array.isArray(message.tool_calls)
    ? message.tool_calls.map((call) => ({
        id: call.id || `call_${Math.random().toString(36).slice(2)}`,
        name: call.function?.name || '',
        arguments: typeof call.function?.arguments === 'string' ? call.function.arguments : JSON.stringify(call.function?.arguments ?? {})
      }))
    : [];
  return { text: typeof message.content === 'string' ? message.content : '', toolCalls };
}

function toAnthropic(messages) {
  const system = messages.filter((message) => message.role === 'system').map((message) => message.content).join('\n\n');
  const converted = [];
  for (const message of messages) {
    if (message.role === 'system') continue;
    if (message.role === 'user') {
      converted.push({ role: 'user', content: String(message.content ?? '') });
      continue;
    }
    if (message.role === 'assistant') {
      const content = [];
      if (message.content) content.push({ type: 'text', text: message.content });
      for (const call of message.tool_calls ?? []) {
        let input = {};
        try { input = JSON.parse(call.function?.arguments || '{}'); } catch { input = {}; }
        content.push({ type: 'tool_use', id: call.id, name: call.function?.name, input });
      }
      if (content.length) converted.push({ role: 'assistant', content });
      continue;
    }
    if (message.role === 'tool') {
      const block = { type: 'tool_result', tool_use_id: message.tool_call_id, content: String(message.content ?? '') };
      const last = converted[converted.length - 1];
      if (last?.role === 'user' && Array.isArray(last.content)) last.content.push(block);
      else converted.push({ role: 'user', content: [block] });
    }
  }
  return { system, messages: converted };
}

async function claudeCall(config, messages) {
  const converted = toAnthropic(messages);
  const body = {
    model: config.model,
    max_tokens: 8192,
    messages: converted.messages,
    tools: TOOL_SPECS.map((tool) => ({ name: tool.name, description: tool.description, input_schema: tool.parameters }))
  };
  if (converted.system) body.system = converted.system;
  const endpoint = `${config.baseUrl}${config.baseUrl.endsWith('/v1') ? '' : '/v1'}/messages`;
  const data = await postJson(endpoint, requestHeaders('claude', config.key), body);
  const blocks = Array.isArray(data?.content) ? data.content : [];
  const text = blocks.filter((block) => block.type === 'text').map((block) => block.text).join('\n');
  const toolCalls = blocks.filter((block) => block.type === 'tool_use').map((block) => ({
    id: block.id,
    name: block.name,
    arguments: JSON.stringify(block.input ?? {})
  }));
  if (!text && !toolCalls.length) throw new Error('Réponse Claude vide.');
  return { text, toolCalls };
}

/* ─────────────────────────── loop ─────────────────────────── */

async function main() {
  const options = parseArgs(process.argv.slice(2));
  if (options.help) { console.log(USAGE); return 0; }
  if (options.version) { console.log(`openharness-headless ${VERSION}`); return 0; }
  if (!options.instruction) throw new UsageError('Instruction manquante. Voir --help.');

  const root = projectRoot(options.project);
  const config = resolveConfig(options);
  const messages = [
    {
      role: 'system',
      content: [
        'Tu es OpenHarness en mode headless, un agent de code dans un projet réel.',
        `Racine du projet : ${root}`,
        'Utilise les outils fournis (read_file, write_file, list_dir, grep, run_command) au lieu de deviner.',
        'Lis un fichier avant de le modifier, lance les vérifications utiles, et réponds en français, brièvement.',
        'Ne prétends jamais avoir exécuté une commande ou modifié un fichier sans l’avoir fait avec un outil.',
        'Tu ne peux pas pousser, déployer ni installer de dépendances sans nécessité ; reste dans le projet.'
      ].join('\n')
    },
    { role: 'user', content: options.instruction }
  ];

  let toolCalls = 0;
  for (let step = 0; step < options.maxSteps; step += 1) {
    const reply = config.connection === 'claude' ? await claudeCall(config, messages) : await openAiCall(config, messages);
    if (!reply.toolCalls.length) {
      const text = reply.text.trim();
      if (!text) throw new Error('Le modèle n’a renvoyé aucune réponse.');
      process.stdout.write(`${text}\n`);
      return 0;
    }
    if (toolCalls + reply.toolCalls.length > MAX_TOOL_CALLS) throw new Error(`Plus de ${MAX_TOOL_CALLS} appels d’outils : arrêt.`);
    messages.push({
      role: 'assistant',
      content: reply.text || '',
      tool_calls: reply.toolCalls.map((call) => ({
        id: call.id,
        type: 'function',
        function: { name: call.name, arguments: call.arguments }
      }))
    });
    for (const call of reply.toolCalls) {
      toolCalls += 1;
      const output = clip(await executeTool(root, call.name, call.arguments));
      messages.push({ role: 'tool', tool_call_id: call.id, content: output });
    }
  }
  throw new Error(`Nombre maximal d’étapes atteint (${options.maxSteps}) sans réponse finale.`);
}

const isMain = process.argv[1] && import.meta.url === pathToFileURL(path.resolve(process.argv[1])).href;
if (isMain) {
  main().then((code) => { process.exitCode = code; }).catch((error) => {
    if (error instanceof UsageError) {
      console.error(`oh: ${error.message}`);
      console.error('Utilisez --help pour l’aide.');
      process.exitCode = 2;
    } else {
      console.error(`oh: ${error instanceof Error ? error.message : String(error)}`);
      process.exitCode = 1;
    }
  });
}
