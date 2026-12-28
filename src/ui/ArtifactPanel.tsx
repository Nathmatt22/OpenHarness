import { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import { PapIcon } from './icons';
import { renderMarkdown } from './markdown';
import { DesignEditor } from './DesignEditor';
import { serializeDesign, tryParseDesign } from '../../shared/design';
import { api } from './types';
import {
  artifactDocument, artifactFileName, extractArtifacts, type MessageArtifactPart
} from './artifacts';
import type { TFunction } from './i18n';

/** The artifact opened in a chat view, with the message that holds it. */
export interface OpenArtifact {
  part: MessageArtifactPart;
  /** Persisted message id; empty while streaming or for an optimistic bubble. */
  messageId: string;
  /** Which tab the expanded panel opens on. */
  tab: 'preview' | 'code';
}

/**
 * One message body: plain Markdown, with each ```html block replaced by an
 * artifact card. Used by both the solo chat and the team chat.
 */
export function MessageContent({ content, idPrefix, messageId = '', onOpenArtifact, t }: {
  content: string;
  idPrefix: string;
  messageId?: string;
  onOpenArtifact: (artifact: OpenArtifact) => void;
  t: TFunction;
}) {
  const parts = useMemo(() => extractArtifacts(content, idPrefix), [content, idPrefix]);
  return (
    <div className="message-text markdown">
      {parts.map((part, index) => part.type === 'artifact' ? (
        <ArtifactInline
          key={part.id}
          part={part}
          onOpen={(tab) => onOpenArtifact({ part, messageId, tab })}
          t={t}
        />
      ) : (
        <div
          key={`${idPrefix}-text-${index}`}
          className="markdown-seg"
          dangerouslySetInnerHTML={{ __html: renderMarkdown(part.value) }}
        />
      ))}
    </div>
  );
}

/**
 * The artifact rendered inline in the conversation: a compact sandboxed frame
 * that runs the page directly, with Code and Expand actions for the full panel.
 */
export function ArtifactInline({ part, onOpen, t }: {
  part: MessageArtifactPart;
  onOpen: (tab: 'preview' | 'code') => void;
  t: TFunction;
}) {
  const lines = part.code ? part.code.split('\n').length : 0;
  return (
    <div className="artifact-inline">
      <div className="artifact-inline-head">
        <span className="artifact-card-icon" aria-hidden="true"><PapIcon name="code" size={14} /></span>
        <strong>{part.title || t('artifact.untitled')}</strong>
        <span className="artifact-badge">{part.lang.toUpperCase()}</span>
        <span className="artifact-card-meta">{lines} {t('artifact.lines')}</span>
        <span className="artifact-inline-spacer" />
        <button type="button" className="btn btn-ghost" onClick={() => onOpen('code')}>{t('artifact.code')}</button>
        <button type="button" className="btn btn-ghost" onClick={() => onOpen('preview')}>{t('artifact.expand')}</button>
      </div>
      {part.open ? (
        <div className="artifact-inline-wait">{t('artifact.generating')}</div>
      ) : (
        <iframe
          className="artifact-inline-frame"
          title={part.title || t('artifact.untitled')}
          sandbox="allow-scripts allow-forms allow-modals allow-popups allow-downloads"
          referrerPolicy="no-referrer"
          srcDoc={artifactDocument(part)}
        />
      )}
    </div>
  );
}

/**
 * Full preview: the document runs in an iframe without `allow-same-origin`, so
 * scripts work but the page is an opaque origin that cannot reach the app, its
 * IPC bridge or its storage. "Open in browser" writes a temporary copy instead
 * (electron/main.ts, `artifact:open`), so that page is not sandboxed by the app.
 */
export function ArtifactPanel({ part, onClose, onSave, onRegenerate, initialTab = 'preview', t }: {
  part: MessageArtifactPart;
  onClose: () => void;
  /** Persist the edited block; absent for a message not written yet. */
  onSave?: (code: string) => Promise<void>;
  /** Ask the agent for a revised version of this page. */
  onRegenerate?: (instruction: string, lang: MessageArtifactPart['lang']) => void;
  initialTab?: 'preview' | 'code';
  t: TFunction;
}) {
  const [tab, setTab] = useState<'preview' | 'code'>(initialTab);
  const [draft, setDraft] = useState(part.code);
  const [baseline, setBaseline] = useState(part.code);
  const [copied, setCopied] = useState(false);
  const [saving, setSaving] = useState(false);
  const [saved, setSaved] = useState(false);
  const [instruction, setInstruction] = useState('');
  const [error, setError] = useState('');

  const dirty = draft !== baseline;
  const doc = useMemo(
    () => artifactDocument({ ...part, code: draft }),
    [part.lang, draft]
  );
  const design = useMemo(
    () => (part.lang === 'design' ? tryParseDesign(draft) : null),
    [part.lang, draft]
  );

  useEffect(() => {
    setTab(initialTab);
    setCopied(false);
    setSaved(false);
    setSaving(false);
    setError('');
    setInstruction('');
    setDraft(part.code);
    setBaseline(part.code);
  }, [part.id, initialTab]);

  useEffect(() => {
    const onKey = (event: KeyboardEvent) => { if (event.key === 'Escape') onClose(); };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, [onClose]);

  useEffect(() => {
    if (!copied) return;
    const timer = window.setTimeout(() => setCopied(false), 1600);
    return () => window.clearTimeout(timer);
  }, [copied]);

  const message = (value: unknown) => String(value instanceof Error ? value.message : value);

  const copy = async () => {
    try {
      await api()('clipboard:write', { text: draft });
      setCopied(true);
    } catch { /* clipboard unavailable: nothing to report */ }
  };

  const download = () => {
    const blob = new Blob([draft], {
      type: part.lang === 'design' ? 'application/json' : part.lang === 'svg' ? 'image/svg+xml' : 'text/html'
    });
    const url = URL.createObjectURL(blob);
    const link = document.createElement('a');
    link.href = url;
    link.download = artifactFileName(part);
    link.click();
    window.setTimeout(() => URL.revokeObjectURL(url), 1000);
  };

  const openInBrowser = async () => {
    setError('');
    try {
      await api()('artifact:open', { name: artifactFileName(part), html: doc });
    } catch (e) {
      setError(message(e));
    }
  };

  const save = async () => {
    if (!onSave) return;
    setSaving(true);
    setError('');
    try {
      await onSave(draft);
      setBaseline(draft);
      setSaved(true);
    } catch (e) {
      setError(message(e));
    } finally {
      setSaving(false);
    }
  };

  const ask = () => {
    const value = instruction.trim();
    if (!value || !onRegenerate) return;
    onRegenerate(value, part.lang);
    onClose();
  };

  return createPortal(
    <div className="artifact-overlay" role="dialog" aria-modal="true" onClick={onClose}>
      <div className="artifact-panel" onClick={(event) => event.stopPropagation()}>
        <header className="artifact-head">
          <span className="artifact-title">
            <PapIcon name="sparkles" size={14} />
            <strong>{part.title || t('artifact.untitled')}</strong>
            <span className="artifact-badge">{part.lang.toUpperCase()}</span>
            {dirty && <span className="artifact-dirty" title={t('artifact.unsaved')}>●</span>}
          </span>
          <div className="artifact-tabs" role="tablist">
            <button
              type="button"
              role="tab"
              aria-selected={tab === 'preview'}
              className={tab === 'preview' ? 'active' : ''}
              onClick={() => setTab('preview')}
            >
              {part.lang === 'design' ? t('design.editor') : t('artifact.preview')}
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={tab === 'code'}
              className={tab === 'code' ? 'active' : ''}
              onClick={() => setTab('code')}
            >
              {part.lang === 'design' ? t('design.source') : t('artifact.code')}
            </button>
          </div>
          <div className="artifact-actions">
            <button type="button" className="btn btn-ghost" onClick={() => { void copy(); }}>
              {copied ? t('artifact.copied') : t('artifact.copy')}
            </button>
            <button type="button" className="btn btn-ghost" onClick={download}>{t('artifact.download')}</button>
            <button type="button" className="btn btn-ghost" title={t('artifact.openBrowser')} onClick={() => { void openInBrowser(); }}>
              {t('artifact.openBrowser')}
            </button>
            <button type="button" className="icon-btn" title={t('artifact.close')} aria-label={t('artifact.close')} onClick={onClose}>
              <svg width="12" height="12" viewBox="0 0 12 12" fill="none" aria-hidden="true">
                <path d="M2 2l8 8M10 2l-8 8" stroke="currentColor" strokeWidth="1.6" strokeLinecap="round" />
              </svg>
            </button>
          </div>
        </header>
        <div className="artifact-body">
          {tab === 'preview' && part.lang === 'design' ? (
            design?.ok ? (
              <DesignEditor
                project={design.project}
                onChange={(next) => { setDraft(serializeDesign(next)); setSaved(false); }}
                t={t}
              />
            ) : (
              <div className="artifact-design-error">
                {design && !design.ok ? design.error : t('design.generating')}
              </div>
            )
          ) : tab === 'preview' ? (
            <iframe
              className="artifact-frame"
              title={part.title || t('artifact.untitled')}
              sandbox="allow-scripts allow-forms allow-modals allow-popups allow-downloads"
              referrerPolicy="no-referrer"
              srcDoc={doc}
            />
          ) : (
            <textarea
              className="artifact-editor"
              value={draft}
              spellCheck={false}
              aria-label={t('artifact.code')}
              onChange={(event) => { setDraft(event.target.value); setSaved(false); }}
            />
          )}
        </div>
        {onRegenerate && (
          <form
            className="artifact-ask"
            onSubmit={(event) => { event.preventDefault(); ask(); }}
          >
            <input
              className="artifact-ask-input"
              value={instruction}
              onChange={(event) => setInstruction(event.target.value)}
              placeholder={t('artifact.changeHint')}
              aria-label={t('artifact.changeHint')}
            />
            <button type="submit" className="btn" disabled={!instruction.trim()}>
              {t('artifact.regenerate')}
            </button>
          </form>
        )}
        {error && <div className="artifact-error">{error}</div>}
        <footer className="artifact-foot">
          <span className="artifact-note">
            {part.lang === 'design'
              ? (onSave ? t('design.note') : t('artifact.readonly'))
              : (onSave ? t('artifact.sandbox') : t('artifact.readonly'))}
          </span>
          <span className="artifact-foot-actions">
            {dirty && (
              <button type="button" className="btn btn-ghost" onClick={() => { setDraft(baseline); setSaved(false); }}>
                {t('artifact.reset')}
              </button>
            )}
            {onSave && (
              <button type="button" className="btn btn-primary" disabled={!dirty || saving} onClick={() => { void save(); }}>
                {saving ? t('artifact.saving') : saved && !dirty ? t('artifact.saved') : t('artifact.save')}
              </button>
            )}
          </span>
        </footer>
      </div>
    </div>,
    document.body
  );
}
