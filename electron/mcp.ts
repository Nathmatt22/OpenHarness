import { spawn, type ChildProcessWithoutNullStreams } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import { HttpMcpTransport, McpError } from './mcp-http';

/**
 * Minimal MCP (Model Context Protocol) client over stdio or Streamable HTTP.
 *
 * Speaks the official JSON-RPC 2.0 lifecycle — `initialize`, `notifications/initialized`,
 * `tools/list`, `tools/call` and `ping` — against a server launched as a child
 * process, exactly like the reference SDK. Tools are surfaced to OpenHarness
 * agents as full-line `MTOOL:` markers (see electron/main.ts); the harness
 * never runs a tool that was not listed by its server.
 *
 * Config is a JSON file (docs/MCP.md): `{ "mcpServers": { "<name>": { "command": …,
 * "args": […], "env": {…} } } }` — the same shape as Claude Desktop / Cursor,
 * so existing server definitions can be reused as-is. An entry may instead be
 * `{ "url": "https://…", "headers": { "Authorization": "Bearer …" } }` for a
 * remote Streamable HTTP server (bearer headers only, no OAuth flow).
 */

/** Hard cap on one JSON-RPC frame (protects against a runaway server). */
const MAX_FRAME_BYTES = 4 * 1024 * 1024;
/** Bounded wait for a tool call / listing (milliseconds). */
export const MCP_TIMEOUT_MS = 120_000;
/** Time budget for `initialize` (milliseconds). */
export const MCP_INIT_TIMEOUT_MS = 30_000;

export { McpError };

function fail(message: string): never { throw new McpError(message); }

export interface McpServerConfig {
  /**
   * Executable to launch (bare name resolved on PATH, or an absolute path).
   * Empty string for a remote HTTP server configured with `url`.
   */
  command: string;
  /** Command arguments. */
  args?: string[];
  /** Extra environment variables layered over the parent environment. */
  env?: Record<string, string>;
  /** Optional working directory (must exist). */
  cwd?: string;
  /** Streamable HTTP endpoint (http/https). When set, no process is spawned. */
  url?: string;
  /** Extra HTTP headers, e.g. `{ "Authorization": "Bearer …" }`. */
  headers?: Record<string, string>;
}

export interface McpTool {
  name: string;
  description?: string;
  inputSchema?: unknown;
}

export interface McpServerStatus {
  name: string;
  config: McpServerConfig;
  state: 'stopped' | 'starting' | 'ready' | 'error';
  tools: McpTool[];
  error?: string;
}

/** Parse and validate a config file body into a name → config map. */
export function parseMcpConfig(raw: string): Record<string, McpServerConfig> {
  let parsed: any;
  try { parsed = JSON.parse(raw); }
  catch { fail('Configuration MCP illisible (JSON invalide).'); }
  const servers = parsed?.mcpServers;
  if (!servers || typeof servers !== 'object' || Array.isArray(servers)) {
    fail('La configuration MCP attend un objet "mcpServers".');
  }
  const out: Record<string, McpServerConfig> = {};
  for (const [name, value] of Object.entries(servers)) {
    const cfg = value as any;
    if (!cfg || typeof cfg !== 'object') continue;
    // A server entry is a stdio command or an HTTP endpoint; anything else is skipped.
    const hasCommand = typeof cfg.command === 'string' && !!cfg.command.trim();
    let endpoint: string | undefined;
    if (typeof cfg.url === 'string' && cfg.url.trim()) {
      try {
        const parsed = new URL(cfg.url.trim());
        if (parsed.protocol === 'http:' || parsed.protocol === 'https:') endpoint = parsed.toString();
      } catch { /* invalid URL: not a server entry */ }
    }
    if (!hasCommand && !endpoint) continue;
    const headers = cfg.headers && typeof cfg.headers === 'object' && !Array.isArray(cfg.headers)
      ? Object.fromEntries(Object.entries(cfg.headers)
          .slice(0, 32)
          .map(([k, v]) => [String(k).slice(0, 128), String(v).slice(0, 4096)]))
      : undefined;
    out[name.trim().slice(0, 64)] = {
      command: hasCommand ? cfg.command.trim() : '',
      args: hasCommand && Array.isArray(cfg.args) ? cfg.args.map(String).slice(0, 32) : [],
      env: cfg.env && typeof cfg.env === 'object' && !Array.isArray(cfg.env)
        ? Object.fromEntries(Object.entries(cfg.env).map(([k, v]) => [String(k).slice(0, 128), String(v).slice(0, 4096)]))
        : undefined,
      cwd: typeof cfg.cwd === 'string' && cfg.cwd.trim() ? cfg.cwd.trim() : undefined,
      // Keep stdio entries byte-identical to the previous shape.
      ...(endpoint ? { url: endpoint, headers } : {})
    };
  }
  if (!Object.keys(out).length) fail('Aucun serveur MCP défini dans la configuration.');
  return out;
}

/* ─────────────────────────── transport ─────────────────────────── */

interface Pending {
  resolve: (value: any) => void;
  reject: (error: Error) => void;
  timer: NodeJS.Timeout;
}

/** One connected stdio server process. */
export class McpConnection {
  private child: ChildProcessWithoutNullStreams | null = null;
  private http: HttpMcpTransport | null = null;
  private buffer = '';
  private nextId = 1;
  private pending = new Map<number, Pending>();
  private closed = false;
  tools: McpTool[] = [];
  serverInfo = '';

  constructor(
    public name: string,
    public config: McpServerConfig
  ) {}

  get state(): 'stopped' | 'starting' | 'ready' | 'error' {
    return this.stateField;
  }
  private stateField: McpServerStatus['state'] = 'stopped';

  private setState(state: McpServerStatus['state'], error?: string) {
    this.stateField = state;
    if (error !== undefined) this.errorField = error;
  }
  private errorField = '';

  /** Launch the process and perform the MCP `initialize` handshake. */
  async start(signal?: AbortSignal): Promise<void> {
    if (this.child || this.http) return;
    if (signal?.aborted) fail('Démarrage du serveur MCP interrompu.');
    if (this.config.url) return this.startHttp(signal);
    this.setState('starting');
    try {
      this.child = spawn(this.config.command, this.config.args ?? [], {
        stdio: ['pipe', 'pipe', 'pipe'],
        env: { ...process.env, ...(this.config.env ?? {}) },
        cwd: this.config.cwd,
        windowsHide: true
      }) as ChildProcessWithoutNullStreams;
    } catch (e) {
      this.setState('error', e instanceof Error ? e.message : String(e));
      throw new McpError(`Lancement du serveur MCP « ${this.name} » impossible : ${e instanceof Error ? e.message : e}`);
    }
    const child = this.child;
    child.on('error', (e) => this.crash(`Lancement impossible : ${e.message}`));
    child.stderr?.on('data', (chunk: Buffer) => {
      // Servers log on stderr; keep a bounded tail for diagnostics.
      this.stderrTail = `${this.stderrTail}${chunk.toString('utf8')}`.slice(-4000);
    });
    child.stdout?.on('data', (chunk: Buffer) => this.feed(chunk));
    child.on('close', () => {
      this.child = null;
      this.setState('stopped');
      for (const [, p] of this.pending) {
        clearTimeout(p.timer);
        p.reject(new McpError(`Le serveur MCP « ${this.name} » s'est arrêté.`));
      }
      this.pending.clear();
    });

    try {
      const init = await this.request('initialize', {
        protocolVersion: '2024-11-05',
        capabilities: {},
        clientInfo: { name: 'OpenHarness', version: '0.5.0' }
      }, MCP_INIT_TIMEOUT_MS, signal);
      this.serverInfo = init?.serverInfo?.name
        ? `${init.serverInfo.name}${init.serverInfo.version ? ` ${init.serverInfo.version}` : ''}`
        : '';
      child.stdin.write(JSON.stringify({ jsonrpc: '2.0', method: 'notifications/initialized' }) + '\n');
      const listed = await this.listTools(signal);
      this.tools = listed;
      this.setState('ready');
    } catch (e) {
      this.kill();
      this.setState('error', e instanceof Error ? e.message : String(e));
      throw e;
    }
  }

  /** Initialize a remote Streamable HTTP server (no child process). */
  private async startHttp(signal?: AbortSignal): Promise<void> {
    this.setState('starting');
    const transport = new HttpMcpTransport({ url: this.config.url!, headers: this.config.headers });
    this.http = transport;
    try {
      const init = await transport.request('initialize', {
        protocolVersion: '2025-03-26',
        capabilities: {},
        clientInfo: { name: 'OpenHarness', version: '0.5.0' }
      }, MCP_INIT_TIMEOUT_MS, signal);
      transport.setProtocolVersion(init?.protocolVersion);
      this.serverInfo = init?.serverInfo?.name
        ? `${init.serverInfo.name}${init.serverInfo.version ? ` ${init.serverInfo.version}` : ''}`
        : '';
      await transport.notify('notifications/initialized', {}, signal);
      this.tools = await this.listTools(signal);
      this.setState('ready');
    } catch (e) {
      this.http = null;
      void transport.close();
      this.setState('error', e instanceof Error ? e.message : String(e));
      throw e;
    }
  }

  private stderrTail = '';

  /** Latest bounded stderr output, for status surfaces. */
  get lastError(): string {
    return this.errorField || this.stderrTail.split('\n').filter(Boolean).pop() || '';
  }

  private crash(message: string) {
    this.setState('error', message);
    this.kill();
  }

  /** Feed raw stdout into the newline-delimited JSON-RPC frame parser. */
  private feed(chunk: Buffer) {
    this.buffer = `${this.buffer}${chunk.toString('utf8')}`;
    if (this.buffer.length > MAX_FRAME_BYTES) {
      this.crash('Cadre JSON-RPC trop volumineux.');
      return;
    }
    let index = this.buffer.indexOf('\n');
    while (index !== -1) {
      const line = this.buffer.slice(0, index).trim();
      this.buffer = this.buffer.slice(index + 1);
      if (line) this.dispatch(line);
      index = this.buffer.indexOf('\n');
    }
  }

  private dispatch(line: string) {
    let message: any;
    try { message = JSON.parse(line); } catch { return; } // not JSON: ignore
    const id = message?.id;
    if (id === undefined || id === null) return; // server-initiated notifications
    const pending = this.pending.get(Number(id));
    if (!pending) return;
    this.pending.delete(Number(id));
    clearTimeout(pending.timer);
    if (message.error) {
      pending.reject(new McpError(`${message.error.message ?? 'Erreur MCP'}${message.error.data ? ` (${JSON.stringify(message.error.data).slice(0, 200)})` : ''}`));
    } else {
      pending.resolve(message.result);
    }
  }

  private request(method: string, params: unknown, timeoutMs: number, signal?: AbortSignal): Promise<any> {
    if (this.http) return this.http.request(method, params, timeoutMs, signal);
    if (!this.child) return Promise.reject(new McpError(`Serveur MCP « ${this.name} » non démarré.`));
    const id = this.nextId++;
    const frame = JSON.stringify({ jsonrpc: '2.0', id, method, params }) + '\n';
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        reject(new McpError(`Délai dépassé (${Math.round(timeoutMs / 1000)} s) — ${method}.`));
      }, timeoutMs);
      this.pending.set(id, { resolve, reject, timer });
      if (signal) {
        const abort = () => {
          if (this.pending.has(id)) {
            clearTimeout(timer);
            this.pending.delete(id);
            reject(new McpError('Requête MCP interrompue.'));
          }
        };
        if (signal.aborted) abort();
        else signal.addEventListener('abort', abort, { once: true });
      }
      try { this.child!.stdin.write(frame); }
      catch (e) {
        clearTimeout(timer);
        this.pending.delete(id);
        reject(new McpError(`Écriture vers le serveur MCP impossible : ${e instanceof Error ? e.message : e}`));
      }
    });
  }

  /** List the tools this server exposes (refreshed at connect time). */
  async listTools(signal?: AbortSignal): Promise<McpTool[]> {
    const result = await this.request('tools/list', {}, MCP_INIT_TIMEOUT_MS, signal);
    const tools = Array.isArray(result?.tools) ? result.tools : [];
    return tools
      .filter((t: any) => t && typeof t.name === 'string')
      .map((t: any) => ({
        name: String(t.name).slice(0, 128),
        description: typeof t.description === 'string' ? t.description.slice(0, 2000) : undefined,
        inputSchema: t.inputSchema ?? undefined
      }))
      .slice(0, 64);
  }

  /**
   * Call one tool. Arguments come from the model as JSON and are validated
   * against the declared schema shape (best effort, size-bounded) before the
   * call is sent.
   */
  async callTool(toolName: string, argsJson: string, signal?: AbortSignal): Promise<{ text: string; isError: boolean }> {
    if (!this.child && !this.http) fail(`Serveur MCP « ${this.name} » non démarré.`);
    const tool = this.tools.find((t) => t.name === toolName);
    if (!tool) fail(`Outil « ${toolName} » introuvable sur « ${this.name} ».`);
    let args: unknown;
    try { args = argsJson.trim() ? JSON.parse(argsJson) : {}; }
    catch { fail('Arguments MTOOL invalides (JSON attendu).'); }
    const size = JSON.stringify(args ?? {})?.length ?? 0;
    if (size > 256 * 1024) fail('Arguments MTOOL trop volumineux (256 Ko max).');
    const result = await this.request('tools/call', { name: toolName, arguments: args ?? {} }, MCP_TIMEOUT_MS, signal);
    const blocks = Array.isArray(result?.content) ? result.content : [];
    const text = blocks
      .map((b: any) => (b?.type === 'text' && typeof b.text === 'string' ? b.text : b?.type === 'resource' ? '[resource]' : b?.type === 'image' ? '[image]' : ''))
      .filter(Boolean)
      .join('\n')
      .slice(0, 32 * 1024);
    return { text: text || '(réponse vide)', isError: result?.isError === true };
  }

  /** Stop the process (idempotent). */
  kill() {
    this.closed = true;
    const transport = this.http;
    this.http = null;
    if (transport) void transport.close();
    const child = this.child;
    this.child = null;
    if (!child) { this.setState('stopped'); return; }
    try { child.stdin.end(); } catch { /* already gone */ }
    try { child.kill(); } catch { /* already gone */ }
    this.setState('stopped');
    for (const [, p] of this.pending) {
      clearTimeout(p.timer);
      p.reject(new McpError(`Le serveur MCP « ${this.name} » s'est arrêté.`));
    }
    this.pending.clear();
  }

  /** Status snapshot for the settings surface. */
  status(): McpServerStatus {
    return {
      name: this.name,
      config: this.config,
      state: this.stateField,
      tools: this.tools,
      error: this.lastError || undefined
    };
  }
}

/* ─────────────────────────── registry ─────────────────────────── */

/** Process-wide MCP connections, keyed by server name. */
const connections = new Map<string, McpConnection>();

/** All known connections (ready or not). */
export function listConnections(): McpConnection[] {
  return [...connections.values()];
}

/** Get or create the connection for one server name (not started). */
export function connectionFor(name: string, config: McpServerConfig): McpConnection {
  const existing = connections.get(name);
  if (existing) {
    existing.config = config;
    return existing;
  }
  const created = new McpConnection(name, config);
  connections.set(name, created);
  return created;
}

/** Drop one connection from the registry and stop its process. */
export function dropConnection(name: string): void {
  connections.get(name)?.kill();
  connections.delete(name);
}

/** Stop every MCP process (called when the app quits). */
export function shutdownAll(): void {
  for (const [, connection] of connections) connection.kill();
  connections.clear();
}

/**
 * Collect a flat tool catalog across the ready connections:
 * `[{ server, name, description }]`, suitable for the agent system prompt.
 */
export function toolCatalog(): { server: string; name: string; description?: string }[] {
  const catalog: { server: string; name: string; description?: string }[] = [];
  for (const [, connection] of connections) {
    if (connection.state !== 'ready') continue;
    for (const tool of connection.tools) {
      catalog.push({ server: connection.name, name: tool.name, description: tool.description });
    }
  }
  return catalog;
}

/* ─────────────────────────── config file ─────────────────────────── */

/** Default config path: `~/.openharness/mcp-servers.json`. */
export function defaultConfigPath(home: string): string {
  return path.join(home, '.openharness', 'mcp-servers.json');
}

/** Read and parse the config file (null when it does not exist). */
export function readConfigFile(configPath: string): Record<string, McpServerConfig> | null {
  if (!fs.existsSync(configPath)) return null;
  return parseMcpConfig(fs.readFileSync(configPath, 'utf8'));
}

/** Atomically write the config file (parents created). */
export function writeConfigFile(configPath: string, servers: Record<string, McpServerConfig>): void {
  fs.mkdirSync(path.dirname(configPath), { recursive: true });
  const tmp = `${configPath}.${randomUUID()}.tmp`;
  fs.writeFileSync(tmp, JSON.stringify({ mcpServers: servers }, null, 2), 'utf8');
  fs.renameSync(tmp, configPath);
}

/** Render one tool's schema into a compact one-line hint for the prompt. */
export function schemaHint(schema: unknown): string {
  if (!schema || typeof schema !== 'object') return '';
  const props = (schema as any).properties;
  if (!props || typeof props !== 'object') return '';
  const required = new Set<string>(Array.isArray((schema as any).required) ? (schema as any).required : []);
  const parts = Object.entries(props as Record<string, any>).slice(0, 8).map(([key, value]) => {
    const type = typeof value?.type === 'string' ? value.type : 'any';
    return required.has(key) ? `${key}:${type}` : `${key}?:${type}`;
  });
  return parts.join(', ');
}
