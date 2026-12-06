/**
 * MCP "Streamable HTTP" transport (JSON-RPC 2.0 over HTTP POST).
 *
 * One request = one POST to the server URL. The server may answer with plain
 * JSON (`application/json`) or with an SSE stream (`text/event-stream`) that
 * eventually carries the response for our id. The `Mcp-Session-Id` returned by
 * `initialize` is echoed on every later request, and `MCP-Protocol-Version` is
 * sent once the handshake has settled.
 *
 * Authentication is header based (typically `Authorization: Bearer …` from the
 * config file). Full OAuth discovery/refresh is intentionally not implemented.
 */

/** One protocol-level failure (transport, timeout or JSON-RPC error). */
export class McpError extends Error {}

export interface HttpTransportOptions {
  url: string;
  headers?: Record<string, string>;
}

const DEFAULT_HEADERS: Record<string, string> = {
  'content-type': 'application/json',
  accept: 'application/json, text/event-stream'
};

export class HttpMcpTransport {
  private sessionId = '';
  private protocolVersion = '';
  private nextId = 1;

  constructor(private options: HttpTransportOptions) {}

  get session(): string { return this.sessionId; }

  setProtocolVersion(version: unknown): void {
    if (typeof version === 'string' && version.trim()) this.protocolVersion = version.trim();
  }

  private headers(): Record<string, string> {
    const headers: Record<string, string> = { ...DEFAULT_HEADERS, ...(this.options.headers ?? {}) };
    if (this.sessionId) headers['mcp-session-id'] = this.sessionId;
    if (this.protocolVersion) headers['mcp-protocol-version'] = this.protocolVersion;
    return headers;
  }

  private captureSession(response: Response): void {
    const session = response.headers.get('mcp-session-id');
    if (session && session.trim()) this.sessionId = session.trim();
  }

  private async post(body: unknown, timeoutMs: number, signal?: AbortSignal): Promise<Response> {
    const controller = new AbortController();
    let timedOut = false;
    const onAbort = () => controller.abort();
    if (signal) {
      if (signal.aborted) controller.abort();
      else signal.addEventListener('abort', onAbort, { once: true });
    }
    const timer = setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
    try {
      const response = await fetch(this.options.url, {
        method: 'POST',
        headers: this.headers(),
        body: JSON.stringify(body),
        signal: controller.signal,
        redirect: 'follow'
      });
      this.captureSession(response);
      return response;
    } catch (error) {
      if (timedOut) throw new McpError(`Délai dépassé (${Math.round(timeoutMs / 1000)} s) — ${this.options.url}.`);
      if (controller.signal.aborted) throw new McpError('Requête MCP interrompue.');
      throw new McpError(`Serveur MCP HTTP injoignable : ${error instanceof Error ? error.message : String(error)}`);
    } finally {
      clearTimeout(timer);
      signal?.removeEventListener('abort', onAbort);
    }
  }

  /** POST one JSON-RPC request and return its `result`. */
  async request(method: string, params: unknown, timeoutMs: number, signal?: AbortSignal): Promise<any> {
    const id = this.nextId++;
    const response = await this.post({ jsonrpc: '2.0', id, method, params }, timeoutMs, signal);
    if (!response.ok) {
      const detail = await response.text().catch(() => '');
      throw new McpError(`HTTP ${response.status}${detail ? ` — ${detail.replace(/\s+/g, ' ').slice(0, 200)}` : ''}`);
    }
    const type = response.headers.get('content-type') ?? '';
    if (type.includes('text/event-stream')) return this.readSse(response, id, timeoutMs, signal);
    const text = await response.text();
    if (!text.trim()) throw new McpError(`Réponse MCP vide pour ${method}.`);
    let message: any;
    try { message = JSON.parse(text); } catch { throw new McpError('Réponse MCP illisible (JSON attendu).'); }
    return unwrap(message, id);
  }

  /** POST a JSON-RPC notification (no id, no response body). */
  async notify(method: string, params: unknown, signal?: AbortSignal): Promise<void> {
    const response = await this.post({ jsonrpc: '2.0', method, params }, 30_000, signal);
    // 202 Accepted is the spec answer; tolerate any 2xx.
    if (!response.ok) {
      const detail = await response.text().catch(() => '');
      throw new McpError(`Notification MCP refusée (HTTP ${response.status})${detail ? ` — ${detail.slice(0, 120)}` : ''}`);
    }
    // Drain the body so the socket can be reused.
    await response.text().catch(() => '');
  }

  /** Read an SSE body until the response matching `id` arrives. */
  private async readSse(response: Response, id: number, timeoutMs: number, signal?: AbortSignal): Promise<any> {
    const body = response.body;
    if (!body) throw new McpError('Flux SSE MCP vide.');
    const reader = body.getReader();
    const decoder = new TextDecoder();
    let buffer = '';
    // The POST returns as soon as headers arrive: the stream needs its own cap.
    let timedOut = false;
    const timer = setTimeout(() => { timedOut = true; void reader.cancel().catch(() => undefined); }, timeoutMs);
    try {
      while (true) {
        if (signal?.aborted) throw new McpError('Requête MCP interrompue.');
        const { done, value } = await reader.read();
        if (done) break;
        buffer += decoder.decode(value, { stream: true });
        let index = buffer.indexOf('\n\n');
        while (index !== -1) {
          const block = buffer.slice(0, index);
          buffer = buffer.slice(index + 2);
          const data = block.split('\n')
            .filter((line) => line.startsWith('data:'))
            .map((line) => line.slice(5).trimStart())
            .join('\n');
          if (data) {
            let message: any;
            try { message = JSON.parse(data); } catch { message = undefined; }
            if (message && message.id === id) {
              void reader.cancel().catch(() => undefined);
              return unwrap(message, id);
            }
          }
          index = buffer.indexOf('\n\n');
        }
      }
    } finally {
      clearTimeout(timer);
      try { reader.releaseLock(); } catch { /* already cancelled */ }
    }
    if (timedOut) throw new McpError(`Délai dépassé (${Math.round(timeoutMs / 1000)} s) — réponse SSE.`);
    throw new McpError('Flux SSE MCP terminé sans réponse.');
  }

  /** Best-effort session termination (some servers do not implement DELETE). */
  async close(): Promise<void> {
    if (!this.sessionId) return;
    try {
      await fetch(this.options.url, { method: 'DELETE', headers: this.headers() });
    } catch { /* server gone: nothing to clean */ }
    this.sessionId = '';
  }
}

/** Resolve one JSON-RPC message into its result, or throw its error. */
function unwrap(message: any, id: number): any {
  if (!message || typeof message !== 'object') throw new McpError('Réponse MCP invalide.');
  if (message.id !== undefined && message.id !== null && message.id !== id) {
    throw new McpError('Réponse MCP pour une autre requête.');
  }
  if (message.error) {
    const data = message.error.data ? ` (${JSON.stringify(message.error.data).slice(0, 200)})` : '';
    throw new McpError(`${message.error.message ?? 'Erreur MCP'}${data}`);
  }
  return message.result;
}
