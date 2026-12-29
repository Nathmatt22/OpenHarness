import { useState } from 'react';
import { PapIcon } from './icons';
import { parseToolResults, type StepKind } from '../../shared/tool-results';
import type { AgentStep } from './types';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';
import { api, type Agent } from './types';

const ICONS: Record<StepKind, string> = {
  context: 'search',
  waiting: 'layers',
  thinking: 'sparkles',
  writing: 'edit',
  web: 'globe',
  mcp: 'workflow',
  skill: 'layers',
  file: 'search',
  write: 'edit',
  create: 'plus',
  delete: 'shield',
  run: 'code',
  vm: 'monitor',
  other: 'workflow'
};

/** One live activity badge: pulsing dot + localized label. */
export function ActivityBadge({ activity, agent, t }: { activity: Activity; agent?: Agent; t: TFunction }) {
  return (
    <span className={`activity-badge ${activity}`}>
      <span className="pulse" />
      {agent && <PapIcon name={agent.icon || 'sparkles'} size={11} />}
      <span className="label">
        {t(`act.${activity}`, { agent: agent?.name ?? '' })}
      </span>
    </span>
  );
}

/**
 * Live turn status: shows what the agent is really doing now (context,
 * waiting, reasoning, writing, tool call…) and unfolds, on click, the full
 * timeline of the steps it actually went through, with durations.
 */
export function TurnStatus({ activity, agent, steps, t }: {
  activity?: { agentId?: string; activity: Activity };
  agent?: Agent;
  steps: AgentStep[];
  t: TFunction;
}) {
  const [open, setOpen] = useState(false);
  if (!activity && !steps.length) return null;
  const last = steps[steps.length - 1];
  const label = activity
    ? t(`act.${activity.activity}`, { agent: agent?.name ?? '' })
    : last ? t(`step.${last.kind}`) : '';
  return (
    <div className="turn-status">
      <button
        type="button"
        className={`activity-badge ${activity?.activity ?? 'queued'} turn-status-toggle`}
        onClick={() => setOpen((value) => !value)}
        aria-expanded={open}
        title={t('step.timeline')}
      >
        <span className="pulse" />
        {agent && <PapIcon name={agent.icon || 'sparkles'} size={11} />}
        <span className="label">{label}</span>
        <span className="turn-status-caret" aria-hidden="true">{open ? '▴' : '▾'}</span>
      </button>
      {open && <ActivitySteps steps={steps} live t={t} />}
    </div>
  );
}

/** Turn one stored tool-results message into finished steps for the history. */
export function stepsFromToolMessage(messageId: string, content: string): AgentStep[] {
  return parseToolResults(content).map((entry, index) => ({
    id: `${messageId}-${index}`,
    kind: entry.kind,
    detail: entry.detail,
    text: entry.body,
    status: entry.ok ? 'done' : 'failed'
  }));
}

/** Short duration or start time for one step (only when really observed). */
export function stepTiming(step: AgentStep): string {
  if (!step.startedAt) return '';
  if (step.status === 'running') {
    return new Date(step.startedAt).toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  }
  if (!step.endedAt) return '';
  const ms = Math.max(0, step.endedAt - step.startedAt);
  if (ms < 1000) return `${Math.round(ms)} ms`;
  return `${(ms / 1000).toFixed(ms < 10000 ? 1 : 0)} s`;
}

/**
 * Claude-style activity list: one compact row per step of the turn, expandable
 * to what the agent actually received (page text, file content, tool output).
 * The raw payload never lands in the transcript as a user message.
 */
export function ActivitySteps({ steps, t, live, label }: { steps: AgentStep[]; t: TFunction; live?: boolean; label?: string }) {
  if (!steps.length) return null;
  return (
    <div className="activity-inline">
      {label && <div className="activity-inline-label">{label}</div>}
      <div className={`activity-card ${live ? 'live' : ''}`}>
        {steps.map((step) => <ActivityRow key={step.id} step={step} t={t} />)}
      </div>
    </div>
  );
}

function ActivityRow({ step, t }: { step: AgentStep; t: TFunction }) {
  const [open, setOpen] = useState(false);
  const text = (step.text ?? '').trim();
  const expandable = text.length > 0;
  const timing = stepTiming(step);
  return (
    <div className={`activity-step ${step.status} ${expandable ? 'expandable' : ''}`}>
      <button
        type="button"
        className="activity-step-head"
        onClick={() => { if (expandable) setOpen((value) => !value); }}
        aria-expanded={expandable ? open : undefined}
      >
        {step.status === 'running'
          ? <span className="pulse" />
          : <PapIcon name={ICONS[step.kind] ?? 'sparkles'} size={12} />}
        <span className="activity-step-label">{t(`step.${step.kind}`)}</span>
        {step.detail && (/^https?:\/\//i.test(step.detail) && step.kind === 'web' ? (
          <span
            className="activity-step-detail step-link"
            role="link"
            tabIndex={0}
            title={`${step.detail} — ${t('step.openPage')}`}
            onClick={(e) => { e.stopPropagation(); void api()('link:open', { url: step.detail! }); }}
            onKeyDown={(e) => { if (e.key === 'Enter') { e.stopPropagation(); void api()('link:open', { url: step.detail! }); } }}
          >
            {step.detail} ↗
          </span>
        ) : (
          <span className="activity-step-detail" title={step.detail}>{step.detail}</span>
        ))}
        {step.status === 'failed' && <span className="activity-step-failed">{t('step.failed')}</span>}
        {timing && <span className="activity-step-time">{timing}</span>}
        {expandable && <span className="activity-step-toggle">{open ? t('step.hide') : t('step.details')}</span>}
      </button>
      {open && expandable && (
        <pre className="activity-step-body">{text.length > 12000 ? `${text.slice(0, 12000)}\n…` : text}</pre>
      )}
    </div>
  );
}
