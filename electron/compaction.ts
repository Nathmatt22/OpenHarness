import type { ChatMessage } from './providers';

/**
 * Deterministic history compaction.
 *
 * Drops the oldest whole turns until the remaining history fits a token
 * budget. It never splits an assistant tool-call message from its tool
 * results, and always keeps the last `keepLast` messages so the current task
 * stays intact.
 */

export function messageTokens(message: ChatMessage): number {
  let chars = String(message.content ?? '').length;
  for (const call of message.toolCalls ?? []) chars += call.input.length + call.name.length + 16;
  for (const result of message.toolResults ?? []) chars += result.output.length + 16;
  for (const attachment of message.attachments ?? []) chars += (attachment.text?.length ?? 0) + (attachment.data?.length ?? 0);
  return Math.ceil(chars / 4) + 8;
}

export function historyTokens(messages: ChatMessage[]): number {
  return messages.reduce((total, message) => total + messageTokens(message), 0);
}

/** A safe cut point starts a user turn and is not a tool result. */
function isTurnStart(messages: ChatMessage[], index: number): boolean {
  const message = messages[index];
  if (!message || message.role !== 'user' || message.toolResults?.length) return false;
  const previous = index > 0 ? messages[index - 1] : undefined;
  return !previous?.toolCalls?.length;
}

export function compactHistory(
  messages: ChatMessage[],
  budgetTokens: number,
  keepLast = 6
): { messages: ChatMessage[]; omitted: number } {
  if (!messages.length || budgetTokens <= 0) return { messages, omitted: 0 };
  const keep = Math.max(0, Math.min(keepLast, messages.length));
  const tail = messages.slice(messages.length - keep);
  let tokens = historyTokens(tail);
  let start = messages.length - keep;
  while (start > 0) {
    const candidate = messages[start - 1];
    const candidateTokens = messageTokens(candidate);
    if (tokens + candidateTokens > budgetTokens) {
      // Move to the nearest earlier turn start instead of splitting a pair.
      let cut = start - 1;
      while (cut > 0 && !isTurnStart(messages, cut)) cut -= 1;
      if (cut <= 0) break;
      start = cut;
      tokens = historyTokens(messages.slice(start));
      continue;
    }
    tokens += candidateTokens;
    start -= 1;
    // Never leave a tool result without its assistant tool-call message.
    if (messages[start]?.role === 'user' && messages[start]?.toolResults?.length) {
      start -= 1;
    }
  }
  const kept = messages.slice(start);
  return { messages: kept, omitted: messages.length - kept.length };
}
