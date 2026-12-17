import { useEffect, useMemo, useRef, useState } from 'react';
import { PapIcon } from './icons';
import { inline } from './markdown';
import { api, type Attachment, type Connection, type StudyKind, type StudyMaterial } from './types';
import { STUDY_LEVELS, normalizeStudyLevel, studyLevelKey, studyToMarkdown } from '../../shared/study';
import type { Lang, TFunction } from './i18n';
import './study.css';

interface StudyItem {
  id: string;
  createdAt: string;
  topic: string;
  level: string;
  model: string;
  material: StudyMaterial;
}

const HISTORY_KEY = 'openharness.study.history.v1';
const HISTORY_LIMIT = 20;

const KINDS: { kind: StudyKind; icon: string; label: string; hint: string; action: string }[] = [
  { kind: 'sheet', icon: 'study', label: 'study.kindSheet', hint: 'study.kindSheetHint', action: 'study.generateSheet' },
  { kind: 'quiz', icon: 'quiz', label: 'study.kindQuiz', hint: 'study.kindQuizHint', action: 'study.generateQuiz' },
  { kind: 'flashcards', icon: 'cards', label: 'study.kindFlashcards', hint: 'study.kindFlashcardsHint', action: 'study.generateFlashcards' },
  { kind: 'plan', icon: 'plan', label: 'study.kindPlan', hint: 'study.kindPlanHint', action: 'study.generatePlan' }
];

const LEVELS = STUDY_LEVELS;

const EXAMPLES: { kind: StudyKind; label: string; topic: string; count?: number; days?: number }[] = [
  { kind: 'sheet', label: 'study.example1Label', topic: 'study.example1Topic' },
  { kind: 'quiz', label: 'study.example2Label', topic: 'study.example2Topic', count: 10 },
  { kind: 'flashcards', label: 'study.example3Label', topic: 'study.example3Topic', count: 10 },
  { kind: 'plan', label: 'study.example4Label', topic: 'study.example4Topic', days: 7 }
];

function kindMeta(kind: StudyKind) {
  return KINDS.find((item) => item.kind === kind) ?? KINDS[0];
}

function isStudyItem(value: unknown): value is StudyItem {
  const item = value as Partial<StudyItem> | null;
  return !!item && typeof item.id === 'string' && typeof item.createdAt === 'string'
    && !!item.material && KINDS.some((entry) => entry.kind === item.material!.kind);
}

function loadHistory(): StudyItem[] {
  try {
    const raw = localStorage.getItem(HISTORY_KEY);
    const parsed: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed)
      ? parsed.filter(isStudyItem).map((item) => ({ ...item, level: normalizeStudyLevel(item.level) })).slice(0, HISTORY_LIMIT)
      : [];
  } catch {
    return [];
  }
}

function persistHistory(items: StudyItem[]) {
  try { localStorage.setItem(HISTORY_KEY, JSON.stringify(items)); } catch { /* storage full or disabled */ }
}

function Rich({ text }: { text: string }) {
  return <span dangerouslySetInnerHTML={{ __html: inline(text) }} />;
}

function formatDate(iso: string, lang: Lang) {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  return date.toLocaleDateString(lang === 'en' ? 'en-GB' : 'fr-FR', { day: 'numeric', month: 'short' });
}

function safeFileName(title: string) {
  return (title || 'fiche-revision').toLowerCase()
    .normalize('NFD').replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 60) || 'fiche-revision';
}

/** Study workspace: ask for a revision sheet, quiz, flashcard deck or plan. */
export function StudyPage({ connections, lang, t, onSettings }: {
  connections: Connection[];
  lang: Lang;
  t: TFunction;
  onSettings: () => void;
}) {
  const [kind, setKind] = useState<StudyKind>('sheet');
  const [topic, setTopic] = useState('');
  const [level, setLevel] = useState('');
  const [count, setCount] = useState(10);
  const [days, setDays] = useState(7);
  const [notes, setNotes] = useState('');
  const [attachments, setAttachments] = useState<Attachment[]>([]);
  const [connectionId, setConnectionId] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [copied, setCopied] = useState(false);
  const [history, setHistory] = useState<StudyItem[]>(loadHistory);
  const [current, setCurrent] = useState<StudyItem | null>(null);
  const copyTimer = useRef<number | undefined>(undefined);
  const resultRef = useRef<HTMLElement | null>(null);

  useEffect(() => () => { if (copyTimer.current) window.clearTimeout(copyTimer.current); }, []);
  // On narrow screens the result sits below the form: bring it into view.
  useEffect(() => {
    if (busy) resultRef.current?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }, [busy]);

  const activeConnectionId = useMemo(
    () => (connectionId && connections.some((c) => c.id === connectionId) ? connectionId : connections[0]?.id ?? ''),
    [connections, connectionId]
  );
  const activeKind = kindMeta(kind);
  // Keep saved old levels (Collège/Lycée) readable in the dropdown.
  const levelOptions = useMemo(() => {
    if (!level || LEVELS.some((item) => item.value === level)) return LEVELS;
    const key = studyLevelKey(level);
    return key ? [...LEVELS, { value: level, key }] : [...LEVELS, { value: level, key: '' }];
  }, [level]);

  const openItem = (item: StudyItem) => {
    setCurrent(item);
    setKind(item.material.kind);
    setTopic(item.topic || item.material.title);
    setLevel(normalizeStudyLevel(item.level));
    setNotes('');
    setAttachments([]);
    setError('');
    setCopied(false);
  };

  const removeItem = (id: string) => {
    setHistory((prev) => {
      const next = prev.filter((item) => item.id !== id);
      persistHistory(next);
      return next;
    });
    if (current?.id === id) setCurrent(null);
  };

  const pickFiles = async () => {
    try {
      const picked = await api()('files:pick');
      if (!picked.length) return;
      setAttachments((prev) => [...prev, ...picked].slice(0, 4));
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    }
  };

  const generate = async (override?: { kind?: StudyKind; topic?: string; count?: number; days?: number }) => {
    const nextKind = override?.kind ?? kind;
    const nextTopic = (override?.topic ?? topic).trim();
    if (!nextTopic || busy) return;
    if (!activeConnectionId) {
      setError(t('study.noConnection'));
      return;
    }
    const nextCount = override?.count ?? count;
    const nextDays = override?.days ?? days;
    setBusy(true);
    setError('');
    setCopied(false);
    try {
      const result = await api()('study:generate', {
        kind: nextKind,
        topic: nextTopic,
        level,
        count: nextKind === 'quiz' || nextKind === 'flashcards' ? nextCount : undefined,
        days: nextKind === 'plan' ? nextDays : undefined,
        notes: notes.trim() || undefined,
        attachments,
        connectionId: activeConnectionId,
        lang
      });
      const item: StudyItem = {
        id: `${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
        createdAt: new Date().toISOString(),
        topic: nextTopic,
        level,
        model: result.model,
        material: result.material
      };
      setCurrent(item);
      setKind(nextKind);
      setHistory((prev) => {
        const next = [item, ...prev.filter((entry) => entry.id !== item.id)].slice(0, HISTORY_LIMIT);
        persistHistory(next);
        return next;
      });
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    } finally {
      setBusy(false);
    }
  };

  const copyMaterial = async () => {
    if (!current) return;
    try {
      await api()('clipboard:write', { text: studyToMarkdown(current.material, lang) });
      setCopied(true);
      if (copyTimer.current) window.clearTimeout(copyTimer.current);
      copyTimer.current = window.setTimeout(() => setCopied(false), 1800);
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    }
  };

  const exportMaterial = () => {
    if (!current) return;
    try {
      const blob = new Blob([studyToMarkdown(current.material, lang)], { type: 'text/markdown;charset=utf-8' });
      const url = URL.createObjectURL(blob);
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = `${safeFileName(current.material.title)}.md`;
      document.body.appendChild(anchor);
      anchor.click();
      anchor.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 1000);
    } catch (e) {
      setError(String(e instanceof Error ? e.message : e));
    }
  };

  const applyExample = (example: (typeof EXAMPLES)[number]) => {
    setKind(example.kind);
    setTopic(t(example.topic));
    if (example.count) setCount(example.count);
    if (example.days) setDays(example.days);
    setLevel('');
    setNotes('');
    setAttachments([]);
    setError('');
  };

  return (
    <div className="study-page">
      <div className="study-layout">
        <aside className="study-side">
          <section className="card study-form">
            <span className="eyebrow">{t('study.formEyebrow')}</span>
            <h2>{t('study.formTitle')}</h2>
            <div className="study-kinds" role="radiogroup" aria-label={t('study.formTitle')}>
              {KINDS.map((item) => (
                <button
                  key={item.kind}
                  type="button"
                  role="radio"
                  aria-checked={kind === item.kind}
                  className={`study-kind ${kind === item.kind ? 'active' : ''}`}
                  onClick={() => setKind(item.kind)}
                >
                  <span className="study-kind-icon"><PapIcon name={item.icon} size={18} /></span>
                  <span className="study-kind-text">
                    <strong>{t(item.label)}</strong>
                    <small>{t(item.hint)}</small>
                  </span>
                </button>
              ))}
            </div>

            <label className="study-field">
              {t('study.topic')}
              <textarea
                className="field"
                rows={2}
                maxLength={600}
                value={topic}
                placeholder={t('study.topicPlaceholder')}
                onChange={(e) => setTopic(e.target.value)}
                onKeyDown={(e) => { if (e.key === 'Enter' && (e.ctrlKey || e.metaKey)) { e.preventDefault(); void generate(); } }}
              />
            </label>

            <div className={`study-row ${kind === 'sheet' ? 'single' : ''}`}>
              <label className="study-field">
                {t('study.level')}
                <select className="field" value={level} onChange={(e) => setLevel(e.target.value)}>
                  {levelOptions.map((item) => <option key={item.value || 'any'} value={item.value}>{item.key ? t(item.key) : item.value}</option>)}
                </select>
              </label>
              {kind === 'plan' ? (
                <label className="study-field">
                  {t('study.days')}
                  <select className="field" value={days} onChange={(e) => setDays(Number(e.target.value))}>
                    {[3, 5, 7, 14, 21].map((value) => <option key={value} value={value}>{t('study.daysValue', { count: value })}</option>)}
                  </select>
                </label>
              ) : kind !== 'sheet' ? (
                <label className="study-field">
                  {kind === 'quiz' ? t('study.count') : t('study.cardsCount')}
                  <select className="field" value={count} onChange={(e) => setCount(Number(e.target.value))}>
                    {[5, 10, 15, 20].map((value) => <option key={value} value={value}>{value}</option>)}
                  </select>
                </label>
              ) : null}
            </div>

            <label className="study-field">
              {t('study.notes')}
              <textarea
                className="field study-notes"
                rows={3}
                maxLength={30000}
                value={notes}
                placeholder={t('study.notesPlaceholder')}
                onChange={(e) => setNotes(e.target.value)}
              />
            </label>

            <div className="study-attach-row">
              <button type="button" className="btn btn-ghost btn-small" onClick={() => { void pickFiles(); }}>
                <PapIcon name="plus" size={13} /> {t('study.attachments')}
              </button>
              <span className="study-hint">{t('study.attachmentsHint')}</span>
            </div>
            {attachments.length > 0 && (
              <div className="study-attachments">
                {attachments.map((file, index) => (
                  <span className="attachment-file" key={`${file.name}-${index}`} title={file.name}>
                    <PapIcon name="layers" size={11} /> {file.name}
                    <button
                      type="button"
                      className="attachment-remove"
                      title={file.name}
                      onClick={() => setAttachments((prev) => prev.filter((_, i) => i !== index))}
                    >×</button>
                  </span>
                ))}
              </div>
            )}

            {connections.length > 0 ? (
              <label className="study-field">
                {t('study.connection')}
                <select className="field" value={activeConnectionId} onChange={(e) => setConnectionId(e.target.value)}>
                  {connections.map((connection) => (
                    <option key={connection.id} value={connection.id}>{connection.name} · {connection.model}</option>
                  ))}
                </select>
              </label>
            ) : (
              <div className="study-noconn">
                <p><PapIcon name="shield" size={14} /> {t('study.noConnection')}</p>
                <button type="button" className="btn btn-ghost btn-small" onClick={onSettings}>{t('study.openSettings')}</button>
              </div>
            )}

            {error && <div className="notice error">{error}</div>}

            <button
              type="button"
              className="btn btn-primary btn-block study-generate"
              disabled={!topic.trim() || busy || !activeConnectionId}
              onClick={() => { void generate(); }}
            >
              <PapIcon name={busy ? 'sparkles' : activeKind.icon} size={15} />
              {busy ? t('study.generating') : t(activeKind.action)}
            </button>
          </section>

          <section className="study-history">
            <div className="study-history-head">
              <span className="eyebrow">{t('study.history')}</span>
              {history.length > 0 && <span className="study-history-count">{history.length}</span>}
            </div>
            {history.length === 0 ? (
              <p className="study-history-empty">{t('study.noHistory')}</p>
            ) : (
              <div className="study-history-list">
                {history.map((item) => {
                  const meta = kindMeta(item.material.kind);
                  return (
                    <div className={`study-hist ${current?.id === item.id ? 'active' : ''}`} key={item.id}>
                      <button type="button" className="study-hist-open" onClick={() => openItem(item)}>
                        <PapIcon name={meta.icon} size={15} />
                        <span className="study-hist-text">
                          <strong>{item.material.title}</strong>
                          <small>{t(meta.label)}{formatDate(item.createdAt, lang) ? ` · ${formatDate(item.createdAt, lang)}` : ''}</small>
                        </span>
                      </button>
                      <button type="button" className="study-hist-del" title={t('study.delete')} aria-label={t('study.delete')} onClick={() => removeItem(item.id)}>×</button>
                    </div>
                  );
                })}
              </div>
            )}
          </section>
        </aside>

        <section className="study-result" ref={resultRef}>
          {busy ? (
            <div className="study-loading card">
              <div className="study-loading-orb"><PapIcon name={activeKind.icon} size={28} /></div>
              <h2>{t('study.generating')}</h2>
              <p>{t('study.generatingHint')}</p>
              <div className="study-loading-bars"><span /><span /><span /></div>
            </div>
          ) : current ? (
            <div className="study-card-result card">
              <header className="study-result-head">
                <div className="study-result-title">
                  <span className="study-type-chip"><PapIcon name={kindMeta(current.material.kind).icon} size={13} /> {t(kindMeta(current.material.kind).label)}</span>
                  <h2>{current.material.title}</h2>
                  {current.material.subject && <p>{current.material.subject}</p>}
                </div>
                <div className="study-actions">
                  <button type="button" className="btn btn-ghost btn-small" onClick={() => { void copyMaterial(); }}>
                    <PapIcon name="copy" size={13} /> {copied ? t('study.copied') : t('study.copy')}
                  </button>
                  <button type="button" className="btn btn-ghost btn-small" onClick={exportMaterial}>
                    <PapIcon name="download" size={13} /> {t('study.export')}
                  </button>
                </div>
              </header>

              {current.model && <div className="study-meta">{t('study.createdWith', { model: current.model })}</div>}

              {current.material.kind === 'sheet' && (
                <SheetView
                  key={current.id}
                  material={current.material}
                  t={t}
                  onQuiz={() => {
                    setKind('quiz');
                    void generate({
                      kind: 'quiz',
                      topic: current.topic || current.material.title,
                      count: Math.max(5, Math.min(10, count))
                    });
                  }}
                />
              )}
              {current.material.kind === 'quiz' && <QuizView key={current.id} material={current.material} t={t} />}
              {current.material.kind === 'flashcards' && <FlashcardsView key={current.id} material={current.material} t={t} />}
              {current.material.kind === 'plan' && <PlanView key={current.id} material={current.material} t={t} />}
            </div>
          ) : (
            <div className="study-empty">
              <div className="study-empty-icon"><PapIcon name="study" size={34} /></div>
              <h2>{t('study.emptyTitle')}</h2>
              <p>{t('study.emptySub')}</p>
              <div className="study-examples">
                <span className="eyebrow">{t('study.tryTitle')}</span>
                {EXAMPLES.map((example) => (
                  <button key={example.kind} type="button" className="study-example" onClick={() => applyExample(example)}>
                    <span className="study-example-icon"><PapIcon name={kindMeta(example.kind).icon} size={16} /></span>
                    <span>{t(example.label)}</span>
                  </button>
                ))}
              </div>
            </div>
          )}
        </section>
      </div>
    </div>
  );
}

function SheetView({ material, t, onQuiz }: {
  material: Extract<StudyMaterial, { kind: 'sheet' }>;
  t: TFunction;
  onQuiz: () => void;
}) {
  return (
    <div className="study-sheet">
      {material.summary && (
        <div className="study-summary">
          <span className="study-label">{t('study.summary')}</span>
          <p><Rich text={material.summary} /></p>
        </div>
      )}

      {material.sections.map((section, index) => (
        <article className="study-section" key={`${section.heading}-${index}`}>
          <h3><span className="study-section-num">{String(index + 1).padStart(2, '0')}</span>{section.heading}</h3>
          <ul>
            {section.points.map((point, pointIndex) => (
              <li key={pointIndex}><Rich text={point} /></li>
            ))}
          </ul>
          {section.formula && (
            <div className="study-formula">
              <span>{t('study.formula')}</span>
              <code>{section.formula}</code>
            </div>
          )}
          {section.tip && (
            <div className="study-tip">
              <PapIcon name="sparkles" size={14} />
              <p><strong>{t('study.tip')} : </strong><Rich text={section.tip} /></p>
            </div>
          )}
        </article>
      ))}

      {material.keyTerms.length > 0 && (
        <div className="study-block">
          <h3>{t('study.keyTerms')}</h3>
          <div className="study-terms-grid">
            {material.keyTerms.map((item, index) => (
              <div className="study-term" key={`${item.term}-${index}`}>
                <strong>{item.term}</strong>
                <p><Rich text={item.definition} /></p>
              </div>
            ))}
          </div>
        </div>
      )}

      {material.remember.length > 0 && (
        <div className="study-remember">
          <h3><PapIcon name="check" size={15} /> {t('study.remember')}</h3>
          <ul>
            {material.remember.map((line, index) => (
              <li key={index}><Rich text={line} /></li>
            ))}
          </ul>
        </div>
      )}

      <div className="study-sheet-cta">
        <button type="button" className="btn btn-primary" onClick={onQuiz}>
          <PapIcon name="quiz" size={15} /> {t('study.quizFromSheet')}
        </button>
      </div>
    </div>
  );
}

function QuizView({ material, t }: {
  material: Extract<StudyMaterial, { kind: 'quiz' }>;
  t: TFunction;
}) {
  const [answers, setAnswers] = useState<Record<number, number>>({});
  const total = material.questions.length;
  const answered = Object.keys(answers).length;
  const score = material.questions.reduce((sum, question, index) => sum + (answers[index] === question.answer ? 1 : 0), 0);
  const completed = total > 0 && answered === total;
  const percent = total ? Math.round((score / total) * 100) : 0;

  const choose = (questionIndex: number, optionIndex: number) => {
    if (answers[questionIndex] !== undefined) return;
    setAnswers((prev) => ({ ...prev, [questionIndex]: optionIndex }));
  };

  return (
    <div className="study-quiz">
      <div className="study-quiz-bar">
        <div className="study-quiz-stats">
          <strong>{t('study.quizProgress', { answered, total })}</strong>
          <span>{t('study.scoreLabel', { score, total })}</span>
        </div>
        <div className="study-progress"><span style={{ width: `${total ? (answered / total) * 100 : 0}%` }} /></div>
      </div>

      {material.questions.map((question, questionIndex) => {
        const selected = answers[questionIndex];
        const revealed = selected !== undefined;
        const correct = selected === question.answer;
        return (
          <article className={`study-quiz-q ${revealed ? (correct ? 'correct' : 'wrong') : ''}`} key={questionIndex}>
            <div className="study-quiz-qhead">
              <span className="study-qnum">{questionIndex + 1}</span>
              <h3><Rich text={question.question} /></h3>
            </div>
            <div className="study-options">
              {question.options.map((option, optionIndex) => {
                const isCorrectOption = revealed && optionIndex === question.answer;
                const isWrongSelected = revealed && selected === optionIndex && optionIndex !== question.answer;
                return (
                  <button
                    key={optionIndex}
                    type="button"
                    className={`study-option ${isCorrectOption ? 'correct' : ''} ${isWrongSelected ? 'wrong' : ''} ${selected === optionIndex ? 'selected' : ''}`}
                    disabled={revealed}
                    onClick={() => choose(questionIndex, optionIndex)}
                  >
                    <span className="study-option-letter">{String.fromCharCode(65 + optionIndex)}</span>
                    <span className="study-option-text"><Rich text={option} /></span>
                    {isCorrectOption && <span className="study-option-mark">✓</span>}
                    {isWrongSelected && <span className="study-option-mark">×</span>}
                  </button>
                );
              })}
            </div>
            {revealed && (
              <div className={`study-feedback ${correct ? 'ok' : 'bad'}`}>
                <strong>{correct ? t('study.correct') : t('study.wrong')}</strong>
                {!correct && (
                  <span>
                    {t('study.correctAnswer', { answer: `${String.fromCharCode(65 + question.answer)}.` })}{' '}
                    <Rich text={question.options[question.answer] ?? ''} />
                  </span>
                )}
                {question.explanation && <p><Rich text={question.explanation} /></p>}
              </div>
            )}
          </article>
        );
      })}

      {completed && (
        <div className="study-quiz-done">
          <span className="study-score-big">{score}<small>/{total}</small></span>
          <h3>{percent >= 80 ? t('study.scoreGreat') : percent >= 50 ? t('study.scoreGood') : t('study.scoreRetry')}</h3>
          <p>{t('study.scoreLabel', { score, total })} · {percent}%</p>
          <button type="button" className="btn btn-primary" onClick={() => setAnswers({})}>
            {t('study.restart')}
          </button>
        </div>
      )}
    </div>
  );
}

function FlashcardsView({ material, t }: {
  material: Extract<StudyMaterial, { kind: 'flashcards' }>;
  t: TFunction;
}) {
  const total = material.cards.length;
  const [index, setIndex] = useState(0);
  const [flipped, setFlipped] = useState(false);
  const [known, setKnown] = useState<Set<number>>(new Set());
  const [done, setDone] = useState(false);
  const card = material.cards[index];
  const mastered = known.size;

  const advance = (mark: 'known' | 'review') => {
    setKnown((prev) => {
      const next = new Set(prev);
      if (mark === 'known') next.add(index); else next.delete(index);
      return next;
    });
    setFlipped(false);
    if (index < total - 1) setIndex(index + 1);
    else setDone(true);
  };

  const restart = () => {
    setIndex(0); setFlipped(false); setKnown(new Set()); setDone(false);
  };

  const reviewUnknown = () => {
    const firstUnknown = material.cards.findIndex((_, cardIndex) => !known.has(cardIndex));
    setIndex(firstUnknown >= 0 ? firstUnknown : 0);
    setFlipped(false);
    setDone(false);
  };

  if (done) {
    const unknown = total - mastered;
    return (
      <div className="study-cards-done">
        <div className="study-done-icon"><PapIcon name="cards" size={28} /></div>
        <h3>{t('study.finishCards')}</h3>
        <p>{t('study.mastered', { known: mastered, total })}</p>
        <div className="study-progress"><span style={{ width: `${total ? (mastered / total) * 100 : 0}%` }} /></div>
        <p className="study-cards-done-hint">{unknown > 0 ? t('study.reviewHint', { count: unknown }) : t('study.allKnown')}</p>
        <div className="study-done-actions">
          {unknown > 0 && (
            <button type="button" className="btn btn-primary" onClick={reviewUnknown}>
              <PapIcon name="cards" size={14} /> {t('study.reviewUnknown', { count: unknown })}
            </button>
          )}
          <button type="button" className={`btn ${unknown > 0 ? 'btn-ghost' : 'btn-primary'}`} onClick={restart}>
            {t('study.again')}
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className="study-cards">
      <div className="study-cards-bar">
        <strong>{t('study.cardOf', { current: index + 1, total })}</strong>
        <span>{t('study.mastered', { known: mastered, total })}</span>
      </div>
      <div className="study-progress"><span style={{ width: `${total ? (mastered / total) * 100 : 0}%` }} /></div>

      <button
        type="button"
        className={`study-flashcard ${flipped ? 'flipped' : ''}`}
        onClick={() => setFlipped((value) => !value)}
        aria-label={t('study.flip')}
      >
        <span className="study-flashcard-side">{flipped ? t('study.back') : t('study.front')}</span>
        <span className="study-flashcard-body" key={`${index}-${flipped}`}>
          <Rich text={flipped ? card.back : card.front} />
        </span>
        <span className="study-flashcard-hint"><PapIcon name="cards" size={13} /> {t('study.flipHint')}</span>
      </button>

      <div className="study-card-nav">
        <button type="button" className="btn btn-ghost btn-small" disabled={index === 0} onClick={() => { setIndex(index - 1); setFlipped(false); }}>
          ← {t('study.previous')}
        </button>
        <button type="button" className="btn btn-ghost btn-small" onClick={() => setFlipped((value) => !value)}>
          {t('study.flip')}
        </button>
        <button type="button" className="btn btn-ghost btn-small" disabled={index >= total - 1} onClick={() => { setIndex(index + 1); setFlipped(false); }}>
          {t('study.next')} →
        </button>
      </div>

      <div className="study-card-mark">
        <button type="button" className="btn study-review-btn" onClick={() => advance('review')}>
          {t('study.review')}
        </button>
        <button type="button" className="btn btn-primary study-known-btn" onClick={() => advance('known')}>
          <PapIcon name="check" size={14} /> {t('study.known')}
        </button>
      </div>
    </div>
  );
}

function PlanView({ material, t }: {
  material: Extract<StudyMaterial, { kind: 'plan' }>;
  t: TFunction;
}) {
  const [done, setDone] = useState<Set<string>>(new Set());
  const total = material.days.reduce((sum, day) => sum + day.tasks.length, 0);
  const count = done.size;
  const percent = total ? Math.round((count / total) * 100) : 0;

  const toggle = (key: string) => {
    setDone((prev) => {
      const next = new Set(prev);
      if (next.has(key)) next.delete(key); else next.add(key);
      return next;
    });
  };

  return (
    <div className="study-plan">
      <div className="study-quiz-bar">
        <div className="study-quiz-stats">
          <strong>{t('study.tasksDone', { done: count, total })}</strong>
          <span>{percent}%</span>
        </div>
        <div className="study-progress"><span style={{ width: `${percent}%` }} /></div>
      </div>

      {material.days.map((day, dayIndex) => (
        <article className="study-day" key={`${day.day}-${dayIndex}`}>
          <div className="study-day-badge">
            <span>{t('study.day', { day: day.day })}</span>
            <small>{day.duration}</small>
          </div>
          <div className="study-day-body">
            <h3><Rich text={day.title} /></h3>
            {day.goal && (
              <p className="study-day-goal"><strong>{t('study.goal')} :</strong> <Rich text={day.goal} /></p>
            )}
            <ul className="study-tasks">
              {day.tasks.map((task, taskIndex) => {
                const key = `${dayIndex}-${taskIndex}`;
                const checked = done.has(key);
                return (
                  <li key={key}>
                    <label className={`study-task ${checked ? 'done' : ''}`}>
                      <input type="checkbox" checked={checked} onChange={() => toggle(key)} />
                      <span><Rich text={task} /></span>
                    </label>
                  </li>
                );
              })}
            </ul>
          </div>
        </article>
      ))}

      {total > 0 && count === total && (
        <div className="study-plan-done">
          <PapIcon name="check" size={18} />
          <span>{t('study.planDone')}</span>
        </div>
      )}
    </div>
  );
}
