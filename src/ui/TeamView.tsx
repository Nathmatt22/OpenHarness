import { useEffect, useState } from 'react';
import { PapIcon } from './icons';
import { AgentAvatar } from './components';
import { Agent, Team, Vme, api } from './types';
import { encodeFolderFlags, parseFolderFlags } from '../../shared/workspace-flags';
import { ActivityBadge } from './ActivitySteps';
import type { Activity } from './hooks';
import type { TFunction } from './i18n';

/**
 * Team space, laid out like the reference: the hand-off pipeline on top, the
 * mission on the left and what the team is allowed to do on the right.
 */
export function TeamView({ teams, agents, vmes, missionRunning, events, setEvents, missionDone, missionId, activities, onRefresh, onSettings, t } : {
  teams: Team[]; agents: any[]; vmes?: Vme[]; missionRunning: boolean; events: any[]; setEvents: (fn: (prev: any[]) => any[]) => void; missionDone: string; missionId: string;
  activities?: Record<string, { agentId?: string; activity: Activity }>;
  onRefresh: () => Promise<void>; onSettings: () => void; t: TFunction;
}) {
  const [teamId, setTeamId] = useState('');
  const [task, setTask] = useState('');
  const [error, setError] = useState('');
  const [toggling, setToggling] = useState(false);
  // File changes made by missions, across threads, newest first.
  const [edits, setEdits] = useState<{ id: string; path: string; kind: string }[]>([]);
  const loadEdits = async () => {
    try { setEdits(await api()('edits:list', {})); }
    catch { setEdits([]); }
  };
  useEffect(() => { void loadEdits(); }, [missionDone, events.length]);
  const selectedTeam = teams.find((t_) => t_.id === teamId) || teams[0];
  const roster: string[] = selectedTeam ? JSON.parse(selectedTeam.agent_ids) : [];
  const rosterAgents = roster
    .map((id) => agents.find((a: Agent) => a.id === id))
    .filter(Boolean) as Agent[];
  const { folders, writable } = parseFolderFlags(
    selectedTeam?.folders ? (JSON.parse(selectedTeam.folders) as string[]) : []
  );
  // The machine assigned to the selected team (undefined when the team has none).
  const teamVme = (vmes || []).find((v) => v.id === selectedTeam?.virtual_machine);

  const start = async () => {
    if (!selectedTeam || !task.trim()) return;
    setError('');
    setEvents(() => []);
    try {
      await api()('mission:start', { teamId: selectedTeam.id, task: task.trim() });
    } catch (e) { setError(String(e instanceof Error ? e.message : e)); }
  };

  const stop = async () => {
    if (!missionId) return;
    try { await api()('mission:stop', { id: missionId }); } catch (e) { setError(String(e)); }
  };

  /** Persist one team switch (RUN, VM_RUN) without touching the other fields. */
  const persist = async (patch: { allowRun?: boolean; vmAllowRun?: boolean }) => {
    if (!selectedTeam) return;
    setToggling(true);
    try {
      await api()('team:save', {
        id: selectedTeam.id,
        name: selectedTeam.name,
        agentIds: JSON.parse(selectedTeam.agent_ids) as string[],
        folders: encodeFolderFlags(folders, writable),
        allowRun: selectedTeam.allow_run === 1,
        virtualMachineId: selectedTeam.virtual_machine || undefined,
        vmAllowRun: selectedTeam.vm_allow_run === 1,
        ...patch
      });
      await onRefresh();
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    } finally {
      setToggling(false);
    }
  };

  const agentName = (id: string) => agents.find((a: any) => a.id === id)?.name ?? t('team.orchestrator');

  /** Open the machine desktop (or its web page) and surface any refusal. */
  const openVme = async (id: string, page?: number) => {
    try { await api()('vme:open', { id, page }); }
    catch (e) { setError(String(e instanceof Error ? e.message : e)); }
  };

  return (
    <section className="team-view">
      <div className="page-body">
        <div className="panel pipeline">
          <div className="pipeline-head">
            <span className="eyebrow">{t('team.pipeline')}</span>
            <select className="select mini" value={selectedTeam?.id ?? ''} onChange={(e) => setTeamId(e.target.value)}>
              {teams.map((t_) => <option key={t_.id} value={t_.id}>{t_.name}</option>)}
            </select>
          </div>
          {teams.length === 0 ? (
            <p className="cap-empty">{t('team.createFirst')}</p>
          ) : (
            <div className="pipeline-steps" style={{ '--steps': rosterAgents.length } as React.CSSProperties}>
              {rosterAgents.map((a, i) => (
                <div className="pipeline-step" key={a.id}>
                  <AgentAvatar name={a.name} index={i} size={40} />
                  <div className="pipeline-name">{a.name}</div>
                  <div className="pipeline-role">{a.description}</div>
                </div>
              ))}
            </div>
          )}
        </div>

        <div className="team-grid">
          <div className="panel team-mission">
            <div className="panel-head">
              <h2>{t('team.discussion')}</h2>
              {missionRunning ? (
                <div className="mission-actions">
                  {activities && missionId && activities[missionId] && (
                    <ActivityBadge
                      activity={activities[missionId].activity}
                      agent={agents.find((a: any) => a.id === activities[missionId].agentId)}
                      t={t}
                    />
                  )}
                  <span className="team-status"><span className="dot" /> {t('team.running')}</span>
                  <button className="btn btn-ghost" onClick={stop}>{t('team.stop')}</button>
                </div>
              ) : (
                <button className="btn btn-primary" disabled={!selectedTeam || !task.trim()} onClick={start}>
                  {t('team.start')}
                </button>
              )}
            </div>

            <textarea
              className="field mission-input"
              rows={4}
              value={task}
              placeholder={t('team.missionPlaceholder')}
              onChange={(e) => setTask(e.target.value)}
            />

            {error && <div className="notice error">{error}</div>}

            {events.length === 0 ? (
              <div className="mission-ready">
                <h3>{t('team.ready')}</h3>
                <p>{selectedTeam ? t('team.readyHint') : t('team.createFirst')}</p>
              </div>
            ) : (
              <div className="mission-timeline">
                {events.map((ev, i) => (
                  <article className={`timeline-item ${i === events.length - 1 ? 'latest' : ''}`} key={i}>
                    <div className="who">
                      <span>{agentName(ev.agentId)}</span>
                      <span className="at">{ev.created_at ? new Date(ev.created_at).toLocaleTimeString('fr-FR', { hour: '2-digit', minute: '2-digit' }) : ''}</span>
                    </div>
                    <p className="text">{ev.content}</p>
                  </article>
                ))}
              </div>
            )}

            {missionDone && !missionRunning && <div className="notice">{t('team.done', { status: missionDone })}</div>}
          </div>

          <aside className="panel team-caps">
            <h2>{t('team.capabilities')}</h2>

            {folders.length === 0
              ? <p className="cap-empty">{t('team.noFolders')}</p>
              : folders.map((f) => (
                <div className="cap-row" key={f}>
                  <div className="cap-text">
                    <div className="cap-path" title={f}>{f}</div>
                    <div className="cap-sub">{t('team.sharedFolder')}</div>
                  </div>
                  <span className={`cap-tag ${writable.has(f) ? 'write' : 'read'}`}>
                    {writable.has(f) ? t('team.readWrite') : t('set.writableOff')}
                  </span>
                </div>
              ))}

            <div className="cap-sep" />

            <label className="cap-toggle">
              <div className="cap-text">
                <div className="cap-title">{t('team.runApps')}</div>
                <div className="cap-sub">{t('team.runAppsSub')}</div>
              </div>
              <input
                type="checkbox"
                className="switch"
                checked={selectedTeam?.allow_run === 1}
                disabled={!selectedTeam || toggling}
                onChange={() => void persist({ allowRun: selectedTeam?.allow_run !== 1 })}
              />
            </label>

            <label className="cap-toggle">
              <div className="cap-text">
                <div className="cap-title">{t('team.vmToggle')}</div>
                <div className="cap-sub">{teamVme ? teamVme.name : t('team.noVme')}</div>
              </div>
              <input
                type="checkbox"
                className="switch"
                checked={selectedTeam?.vm_allow_run === 1}
                disabled={!teamVme || toggling}
                onChange={() => void persist({ vmAllowRun: selectedTeam?.vm_allow_run !== 1 })}
              />
            </label>

            {teamVme && (
              <div className="cap-actions">
                <button className="btn btn-ghost" onClick={() => void openVme(teamVme.id)}>
                  <PapIcon name="monitor" size={14} /> {t('team.vmOpen')}
                </button>
                {teamVme.pages.length > 0 && (
                  <button className="btn btn-ghost" onClick={() => void openVme(teamVme.id, 0)}>
                    <PapIcon name="globe" size={14} /> {t('team.vmWeb')}
                  </button>
                )}
              </div>
            )}

            <button className="cap-manage" onClick={onSettings}>{t('team.manage')} →</button>
          </aside>
        </div>

        {edits.length > 0 && (
          <div className="panel" style={{ marginTop: 14 }}>
            <h2>{t('edits.title')}</h2>
            <div className="edits-list">
              {edits.slice(0, 5).map((edit) => (
                <button
                  key={edit.id}
                  className="edits-action"
                  title={`${edit.path} — ${t('edits.undo')}`}
                  onClick={async () => {
                    try { await api()('edits:undo', { id: edit.id }); await loadEdits(); }
                    catch (e) { setError(String(e instanceof Error ? e.message : e)); }
                  }}
                >
                  ↺ {edit.path.split(/[\\/]/).pop()}
                  <span className="edits-kind">{t(`edits.${edit.kind}`)}</span>
                </button>
              ))}
            </div>
          </div>
        )}
      </div>
    </section>
  );
}
