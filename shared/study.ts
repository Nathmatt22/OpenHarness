/**
 * Study workspace: prompts, response normalisation and Markdown export.
 *
 * The provider returns strict JSON, but real models sometimes wrap it in a
 * code fence or rename a field. This module keeps the renderer safe from those
 * differences: every field is bounded and typed before it reaches React.
 */

export type StudyKind = 'sheet' | 'quiz' | 'flashcards' | 'plan';
export type StudyLang = 'fr' | 'en';

export interface StudySheetSection {
  heading: string;
  points: string[];
  formula?: string;
  tip?: string;
}

export interface StudyTerm { term: string; definition: string; }

export interface StudySheet {
  kind: 'sheet';
  title: string;
  subject: string;
  summary: string;
  sections: StudySheetSection[];
  keyTerms: StudyTerm[];
  remember: string[];
}

export interface StudyQuizQuestion {
  question: string;
  options: string[];
  answer: number;
  explanation: string;
}

export interface StudyQuiz {
  kind: 'quiz';
  title: string;
  subject: string;
  questions: StudyQuizQuestion[];
}

export interface StudyCard { front: string; back: string; }

export interface StudyFlashcards {
  kind: 'flashcards';
  title: string;
  subject: string;
  cards: StudyCard[];
}

export interface StudyPlanDay {
  day: number;
  title: string;
  duration: string;
  goal: string;
  tasks: string[];
}

export interface StudyPlan {
  kind: 'plan';
  title: string;
  subject: string;
  days: StudyPlanDay[];
}

export type StudyMaterial = StudySheet | StudyQuiz | StudyFlashcards | StudyPlan;

/** Structural check for saved study material coming from localStorage. */
export function isStudyMaterial(value: unknown): value is StudyMaterial {
  const material = objectRecord(value);
  if (!material) return false;
  const strings = (candidate: unknown) => Array.isArray(candidate) && candidate.every((item) => typeof item === 'string');
  const records = (candidate: unknown) => Array.isArray(candidate) && candidate.every((item) => !!objectRecord(item));
  switch (material.kind) {
    case 'sheet':
      return typeof material.title === 'string' && typeof material.subject === 'string' && typeof material.summary === 'string'
        && records(material.sections) && (material.sections as any[]).every((section) => typeof section.heading === 'string' && strings(section.points))
        && records(material.keyTerms) && (material.keyTerms as any[]).every((term) => typeof term.term === 'string' && typeof term.definition === 'string')
        && strings(material.remember);
    case 'quiz':
      return typeof material.title === 'string' && typeof material.subject === 'string'
        && records(material.questions) && (material.questions as any[]).every((question) =>
          typeof question.question === 'string' && strings(question.options) && typeof question.answer === 'number'
          && typeof question.explanation === 'string');
    case 'flashcards':
      return typeof material.title === 'string' && typeof material.subject === 'string'
        && records(material.cards) && (material.cards as any[]).every((card) => typeof card.front === 'string' && typeof card.back === 'string');
    case 'plan':
      return typeof material.title === 'string' && typeof material.subject === 'string'
        && records(material.days) && (material.days as any[]).every((day) =>
          typeof day.day === 'number' && typeof day.title === 'string' && typeof day.duration === 'string'
          && typeof day.goal === 'string' && strings(day.tasks));
    default:
      return false;
  }
}

export interface StudyRequest {
  kind: StudyKind;
  topic: string;
  level?: string;
  count?: number;
  days?: number;
  notes?: string;
  lang?: StudyLang;
}

export interface StudyLevelOption {
  value: string;
  key: string;
}

/** Levels offered in the study form. Values stay in French so saved history keeps a stable key. */
export const STUDY_LEVELS: StudyLevelOption[] = [
  { value: '', key: 'study.levelAny' },
  { value: '6ème', key: 'study.level6eme' },
  { value: '5ème', key: 'study.level5eme' },
  { value: '4ème', key: 'study.level4eme' },
  { value: '3ème', key: 'study.level3eme' },
  { value: '2nde', key: 'study.level2nde' },
  { value: '1ère', key: 'study.level1ere' },
  { value: 'Terminale', key: 'study.levelTerminale' },
  { value: 'Licence', key: 'study.levelLicence' },
  { value: 'Master', key: 'study.levelMaster' },
  { value: 'Concours ou examen', key: 'study.levelConcours' }
];

/** Old broad levels kept readable in saved history. */
const LEGACY_STUDY_LEVELS: Record<string, { value: string; key: string }> = {
  'collège': { value: 'Collège', key: 'study.levelCollege' },
  'college': { value: 'Collège', key: 'study.levelCollege' },
  'middle school': { value: 'Collège', key: 'study.levelCollege' },
  'lycée': { value: 'Lycée', key: 'study.levelLycee' },
  'lycee': { value: 'Lycée', key: 'study.levelLycee' },
  'high school': { value: 'Lycée', key: 'study.levelLycee' }
};

/** Unaccented spellings accepted for saved class levels. */
const LEVEL_ALIASES: Record<string, string> = {
  '6eme': '6ème', '5eme': '5ème', '4eme': '4ème', '3eme': '3ème', '1ere': '1ère'
};

/**
 * Convert a saved level to its stable value. Canonical class values are kept,
 * old lycée/collège values are mapped to their legacy value (readable in the UI)
 * and unknown values are preserved as trimmed text.
 */
export function normalizeStudyLevel(value: unknown): string {
  const level = String(value ?? '').trim().slice(0, 80);
  if (!level) return '';
  const lower = level.toLowerCase();
  const canonical = STUDY_LEVELS.find((entry) => entry.value.toLowerCase() === lower);
  if (canonical) return canonical.value;
  return LEVEL_ALIASES[lower] ?? LEGACY_STUDY_LEVELS[lower]?.value ?? level;
}

/** Translation key for a saved level, including old lycée/collège values. */
export function studyLevelKey(value: string): string | null {
  const normalized = normalizeStudyLevel(value);
  if (!normalized) return 'study.levelAny';
  const canonical = STUDY_LEVELS.find((entry) => entry.value === normalized);
  if (canonical) return canonical.key;
  const legacy = Object.values(LEGACY_STUDY_LEVELS).find((entry) => entry.value === normalized);
  return legacy?.key ?? null;
}

/** Clamp the user's request to the ranges the UI supports. */
export function normalizeStudyRequest(input: Partial<StudyRequest>): StudyRequest {
  const kinds: StudyKind[] = ['sheet', 'quiz', 'flashcards', 'plan'];
  const kind = kinds.includes(input.kind as StudyKind) ? (input.kind as StudyKind) : 'sheet';
  const topic = String(input.topic ?? '').trim().slice(0, 600);
  const level = normalizeStudyLevel(input.level);
  const notes = String(input.notes ?? '').trim().slice(0, 30_000);
  const count = Math.min(20, Math.max(3, Math.round(Number(input.count) || 10)));
  const days = Math.min(30, Math.max(1, Math.round(Number(input.days) || 7)));
  return {
    kind, topic, level, notes, count, days,
    lang: input.lang === 'en' ? 'en' : 'fr'
  };
}

const STUDY_SYSTEM = [
  'Tu es un professeur particulier expérimenté. Tu crées des supports de révision exacts, clairs et adaptés au niveau demandé.',
  'Tu réponds UNIQUEMENT par un objet JSON valide : aucun texte avant ou après, aucune balise Markdown, aucun commentaire.',
  'Toutes les chaînes sont rédigées dans la langue demandée.',
  'N’invente jamais un fait, une date ou une formule. Si une information est incertaine, reste général et exact.',
  'Pour les formules, utilise une notation texte lisible (ex. E = mc², a² + b² = c²).'
].join('\n');

/** Build the user request for the requested study material. */
export function buildStudyPrompt(input: StudyRequest): { system: string; user: string } {
  const req = normalizeStudyRequest(input);
  const language = req.lang === 'en' ? 'English' : 'français';
  const level = req.level || (req.lang === 'en' ? 'not specified' : 'non précisé');
  const lines = [
    `Langue de rédaction : ${language}.`,
    `Niveau : ${level}.`,
    `Sujet / demande de l’élève : ${req.topic}`,
    req.notes ? `\nNotes ou cours fournis par l’élève (à respecter en priorité) :\n${req.notes}` : '',
    ''
  ];

  if (req.kind === 'sheet') {
    lines.push(
      'Crée une fiche de révision complète et mémorisable.',
      'Format JSON attendu :',
      '{',
      '  "title": "Titre clair du chapitre",',
      '  "subject": "Matière",',
      '  "summary": "Résumé en 2 à 3 phrases",',
      '  "sections": [',
      '    { "heading": "Titre de la partie", "points": ["Point essentiel expliqué", "..."], "tip": "Astuce ou piège fréquent (facultatif)", "formula": "Formule à retenir (facultatif, uniquement si utile)" }',
      '  ],',
      '  "keyTerms": [ { "term": "Mot clé", "definition": "Définition courte" } ],',
      '  "remember": ["À retenir 1", "À retenir 2"]',
      '}',
      'Contraintes : 4 à 6 sections, 3 à 5 points par section, 5 à 8 mots clés, 3 à 5 éléments dans « remember ». Les points doivent expliquer, pas seulement lister. Ajoute des moyens mnémotechniques ou des pièges quand c’est pertinent.'
    );
  } else if (req.kind === 'quiz') {
    lines.push(
      `Crée un QCM de ${req.count} questions pour tester la compréhension et la mémorisation.`,
      'Format JSON attendu :',
      '{',
      '  "title": "Titre du quiz",',
      '  "subject": "Matière",',
      '  "questions": [',
      '    { "question": "Énoncé clair", "options": ["Réponse A", "Réponse B", "Réponse C", "Réponse D"], "answer": 0, "explanation": "Explication courte" }',
      '  ]',
      '}',
      `Contraintes : exactement ${req.count} questions, exactement 4 options par question, une seule bonne réponse. « answer » est l’index de la bonne réponse (0 pour la première option, 1 pour la deuxième, etc.). Les mauvaises réponses doivent être plausibles. Varie la difficulté et les angles. Chaque explication dit pourquoi la bonne réponse est correcte et pourquoi le piège principal est faux.`
    );
  } else if (req.kind === 'flashcards') {
    lines.push(
      `Crée ${req.count} flashcards recto-verso pour une révision active.`,
      'Format JSON attendu :',
      '{',
      '  "title": "Titre du paquet",',
      '  "subject": "Matière",',
      '  "cards": [ { "front": "Question ou terme au recto", "back": "Réponse claire au verso" } ]',
      '}',
      `Contraintes : exactement ${req.count} cartes, sans doublon. Le recto pose une question précise ou donne un terme ; le verso répond en 1 à 3 phrases (ou une formule). Couvre les notions essentielles et les confusions fréquentes.`
    );
  } else {
    lines.push(
      `Crée un plan de révision réaliste sur ${req.days} jour(s).`,
      'Format JSON attendu :',
      '{',
      '  "title": "Titre du plan",',
      '  "subject": "Matière",',
      '  "days": [',
      '    { "day": 1, "title": "Thème du jour", "duration": "45 min", "goal": "Ce que l’élève doit savoir faire à la fin", "tasks": ["Tâche concrète 1", "Tâche concrète 2"] }',
      '  ]',
      '}',
      `Contraintes : exactement ${req.days} jour(s), numérotés à partir de 1. Durée réaliste (30 à 90 min par jour). 2 à 4 tâches concrètes par jour (relire, refaire un exercice, s’auto-tester…). Alterne découverte, entraînement actif et révision espacée. Le dernier jour doit inclure un test ou un bilan sans support.`
    );
  }
  return { system: STUDY_SYSTEM, user: lines.filter((line) => line !== undefined).join('\n') };
}

function asText(value: unknown, max = 4000): string {
  if (typeof value === 'string') return value.trim().slice(0, max);
  if (typeof value === 'number' && Number.isFinite(value)) return String(value);
  return '';
}

function asTextList(value: unknown, maxItems = 16, maxLen = 1200): string[] {
  const list = Array.isArray(value) ? value : (typeof value === 'string' ? [value] : []);
  return list
    .map((item) => {
      if (typeof item === 'string' || typeof item === 'number') return asText(item, maxLen);
      if (item && typeof item === 'object') {
        const record = item as Record<string, unknown>;
        return asText(record.text ?? record.content ?? record.task ?? record.point ?? record.label, maxLen);
      }
      return '';
    })
    .filter(Boolean)
    .slice(0, maxItems);
}

function objectRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : null;
}

/** Find the JSON payload in a model answer (fenced blocks, prefixed prose or plain). */
export function extractStudyJson(raw: string): unknown {
  const original = String(raw ?? '').replace(/^\uFEFF/, '').trim();
  const tryParse = (candidate: string): unknown => {
    try { return JSON.parse(candidate); } catch { return undefined; }
  };
  const blocks = [...original.matchAll(/```([a-zA-Z0-9_-]*)[ \t]*\r?\n?([\s\S]*?)```/g)];
  // Prefer an explicitly labelled JSON block, then any block that parses.
  blocks.sort((left, right) => Number(right[1].toLowerCase() === 'json') - Number(left[1].toLowerCase() === 'json'));
  for (const block of blocks) {
    const parsed = tryParse(block[2].trim());
    if (parsed !== undefined) return parsed;
  }
  const direct = tryParse(original);
  if (direct !== undefined) return direct;
  const open = original.indexOf('{');
  const close = original.lastIndexOf('}');
  if (open >= 0 && close > open) {
    const parsed = tryParse(original.slice(open, close + 1));
    if (parsed !== undefined) return parsed;
  }
  const arrayOpen = original.indexOf('[');
  const arrayClose = original.lastIndexOf(']');
  if (arrayOpen >= 0 && arrayClose > arrayOpen) {
    const parsed = tryParse(original.slice(arrayOpen, arrayClose + 1));
    if (parsed !== undefined) return parsed;
  }
  throw new Error('La réponse du modèle n’est pas un JSON valide. Réessayez.');
}

function parseSheet(data: unknown, raw: string): StudySheet {
  const record = objectRecord(data);
  if (!record) {
    // Last resort for a model that ignored JSON: keep a readable Markdown sheet.
    const text = String(raw ?? '').trim();
    if (!text) throw new Error('La fiche générée est vide. Réessayez.');
    const titleLine = /^#\s+(.+)$/m.exec(text)?.[1]?.trim() || 'Fiche de révision';
    const sections: StudySheetSection[] = [];
    const chunks = text.split(/^##+\s+/m).slice(1);
    for (const chunk of chunks) {
      const [first, ...rest] = chunk.split('\n');
      const points = rest.map((line) => line.replace(/^\s*[-*•]\s+/, '').trim()).filter(Boolean).slice(0, 8);
      sections.push({ heading: first.trim() || 'Points clés', points: points.length ? points : [rest.join(' ').trim()].filter(Boolean) });
    }
    if (!sections.length) {
      const points = text.split('\n').map((line) => line.replace(/^\s*[-*•]\s+/, '').trim()).filter((line) => line && !line.startsWith('#')).slice(0, 10);
      sections.push({ heading: 'Essentiel', points: points.length ? points : [text.slice(0, 1000)] });
    }
    return {
      kind: 'sheet', title: titleLine, subject: '', summary: sections[0]?.points[0] ?? '',
      sections, keyTerms: [], remember: []
    };
  }

  const sections: StudySheetSection[] = [];
  for (const item of Array.isArray(record.sections) ? record.sections : []) {
    const section = objectRecord(item);
    if (!section) continue;
    const heading = asText(section.heading ?? section.title ?? section.name, 180);
    const rawPoints = section.points ?? section.content ?? section.items ?? section.bullets;
    const points = asTextList(rawPoints, 10, 1500);
    if (!heading && !points.length) continue;
    sections.push({
      heading: heading || 'Points clés',
      points: points.length ? points : [asText(section.content, 1500)].filter(Boolean),
      formula: asText(section.formula ?? section.formule, 400) || undefined,
      tip: asText(section.tip ?? section.astuce ?? section.warning ?? section.pitfall, 600) || undefined
    });
  }
  if (!sections.length) {
    const flat = asTextList(record.points ?? record.content ?? record.keyPoints, 12, 1500);
    if (flat.length) sections.push({ heading: 'Essentiel', points: flat });
  }
  if (!sections.length) throw new Error('La fiche générée ne contient aucune section. Réessayez.');

  const keyTerms: StudyTerm[] = [];
  for (const item of Array.isArray(record.keyTerms ?? record.key_terms ?? record.terms ?? record.glossary) ? (record.keyTerms ?? record.key_terms ?? record.terms ?? record.glossary) as unknown[] : []) {
    const term = objectRecord(item);
    if (!term) continue;
    const name = asText(term.term ?? term.name ?? term.word, 140);
    const definition = asText(term.definition ?? term.meaning ?? term.text, 600);
    if (name && definition) keyTerms.push({ term: name, definition });
  }

  return {
    kind: 'sheet',
    title: asText(record.title ?? record.titre, 160) || 'Fiche de révision',
    subject: asText(record.subject ?? record.matter ?? record.matiere ?? record.matière, 80),
    summary: asText(record.summary ?? record.intro ?? record.introduction, 1200),
    sections: sections.slice(0, 10),
    keyTerms: keyTerms.slice(0, 12),
    remember: asTextList(record.remember ?? record.aRetenir ?? record.keyTakeaways ?? record.toRemember, 8, 600)
  };
}

function resolveAnswer(raw: unknown, options: string[]): number {
  if (typeof raw === 'number' && Number.isInteger(raw)) {
    return raw >= 0 && raw < options.length ? raw : -1;
  }
  if (typeof raw === 'string') {
    const value = raw.trim();
    if (/^[A-Fa-f]$/.test(value)) {
      const index = value.toUpperCase().charCodeAt(0) - 65;
      return index >= 0 && index < options.length ? index : -1;
    }
    if (/^\d+$/.test(value)) {
      const index = Number(value);
      return index >= 0 && index < options.length ? index : -1;
    }
    const exact = options.findIndex((option) => option.trim().toLowerCase() === value.toLowerCase());
    if (exact >= 0) return exact;
    const letter = /^([A-Fa-f])\s*[).:-]/.exec(value)?.[1];
    if (letter) {
      const index = letter.toUpperCase().charCodeAt(0) - 65;
      return index >= 0 && index < options.length ? index : -1;
    }
  }
  return -1;
}

function parseQuiz(data: unknown): StudyQuiz {
  const root: unknown[] = Array.isArray(data)
    ? data
    : (Array.isArray(objectRecord(data)?.questions) ? objectRecord(data)!.questions as unknown[] : []);
  const record = objectRecord(data);
  const questions: StudyQuizQuestion[] = [];
  for (const item of root) {
    const q = objectRecord(item);
    if (!q) continue;
    const question = asText(q.question ?? q.prompt ?? q.q ?? q.text, 1000);
    const rawOptions = q.options ?? q.choices ?? q.answers ?? q.propositions;
    const options = asTextList(rawOptions, 6, 500).filter(Boolean);
    if (!question || options.length < 2) continue;
    const rawAnswer = q.answer ?? q.answerIndex ?? q.correct ?? q.correctAnswer ?? q.correct_index ?? q.index;
    const answer = resolveAnswer(rawAnswer, options);
    if (answer < 0) continue;
    questions.push({
      question, options, answer,
      explanation: asText(q.explanation ?? q.rationale ?? q.justification ?? q.why, 1000)
    });
  }
  if (!questions.length) throw new Error('Le quiz généré est vide ou illisible. Réessayez.');
  return {
    kind: 'quiz',
    title: asText(record?.title ?? record?.titre, 160) || 'Quiz de révision',
    subject: asText(record?.subject ?? record?.matiere ?? record?.matière, 80),
    questions: questions.slice(0, 30)
  };
}

function parseFlashcards(data: unknown): StudyFlashcards {
  const record = objectRecord(data);
  const root: unknown[] = Array.isArray(data)
    ? data
    : (Array.isArray(record?.cards ?? record?.flashcards) ? (record!.cards ?? record!.flashcards) as unknown[] : []);
  const cards: StudyCard[] = [];
  for (const item of root) {
    const card = objectRecord(item);
    if (!card) continue;
    const front = asText(card.front ?? card.question ?? card.term ?? card.recto, 800);
    const back = asText(card.back ?? card.answer ?? card.definition ?? card.verso, 1500);
    if (front && back) cards.push({ front, back });
  }
  if (!cards.length) throw new Error('Les flashcards générées sont vides ou illisibles. Réessayez.');
  return {
    kind: 'flashcards',
    title: asText(record?.title ?? record?.titre, 160) || 'Flashcards',
    subject: asText(record?.subject ?? record?.matiere ?? record?.matière, 80),
    cards: cards.slice(0, 40)
  };
}

function parsePlan(data: unknown): StudyPlan {
  const record = objectRecord(data);
  const root: unknown[] = Array.isArray(data)
    ? data
    : (Array.isArray(record?.days ?? record?.plan ?? record?.schedule) ? (record!.days ?? record!.plan ?? record!.schedule) as unknown[] : []);
  const days: StudyPlanDay[] = [];
  root.forEach((item, index) => {
    const day = objectRecord(item);
    if (!day) return;
    const durationRaw = day.duration ?? day.time ?? day.duree ?? day.durée;
    const duration = typeof durationRaw === 'number' ? `${durationRaw} min` : asText(durationRaw, 60);
    const tasks = asTextList(day.tasks ?? day.actions ?? day.steps ?? day.activities ?? day.items, 8, 600);
    const goal = asText(day.goal ?? day.objective ?? day.objectif, 500);
    const title = asText(day.title ?? day.topic ?? day.theme ?? day.focus, 200);
    if (!title && !tasks.length && !goal) return;
    days.push({
      day: Number.isFinite(Number(day.day)) ? Math.max(1, Math.round(Number(day.day))) : index + 1,
      title: title || `Jour ${index + 1}`,
      duration: duration || '45 min',
      goal,
      tasks: tasks.length ? tasks : [goal].filter(Boolean)
    });
  });
  if (!days.length) throw new Error('Le plan de révision généré est vide ou illisible. Réessayez.');
  return {
    kind: 'plan',
    title: asText(record?.title ?? record?.titre, 160) || 'Plan de révision',
    subject: asText(record?.subject ?? record?.matiere ?? record?.matière, 80),
    days: days.slice(0, 30)
  };
}

/** Parse and normalise a model answer into a typed study material. */
export function parseStudyResponse(kind: StudyKind, raw: string): StudyMaterial {
  if (kind === 'sheet') {
    let data: unknown;
    try {
      data = extractStudyJson(raw);
    } catch {
      // A sheet is still useful as plain Markdown when the model ignored JSON.
      return parseSheet(null, raw);
    }
    return parseSheet(data, raw);
  }
  const data = extractStudyJson(raw);
  if (kind === 'quiz') return parseQuiz(data);
  if (kind === 'flashcards') return parseFlashcards(data);
  return parsePlan(data);
}

/** Plain Markdown export for copying or saving a study material. */
export function studyToMarkdown(material: StudyMaterial, lang: StudyLang = 'fr'): string {
  const fr = lang !== 'en';
  const subjectLine = material.subject ? `*${material.subject}*\n\n` : '';
  if (material.kind === 'sheet') {
    const out = [`# ${material.title}`, '', subjectLine + (material.summary ? `${material.summary}\n` : '')];
    for (const section of material.sections) {
      out.push(`## ${section.heading}`);
      for (const point of section.points) out.push(`- ${point}`);
      if (section.formula) out.push('', `> ${fr ? 'Formule' : 'Formula'} : ${section.formula}`);
      if (section.tip) out.push('', `> ${fr ? 'Astuce' : 'Tip'} : ${section.tip}`);
      out.push('');
    }
    if (material.keyTerms.length) {
      out.push(`## ${fr ? 'Mots clés' : 'Key terms'}`);
      for (const item of material.keyTerms) out.push(`- **${item.term}** : ${item.definition}`);
      out.push('');
    }
    if (material.remember.length) {
      out.push(`## ${fr ? 'À retenir' : 'Remember'}`);
      for (const line of material.remember) out.push(`- ${line}`);
      out.push('');
    }
    return out.join('\n').trim() + '\n';
  }
  if (material.kind === 'quiz') {
    const out = [`# ${material.title}`, '', subjectLine.trim()];
    material.questions.forEach((question, index) => {
      out.push(`## ${fr ? 'Question' : 'Question'} ${index + 1}`, '', question.question, '');
      question.options.forEach((option, optionIndex) => out.push(`- ${String.fromCharCode(65 + optionIndex)}. ${option}`));
      out.push('', `**${fr ? 'Réponse' : 'Answer'} :** ${String.fromCharCode(65 + question.answer)}${question.explanation ? ` — ${question.explanation}` : ''}`, '');
    });
    return out.join('\n').trim() + '\n';
  }
  if (material.kind === 'flashcards') {
    const out = [`# ${material.title}`, '', subjectLine.trim()];
    material.cards.forEach((card, index) => {
      out.push(`## ${fr ? 'Carte' : 'Card'} ${index + 1}`, '', `**${fr ? 'Recto' : 'Front'} :** ${card.front}`, '', `**${fr ? 'Verso' : 'Back'} :** ${card.back}`, '');
    });
    return out.join('\n').trim() + '\n';
  }
  const out = [`# ${material.title}`, '', subjectLine.trim()];
  for (const day of material.days) {
    out.push(`## ${fr ? 'Jour' : 'Day'} ${day.day} — ${day.title} (${day.duration})`, '');
    if (day.goal) out.push(`**${fr ? 'Objectif' : 'Goal'} :** ${day.goal}`, '');
    for (const task of day.tasks) out.push(`- [ ] ${task}`);
    out.push('');
  }
  return out.join('\n').trim() + '\n';
}
