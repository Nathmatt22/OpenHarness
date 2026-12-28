import { describe, it, expect } from 'vitest';
import {
  artifactDocument, artifactFileName, artifactTitle, extractArtifacts, replaceArtifactCode
} from './artifacts';

describe('artifact extraction', () => {
  it('splits prose and an html fence', () => {
    const parts = extractArtifacts('Voici la page :\n\n```html\n<h1>Bonjour</h1>\n```\n\nDites-moi.', 'm1');
    expect(parts.map((part) => part.type)).toEqual(['text', 'artifact', 'text']);
    const artifact = parts[1];
    if (artifact.type !== 'artifact') throw new Error('expected an artifact');
    expect(artifact.id).toBe('m1:1');
    expect(artifact.index).toBe(1);
    expect(artifact.lang).toBe('html');
    expect(artifact.code).toBe('<h1>Bonjour</h1>');
    expect(artifact.open).toBe(false);
    expect(artifact.title).toBe('Bonjour');
  });

  it('keeps non-artifact code fences as text', () => {
    const parts = extractArtifacts('```js\nconst x = 1;\n```\n');
    expect(parts).toHaveLength(1);
    expect(parts[0].type).toBe('text');
    if (parts[0].type !== 'text') throw new Error('expected text');
    expect(parts[0].value).toContain('```js');
  });

  it('does not mistake ```html inside a js block for an artifact', () => {
    const parts = extractArtifacts('```js\nconst sample = "```html";\n```\n');
    expect(parts.every((part) => part.type === 'text')).toBe(true);
  });

  it('marks an unterminated fence as open (still streaming)', () => {
    const parts = extractArtifacts('```html\n<div>en cours', 's');
    expect(parts).toHaveLength(1);
    const artifact = parts[0];
    if (artifact.type !== 'artifact') throw new Error('expected an artifact');
    expect(artifact.open).toBe(true);
    expect(artifact.code).toBe('<div>en cours');
  });

  it('accepts SVG blocks and numbered ids', () => {
    const parts = extractArtifacts('```SVG\n<svg></svg>\n```\n\n```html\n<b>deux</b>\n```\n', 'x');
    const artifacts = parts.filter((part) => part.type === 'artifact');
    expect(artifacts).toHaveLength(2);
    if (artifacts[0].type !== 'artifact' || artifacts[1].type !== 'artifact') throw new Error('expected artifacts');
    expect(artifacts[0].lang).toBe('svg');
    expect(artifacts[0].id).toBe('x:1');
    expect(artifacts[1].id).toBe('x:2');
  });

  it('returns nothing but text when there is no artifact', () => {
    const parts = extractArtifacts('Bonjour **tout le monde**.');
    expect(parts).toEqual([{ type: 'text', value: 'Bonjour **tout le monde**.' }]);
  });
});

describe('artifact edits', () => {
  const answer = [
    'Deux pages :',
    '```html',
    '<h1>Une</h1>',
    '```',
    '```js',
    'const x = 1;',
    '```',
    '```html',
    '<h1>Deux</h1>',
    '```'
  ].join('\n');

  it('replaces only the requested artifact and keeps the rest', () => {
    const next = replaceArtifactCode(answer, 2, '<h1>Deux bis</h1>');
    expect(next).not.toBeNull();
    expect(next).toContain('<h1>Une</h1>');
    expect(next).toContain('<h1>Deux bis</h1>');
    expect(next).not.toContain('<h1>Deux</h1>\n```');
    expect(next).toContain('const x = 1;');
    expect(extractArtifacts(String(next), 'e')).toHaveLength(4);
  });

  it('closes a fence that was still open', () => {
    const next = replaceArtifactCode('```html\n<div>', 1, '<div>fini</div>');
    expect(next).toBe('```html\n<div>fini</div>\n```');
  });

  it('returns null for an unknown artifact index', () => {
    expect(replaceArtifactCode(answer, 9, '<p>x</p>')).toBeNull();
    expect(replaceArtifactCode(answer, 0, '<p>x</p>')).toBeNull();
    expect(replaceArtifactCode('aucun bloc', 1, '<p>x</p>')).toBeNull();
  });
});

describe('artifact helpers', () => {
  it('reads a title from a comment, <title> or <h1>', () => {
    expect(artifactTitle('<!-- title: Carte météo --><div></div>')).toBe('Carte météo');
    expect(artifactTitle('<html><head><title>  Calculatrice </title></head></html>')).toBe('Calculatrice');
    expect(artifactTitle('<body><h1>Tableau <em>de bord</em></h1></body>')).toBe('Tableau de bord');
    expect(artifactTitle('<div></div>')).toBe('');
  });

  it('wraps SVG in a document and names the download', () => {
    const svg = {
      type: 'artifact' as const, id: 'a:1', lang: 'svg' as const,
      title: 'Mon logo', code: '<svg></svg>', open: false
    };
    expect(artifactDocument(svg)).toContain('<svg></svg>');
    expect(artifactDocument(svg)).toContain('<!doctype html>');
    expect(artifactFileName(svg)).toBe('mon-logo.svg');
    expect(artifactDocument({ ...svg, lang: 'html', code: '<p>x</p>' })).toBe('<p>x</p>');
    expect(artifactFileName({ ...svg, lang: 'html', title: '' })).toBe('artifact.html');
  });
});

describe('vector design artifacts (```ohdesign)', () => {
  const design = JSON.stringify({
    format: 'openharness-design',
    version: 1,
    title: 'Logo Chaussettes',
    canvas: { width: 256, height: 256, background: null },
    elements: [
      { id: 'boule', type: 'ellipse', x: 128, y: 128, rx: 100, ry: 100, fill: '#d97757' }
    ]
  });

  it('extracts a design block with its title and language', () => {
    const parts = extractArtifacts('Voici un logo :\n```ohdesign\n' + design + '\n```\n', 'm2');
    expect(parts.map((part) => part.type)).toEqual(['text', 'artifact']);
    const artifact = parts[1];
    if (artifact.type !== 'artifact') throw new Error('expected an artifact');
    expect(artifact.lang).toBe('design');
    expect(artifact.title).toBe('Logo Chaussettes');
    expect(artifact.code).toBe(design);
  });

  it('renders a script-free preview page and names the project file', () => {
    const part = { type: 'artifact' as const, id: 'm2:1', lang: 'design' as const, title: 'Logo Chaussettes', code: design, open: false };
    const doc = artifactDocument(part);
    expect(doc).toContain('<!doctype html>');
    expect(doc).toContain('<ellipse data-oh-el="boule" cx="128" cy="128" rx="100" ry="100" fill="#d97757" />');
    expect(doc).not.toContain('<script');
    expect(artifactFileName(part)).toBe('logo-chaussettes.ohdesign.json');
    const broken = artifactDocument({ ...part, code: 'pas du json' });
    expect(broken).toContain('Design invalide');
  });

  it('persists an edited design block in place', () => {
    const answer = 'Texte\n```ohdesign\n' + design + '\n```';
    const edited = design.replace('#d97757', '#1f2937');
    const next = replaceArtifactCode(answer, 1, edited);
    expect(next).toContain('#1f2937');
    const parts = extractArtifacts(String(next), 'e');
    const artifact = parts.find((part) => part.type === 'artifact');
    expect(artifact && artifact.type === 'artifact' ? artifact.lang : '').toBe('design');
  });
});
