import { describe, it, expect } from 'vitest';
import { compactHistory, historyTokens, messageTokens } from './compaction';
import type { ChatMessage } from './providers';

const user = (content: string): ChatMessage => ({ role: 'user', content });
const assistant = (content: string): ChatMessage => ({ role: 'assistant', content });
const call = (id: string): ChatMessage => ({
  role: 'assistant', content: '',
  toolCalls: [{ id, name: 'read_file', input: '{"path":"a.ts"}' }]
});
const result = (id: string): ChatMessage => ({
  role: 'user', content: '',
  toolResults: [{ id, name: 'read_file', output: 'x'.repeat(400) }]
});

describe('history compaction', () => {
  it('keeps everything when it already fits', () => {
    const messages = [user('bonjour'), assistant('salut')];
    expect(compactHistory(messages, 10_000)).toEqual({ messages, omitted: 0 });
  });

  it('drops the oldest turns to respect the budget', () => {
    const messages = [
      user('vieux tour '.repeat(500)), assistant('réponse '.repeat(500)),
      user('récent'), assistant('ok')
    ];
    const compacted = compactHistory(messages, 400, 2);
    expect(compacted.omitted).toBeGreaterThan(0);
    expect(compacted.messages.at(-1)?.content).toBe('ok');
    expect(historyTokens(compacted.messages)).toBeLessThanOrEqual(400 + messageTokens(messages[2]) + messageTokens(messages[3]));
  });

  it('never exceeds the budget when only the kept tail fits', () => {
    const messages = [
      user('a'.repeat(200)), assistant('b'.repeat(200)),
      user('c'.repeat(200)), assistant('d'.repeat(200))
    ];
    const budget = messageTokens(messages[3]) + 10;
    const compacted = compactHistory(messages, budget, 1);
    expect(historyTokens(compacted.messages)).toBeLessThanOrEqual(budget);
    expect(compacted.omitted).toBeGreaterThan(0);
  });

  it('never separates a tool call from its result', () => {
    const messages = [
      user('ancien '.repeat(300)), assistant('x '.repeat(300)),
      user('nouveau'), call('t1'), result('t1'), assistant('fini')
    ];
    const compacted = compactHistory(messages, 300, 2);
    const hasCall = compacted.messages.some((message) => message.toolCalls?.length);
    const hasResult = compacted.messages.some((message) => message.toolResults?.length);
    expect(hasCall).toBe(hasResult);
  });
});
