import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import http from 'node:http';
import {
  parseMcpConfig, McpConnection, defaultConfigPath, readConfigFile, writeConfigFile, schemaHint
} from './mcp';

/**
 * Tests for the MCP client (electron/mcp.ts): config parsing, the JSON-RPC
 * lifecycle against a real stdio server (a tiny Node script speaking the
 * protocol), tool listing + calls, and confinement (timeouts, unknown tools).
 */


/** Spawn a minimal but real MCP stdio server for the lifecycle tests. */
function stubServerScript(): string {
  const script = path.join(os.tmpdir(), `oh-mcp-stub-${Date.now()}.mjs`);
  fs.writeFileSync(script, `
const tools = [
  { name: 'echo', description: 'Renvoie le texte reçu', inputSchema: { type: 'object', properties: { text: { type: 'string' } }, required: ['text'] } },
  { name: 'add', description: 'Additionne', inputSchema: { type: 'object', properties: { a: { type: 'number' }, b: { type: 'number' } } } },
  { name: 'boom', description: 'Échoue toujours' }
];
function write(message) { process.stdout.write(JSON.stringify(message) + '\\n'); }
let buffer = '';
process.stdin.setEncoding('utf8');
process.stdin.on('data', (chunk) => {
  buffer += chunk;
  let index = buffer.indexOf('\\n');
  while (index !== -1) {
    const line = buffer.slice(0, index).trim();
    buffer = buffer.slice(index + 1);
    if (line) handle(line);
    index = buffer.indexOf('\\n');
  }
});
function handle(line) {
  let message;
  try { message = JSON.parse(line); } catch { return; }
  if (message.method === 'initialize') {
    write({ jsonrpc: '2.0', id: message.id, result: { protocolVersion: '2024-11-05', serverInfo: { name: 'stub', version: '1.0.0' } } });
    return;
  }
  if (message.method === 'tools/list') {
    write({ jsonrpc: '2.0', id: message.id, result: { tools } });
    return;
  }
  if (message.method === 'tools/call') {
    const { name, arguments: args } = message.params ?? {};
    if (name === 'echo') { write({ jsonrpc: '2.0', id: message.id, result: { content: [{ type: 'text', text: 'écho: ' + (args.text ?? '') }] } }); return; }
    if (name === 'add') { write({ jsonrpc: '2.0', id: message.id, result: { content: [{ type: 'text', text: String((args.a ?? 0) + (args.b ?? 0)) }] } }); return; }
    if (name === 'boom') { write({ jsonrpc: '2.0', id: message.id, result: { isError: true, content: [{ type: 'text', text: 'échec demandé' }] } }); return; }
    write({ jsonrpc: '2.0', id: message.id, error: { code: -32602, message: 'Outil inconnu' } });
  }
  if (message.id !== undefined) write({ jsonrpc: '2.0', id: message.id, result: {} });
}
`);
  return script;
}

describe('MCP config', () => {
  it('parses the Claude Desktop / Cursor config shape', () => {
    const servers = parseMcpConfig(JSON.stringify({
      mcpServers: {
        ' filesystem ': { command: ' npx ', args: ['-y', 'server'], env: { TOKEN: 'secret' }, extra: 'ignored' },
        broken: { args: [] }
      }
    }));
    expect(Object.keys(servers)).toEqual(['filesystem']);
    expect(servers.filesystem).toEqual({ command: 'npx', args: ['-y', 'server'], env: { TOKEN: 'secret' }, cwd: undefined });
  });

  it('skips non-server entries and refuses malformed configs', () => {
    expect(() => parseMcpConfig('not json')).toThrow(/JSON/);
    expect(() => parseMcpConfig('{"servers":{}}')).toThrow(/mcpServers/);
    expect(() => parseMcpConfig('{"mcpServers":{}}')).toThrow(/Aucun serveur/);
    // An entry without a command is not a server: it is dropped silently.
    const parsed = parseMcpConfig('{"mcpServers":{"broken":{"args":[]},"ok":{"command":"node"}}}');
    expect(Object.keys(parsed)).toEqual(['ok']);
  });

  it('round-trips the config file atomically', () => {
    const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-mcp-cfg-'));
    const configPath = defaultConfigPath(dir);
    expect(readConfigFile(configPath)).toBeNull();
    writeConfigFile(configPath, { demo: { command: 'node', args: ['x.js'] } });
    expect(readConfigFile(configPath)?.demo.command).toBe('node');
    expect(JSON.parse(fs.readFileSync(configPath, 'utf8')).mcpServers.demo.command).toBe('node');
    fs.rmSync(dir, { recursive: true, force: true });
  });

  it('accepts a remote Streamable HTTP entry with bearer headers', () => {
    const servers = parseMcpConfig(JSON.stringify({
      mcpServers: {
        remote: { url: 'https://mcp.example.org/mcp', headers: { Authorization: 'Bearer token' } },
        local: { command: 'node', args: ['server.js'] },
        invalid: { url: 'ftp://example.org' }
      }
    }));
    expect(Object.keys(servers)).toEqual(['remote', 'local']);
    expect(servers.remote).toEqual({
      command: '', args: [], env: undefined, cwd: undefined,
      url: 'https://mcp.example.org/mcp', headers: { Authorization: 'Bearer token' }
    });
    // stdio entries keep their original shape (no url/headers keys).
    expect(servers.local).not.toHaveProperty('url');
  });

  it('renders compact schema hints', () => {
    expect(schemaHint({
      type: 'object',
      properties: { path: { type: 'string' }, limit: { type: 'number' } },
      required: ['path']
    })).toBe('path:string, limit?:number');
    expect(schemaHint(null)).toBe('');
  });
});

/* ── Streamable HTTP: a tiny HTTP + SSE MCP server ─────────────────── */

interface HttpStub {
  url: string;
  sessions: string[];
  authorizations: string[];
  deletes: number;
  close: () => Promise<void>;
}

function startHttpStub(): Promise<HttpStub> {
  const stub: HttpStub = { url: '', sessions: [], authorizations: [], deletes: 0, close: async () => undefined };
  const server = http.createServer((req, res) => {
    let body = '';
    req.on('data', (chunk) => { body += chunk; });
    req.on('end', () => {
      stub.authorizations.push(String(req.headers.authorization ?? ''));
      if (req.method === 'DELETE') {
        stub.deletes += 1;
        res.writeHead(200); res.end(); return;
      }
      let message: any = {};
      try { message = body ? JSON.parse(body) : {}; } catch { res.writeHead(400); res.end(); return; }
      if (message.method === 'initialize') {
        res.writeHead(200, { 'content-type': 'application/json', 'mcp-session-id': 'sess-42' });
        res.end(JSON.stringify({
          jsonrpc: '2.0', id: message.id,
          result: { protocolVersion: '2025-03-26', serverInfo: { name: 'http-stub', version: '2.0.0' } }
        }));
        return;
      }
      stub.sessions.push(String(req.headers['mcp-session-id'] ?? ''));
      if (message.method === 'notifications/initialized') { res.writeHead(202); res.end(); return; }
      if (message.method === 'tools/list') {
        res.writeHead(200, { 'content-type': 'text/event-stream', 'cache-control': 'no-cache' });
        res.write('event: message\n');
        res.write(`data: ${JSON.stringify({
          jsonrpc: '2.0', id: message.id,
          result: { tools: [{ name: 'remote_echo', description: 'Écho distant', inputSchema: { type: 'object', properties: { text: { type: 'string' } } } }] }
        })}\n\n`);
        res.end();
        return;
      }
      if (message.method === 'tools/call') {
        res.writeHead(200, { 'content-type': 'application/json' });
        res.end(JSON.stringify({
          jsonrpc: '2.0', id: message.id,
          result: { content: [{ type: 'text', text: `remote:${message.params?.arguments?.text ?? ''}` }] }
        }));
        return;
      }
      res.writeHead(200, { 'content-type': 'application/json' });
      res.end(JSON.stringify({ jsonrpc: '2.0', id: message.id, result: {} }));
    });
  });
  return new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => {
      const address = server.address() as { port: number };
      stub.url = `http://127.0.0.1:${address.port}/mcp`;
      stub.close = () => new Promise((done) => server.close(() => done()));
      resolve(stub);
    });
  });
}

describe('MCP connection (Streamable HTTP + SSE)', () => {
  let stub: HttpStub;
  beforeAll(async () => { stub = await startHttpStub(); });
  afterAll(async () => { await stub.close(); });

  it('initializes, lists tools over SSE and calls them over JSON', async () => {
    const connection = new McpConnection('remote', {
      command: '', url: stub.url, headers: { Authorization: 'Bearer test-token' }
    });
    await connection.start();
    expect(connection.state).toBe('ready');
    expect(connection.serverInfo).toContain('http-stub');
    expect(connection.tools.map((tool) => tool.name)).toEqual(['remote_echo']);
    // Every request carried the configured header; later ones carried the session.
    expect(stub.authorizations.every((value) => value === 'Bearer test-token')).toBe(true);
    expect(stub.sessions).toContain('sess-42');

    const result = await connection.callTool('remote_echo', JSON.stringify({ text: 'salut' }));
    expect(result.isError).toBe(false);
    expect(result.text).toBe('remote:salut');

    connection.kill();
    await new Promise((done) => setTimeout(done, 10));
    expect(stub.deletes).toBe(1);
  }, 30000);

  it('reports an HTTP failure as a connection error', async () => {
    const failing = new McpConnection('failing', { command: '', url: 'http://127.0.0.1:1/mcp' });
    await expect(failing.start()).rejects.toThrow();
    expect(failing.state).toBe('error');
  }, 30000);
});

describe('MCP connection (real stdio server)', () => {
  const script = stubServerScript();

  const freshConnection = () => new McpConnection('stub', { command: process.execPath, args: [script] });

  it('initializes, lists tools and calls them over stdio', async () => {
    const connection = freshConnection();
    await connection.start();
    expect(connection.state).toBe('ready');
    expect(connection.serverInfo).toContain('stub');
    expect(connection.tools.map((t) => t.name)).toEqual(['echo', 'add', 'boom']);

    const echoed = await connection.callTool('echo', JSON.stringify({ text: 'bonjour' }));
    expect(echoed.isError).toBe(false);
    expect(echoed.text).toBe('écho: bonjour');

    const sum = await connection.callTool('add', '{"a":2,"b":40}');
    expect(sum.text).toBe('42');

    connection.kill();
  }, 30000);

  it('surfaces tool errors and refuses unknown tools', async () => {
    const connection = freshConnection();
    await connection.start();
    const failure = await connection.callTool('boom', '{}');
    expect(failure.isError).toBe(true);
    expect(failure.text).toContain('échec demandé');
    await expect(connection.callTool('inconnu', '{}')).rejects.toThrow(/introuvable/);
    connection.kill();
  }, 30000);

  it('rejects invalid JSON arguments before reaching the server', async () => {
    const connection = freshConnection();
    await connection.start();
    await expect(connection.callTool('echo', '{pas du json}')).rejects.toThrow(/JSON/);
    connection.kill();
  }, 30000);

  it('reports status snapshots', async () => {
    const connection = freshConnection();
    expect(connection.status().state).toBe('stopped');
    await connection.start();
    const status = connection.status();
    expect(status.state).toBe('ready');
    expect(status.tools.length).toBe(3);
    connection.kill();
    expect(connection.status().state).toBe('stopped');
  }, 30000);
});
