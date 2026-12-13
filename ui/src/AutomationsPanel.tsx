import { useCallback, useEffect, useState } from 'react';
import {
  automationsDelete,
  automationsList,
  automationsRun,
  automationsRuns,
  automationsSave,
  pickProjectFolder
} from './api';
import type {
  Agent,
  Automation,
  AutomationRun,
  Connection,
  ScheduleKind
} from './types';
import { basename, formatDateTime, messageOf } from './panel-utils';

interface AutomationsPanelProps {
  agents: Agent[];
  connections: Connection[];
}

/** Scheduled agent runs: create, enable, run now, read the history. */
export default function AutomationsPanel({ agents, connections }: AutomationsPanelProps) {
  const [automations, setAutomations] = useState<Automation[]>([]);
  const [runs, setRuns] = useState<Record<string, AutomationRun[]>>({});
  const [openRuns, setOpenRuns] = useState<string | null>(null);

  const [title, setTitle] = useState('');
  const [prompt, setPrompt] = useState('');
  const [agentId, setAgentId] = useState(agents[0]?.id ?? 'assistant');
  const [connectionId, setConnectionId] = useState(connections[0]?.id ?? '');
  const [projectPath, setProjectPath] = useState<string | null>(null);
  const [kind, setKind] = useState<ScheduleKind>('daily');
  const [value, setValue] = useState('09:00');

  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async () => {
    try {
      setAutomations(await automationsList());
    } catch (caught) {
      setError(messageOf(caught));
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const showRuns = async (id: string) => {
    if (openRuns === id) {
      setOpenRuns(null);
      return;
    }
    try {
      const history = await automationsRuns(id);
      setRuns((previous) => ({ ...previous, [id]: history }));
      setOpenRuns(id);
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const chooseFolder = async () => {
    try {
      setProjectPath(await pickProjectFolder());
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const create = async () => {
    setBusy(true);
    setError(null);
    try {
      const saved = await automationsSave({
        title: title.trim(),
        prompt: prompt.trim(),
        agentId,
        connectionId,
        projectPath,
        schedule: { kind, value: kind === 'hourly' ? undefined : kind === 'daily' ? value : Number(value) || 60 },
        enabled: true
      });
      setAutomations((previous) => [...previous, saved]);
      setTitle('');
      setPrompt('');
      setProjectPath(null);
    } catch (caught) {
      setError(messageOf(caught));
    } finally {
      setBusy(false);
    }
  };

  const toggle = async (automation: Automation) => {
    try {
      const saved = await automationsSave({
        id: automation.id,
        title: automation.title,
        prompt: automation.prompt,
        agentId: automation.agentId,
        connectionId: automation.connectionId,
        projectPath: automation.projectPath,
        schedule: automation.schedule,
        enabled: !automation.enabled
      });
      setAutomations((previous) =>
        previous.map((item) =>
          item.id === saved.id ? { ...item, enabled: !automation.enabled } : item
        )
      );
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const remove = async (id: string) => {
    try {
      await automationsDelete(id);
      setAutomations((previous) => previous.filter((item) => item.id !== id));
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const runNow = async (id: string) => {
    try {
      const run = await automationsRun(id);
      setRuns((previous) => ({ ...previous, [id]: [run, ...(previous[id] ?? [])] }));
      setOpenRuns(id);
      window.setTimeout(() => void showRunsRefresh(id), 1200);
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const showRunsRefresh = async (id: string) => {
    try {
      const history = await automationsRuns(id);
      setRuns((previous) => ({ ...previous, [id]: history }));
    } catch {
      // The next manual refresh will show it.
    }
  };

  const valid = Boolean(title.trim() && prompt.trim() && connectionId);

  return (
    <div className="panel">
      <section className="card">
        <h2>Automatisations</h2>
        {automations.length === 0 ? (
          <p className="muted">Aucune automatisation. Crée-en une pour lancer un agent à heure fixe.</p>
        ) : (
          <ul className="rows">
            {automations.map((automation) => (
              <li key={automation.id} className="stack">
                <div className="row-main">
                  <div>
                    <strong>{automation.title}</strong>
                    <span className="muted">
                      {automation.schedule.kind === 'daily'
                        ? `chaque jour à ${automation.schedule.value}`
                        : automation.schedule.kind === 'hourly'
                          ? 'toutes les heures'
                          : `toutes les ${automation.schedule.value} min`}
                      {' · '}
                      {automation.enabled ? 'active' : 'en pause'}
                      {automation.nextRunAt ? ` · prochaine ${formatDateTime(automation.nextRunAt)}` : ''}
                    </span>
                  </div>
                  <div className="actions">
                    <button type="button" className="ghost" onClick={() => void runNow(automation.id)}>
                      Exécuter
                    </button>
                    <button type="button" className="ghost" onClick={() => void toggle(automation)}>
                      {automation.enabled ? 'Pause' : 'Activer'}
                    </button>
                    <button type="button" className="ghost" onClick={() => void showRuns(automation.id)}>
                      Historique
                    </button>
                    <button type="button" className="ghost danger" onClick={() => void remove(automation.id)}>
                      Supprimer
                    </button>
                  </div>
                </div>
                {openRuns === automation.id ? (
                  <ul className="runs">
                    {(runs[automation.id] ?? []).length === 0 ? (
                      <li className="muted small">Aucune exécution.</li>
                    ) : (
                      (runs[automation.id] ?? []).map((run) => (
                        <li key={run.id}>
                          <span className={`badge badge-${run.status}`}>{run.status}</span>
                          <span className="muted small">{formatDateTime(run.startedAt)}</span>
                          <span className="small">{run.message}</span>
                        </li>
                      ))
                    )}
                  </ul>
                ) : null}
              </li>
            ))}
          </ul>
        )}

        <div className="form">
          <label>
            <span>Titre</span>
            <input value={title} onChange={(event) => setTitle(event.target.value)} placeholder="Revue quotidienne" />
          </label>
          <label>
            <span>Agent</span>
            <select value={agentId} onChange={(event) => setAgentId(event.target.value)}>
              {agents.map((agent) => (
                <option key={agent.id} value={agent.id}>
                  {agent.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            <span>Connexion</span>
            <select value={connectionId} onChange={(event) => setConnectionId(event.target.value)}>
              {connections.length === 0 ? <option value="">Aucune connexion</option> : null}
              {connections.map((connection) => (
                <option key={connection.id} value={connection.id}>
                  {connection.name}
                </option>
              ))}
            </select>
          </label>
          <label>
            <span>Planification</span>
            <select
              value={kind}
              onChange={(event) => {
                const next = event.target.value as ScheduleKind;
                setKind(next);
                setValue(next === 'daily' ? '09:00' : next === 'interval' ? '30' : '');
              }}
            >
              <option value="daily">Chaque jour</option>
              <option value="hourly">Toutes les heures</option>
              <option value="interval">Intervalle (minutes)</option>
            </select>
          </label>
          {kind !== 'hourly' ? (
            <label>
              <span>{kind === 'daily' ? 'Heure (HH:MM)' : 'Minutes'}</span>
              <input value={value} onChange={(event) => setValue(event.target.value)} />
            </label>
          ) : null}
          <label className="wide">
            <span>Consigne</span>
            <textarea rows={3} value={prompt} onChange={(event) => setPrompt(event.target.value)} />
          </label>
          <div className="actions wide">
            <button type="button" className="ghost" onClick={() => void chooseFolder()}>
              {projectPath ? `📁 ${basename(projectPath)}` : 'Choisir un dossier'}
            </button>
            {projectPath ? (
              <button type="button" className="ghost danger" onClick={() => setProjectPath(null)}>
                Retirer
              </button>
            ) : null}
            <button type="button" className="primary" onClick={() => void create()} disabled={!valid || busy}>
              Créer
            </button>
          </div>
          {error ? <p className="error small">{error}</p> : null}
        </div>
      </section>
    </div>
  );
}
