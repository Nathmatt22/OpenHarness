import { describe, it, expect } from 'vitest';
import {
  DESIGN_FORMAT, designFileName, designToSvg, elementLabel, isDesignRequest, moveElement, parseDesign,
  removeElement, safeColor, serializeDesign, tryParseDesign, updateElement, designPreviewDocument,
  type DesignProject
} from './design';
import { artifactLanguages, needsDesignCorrection } from './artifacts';

const sample = () => parseDesign(JSON.stringify({
  format: 'openharness-design',
  version: 1,
  title: 'Logo Chaussettes',
  canvas: { width: 512, height: 512, background: null },
  elements: [
    { id: 'fond', name: 'Fond', type: 'rect', x: 0, y: 0, width: 512, height: 512, fill: '#f4efe6' },
    { id: 'chaussette', type: 'path', x: 40, y: 60, d: 'M0 0 L120 0 L120 200 L0 200 Z', fill: '#d97757' },
    { id: 'boule', type: 'ellipse', x: 300, y: 120, rx: 42, ry: 42, fill: '#1f2937', opacity: 0.5 },
    { id: 'titre', type: 'text', x: 256, y: 430, text: 'CHAUSSETTES & Cie', fontSize: 36, fontWeight: 700, textAnchor: 'middle', fill: '#1f2937' }
  ]
}));

describe('design parsing', () => {
  it('reads a valid project and keeps every element separate', () => {
    const project = sample();
    expect(project.format).toBe(DESIGN_FORMAT);
    expect(project.title).toBe('Logo Chaussettes');
    expect(project.canvas).toEqual({ width: 512, height: 512, background: null });
    expect(project.elements.map((element) => element.id)).toEqual(['fond', 'chaussette', 'boule', 'titre']);
    expect(project.elements[2].fill).toBe('#1f2937');
    expect(project.elements[3].text).toBe('CHAUSSETTES & Cie');
  });

  it('round-trips through serializeDesign', () => {
    const project = sample();
    expect(parseDesign(serializeDesign(project))).toEqual(project);
  });

  it('rejects non-JSON, wrong format and missing elements', () => {
    expect(tryParseDesign('pas du json').ok).toBe(false);
    expect(tryParseDesign('[]').ok).toBe(false);
    expect(tryParseDesign(JSON.stringify({ format: 'autre', elements: [] })).ok).toBe(false);
    expect(tryParseDesign(JSON.stringify({ format: 'openharness-design' })).ok).toBe(false);
    expect(() => parseDesign('{')).toThrow();
  });

  it('repairs missing or duplicate ids and fills defaults', () => {
    const project = parseDesign(JSON.stringify({
      elements: [
        { type: 'rect', x: 10, y: 20 },
        { id: 'dup', type: 'rect', x: 1, y: 2, width: 3, height: 4 },
        { id: 'dup', type: 'ellipse', x: 5, y: 6 },
        { type: 'image', src: 'x.png' }
      ]
    }));
    expect(project.title).toBe('Sans titre');
    expect(project.canvas).toEqual({ width: 512, height: 512, background: null });
    expect(project.elements).toHaveLength(3);
    expect(project.elements.map((element) => element.id)).toEqual(['el-1', 'dup', 'el-3']);
    expect(project.elements[0]).toMatchObject({ type: 'rect', width: 100, height: 100, fill: '#000000' });
  });

  it('drops elements without usable type-specific data', () => {
    const project = parseDesign(JSON.stringify({
      elements: [
        { id: 'bad-path', type: 'path', d: '"><script>alert(1)</script>' },
        { id: 'ok', type: 'text', text: 'Salut', x: 10, y: 20 }
      ]
    }));
    expect(project.elements.map((element) => element.id)).toEqual(['ok']);
    const nothing = tryParseDesign(JSON.stringify({ elements: [{ type: 'path' }] }));
    expect(nothing.ok).toBe(false);
  });

  it('sanitises colours so they cannot break SVG attributes', () => {
    expect(safeColor('#ff00aa', '#000')).toBe('#ff00aa');
    expect(safeColor('rgb(10, 20, 30)', '#000')).toBe('rgb(10, 20, 30)');
    expect(safeColor('rebeccapurple', '#000')).toBe('rebeccapurple');
    expect(safeColor('none', '#000')).toBe('none');
    expect(safeColor('" onload="alert(1)', '#000')).toBe('#000');
    const project = parseDesign(JSON.stringify({
      canvas: { width: 100, height: 100, background: 'red; x' },
      elements: [{ id: 'a', type: 'rect', fill: '" onmouseover="x', stroke: 'javascript:1' }]
    }));
    expect(project.elements[0].fill).toBe('#000000');
    expect(project.canvas.background).toBe('#000000');
    expect(designToSvg(project)).not.toContain('onmouseover');
  });
});

describe('design editing', () => {
  it('moves, updates and removes one element without touching the others', () => {
    const project = sample();
    const moved = moveElement(project, 'boule', 10, -5);
    expect(moved.elements[2]).toMatchObject({ x: 310, y: 115 });
    expect(moved.elements[0]).toEqual(project.elements[0]);
    expect(project.elements[2].x).toBe(300);

    const recoloured = updateElement(moved, 'boule', { fill: '#ff0000' });
    expect(recoloured.elements[2].fill).toBe('#ff0000');
    expect(recoloured.elements[2].id).toBe('boule');

    const retitled = updateElement(recoloured, 'titre', { text: 'NOUVEAU' });
    expect(retitled.elements[3].text).toBe('NOUVEAU');

    const removed = removeElement(retitled, 'fond');
    expect(removed.elements.map((element) => element.id)).toEqual(['chaussette', 'boule', 'titre']);
    expect(elementLabel(retitled.elements[3])).toBe('“NOUVEAU”');
    expect(elementLabel(retitled.elements[0])).toBe('Fond');
  });
});

describe('design exports', () => {
  it('builds a standalone transparent SVG with one node per element', () => {
    const svg = designToSvg(sample());
    expect(svg).toContain('<svg xmlns="http://www.w3.org/2000/svg" width="512" height="512" viewBox="0 0 512 512">');
    expect(svg).toContain('data-oh-el="fond" x="0" y="0" width="512" height="512" fill="#f4efe6"');
    expect(svg).toContain('data-oh-el="chaussette" d="M0 0 L120 0 L120 200 L0 200 Z" transform="translate(40 60)" fill="#d97757"');
    expect(svg).toContain('data-oh-el="boule" cx="300" cy="120" rx="42" ry="42" fill="#1f2937" opacity="0.5"');
    expect(svg).toContain('>CHAUSSETTES &amp; Cie</text>');
  });

  it('draws the canvas background only when one is set', () => {
    const project: DesignProject = { ...sample(), canvas: { width: 200, height: 100, background: '#ffffff' } };
    const svg = designToSvg(project);
    expect(svg).toContain('<rect width="200" height="100" fill="#ffffff" />');
    expect(svg).toContain('viewBox="0 0 200 100"');
    const transparent = designToSvg({ ...project, canvas: { width: 200, height: 100, background: null } });
    expect(transparent).not.toContain('<rect width="200" height="100"');
  });

  it('escapes text content and attribute values', () => {
    const project = updateElement(sample(), 'titre', { text: '<b>"x" & y</b>', fontFamily: 'Arial' });
    const svg = designToSvg(project);
    expect(svg).toContain('&lt;b&gt;&quot;x&quot; &amp; y&lt;/b&gt;');
    expect(svg).not.toContain('<b>');
  });

  it('names export files from the title', () => {
    const project = sample();
    expect(designFileName(project, 'ohdesign.json')).toBe('logo-chaussettes.ohdesign.json');
    expect(designFileName(project, 'svg')).toBe('logo-chaussettes.svg');
    expect(designFileName(project, 'png')).toBe('logo-chaussettes.png');
    expect(designFileName({ title: 'Été ★ 2026' }, 'svg')).toBe('ete-2026.svg');
    expect(designFileName({ title: '' }, 'svg')).toBe('design.svg');
  });

  it('wraps the SVG in a safe preview page without scripts', () => {
    const html = designPreviewDocument(sample());
    expect(html).toContain('<!doctype html>');
    expect(html).toContain('<svg xmlns="http://www.w3.org/2000/svg"');
    expect(html).not.toContain('<script');
  });
});

describe('design request routing', () => {
  it('detects every kind of design request, including interface sketches and mockups', () => {
    for (const request of [
      'fais un logo pour une marque de chaussettes',
      'fais-moi un croquis d’interface de shop Minecraft',
      'génère une maquette de site web pour une boutique',
      'draw a wireframe of a mobile shop ui',
      'crée une bannière pour ma chaîne',
      'fais une affiche de concert',
      'Make a UI mockup for a dashboard'
    ]) expect(isDesignRequest(request), request).toBe(true);
  });

  it('does not treat normal questions, tools or code tasks as design requests', () => {
    for (const request of [
      'explique-moi le fonctionnement de HTTP',
      'écris un script Python qui trie une liste',
      'fais une calculatrice en HTML',
      'crée un site web avec un formulaire de contact',
      'affiche le contenu du dossier',
      'ajoute une icône au bouton'
    ]) expect(isDesignRequest(request), request).toBe(false);
  });

  it('flags HTML/SVG answers for correction but accepts design blocks', () => {
    const html = 'Voici la boutique :\n```html\n<h1>Shop</h1>\n```';
    const svg = '```svg\n<svg></svg>\n```';
    const design = '```ohdesign\n' + serializeDesign(sample()) + '\n```';
    expect(artifactLanguages(html)).toEqual(['html']);
    expect(needsDesignCorrection(html)).toBe(true);
    expect(needsDesignCorrection(svg)).toBe(true);
    expect(needsDesignCorrection(design)).toBe(false);
    expect(needsDesignCorrection('Réponse en texte seul.')).toBe(false);
  });
});
