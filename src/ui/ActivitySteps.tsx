import { useState } from 'react';
import { PapIcon } from './icons';
import { parseToolResults, type StepKind } from '../../shared/tool-results';
import type { AgentStep } from './types';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';
import { api, type Agent } from './types';

const ICONS: Record<StepKind, string> = {
  thinking: 'sparkles',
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
        {expandable && <span className="activity-step-toggle">{open ? t('step.hide') : t('step.details')}</span>}
      </button>
      {open && expandable && (
        <pre className="activity-step-body">{text.length > 12000 ? `${text.slice(0, 12000)}\n…` : text}</pre>
      )}
    </div>
  );
}
