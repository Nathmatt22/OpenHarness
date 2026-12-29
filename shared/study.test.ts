import { describe, expect, it } from 'vitest';
import {
  STUDY_LEVELS, buildStudyPrompt, isStudyMaterial, normalizeStudyRequest, normalizeStudyLevel, parseStudyResponse,
  studyLevelKey, studyToMarkdown
} from './study';

describe('study workspace helpers', () => {
  it('clamps the request and writes the requested count into the prompt', () => {
    const request = normalizeStudyRequest({ kind: 'quiz', topic: 'Les fractions', count: 99, days: 0, lang: 'en' });
    expect(request.count).toBe(20);
    expect(request.days).toBe(7);
    const prompt = buildStudyPrompt(request);
    expect(prompt.system).toContain('JSON valide');
    expect(prompt.user).toContain('exactement 20 questions');
    expect(prompt.user).toContain('English');
  });

  it('offers school classes and migrates old levels without losing them', () => {
    const values = STUDY_LEVELS.map((entry) => entry.value);
    expect(values).toContain('6ème');
    expect(values).toContain('Terminale');
    expect(values).not.toContain('Collège');
    expect(values).not.toContain('Lycée');
    expect(normalizeStudyLevel('Collège')).toBe('Collège');
    expect(normalizeStudyLevel('Lycée')).toBe('Lycée');
    expect(normalizeStudyLevel('6eme')).toBe('6ème');
    expect(normalizeStudyLevel('6ème')).toBe('6ème');
    expect(normalizeStudyLevel(' 2nde ')).toBe('2nde');
    expect(studyLevelKey('Lycée')).toBe('study.levelLycee');
    expect(studyLevelKey('Terminale')).toBe('study.levelTerminale');
    expect(normalizeStudyRequest({ topic: 'Maths', level: 'Collège' }).level).toBe('Collège');
  });

  it('parses a fenced quiz and resolves a letter answer', () => {
    const raw = 'Voici le quiz :\n```json\n{"title":"Fractions","subject":"Maths","questions":[' +
      '{"question":"1/2 + 1/4 ?","options":["1/6","3/4","2/6","1/8"],"answer":"B","explanation":"On met au même dénominateur."},' +
      '{"question":"Invalide","options":["A"],"answer":3,"explanation":"x"}' +
      ']}\n```';
    const material = parseStudyResponse('quiz', raw);
    expect(material.kind).toBe('quiz');
    if (material.kind !== 'quiz') return;
    expect(material.title).toBe('Fractions');
    expect(material.questions).toHaveLength(1);
    expect(material.questions[0].answer).toBe(1);
    expect(material.questions[0].options[1]).toBe('3/4');
  });

  it('normalises sheet sections, key terms and remember points', () => {
    const raw = JSON.stringify({
      title: 'La photosynthèse',
      subject: 'SVT',
      summary: 'Les plantes fabriquent de la matière organique.',
      sections: [{ heading: 'Définition', points: ['Besoin de lumière', 'Besoin de CO2'], tip: 'Piège classique' }],
      keyTerms: [{ term: 'Chlorophylle', definition: 'Pigment vert' }],
      remember: ['Équation : 6 CO2 + 6 H2O → C6H12O6 + 6 O2']
    });
    const material = parseStudyResponse('sheet', raw);
    expect(material.kind).toBe('sheet');
    if (material.kind !== 'sheet') return;
    expect(material.sections[0].points).toHaveLength(2);
    expect(material.keyTerms[0].term).toBe('Chlorophylle');
    expect(studyToMarkdown(material, 'fr')).toContain('## Définition');
  });

  it('keeps a Markdown fiche readable when the model ignored JSON', () => {
    const raw = '# Les fractions\n\n## Addition\n- Même dénominateur\n- Simplifier\n';
    const material = parseStudyResponse('sheet', raw);
    expect(material.kind).toBe('sheet');
    if (material.kind !== 'sheet') return;
    expect(material.title).toBe('Les fractions');
    expect(material.sections[0].heading).toBe('Addition');
    expect(material.sections[0].points).toContain('Même dénominateur');
  });

  it('finds the study JSON block even when another code block comes first', () => {
    const raw = 'Exemple de code :\n```js\nconsole.log(1)\n```\n\nVoici le quiz :\n```json\n{"title":"Quiz","questions":[{"question":"Q","options":["A","B"],"answer":0,"explanation":"x"}]}\n```';
    const material = parseStudyResponse('quiz', raw);
    expect(material.kind).toBe('quiz');
    if (material.kind === 'quiz') expect(material.questions).toHaveLength(1);
  });

  it('rejects a malformed history material instead of crashing the page', () => {
    expect(isStudyMaterial({ kind: 'sheet' })).toBe(false);
    expect(isStudyMaterial({ kind: 'quiz', title: 'Q', subject: '', questions: 'nope' })).toBe(false);
    expect(isStudyMaterial({ kind: 'sheet', title: 'T', subject: '', summary: '', sections: [], keyTerms: [], remember: [] })).toBe(true);
  });

  it('parses flashcards and study plans from bare arrays', () => {
    const cards = parseStudyResponse('flashcards', JSON.stringify([
      { front: 'Hello', back: 'Bonjour' },
      { question: 'Bye', answer: 'Au revoir' }
    ]));
    expect(cards.kind).toBe('flashcards');
    if (cards.kind === 'flashcards') expect(cards.cards).toHaveLength(2);

    const plan = parseStudyResponse('plan', JSON.stringify({
      title: 'Brevet', days: [{ title: 'Maths', duration: 45, tasks: ['Refaire un exercice', { text: 'S’auto-tester' }] }]
    }));
    expect(plan.kind).toBe('plan');
    if (plan.kind === 'plan') {
      expect(plan.days[0].day).toBe(1);
      expect(plan.days[0].duration).toBe('45 min');
      expect(plan.days[0].tasks).toEqual(['Refaire un exercice', 'S’auto-tester']);
    }
  });
});
