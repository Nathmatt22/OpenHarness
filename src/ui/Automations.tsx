import { useEffect, useState } from 'react';
import { PapIcon } from './icons';
import { api, type Agent, type Automation, type AutomationRun, type Connection } from './types';

/** Automations page: scheduled agents with full chat capabilities. */
export function AutomationsPage({ agents, connections, t }: {
  agents: Agent[]; connections: Connection[]; t: (key: string, vars?: Record<string, string | number>) => string;
}) {
  const [items, setItems] = useState<Automation[]>([]);
  const [selected, setSelected] = useState('');
  const [runs, setRuns] = useState<AutomationRun[]>([]);
  const [expanded, setExpanded] = useState('');
  const [title, setTitle] = useState('');
  const [prompt, setPrompt] = useState('');
  const [agentId, setAgentId] = useState('');
  const [connectionId, setConnectionId] = useState('');
  const [projectPath, setProjectPath] = useState('');
  const [kind, setKind] = useState<'daily' | 'interval' | 'hourly'>('daily');
  const [value, setValue] = useState('09:00');
  const [notify, setNotify] = useState(true);
  const [enabled, setEnabled] = useState(true);
  const [notice, setNotice] = useState('');

  const load = async () => {
    try {
      const list = await api()('automations:list');
      setItems(list);
      if (!selected && list.length) select(list[0]);
    } catch (error) { setNotice(String(error instanceof Error ? error.message : error)); }
  };

  const select = (automation: Automation) => {
    setSelected(automation.id);
    setTitle(automation.title);
    setPrompt(automation.prompt);
    setAgentId(automation.agent_id || '');
    setConnectionId(automation.connection_id || '');
    setProjectPath(automation.project_path || '');
    setKind(automation.schedule_kind);
    setValue(automation.schedule_value);
    setNotify(automation.notify === 1);
    setEnabled(automation.enabled === 1);
    void api()('automations:runs', { automationId: automation.id }).then(setRuns).catch(() => setRuns([]));
  };

  useEffect(() => { void load(); }, []);

  const save = async () => {
    setNotice('');
    try {
      const result = await api()('automations:save', {
        id: selected || undefined, title, prompt, agentId: agentId || undefined,
        connectionId: connectionId || undefined, projectPath: projectPath || undefined,
        scheduleKind: kind, scheduleValue: value, notify, enabled
      });
      setSelected(result.id);
      await load();
      setNotice(t('auto.saved'));
    } catch (error) { setNotice(String(error instanceof Error ? error.message : error)); }
  };

  const remove = async (id: string) => {
    await api()('automations:delete', { id });
    setSelected('');
    setRuns([]);
    await load();
  };

  const runNow = async (id: string) => {
    await api()('automations:run', { id });
    setNotice(t('auto.started'));
  };

  const current = items.find((item) => item.id === selected);
  const newAutomation = () => {
    setSelected(''); setTitle(''); setPrompt(''); setAgentId(''); setConnectionId('');
    setProjectPath(''); setKind('daily'); setValue('09:00'); setNotify(true); setEnabled(true); setRuns([]);
  };

  return (
    <div className="page automations-page" style={{ padding: 20, display: 'grid', gridTemplateColumns: '280px 1fr', gap: 16 }}>
      <div>
        <div className="form-actions" style={{ marginBottom: 8 }}>
          <button type="button" className="btn btn-primary" onClick={newAutomation}>{t('auto.new')}</button>
        </div>
        {!items.length && <p className="card-sub">{t('auto.empty')}</p>}
        {items.map((item) => (
          <button key={item.id} type="button" className={`connection-row ${item.id === selected ? 'selected' : ''}`}
            style={{ width: '100%', textAlign: 'left' }} onClick={() => select(item)}>
            <div className="meta">
              <div className="name">{item.title}</div>
              <div className="sub">
                {item.schedule_kind === 'daily' ? t('auto.daily', { time: item.schedule_value })
                  : item.schedule_kind === 'hourly' ? t('auto.hourly')
                  : t('auto.interval', { minutes: item.schedule_value })}
                {item.enabled ? '' : ` · ${t('auto.disabled')}`}
              </div>
            </div>
          </button>
        ))}
      </div>

      <div className="card">
        <h2>{selected ? title || t('auto.title') : t('auto.new')}</h2>
        <p className="card-sub">{t('auto.sub')}</p>
        <div className="form">
          <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('auto.name')}
            <input className="field" value={title} onChange={(e) => setTitle(e.target.value)} />
          </label>
          <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('auto.prompt')}
            <textarea className="field" rows={5} value={prompt} onChange={(e) => setPrompt(e.target.value)} />
          </label>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
            <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('auto.agent')}
              <select className="field" value={agentId} onChange={(e) => setAgentId(e.target.value)}>
                <option value="">{t('auto.agentDefault')}</option>
                {agents.map((agent) => <option key={agent.id} value={agent.id}>{agent.name}</option>)}
              </select>
            </label>
            <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('auto.connection')}
              <select className="field" value={connectionId} onChange={(e) => setConnectionId(e.target.value)}>
                <option value="">{t('auto.agentDefault')}</option>
                {connections.map((connection) => <option key={connection.id} value={connection.id}>{connection.name}</option>)}
              </select>
            </label>
          </div>
          <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('auto.project')}
            <input className="field" value={projectPath} onChange={(e) => setProjectPath(e.target.value)} placeholder={t('auto.projectHint')} />
          </label>
          <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
            <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{t('auto.frequency')}
              <select className="field" value={kind} onChange={(e) => {
                const next = e.target.value as 'daily' | 'interval' | 'hourly';
                setKind(next);
                setValue(next === 'daily' ? '09:00' : next === 'interval' ? '60' : '');
              }}>
                <option value="daily">{t('auto.kindDaily')}</option>
                <option value="interval">{t('auto.kindInterval')}</option>
                <option value="hourly">{t('auto.kindHourly')}</option>
              </select>
            </label>
            {kind !== 'hourly' && (
              <label style={{ display: 'grid', gap: 6, fontSize: 12 }}>{kind === 'daily' ? t('auto.time') : t('auto.minutes')}
                <input className="field" value={value} onChange={(e) => setValue(e.target.value)} placeholder={kind === 'daily' ? '09:00' : '60'} />
              </label>
            )}
          </div>
          <label className="check-item"><input type="checkbox" checked={notify} onChange={(e) => setNotify(e.target.checked)} />{t('auto.notify')}</label>
          <label className="check-item"><input type="checkbox" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} />{t('auto.enabled')}</label>
          <div className="form-actions">
            <button type="button" className="btn btn-primary" onClick={() => { void save(); }}>{t('auto.save')}</button>
            {selected && <button type="button" className="btn" onClick={() => { void runNow(selected); }}>{t('auto.run')}</button>}
            {selected && <button type="button" className="btn" onClick={() => { void remove(selected); }}>{t('auto.delete')}</button>}
          </div>
          {notice && <p className="card-sub">{notice}</p>}
        </div>

        {current && (
          <div style={{ marginTop: 18 }}>
            <h3 style={{ marginBottom: 6 }}>{t('auto.history')}</h3>
            <p className="card-sub">{t('auto.historyHint')}</p>
            {!runs.length && <p className="card-sub">{t('auto.noRuns')}</p>}
            {runs.map((run) => {
              const message = run.message || '';
              const open = expanded === run.id;
              return (
                <div key={run.id} className="connection-row" style={{ alignItems: 'flex-start' }}>
                  <div className="meta" style={{ flex: 1, minWidth: 0 }}>
                    <div className="name">
                      <PapIcon name="sparkles" size={12} /> {new Date(run.started_at).toLocaleString()}
                      <span className={`status-chip ${run.status === 'done' ? 'ok' : ''}`}>{run.status}</span>
                    </div>
                    <div className="sub" style={{ whiteSpace: open ? 'pre-wrap' : 'normal' }}>
                      {message ? (open ? message : `${message.slice(0, 85)}${message.length > 85 ? '…' : ''}`) : t('auto.noMessage')}
                    </div>
                    {message.length > 85 && (
                      <button type="button" className="text-btn" onClick={() => setExpanded(open ? '' : run.id)}>
                        {open ? t('auto.collapse') : t('auto.expand')}
                      </button>
                    )}
                  </div>
                </div>
              );
            })}
          </div>
        )}
      </div>
    </div>
  );
}
