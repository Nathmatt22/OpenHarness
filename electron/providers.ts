export type ProviderType = 'claude' | 'openai' | 'custom';
export interface ProviderInput { type: ProviderType; baseUrl?: string; apiKey?: string; model: string; }
export interface Attachment { name: string; mime: string; size: number; kind: 'image' | 'pdf' | 'text'; data?: string; text?: string; }
export interface ChatMessage { role: 'system' | 'user' | 'assistant'; content: string; attachments?: Attachment[]; }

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

const DEFAULT_TIMEOUT_MS = 120000;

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

function anthropicBody(model: string, messages: ChatMessage[], stream: boolean) {
  return JSON.stringify({
    model,
    max_tokens: 4096,
    system: messages.find((m) => m.role === 'system')?.content,
    messages: messages.filter((m) => m.role !== 'system').map((m) => ({ role: m.role, content: claudeContent(m) })),
    stream
  });
}

function openAiBody(model: string, messages: ChatMessage[], stream: boolean, includeUsage = false) {
  return JSON.stringify({
    model,
    messages: messages.map((m) => m.role === 'system' ? m : { role: m.role, content: openAiContent(m) }),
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
  try {
    const response = await fetch(endpointFor(provider), {
      method: 'POST',
      signal: controller.signal,
      headers: headersFor(provider, false),
      body: provider.type === 'claude'
        ? anthropicBody(provider.model, [{ role: 'user', content: 'Reply with the single word OK' }], false)
        : openAiBody(provider.model, [{ role: 'user', content: 'Reply with the single word OK' }], false)
    });
    if (!response.ok) fail(`${response.status} — ${await response.text().catch(() => 'réponse illisible')}`);
    return true;
  } finally {
    clearTimeout(timer);
  }
}

export async function* streamChat(
  provider: ProviderInput,
  messages: ChatMessage[],
  signal: AbortSignal,
  onUsage?: (usage: TokenUsage) => void
): AsyncGenerator<string> {
  const isClaude = provider.type === 'claude';
  const response = await fetch(endpointFor(provider), {
    method: 'POST',
    signal,
    headers: headersFor(provider, true),
    body: isClaude
      ? anthropicBody(provider.model, messages, true)
      : openAiBody(provider.model, messages, true, provider.type === 'openai')
  });
  if (!response.ok) fail(`${response.status} — ${await response.text().catch(() => 'réponse illisible')}`);
  if (!response.body) fail('Le fournisseur n’a pas retourné de flux.');

  // Anthropic reports usage at message_start (input) and message_delta
  // (output); OpenAI reports it on the last chunk. Keep the latest values.
  let input = 0;
  let output = 0;
  let reported = false;
  let outputChars = 0;
  const report = (estimated: boolean) => {
    if (!onUsage) return;
    const promptChars = messages.reduce((sum, message) => sum + messageText(message).length, 0);
    const finalInput = input || estimateTokens(promptChars);
    const finalOutput = output || estimateTokens(outputChars);
    onUsage({ input: finalInput, output: finalOutput, total: finalInput + finalOutput, estimated });
  };
  try {
    for await (const frame of sseFrames(response.body, signal)) {
      if (frame.data === '[DONE]') return;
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
        } else if (parsed.usage) {
          if (typeof parsed.usage.prompt_tokens === 'number') input = parsed.usage.prompt_tokens;
          if (typeof parsed.usage.completion_tokens === 'number') output = parsed.usage.completion_tokens;
          reported = true;
        }
        const text = isClaude
          ? (parsed.type === 'content_block_delta' ? parsed.delta?.text : undefined)
          : parsed.choices?.[0]?.delta?.content;
        if (typeof text === 'string' && text) {
          outputChars += text.length;
          yield text;
        }
        if (parsed.error?.message) fail(String(parsed.error.message));
      } catch (e) {
        if (e instanceof TypeError) throw e;
      }
    }
  } finally {
    // Always hand back a number, flagged when part of it had to be estimated.
    report(!reported || !input || !output);
  }
}

export const DEFAULT_TIMEOUT = DEFAULT_TIMEOUT_MS;
