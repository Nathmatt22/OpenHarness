import { useEffect, useState, type ReactNode } from 'react';
import { PapIcon } from './icons';
import { api, type Conversation, type ProjectEntry, type TerminalRun } from './types';
import type { TFunction } from './i18n';

const FILES_KEY = 'code.panels.files';
const TERMINAL_KEY = 'code.panels.terminal';

function readPanel(key: string, fallback: boolean): boolean {
  try {
    const stored = window.localStorage.getItem(key);
    return stored === null ? fallback : stored === '1';
  } catch { return fallback; }
}

function folderName(fullPath: string): string {
  const clean = fullPath.replace(/[\\/]+$/, '');
  const parts = clean.split(/[\\/]/);
  return parts[parts.length - 1] || clean;
}

/** Code projects: solo conversations attached to a local project folder. */
export function codeProjects(conversations: Conversation[]): Conversation[] {
  return conversations.filter((c) => !!c.project_path && !c.team_id);
}

/**
 * Code mode screen.
 * Without an open project: a clear home with the "Nouveau projet" button, the
 * existing code projects and the three-step creation wizard.
 * With an open project: the conversation with the always-reachable,
 * collapsible "Fichiers du projet" and "Terminal" panels.
 */
export function CodePage({ conversations, t, projectPath, conversationId, onOpenConversation, onCreateProject, children }: {
  conversations: Conversation[];
  t: TFunction;
  projectPath: string;
  conversationId: string;
  onOpenConversation: (id: string) => void;
  onCreateProject: (name: string, path: string) => Promise<void>;
  children?: ReactNode;
}) {
  if (projectPath && conversationId) {
    const conv = conversations.find((c) => c.id === conversationId);
    return (
      <CodeWorkspace
        projectPath={projectPath}
        projectName={conv?.title || folderName(projectPath)}
        t={t}
      >
        {children}
      </CodeWorkspace>
    );
  }
  return (
    <CodeHome
      projects={codeProjects(conversations)}
      t={t}
      onOpenConversation={onOpenConversation}
      onCreateProject={onCreateProject}
    />
  );
}

function CodeHome({ projects, t, onOpenConversation, onCreateProject }: {
  projects: Conversation[];
  t: TFunction;
  onOpenConversation: (id: string) => void;
  onCreateProject: (name: string, path: string) => Promise<void>;
}) {
  const [wizard, setWizard] = useState(false);

  if (wizard) {
    return <CodeWizard t={t} onCancel={() => setWizard(false)} onCreate={onCreateProject} />;
  }

  return (
    <div className="code-home">
      <section className="code-hero">
        <div className="code-hero-icon"><PapIcon name="code" size={22} /></div>
        <h2>{t('code.homeTitle')}</h2>
        <p>{t('code.homeSub')}</p>
        <button type="button" className="btn btn-primary code-new" onClick={() => setWizard(true)}>
          <PapIcon name="plus" size={15} /> {t('code.newProject')}
        </button>
      </section>

      <section className="code-projects">
        <h3>{t('code.projectsTitle')}</h3>
        {!projects.length ? (
          <p className="code-empty">{t('code.noProjects')}</p>
        ) : (
          <div className="code-project-list">
            {projects.map((project) => (
              <button
                key={project.id}
                type="button"
                className="code-project-row"
                onClick={() => onOpenConversation(project.id)}
              >
                <PapIcon name="code" size={15} />
                <span className="code-project-info">
                  <strong>{project.title || t('code.untitled')}</strong>
                  <span title={project.project_path || ''}>{project.project_path}</span>
                </span>
                <span className="code-tag">{t('code.tag')}</span>
              </button>
            ))}
          </div>
        )}
      </section>
    </div>
  );
}

function CodeWizard({ t, onCancel, onCreate }: {
  t: TFunction;
  onCancel: () => void;
  onCreate: (name: string, path: string) => Promise<void>;
}) {
  const [step, setStep] = useState<1 | 2 | 3>(1);
  const [path, setPath] = useState('');
  const [name, setName] = useState('');
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  const chooseFolder = async () => {
    setError('');
    try {
      const chosen = await api()('project:pick');
      if (!chosen) return;
      setPath(chosen);
      // Suggest the folder name, but never overwrite a name the user typed.
      setName((current) => current.trim() ? current : folderName(chosen));
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    }
  };

  const next = () => {
    setError('');
    if (step === 1) {
      if (!path) { setError(t('code.folderMissing')); return; }
      setStep(2);
    } else if (step === 2) {
      if (!name.trim()) { setError(t('code.nameMissing')); return; }
      setStep(3);
    }
  };

  const create = async () => {
    if (busy) return;
    setBusy(true);
    setError('');
    try {
      await onCreate(name.trim(), path);
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
      setBusy(false);
    }
  };

  return (
    <div className="code-wizard-wrap">
      <div className="code-wizard card">
        <div className="code-steps" aria-label={t('code.stepOf', { step, total: 3 })}>
          {[1, 2, 3].map((value) => (
            <span key={value} className={`code-step-pill ${step === value ? 'active' : ''} ${step > value ? 'done' : ''}`}>
              {value}
            </span>
          ))}
          <span className="code-step-label">{t('code.stepOf', { step, total: 3 })}</span>
        </div>

        {step === 1 && (
          <div className="code-step">
            <h2>{t('code.step1Title')}</h2>
            <p className="card-sub">{t('code.step1Body')}</p>
            <button type="button" className="btn btn-primary" onClick={() => { void chooseFolder(); }}>
              <PapIcon name="layers" size={14} /> {path ? t('code.changeFolder') : t('code.pickFolder')}
            </button>
            {path && <div className="code-chosen-path" title={path}>{path}</div>}
          </div>
        )}

        {step === 2 && (
          <div className="code-step">
            <h2>{t('code.step2Title')}</h2>
            <p className="card-sub">{t('code.step2Body')}</p>
            <label className="field-label" htmlFor="code-project-name">{t('code.nameLabel')}</label>
            <input
              id="code-project-name"
              className="field"
              autoFocus
              value={name}
              maxLength={80}
              placeholder={t('code.namePlaceholder')}
              onChange={(e) => setName(e.target.value)}
              onKeyDown={(e) => { if (e.key === 'Enter') next(); }}
            />
            <div className="code-chosen-path" title={path}>{path}</div>
          </div>
        )}

        {step === 3 && (
          <div className="code-step">
            <h2>{t('code.step3Title')}</h2>
            <p className="card-sub">{t('code.step3Body')}</p>
            <dl className="code-recap">
              <dt>{t('code.recapName')}</dt>
              <dd>{name.trim()}</dd>
              <dt>{t('code.recapFolder')}</dt>
              <dd title={path}>{path}</dd>
            </dl>
            <div className="code-what">
              <strong>{t('code.whatTitle')}</strong>
              <ul>
                <li>{t('code.what1')}</li>
                <li>{t('code.what2')}</li>
                <li>{t('code.what3')}</li>
              </ul>
            </div>
          </div>
        )}

        {error && <div className="modal-error">{error}</div>}

        <div className="form-actions code-wizard-actions">
          {step === 1 ? (
            <button type="button" className="btn btn-ghost" onClick={onCancel}>{t('code.cancel')}</button>
          ) : (
            <button type="button" className="btn btn-ghost" disabled={busy} onClick={() => { setError(''); setStep(step === 3 ? 2 : 1); }}>
              {t('code.back')}
            </button>
          )}
          {step < 3 ? (
            <button type="button" className="btn btn-primary" onClick={next}>{t('code.next')}</button>
          ) : (
            <button type="button" className="btn btn-primary" disabled={busy} onClick={() => { void create(); }}>
              {busy ? t('code.creating') : t('code.create')}
            </button>
          )}
        </div>
      </div>
    </div>
  );
}

function CodeWorkspace({ projectPath, projectName, t, children }: {
  projectPath: string;
  projectName: string;
  t: TFunction;
  children?: ReactNode;
}) {
  const [filesOpen, setFilesOpen] = useState(() => readPanel(FILES_KEY, true));
  const [terminalOpen, setTerminalOpen] = useState(() => readPanel(TERMINAL_KEY, false));
  const toggleFiles = () => setFilesOpen((open) => { try { window.localStorage.setItem(FILES_KEY, open ? '0' : '1'); } catch { /* ignore */ } return !open; });
  const toggleTerminal = () => setTerminalOpen((open) => { try { window.localStorage.setItem(TERMINAL_KEY, open ? '0' : '1'); } catch { /* ignore */ } return !open; });

  return (
    <div className="code-workspace">
      <div className="code-toolbar">
        <span className="code-workspace-name"><PapIcon name="code" size={14} /> {projectName}</span>
        <span className="code-tag">{t('code.tag')}</span>
        <span className="code-toolbar-folder" title={projectPath}>{projectPath}</span>
        <div className="code-toolbar-actions">
          <button
            type="button"
            className={`project-btn code-panel-toggle ${filesOpen ? 'active' : ''}`}
            aria-pressed={filesOpen}
            onClick={toggleFiles}
          >
            <PapIcon name="layers" size={12} /> {t('code.filesToggle')}
          </button>
          <button
            type="button"
            className={`project-btn code-panel-toggle ${terminalOpen ? 'active' : ''}`}
            aria-pressed={terminalOpen}
            onClick={toggleTerminal}
          >
            <PapIcon name="monitor" size={12} /> {t('code.terminalToggle')}
          </button>
        </div>
      </div>
      <div className="code-body">
        {filesOpen && <FilesPanel projectPath={projectPath} t={t} onClose={toggleFiles} />}
        <div className="code-chat">{children}</div>
        {terminalOpen && <TerminalPanel projectPath={projectPath} t={t} onClose={toggleTerminal} />}
      </div>
    </div>
  );
}

function FilesPanel({ projectPath, t, onClose }: { projectPath: string; t: TFunction; onClose: () => void }) {
  const [entries, setEntries] = useState<ProjectEntry[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [selected, setSelected] = useState('');
  const [preview, setPreview] = useState('');
  const [previewError, setPreviewError] = useState('');

  const load = async () => {
    setLoading(true);
    setError('');
    try {
      setEntries(await api()('project:files', { path: projectPath }));
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
      setEntries([]);
    } finally { setLoading(false); }
  };

  useEffect(() => {
    setSelected('');
    setPreview('');
    setPreviewError('');
    void load();
    // Reload when the project folder changes.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [projectPath]);

  const openFile = async (relative: string) => {
    setSelected(relative);
    setPreview('');
    setPreviewError('');
    try {
      setPreview(await api()('project:read', { path: projectPath, relative }));
    } catch (e) {
      setPreviewError(String(e instanceof Error ? e.message : e));
    }
  };

  return (
    <aside className="code-panel code-files" aria-label={t('code.filesTitle')}>
      <header className="code-panel-head">
        <div>
          <strong>{t('code.filesTitle')}</strong>
          <span>{t('code.filesSub')}</span>
        </div>
        <div className="code-panel-btns">
          <button type="button" className="text-btn" onClick={() => { void load(); }}>{t('code.refresh')}</button>
          <button type="button" className="text-btn" aria-label={t('code.hidePanel')} onClick={onClose}>{t('code.hide')}</button>
        </div>
      </header>
      <div className="code-panel-body">
        {loading && <p className="code-panel-note">{t('code.filesLoading')}</p>}
        {error && <p className="code-panel-note error">{error}</p>}
        {!loading && !error && !entries.length && <p className="code-panel-note">{t('code.filesEmpty')}</p>}
        {!loading && !error && entries.length > 0 && (
          <div className="code-file-list" role="list">
            {entries.map((entry) => (
              <button
                key={entry.path}
                type="button"
                role="listitem"
                className={`code-file-row ${entry.folder ? 'folder' : ''} ${selected === entry.path ? 'selected' : ''}`}
                style={{ paddingLeft: 8 + entry.path.split('/').length * 10 }}
                title={entry.path}
                disabled={entry.folder}
                onClick={() => { if (!entry.folder) void openFile(entry.path); }}
              >
                {entry.folder ? '▸ ' : ''}{entry.path.split('/').pop()}
              </button>
            ))}
          </div>
        )}
        {selected && (
          <div className="code-preview">
            <div className="code-preview-head">
              <span title={selected}>{selected}</span>
              <button type="button" className="text-btn" onClick={() => { setSelected(''); setPreview(''); }}>{t('code.close')}</button>
            </div>
            {previewError ? <p className="code-panel-note error">{previewError}</p> : <pre>{preview}</pre>}
          </div>
        )}
      </div>
    </aside>
  );
}

function TerminalPanel({ projectPath, t, onClose }: { projectPath: string; t: TFunction; onClose: () => void }) {
  const [command, setCommand] = useState('');
  const [runs, setRuns] = useState<TerminalRun[]>([]);
  const [running, setRunning] = useState(false);

  useEffect(() => { setRuns([]); }, [projectPath]);

  const run = async () => {
    const value = command.trim();
    if (!value || running) return;
    setRunning(true);
    setCommand('');
    try {
      const result = await api()('project:run', { path: projectPath, command: value });
      setRuns((current) => [...current, { command: value, output: result.output, isError: result.isError }]);
    } catch (e) {
      const message = String(e instanceof Error ? e.message : e);
      setRuns((current) => [...current, { command: value, output: message, isError: true }]);
    } finally { setRunning(false); }
  };

  return (
    <section className="code-panel code-terminal" aria-label={t('code.terminalTitle')}>
      <header className="code-panel-head">
        <div>
          <strong>{t('code.terminalTitle')}</strong>
          <span>{t('code.terminalSub')}</span>
        </div>
        <div className="code-panel-btns">
          <button type="button" className="text-btn" disabled={!runs.length} onClick={() => setRuns([])}>{t('code.clear')}</button>
          <button type="button" className="text-btn" aria-label={t('code.hidePanel')} onClick={onClose}>{t('code.hide')}</button>
        </div>
      </header>
      <div className="code-terminal-out">
        {!runs.length && <p className="code-panel-note">{t('code.terminalHint')}</p>}
        {runs.map((entry, index) => (
          <div key={`${entry.command}-${index}`} className="code-terminal-run">
            <div className="code-terminal-cmd">$ {entry.command}</div>
            <pre className={entry.isError ? 'error' : ''}>{entry.output}</pre>
          </div>
        ))}
        {running && <p className="code-panel-note">{t('code.terminalRunning')}</p>}
      </div>
      <div className="code-terminal-input">
        <input
          className="field"
          value={command}
          placeholder={t('code.terminalPlaceholder')}
          onChange={(e) => setCommand(e.target.value)}
          onKeyDown={(e) => { if (e.key === 'Enter') { e.preventDefault(); void run(); } }}
        />
        <button type="button" className="btn btn-primary btn-small" disabled={!command.trim() || running} onClick={() => { void run(); }}>
          {t('code.run')}
        </button>
      </div>
    </section>
  );
}
