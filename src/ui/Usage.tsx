import { PapIcon } from './icons';
import type { ChatMessage } from './types';
import type { TFunction } from './i18n';

const lang = () => (document.documentElement.lang === 'en' ? 'en' : 'fr');
const numberFormat = () => new Intl.NumberFormat(lang());

/** Compact duration: "840 ms", "3,2 s", "2 min 5 s". */
function formatDuration(ms: number): string {
  if (ms < 1000) return `${Math.round(ms)} ms`;
  const seconds = ms / 1000;
  if (seconds < 60) return `${new Intl.NumberFormat(lang(), { maximumFractionDigits: 1 }).format(seconds)} s`;
  const minutes = Math.floor(seconds / 60);
  const rest = Math.round(seconds % 60);
  return `${minutes} min ${rest} s`;
}

/** Tokens and generation time under one assistant answer. */
export function UsageNote({ message, t }: { message: ChatMessage; t: TFunction }) {
  const input = message.input_tokens ?? 0;
  const output = message.output_tokens ?? 0;
  const total = input + output;
  if (!total) return null;
  return (
    <div
      className="usage-note"
      title={t('usage.breakdown', {
        input: numberFormat().format(input),
        output: numberFormat().format(output)
      })}
    >
      <PapIcon name="sparkles" size={10} />
      <span>{t('usage.tokens', { count: numberFormat().format(total) })}</span>
      {message.duration_ms ? <span>· {formatDuration(message.duration_ms)}</span> : null}
      {message.tokens_estimated ? <span className="usage-estimated">{t('usage.estimated')}</span> : null}
    </div>
  );
}

/** Whole-thread totals, shown above the transcript. */
export function ConversationUsage({ messages, t }: { messages: ChatMessage[]; t: TFunction }) {
  const answers = messages.filter((m) => m.role === 'assistant');
  const tokens = answers.reduce((sum, m) => sum + (m.input_tokens ?? 0) + (m.output_tokens ?? 0), 0);
  const duration = answers.reduce((sum, m) => sum + (m.duration_ms ?? 0), 0);
  if (!tokens) return null;
  return (
    <div className="usage-summary">
      {t('usage.conversation', {
        tokens: numberFormat().format(tokens),
        duration: formatDuration(duration)
      })}
    </div>
  );
}
