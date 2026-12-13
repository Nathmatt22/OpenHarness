import { useCallback, useEffect, useState } from 'react';
import { skillsList, skillsRead, skillsReload } from './api';
import type { Skill, SkillBody } from './types';
import { messageOf } from './panel-utils';

/** Agent skills: what is available, and what one skill says. */
export default function SkillsPanel() {
  const [skills, setSkills] = useState<Skill[]>([]);
  const [open, setOpen] = useState<SkillBody | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async (reload: boolean) => {
    setBusy(true);
    try {
      setSkills(reload ? await skillsReload() : await skillsList());
    } catch (caught) {
      setError(messageOf(caught));
    } finally {
      setBusy(false);
    }
  }, []);

  useEffect(() => {
    void load(false);
  }, [load]);

  const read = async (name: string) => {
    if (open?.name === name) {
      setOpen(null);
      return;
    }
    try {
      setOpen(await skillsRead(name));
    } catch (caught) {
      setError(messageOf(caught));
    }
  };

  return (
    <div className="panel">
      <section className="card">
        <h2>Compétences</h2>
        <p className="muted small">
          Les compétences sont chargées depuis le projet et le dossier utilisateur. Elles sont
          proposées aux agents, jamais exécutées.
        </p>
        <div className="actions">
          <button type="button" className="ghost" onClick={() => void load(true)} disabled={busy}>
            {busy ? 'Rechargement…' : 'Recharger'}
          </button>
        </div>
        {skills.length === 0 ? (
          <p className="muted">Aucune compétence trouvée.</p>
        ) : (
          <ul className="rows">
            {skills.map((skill) => (
              <li key={`${skill.source}:${skill.name}`} className="stack">
                <div className="row-main">
                  <div>
                    <strong>{skill.name}</strong>
                    <span className="muted">{skill.description}</span>
                  </div>
                  <div className="actions">
                    <span className="badge">{skill.source}</span>
                    <button type="button" className="ghost" onClick={() => void read(skill.name)}>
                      {open?.name === skill.name ? 'Fermer' : 'Lire'}
                    </button>
                  </div>
                </div>
                {open?.name === skill.name ? (
                  <pre className="skill-body">{open.body}</pre>
                ) : null}
              </li>
            ))}
          </ul>
        )}
        {error ? <p className="error small">{error}</p> : null}
      </section>
    </div>
  );
}
