import { useState } from 'react';
import { AgentAvatar } from './components';
import { PapIcon } from './icons';
import { api, type Agent } from './types';
import type { TFunction } from './i18n';

/** Icons offered for a custom agent, all present in the icon set. */
const AGENT_ICONS = ['sparkles', 'code', 'search', 'globe', 'edit', 'shield', 'layers', 'chart', 'workflow', 'users', 'check', 'monitor'];

type Draft = { name: string; description: string; instructions: string; icon: string };
const BLANK: Draft = { name: '', description: '', instructions: '', icon: 'sparkles' };

export function AgentsPage({ agents, refresh, t }: { agents: Agent[]; refresh: () => Promise<void>; t: TFunction }) {
  const custom = agents.filter((a) => a.custom === 1);
  const [editing, setEditing] = useState<string | 'new' | null>(null);
  const [form, setForm] = useState<Draft>(BLANK);
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);
  const [confirmId, setConfirmId] = useState('');

  const startNew = () => { setForm(BLANK); setError(''); setEditing('new'); };
  const startEdit = (agent: Agent) => {
    setForm({
      name: agent.name,
      description: agent.description ?? '',
      instructions: agent.instructions ?? '',
      icon: agent.icon || 'sparkles'
    });
    setError('');
    setEditing(agent.id);
  };

  const save = async () => {
    if (!form.name.trim() || !form.instructions.trim()) { setError(t('agents.required')); return; }
    setBusy(true);
    try {
      await api()('agent:save', {
        id: editing === 'new' || editing === null ? undefined : editing,
        name: form.name,
        description: form.description,
        instructions: form.instructions,
        icon: form.icon
      });
      await refresh();
      setEditing(null);
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    } finally {
      setBusy(false);
    }
  };

  const remove = async (id: string) => {
    setBusy(true);
    try {
      await api()('agent:delete', { id });
      setConfirmId('');
      await refresh();
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="agents-page">
      <div className="agents-head">
        <div>
          <p className="agents-lede">{t('agents.lede')}</p>
        </div>
        <button className="btn btn-primary" onClick={startNew}>
          <PapIcon name="plus" size={14} /> {t('agents.new')}
        </button>
      </div>

      {editing !== null && (
        <section className="card agent-editor">
          <h2>{editing === 'new' ? t('agents.new') : t('agents.edit')}</h2>
          <div className="form">
            <div className="form-row">
              <label>{t('agents.name')}
                <input
                  className="field"
                  autoFocus
                  value={form.name}
                  onChange={(e) => setForm({ ...form, name: e.target.value })}
                  placeholder="Architecte"
                />
              </label>
              <label>{t('agents.description')}
                <input
                  className="field"
                  value={form.description}
                  onChange={(e) => setForm({ ...form, description: e.target.value })}
                  placeholder={t('agents.descriptionHint')}
                />
              </label>
            </div>
            <div className="agent-icon-picker">
              <span className="field-label">{t('agents.icon')}</span>
              {AGENT_ICONS.map((icon) => (
                <button
                  key={icon}
                  type="button"
                  className={`agent-icon-choice ${form.icon === icon ? 'active' : ''}`}
                  title={icon}
                  aria-label={icon}
                  aria-pressed={form.icon === icon}
                  onClick={() => setForm({ ...form, icon })}
                >
                  <PapIcon name={icon} size={16} />
                </button>
              ))}
            </div>
            <label>{t('agents.instructions')}
              <textarea
                className="field"
                rows={6}
                value={form.instructions}
                onChange={(e) => setForm({ ...form, instructions: e.target.value })}
                placeholder={t('agents.instructionsHint')}
              />
            </label>
            {error && <div className="notice error">{error}</div>}
            <div className="form-actions">
              <button className="btn btn-primary" disabled={busy} onClick={() => { void save(); }}>
                {t('set.save')}
              </button>
              <button className="btn btn-ghost" onClick={() => setEditing(null)}>{t('set.cancel')}</button>
            </div>
          </div>
        </section>
      )}

      {custom.length === 0 && editing === null ? (
        <div className="agents-empty">
          <PapIcon name="sparkles" size={26} />
          <h3>{t('agents.empty')}</h3>
          <p>{t('agents.emptyHint')}</p>
          <button className="btn btn-ghost" onClick={startNew}>
            <PapIcon name="plus" size={14} /> {t('agents.new')}
          </button>
        </div>
      ) : (
        <div className="agents-grid">
          {custom.map((agent, index) => (
            <article className="agent-card" key={agent.id}>
              <header>
                <AgentAvatar name={agent.name} index={index} size={34} />
                <div className="agent-card-title">
                  <h3>{agent.name}</h3>
                  <span className="agent-card-icon"><PapIcon name={agent.icon || 'sparkles'} size={12} /> {agent.description || t('agents.noDescription')}</span>
                </div>
              </header>
              <p className="agent-card-instructions">{agent.instructions}</p>
              <footer>
                {confirmId === agent.id ? (
                  <div className="agent-confirm">
                    <span>{t('agents.deleteConfirm')}</span>
                    <button className="text-btn danger" disabled={busy} onClick={() => { void remove(agent.id); }}>{t('set.delete')}</button>
                    <button className="text-btn" onClick={() => setConfirmId('')}>{t('set.cancel')}</button>
                  </div>
                ) : (
                  <>
                    <button className="btn btn-ghost btn-small" onClick={() => startEdit(agent)}>
                      <PapIcon name="edit" size={13} /> {t('agents.edit')}
                    </button>
                    <button className="text-btn danger" onClick={() => setConfirmId(agent.id)}>{t('set.delete')}</button>
                  </>
                )}
              </footer>
            </article>
          ))}
        </div>
      )}

      {error && editing === null && <div className="notice error">{error}</div>}
    </div>
  );
}
