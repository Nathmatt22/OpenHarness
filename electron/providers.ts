import { logEvent, logError } from './debug-log';

export type ProviderType = 'claude' | 'openai' | 'custom';
export interface ProviderInput { type: ProviderType; baseUrl?: string; apiKey?: string; model: string; }
export interface Attachment { name: string; mime: string; size: number; kind: 'image' | 'pdf' | 'text'; data?: string; text?: string; }
/** One native tool call (arguments kept as the raw JSON string). */
export interface ToolCall { id: string; name: string; input: string; }
/** One inline image attached to a tool result (screenshots, vision). */
export interface ToolImage { mime: string; data: string; }
/** One tool result fed back to the model. */
export interface ToolResult { id: string; name: string; output: string; isError?: boolean; images?: ToolImage[]; }
/** One tool exposed to the model. */
export interface ToolSpec { name: string; description: string; inputSchema: Record<string, unknown>; }

export interface ChatMessage {
  role: 'system' | 'user' | 'assistant';
  content: string;
  attachments?: Attachment[];
  /** Assistant turn: tool calls requested by the model. */
  toolCalls?: ToolCall[];
  /** User turn: results for the previous assistant tool calls. */
  toolResults?: ToolResult[];
}

/** Official provider endpoints. Users never configure these. */
const OFFICIAL_ENDPOINTS: Record<Exclude<ProviderType, 'custom'>, string> = {
  claude: 'https://api.anthropic.com/v1/messages',
  openai: 'https://api.openai.com/v1/chat/completions'
};

export function providerEndpoint(type: Exclude<ProviderType, 'custom'>): string {
  return OFFICIAL_ENDPOINTS[type];
}

/** Tokens consumed by one streamed answer (reported or estimated). */
export interface TokenUsage { input: number; output: number; total: number; estimated: boolean; }

/** Rough token count for endpoints that do not report usage (~4 chars/token). */
function estimateTokens(chars: number): number {
  return chars > 0 ? Math.max(1, Math.round(chars / 4)) : 0;
}

const DEFAULT_TIMEOUT_MS = 300_000;
const DEFAULT_MAX_TOKENS = 8192;

interface SseFrame { event: string; data: string; }

async function* sseFrames(body: ReadableStream<Uint8Array>, signal?: AbortSignal): AsyncGenerator<SseFrame> {
  const reader = body.getReader();
  const decoder = new TextDecoder();
  let buffer = '';
  while (true) {
    if (signal?.aborted) { reader.cancel().catch(() => undefined); fail('Génération interrompue.'); }
    const { value, done } = await reader.read();
    if (done) break;
    buffer += decoder.decode(value, { stream: true });
    const blocks = buffer.split(/\n\n|\r\n\r\n/);
    buffer = blocks.pop() ?? '';
    for (const block of blocks) {
      const event = /^event:\s*(.*)$/m.exec(block)?.[1]?.trim() ?? '';
      const data = block
        .split(/\r?\n/)
        .filter((line) => line.startsWith('data:'))
        .map((line) => line.slice(5).trim())
        .join('\n');
      if (data) yield { event, data };
    }
  }
}

function fail(message: string): never { throw new Error(message); }

function parseJsonInput(raw: string): unknown {
  const text = String(raw ?? '').trim();
  if (!text) return {};
  try { return JSON.parse(text); } catch { return { _raw: text }; }
}

/** Claude content blocks: images and PDFs natively, text files inline. */
function claudeContent(message: ChatMessage): unknown {
  if (!message.attachments?.length) return message.content;
  const parts: any[] = [{ type: 'text', text: message.content }];
  for (const file of message.attachments) {
    if (file.kind === 'image' && file.data) {
      parts.push({ type: 'image', source: { type: 'base64', media_type: file.mime, data: file.data } });
    } else if (file.kind === 'pdf' && file.data) {
      parts.push({ type: 'document', source: { type: 'base64', media_type: 'application/pdf', data: file.data } });
    } else if (file.text) {
      parts.push({ type: 'text', text: `Fichier joint « ${file.name} » :\n${file.text}` });
    }
  }
  return parts;
}

/** OpenAI content parts: images natively, text files inline (PDFs are flagged). */
function openAiContent(message: ChatMessage): unknown {
  if (!message.attachments?.length) return message.content;
  const parts: any[] = [{ type: 'text', text: message.content }];
  for (const file of message.attachments) {
    if (file.kind === 'image' && file.data) {
      parts.push({ type: 'image_url', image_url: { url: `data:${file.mime};base64,${file.data}` } });
    } else if (file.text) {
      parts.push({ type: 'text', text: `Fichier joint « ${file.name} » :\n${file.text}` });
    } else if (file.kind === 'pdf') {
      parts.push({ type: 'text', text: `(PDF joint « ${file.name} » : ce fournisseur ne lit pas les PDF. Demande à l’utilisateur de coller le texte si nécessaire.)` });
    }
  }
  return parts;
}

function anthropicMessages(messages: ChatMessage[]): unknown[] {
  return messages.filter((message) => message.role !== 'system').map((message) => {
    if (message.role === 'assistant') {
      const blocks: any[] = [];
      if (message.content) blocks.push({ type: 'text', text: message.content });
      for (const call of message.toolCalls ?? []) {
        blocks.push({ type: 'tool_use', id: call.id, name: call.name, input: parseJsonInput(call.input) });
      }
      return { role: 'assistant', content: blocks.length ? blocks : message.content };
    }
    if (message.toolResults?.length) {
      const blocks: any[] = message.toolResults.map((result) => ({
        type: 'tool_result',
        tool_use_id: result.id,
        content: result.images?.length
          ? [
              { type: 'text', text: result.output.slice(0, 100_000) },
              ...result.images.slice(0, 2).map((image) => ({
                type: 'image',
                source: { type: 'base64', media_type: image.mime, data: image.data }
              }))
            ]
          : result.output.slice(0, 100_000),
        ...(result.isError ? { is_error: true } : {})
      }));
      if (message.content) blocks.push({ type: 'text', text: message.content });
      return { role: 'user', content: blocks };
    }
    return { role: 'user', content: claudeContent(message) };
  });
}

function anthropicBody(model: string, messages: ChatMessage[], stream: boolean, opts: { maxTokens?: number; cache?: boolean; tools?: ToolSpec[]; think?: boolean } = {}) {
  const system = messages.find((m) => m.role === 'system')?.content;
  // Extended thinking needs a token budget strictly below max_tokens.
  const maxTokens = opts.think ? Math.max(opts.maxTokens ?? DEFAULT_MAX_TOKENS, 4096) : (opts.maxTokens ?? DEFAULT_MAX_TOKENS);
  const budget = Math.max(1024, Math.min(4096, maxTokens - 1024));
  return JSON.stringify({
    model,
    max_tokens: maxTokens,
    ...(opts.think ? { thinking: { type: 'enabled', budget_tokens: budget } } : {}),
    ...(system ? { system: [{ type: 'text', text: system, ...(opts.cache ? { cache_control: { type: 'ephemeral' } } : {}) }] } : {}),
    ...(opts.tools?.length ? {
      tools: opts.tools.map((tool) => ({
        name: tool.name,
        description: tool.description,
        input_schema: tool.inputSchema
      }))
    } : {}),
    messages: anthropicMessages(messages),
    stream
  });
}

function openAiMessages(messages: ChatMessage[]): unknown[] {
  const out: any[] = [];
  for (const message of messages) {
    if (message.role === 'system') { out.push({ role: 'system', content: message.content }); continue; }
    if (message.role === 'assistant') {
      const entry: any = { role: 'assistant', content: message.content || null };
      if (message.toolCalls?.length) {
        entry.tool_calls = message.toolCalls.map((call) => ({
          id: call.id, type: 'function', function: { name: call.name, arguments: call.input || '{}' }
        }));
      }
      out.push(entry);
      continue;
    }
    if (message.toolResults?.length) {
      const images: any[] = [];
      for (const result of message.toolResults) {
        out.push({ role: 'tool', tool_call_id: result.id, content: result.output.slice(0, 100_000) });
        for (const image of result.images ?? []) {
          images.push({ type: 'image_url', image_url: { url: `data:${image.mime};base64,${image.data}` } });
        }
      }
      // OpenAI tool messages are text-only: screenshots ride in a user turn.
      if (images.length) {
        out.push({ role: 'user', content: [{ type: 'text', text: 'Captures d’écran des outils :' }, ...images.slice(0, 2)] });
      }
      if (message.content) out.push({ role: 'user', content: message.content });
      continue;
    }
    out.push({ role: 'user', content: openAiContent(message) });
  }
  return out;
}

function openAiBody(model: string, messages: ChatMessage[], stream: boolean, opts: { maxTokens?: number; tools?: ToolSpec[]; think?: boolean } = {}, includeUsage = false) {
  // Reasoning models (o-series, gpt-5) accept an explicit effort; other models
  // would reject the parameter, so it is only sent when the name matches.
  const reasoningModel = /^(o\d|gpt-5)/i.test(model);
  return JSON.stringify({
    model,
    messages: openAiMessages(messages),
    ...(opts.maxTokens ? { max_tokens: opts.maxTokens } : {}),
    ...(opts.think && reasoningModel ? { reasoning_effort: 'medium' } : {}),
    ...(opts.tools?.length ? {
      tools: opts.tools.map((tool) => ({
        type: 'function',
        function: { name: tool.name, description: tool.description, parameters: tool.inputSchema }
      })),
      tool_choice: 'auto'
    } : {}),
    stream,
    // OpenAI only reports usage on the final stream chunk when asked to.
    ...(stream && includeUsage ? { stream_options: { include_usage: true } } : {})
  });
}

/** Prompt text of one message, used for the fallback token estimate. */
function messageText(message: ChatMessage): string {
  const texts = (message.attachments ?? []).map((file) => file.text ?? '').join('');
  return `${message.content}${texts}`;
}

function headersFor(provider: ProviderInput, stream: boolean): Record<string, string> {
  const headers: Record<string, string> = { 'content-type': 'application/json' };
  if (provider.type === 'claude') {
    headers['x-api-key'] = provider.apiKey ?? '';
    headers['anthropic-version'] = '2023-06-01';
    if (stream) headers['accept'] = 'text/event-stream';
  } else if (provider.apiKey) {
    headers.authorization = `Bearer ${provider.apiKey}`;
  }
  return headers;
}

function parsedBody(body: string): unknown {
  try { return JSON.parse(body); } catch { return body; }
}

function endpointFor(provider: ProviderInput): string {
  if (provider.type === 'claude') return providerEndpoint('claude');
  if (provider.type === 'openai') return providerEndpoint('openai');
  const base = provider.baseUrl?.replace(/\/+$/, '');
  if (!base) fail('Base URL manquante pour l’API personnalisée.');
  return `${base}/chat/completions`;
}

export async function testProvider(provider: ProviderInput): Promise<boolean> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 20000);
  const endpoint = endpointFor(provider);
  const body = provider.type === 'claude'
    ? anthropicBody(provider.model, [{ role: 'user', content: 'Reply with the single word OK' }], false)
    : openAiBody(provider.model, [{ role: 'user', content: 'Reply with the single word OK' }], false);
  const startedAt = Date.now();
  logEvent('model', 'test.request', {
    provider: provider.type, model: provider.model, endpoint, body: parsedBody(body)
  });
  try {
    const response = await fetch(endpoint, {
      method: 'POST',
      signal: controller.signal,
      headers: headersFor(provider, false),
      body
    });
    if (!response.ok) fail(`${response.status} — ${await response.text().catch(() => 'réponse illisible')}`);
    logEvent('model', 'test.response', { endpoint, status: response.status, durationMs: Date.now() - startedAt });
    return true;
  } catch (error) {
    logError('model', 'test.failed', error, { provider: provider.type, model: provider.model, endpoint, durationMs: Date.now() - startedAt });
    throw error;
  } finally {
    clearTimeout(timer);
  }
}

/** A streamed event: visible text or one complete tool call. */
export type ChatEvent =
  | { type: 'text'; text: string }
  | { type: 'thinking'; text: string }
  | { type: 'tool'; id: string; name: string; input: string };

export interface StreamOptions {
  maxTokens?: number;
  tools?: ToolSpec[];
  /** Anthropic prompt caching on the system prompt. */
  cache?: boolean;
  /** Ask the model to reason before answering (extended thinking / reasoning effort). */
  think?: boolean;
  timeoutMs?: number;
  /** Provider stop reason (`length` / `max_tokens` means the answer was cut). */
  onFinish?: (reason: string) => void;
}

/**
 * Stream one provider answer, yielding text deltas and completed tool calls.
 * Tool-calling is native for Claude and OpenAI; custom OpenAI-compatible
 * endpoints also receive tool definitions (the legacy markers remain parsed by
 * the caller, so models without tool support keep working).
 */
export async function* streamChatEvents(
  provider: ProviderInput,
  messages: ChatMessage[],
  signal: AbortSignal,
  opts: StreamOptions = {},
  onUsage?: (usage: TokenUsage) => void
): AsyncGenerator<ChatEvent> {
  const isClaude = provider.type === 'claude';
  const endpoint = endpointFor(provider);
  const body = isClaude
    ? anthropicBody(provider.model, messages, true, { maxTokens: opts.maxTokens, cache: opts.cache, tools: opts.tools, think: opts.think })
    : openAiBody(provider.model, messages, true, { maxTokens: opts.maxTokens, tools: opts.tools, think: opts.think }, provider.type === 'openai');
  const startedAt = Date.now();
  logEvent('model', 'request', {
    provider: provider.type, model: provider.model, endpoint, stream: true,
    tools: opts.tools?.map((tool) => tool.name), body: parsedBody(body)
  });

  // External cancellation and a hard timeout share one controller.
  const controller = new AbortController();
  let timedOut = false;
  const onAbort = () => controller.abort();
  if (signal.aborted) controller.abort();
  else signal.addEventListener('abort', onAbort, { once: true });
  const timer = setTimeout(() => { timedOut = true; controller.abort(); }, opts.timeoutMs ?? DEFAULT_TIMEOUT_MS);

  let response: Response;
  try {
    response = await fetch(endpoint, {
      method: 'POST',
      signal: controller.signal,
      headers: headersFor(provider, true),
      body
    });
  } catch (error) {
    clearTimeout(timer);
    signal.removeEventListener('abort', onAbort);
    const failure = timedOut ? new Error('Délai de réponse du fournisseur dépassé.') : error;
    logError('model', 'request.failed', failure, {
      provider: provider.type, model: provider.model, endpoint, messages: messages.length, durationMs: Date.now() - startedAt
    });
    throw failure;
  }
  if (!response.ok) {
    clearTimeout(timer);
    signal.removeEventListener('abort', onAbort);
    const detail = await response.text().catch(() => 'réponse illisible');
    const error = new Error(`${response.status} — ${detail}`);
    logError('model', 'http.failed', error, {
      provider: provider.type, model: provider.model, endpoint, status: response.status,
      statusText: response.statusText, body: detail, durationMs: Date.now() - startedAt
    });
    throw error;
  }
  if (!response.body) {
    clearTimeout(timer);
    signal.removeEventListener('abort', onAbort);
    const error = new Error('Le fournisseur n’a pas retourné de flux.');
    logError('model', 'stream.missing', error, {
      provider: provider.type, model: provider.model, endpoint, status: response.status
    });
    throw error;
  }

  // Anthropic reports usage at message_start (input) and message_delta
  // (output); OpenAI reports it on the last chunk. Keep the latest values.
  let input = 0;
  let output = 0;
  let reported = false;
  let outputChars = 0;
  let responseText = '';
  let finishReason = '';
  let streamError: unknown;
  const report = (estimated: boolean): TokenUsage => {
    const promptChars = messages.reduce((sum, message) => sum + messageText(message).length, 0);
    const finalInput = input || estimateTokens(promptChars);
    const finalOutput = output || estimateTokens(outputChars);
    const usage = { input: finalInput, output: finalOutput, total: finalInput + finalOutput, estimated };
    if (onUsage) onUsage(usage);
    return usage;
  };

  // Accumulators: Anthropic blocks by index, OpenAI tool calls by index.
  const anthropicTools = new Map<number, { id: string; name: string; json: string }>();
  const openAiTools = new Map<number, { id: string; name: string; json: string }>();
  const emitTools = function* (): Generator<ChatEvent> {
    if (isClaude) {
      for (const [index, tool] of [...anthropicTools.entries()].sort((a, b) => a[0] - b[0])) {
        if (tool.name) yield { type: 'tool', id: tool.id || `tool_${tool.name}_${index}`, name: tool.name, input: tool.json || '{}' };
      }
      anthropicTools.clear();
    } else {
      for (const [index, tool] of [...openAiTools.entries()].sort((a, b) => a[0] - b[0])) {
        if (tool.name) yield { type: 'tool', id: tool.id || `tool_${tool.name}_${index}`, name: tool.name, input: tool.json || '{}' };
      }
      openAiTools.clear();
    }
  };

  try {
    for await (const frame of sseFrames(response.body, controller.signal)) {
      if (frame.data === '[DONE]') {
        yield* emitTools();
        return;
      }
      try {
        const parsed = JSON.parse(frame.data);
        if (isClaude) {
          const usage = parsed.type === 'message_start' ? parsed.message?.usage
            : parsed.type === 'message_delta' ? parsed.usage : undefined;
          if (usage) {
            if (typeof usage.input_tokens === 'number' && usage.input_tokens) {
              input = usage.input_tokens
                + (usage.cache_creation_input_tokens ?? 0)
                + (usage.cache_read_input_tokens ?? 0);
            }
            if (typeof usage.output_tokens === 'number') output = usage.output_tokens;
            reported = true;
          }
          if (parsed.type === 'message_delta' && typeof parsed.delta?.stop_reason === 'string') {
            finishReason = parsed.delta.stop_reason;
          }
          if (parsed.type === 'content_block_start' && parsed.content_block?.type === 'tool_use') {
            anthropicTools.set(Number(parsed.index) || 0, {
              id: String(parsed.content_block.id || ''),
              name: String(parsed.content_block.name || ''),
              json: ''
            });
          }
          if (parsed.type === 'content_block_delta' && parsed.delta?.type === 'input_json_delta') {
            const tool = anthropicTools.get(Number(parsed.index) || 0);
            if (tool) tool.json += String(parsed.delta.partial_json ?? '');
          }
          if (parsed.type === 'content_block_delta' && parsed.delta?.type === 'thinking_delta'
            && typeof parsed.delta.thinking === 'string' && parsed.delta.thinking) {
            yield { type: 'thinking', text: parsed.delta.thinking };
          }
          if (parsed.type === 'content_block_delta' && typeof parsed.delta?.text === 'string' && parsed.delta.text) {
            outputChars += parsed.delta.text.length;
            responseText += parsed.delta.text;
            yield { type: 'text', text: parsed.delta.text };
          }
        } else {
          if (parsed.usage) {
            if (typeof parsed.usage.prompt_tokens === 'number') input = parsed.usage.prompt_tokens;
            if (typeof parsed.usage.completion_tokens === 'number') output = parsed.usage.completion_tokens;
            reported = true;
          }
          if (typeof parsed.choices?.[0]?.finish_reason === 'string' && parsed.choices[0].finish_reason) {
            finishReason = parsed.choices[0].finish_reason;
          }
          const calls = parsed.choices?.[0]?.delta?.tool_calls;
          if (Array.isArray(calls)) {
            for (const call of calls) {
              const index = Number(call.index) || 0;
              const current = openAiTools.get(index) ?? { id: '', name: '', json: '' };
              if (call.id) current.id = String(call.id);
              if (call.function?.name) current.name += String(call.function.name);
              if (call.function?.arguments) current.json += String(call.function.arguments);
              openAiTools.set(index, current);
            }
          }
          // OpenAI-compatible providers (DeepSeek, Qwen, …) stream reasoning
          // in `reasoning_content`; OpenAI reasoning models may also send it.
          const reasoning = parsed.choices?.[0]?.delta?.reasoning_content
            ?? parsed.choices?.[0]?.delta?.reasoning;
          if (typeof reasoning === 'string' && reasoning) {
            yield { type: 'thinking', text: reasoning };
          }
          const text = parsed.choices?.[0]?.delta?.content;
          if (typeof text === 'string' && text) {
            outputChars += text.length;
            responseText += text;
            yield { type: 'text', text };
          }
        }
        if (parsed.error?.message) fail(String(parsed.error.message));
      } catch (e) {
        if (e instanceof TypeError) throw e;
      }
    }
    yield* emitTools();
  } catch (error) {
    streamError = error;
    if (timedOut && error instanceof Error && !/délai/i.test(error.message)) {
      streamError = new Error('Délai de réponse du fournisseur dépassé.');
    }
    throw streamError;
  } finally {
    clearTimeout(timer);
    signal.removeEventListener('abort', onAbort);
    try { if (finishReason && !streamError) opts.onFinish?.(finishReason); } catch { /* listener must not break streaming */ }
    // Always hand back a number, flagged when part of it had to be estimated.
    const usage = report(!reported || !input || !output);
    if (streamError !== undefined) {
      logError('model', 'response.failed', streamError, {
        provider: provider.type, model: provider.model, endpoint, status: response.status,
        durationMs: Date.now() - startedAt, usage, output: responseText
      });
    } else {
      logEvent('model', 'response', {
        provider: provider.type, model: provider.model, endpoint, status: response.status,
        durationMs: Date.now() - startedAt, usage, output: responseText
      });
    }
  }
}

/** Text-only compatibility wrapper used by titles, missions and older callers. */
export async function* streamChat(
  provider: ProviderInput,
  messages: ChatMessage[],
  signal: AbortSignal,
  onUsage?: (usage: TokenUsage) => void,
  opts: StreamOptions = {}
): AsyncGenerator<string> {
  for await (const event of streamChatEvents(provider, messages, signal, opts, onUsage)) {
    if (event.type === 'text') yield event.text;
  }
}

export const DEFAULT_TIMEOUT = DEFAULT_TIMEOUT_MS;
