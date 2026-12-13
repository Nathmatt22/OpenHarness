import { useCallback, useEffect, useRef, useState } from 'react';
import {
  deleteTeam,
  listMissions,
  listTeams,
  missionEvents,
  onChatEvent,
  pickProjectFolder,
  saveTeam,
  startMission,
  stopMission
} from './api';
import type { Agent, Mission, MissionEvent, Team, TeamFolder } from './types';
import { basename, formatDateTime, messageOf } from './panel-utils';

interface TeamsPanelProps {
  agents: Agent[];
}

/** Teams, their folders and the sequential missions they run. */
export default function TeamsPanel({ agents }: TeamsPanelProps) {
  const [teams, setTeams] = useState<Team[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [missions, setMissions] = useState<Mission[]>([]);
  const [events, setEvents] = useState<MissionEvent[]>([]);

  const [name, setName] = useState('');
  const [picked, setPicked] = useState<string[]>([]);
  const [folders, setFolders] = useState<TeamFolder[]>([]);
  const [allowRun, setAllowRun] = useState(false);

  const [missionTitle, setMissionTitle] = useState('');
  const [missionTask, setMissionTask] = useState('');
  const [runningId, setRunningId] = useState<string | null>(null);

  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const selected = teams.find((team) => team.id === selectedId) ?? null;
  const selectedRef = useRef<string | null>(null);

  useEffect(() => {
    selectedRef.current = selectedId;
  }, [selectedId]);

  const loadTeams = useCallback(async () => {
    try {
      const list = await listTeams();
      setTeams(list);
      setSelectedId((previous) => previous ?? list[0]?.id ?? null);
    } catch (caught) {
      setError(messageOf(caught));
    }
  }, []);

  useEffect(() => {
    void loadTeams();
  }, [loadTeams]);

  useEffect(() => {
    if (!selectedId) {
      setMissions([]);
      setEvents([]);
      return;
    }
    let disposed = false;
    void (async () => {
      try {
        const list = await listMissions(selectedId);
        const current = list.find((mission) => mission.status === 'running') ?? list[0];
        const history = current ? await missionEvents(current.id) : [];
        if (disposed) {
          return;
        }
        setMissions(list);
        setEvents(history);
        setRunningId(list.find((mission) => mission.status === 'running')?.id ?? null);
      } catch (caught) {
        if (!disposed) {
          setError(messageOf(caught));
        }
      }
    })();
    return () => {
      disposed = true;
    };
  }, [selectedId]);

  useEffect(() => {
    let disposed = false;
    let unsubscribe: (() => void) | undefined;
    onChatEvent((event) => {
      if (event.kind === 'mission') {
        setEvents((previous) => [
          ...previous,
          {
            id: `live-${event.missionId}-${previous.length}`,
            missionId: event.missionId,
            agentId: event.agentId,
            content: event.content,
            createdAt: new Date().toISOString()
          }
        ]);
      } else if (event.kind === 'missionDone') {
        setRunningId(null);
        setMissions((previous) =>
          previous.map((mission) =>
            mission.id === event.missionId ? { ...mission, status: event.status } : mission
          )
        );
        // The event only carries the status: refetch to pick up the result.
        const teamId = selectedRef.current;
        if (teamId) {
          void listMissions(teamId)
            .then((list) => setMissions(list))
            .catch(() => undefined);
        }
      }
    })
      .then((unlisten) => {
        if (disposed) {
          unlisten();
        } else {
          unsubscribe = unlisten;
        }
      })
      .catch((caught) => setError(messageOf(caught)));
    return () => {
      disposed = true;
      unsubscribe?.();
    };
  }, []);

  const toggleAgent = (id: string) => {
    setPicked((previous) =>
      previous.includes(id) ? previous.filter((item) => item !== id) : [...previous, id]
    );
  };

  const addFolder = async () => {
    try {
      const path = await pickProjectFolder();
      if (!path) {
        return;
      }
      setFolders((previous) =>
        previous.some((folder) => folder.path === path)
          ? previous
          : [...previous, { path, writable: false }]
      );
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const create = async () => {
    setBusy(true);
    setError(null);
    try {
      const saved = await saveTeam({
        name: name.trim(),
        agentIds: picked,
        folders,
        allowRun
      });
      setTeams((previous) => [...previous, saved]);
      setSelectedId(saved.id);
      setName('');
      setPicked([]);
      setFolders([]);
      setAllowRun(false);
    } catch (caught) {
      setError(messageOf(caught));
    } finally {
      setBusy(false);
    }
  };

  const remove = async (id: string) => {
    try {
      await deleteTeam(id);
      setTeams((previous) => previous.filter((team) => team.id !== id));
      if (selectedId === id) {
        setSelectedId(null);
      }
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const run = async () => {
    if (!selected || !missionTask.trim()) {
      return;
    }
    setError(null);
    setEvents([]);
    try {
      const mission = await startMission(
        selected.id,
        missionTitle.trim() || 'Mission',
        missionTask.trim()
      );
      setMissions((previous) => [mission, ...previous]);
      setRunningId(mission.id);
      setMissionTask('');
      setMissionTitle('');
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  const stop = async () => {
    if (!runningId) {
      return;
    }
    try {
      await stopMission(runningId);
    } catch (caught) {
      setError(messageOf(caught));
    } finally {
      setRunningId(null);
    }
  };

  const valid = Boolean(name.trim()) && picked.length > 0;

  return (
    <div className="panel">
      <section className="card">
        <h2>Équipes</h2>
        {teams.length === 0 ? <p className="muted">Aucune équipe pour le moment.</p> : null}
        {teams.length > 0 ? (
          <ul className="rows">
            {teams.map((team) => (
              <li key={team.id}>
                <button
                  type="button"
                  className={`team-select${team.id === selectedId ? ' is-selected' : ''}`}
                  onClick={() => setSelectedId(team.id)}
                >
                  <strong>{team.name}</strong>
                  <span className="muted">
                    {team.agentIds.length} agent(s) · {team.folders.length} dossier(s)
                    {team.allowRun ? ' · lancement autorisé' : ''}
                  </span>
                </button>
                <button type="button" className="ghost danger" onClick={() => void remove(team.id)}>
                  Supprimer
                </button>
              </li>
            ))}
          </ul>
        ) : null}

        <div className="form">
          <label>
            <span>Nom de l’équipe</span>
            <input value={name} onChange={(event) => setName(event.target.value)} placeholder="Studio Rust" />
          </label>
          <label>
            <span>Agents</span>
            <div className="picker">
              {agents.map((agent) => (
                <label key={agent.id} className="picker-item">
                  <input
                    type="checkbox"
                    checked={picked.includes(agent.id)}
                    onChange={() => toggleAgent(agent.id)}
                  />
                  <span>{agent.name}</span>
                </label>
              ))}
            </div>
          </label>
          <div className="folder-list">
            <div className="actions">
              <span className="muted small">Dossiers assignés</span>
              <button type="button" className="ghost" onClick={() => void addFolder()}>
                + Dossier
              </button>
            </div>
            {folders.length === 0 ? (
              <p className="muted small">Aucun dossier : l’équipe ne peut rien lire.</p>
            ) : (
              <ul className="rows">
                {folders.map((folder) => (
                  <li key={folder.path}>
                    <span className="mono small">📁 {basename(folder.path)}</span>
                    <label className="inline">
                      <input
                        type="checkbox"
                        checked={folder.writable}
                        onChange={() =>
                          setFolders((previous) =>
                            previous.map((item) =>
                              item.path === folder.path ? { ...item, writable: !item.writable } : item
                            )
                          )
                        }
                      />
                      <span className="small">écriture</span>
                    </label>
                    <button
                      type="button"
                      className="ghost danger"
                      onClick={() =>
                        setFolders((previous) => previous.filter((item) => item.path !== folder.path))
                      }
                    >
                      ×
                    </button>
                  </li>
                ))}
              </ul>
            )}
          </div>
          <label className="inline">
            <input type="checkbox" checked={allowRun} onChange={(event) => setAllowRun(event.target.checked)} />
            <span>Autoriser le lancement d’applications</span>
          </label>
          <div className="actions">
            <button type="button" className="primary" onClick={() => void create()} disabled={!valid || busy}>
              Créer l’équipe
            </button>
          </div>
          {error ? <p className="error small">{error}</p> : null}
        </div>
      </section>

      <section className="card">
        <h2>Mission</h2>
        {!selected ? (
          <p className="muted">Choisis une équipe pour lancer une mission.</p>
        ) : (
          <>
            <p className="muted small">
              {selected.name} · {selected.agentIds.join(' → ')}
            </p>
            <div className="form">
              <label>
                <span>Titre</span>
                <input value={missionTitle} onChange={(event) => setMissionTitle(event.target.value)} />
              </label>
              <label className="wide">
                <span>Consigne</span>
                <textarea
                  rows={3}
                  value={missionTask}
                  onChange={(event) => setMissionTask(event.target.value)}
                  placeholder="Relis le module providers et signale les régressions."
                />
              </label>
              <div className="actions">
                <button
                  type="button"
                  className="primary"
                  onClick={() => void run()}
                  disabled={!missionTask.trim() || Boolean(runningId)}
                >
                  Lancer la mission
                </button>
                {runningId ? (
                  <button type="button" className="ghost" onClick={() => void stop()}>
                    Arrêter
                  </button>
                ) : null}
              </div>
            </div>

            {events.length > 0 ? (
              <ol className="steps">
                {events.map((event) => (
                  <li key={event.id}>
                    <span className="mono small">{event.agentId}</span>
                    <p className="text">{event.content}</p>
                  </li>
                ))}
              </ol>
            ) : (
              <p className="muted small">Aucune étape pour l’instant.</p>
            )}

            <h2>Missions passées</h2>
            {missions.length === 0 ? (
              <p className="muted small">Aucune mission enregistrée.</p>
            ) : (
              <ul className="rows">
                {missions.map((mission) => (
                  <li key={mission.id}>
                    <div>
                      <strong>{mission.title}</strong>
                      <span className="muted">
                        {formatDateTime(mission.createdAt)} · {mission.status}
                        {mission.result ? ` · ${mission.result}` : ''}
                      </span>
                    </div>
                  </li>
                ))}
              </ul>
            )}
          </>
        )}
      </section>
    </div>
  );
}
