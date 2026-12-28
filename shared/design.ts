/**
 * Design projects — structured vector documents shared by the renderer, the
 * Electron main process and the export tools.
 *
 * A design is a JSON document (fence ```ohdesign) made of SEPARATE elements
 * (rectangles, ellipses, paths, texts) with their own position, fill, stroke
 * and — for texts — content. Nothing is flattened: the file stays editable by
 * hand, in the in-app editor (src/ui/DesignEditor.tsx) or in another tool after
 * an SVG export (designToSvg).
 *
 * NOTE (future photo editor): the document model is deliberately extensible.
 * A bitmap layer can be added later as a new element type `image`
 * ({ type: 'image', x, y, width, height, src }) without changing the parser,
 * the editor shell or the exporters: SVG/PNG already render any element list.
 * Only the editor toolbar would gain raster tools (crop, filters, masks).
 */

export const DESIGN_FORMAT = 'openharness-design';
export const DESIGN_VERSION = 1;
/** Fence language used in assistant answers: ```ohdesign */
export const DESIGN_FENCE = 'ohdesign';

/**
 * Words that mark a design request (logo, illustration, UI sketch, mockup…).
 * A design request must always land in the ```ohdesign pipeline, never in a
 * generated web page. Mirrored by Design.isDesignRequest in util/Design.kt.
 */
const DESIGN_STRONG = /\b(?:logos?|wireframes?|mock-?ups?|maquettes?|croquis|design|illustrations?|identit[ée]\s+visuelle|charte\s+graphique|posters?|flyers?|stickers?|autocollants?|embl[eè]mes?|mascottes?|banni[eè]res?|banners?|avatars?|badges?)\b|\b(?:une?|cette|la|ma|ta|sa|mon|ton|son)\s+affiche\b/i;
const DESIGN_OBJECT = /\b(?:ic[oô]nes?|icons?|banni[eè]res?|banners?|affiches?|posters?|cartes?\s+de\s+visite|flyers?|stickers?|autocollants?|avatars?|badges?|embl[eè]mes?|mascottes?|motifs?|patterns?|visuels?|illustrations?)\b/i;
const DESIGN_CREATE = /\b(?:fais(?:[\s-]moi)?|faire|cr[ée]e|cr[ée]er|cr[ée]ez|g[ée]n[èe]re|g[ée]n[ée]rer|dessine(?:[\s-]moi)?|dessiner|con[çc]ois|concevoir|imagine|imaginer|refais|refaire|propose|proposer|make|create|generate|draw)\b/i;

/** True when the user's message asks for a visual design, not a working page. */
export function isDesignRequest(text: string): boolean {
  const source = String(text ?? '');
  if (!source.trim()) return false;
  if (DESIGN_STRONG.test(source)) return true;
  return DESIGN_CREATE.test(source) && DESIGN_OBJECT.test(source);
}

/** Extra system rule appended for a turn whose request is a design. */
export const DESIGN_TURN_RULE = [
  'Règle prioritaire pour cette demande : l’utilisateur demande un DESIGN (logo, illustration, affiche, motif, icône, croquis ou maquette d’interface, wireframe, mockup, design d’application, de page ou de site web, etc.).',
  'Réponds avec UN seul bloc ```ohdesign au format OpenHarness Design, jamais avec un bloc ```html, ```svg, du CSS ou une page/un site web, même fonctionnel. Un croquis ou une maquette d’interface se dessine avec des éléments séparés (rect, ellipse, path, text) dans un canvas adapté (par exemple 390×844 pour un écran de téléphone, 1280×800 pour une page).',
  'Un court texte autour du bloc suffit.'
].join('\n');

/** Sent once when a design turn produced HTML/SVG instead of ```ohdesign. */
export const DESIGN_CORRECTION_PROMPT = 'Correction obligatoire : ta réponse précédente n’est pas au format design. La demande de l’utilisateur porte sur un design. Ne produis ni page HTML, ni site web, ni SVG monolithique. Réponds uniquement avec UN bloc ```ohdesign complet en JSON OpenHarness Design, éditable dans l’éditeur de designs.';

export type DesignElementType = 'rect' | 'ellipse' | 'path' | 'text';
export type TextAnchor = 'start' | 'middle' | 'end';

/**
 * One editable element. Position (x, y) means:
 * - rect: top-left corner; - ellipse: centre; - text: text anchor point;
 * - path: translation applied to the path data (local coordinates in `d`).
 */
export interface DesignElement {
  id: string;
  type: DesignElementType;
  name?: string;
  x: number;
  y: number;
  /** rect */
  width?: number;
  height?: number;
  /** ellipse (radii, around x/y) */
  rx?: number;
  ry?: number;
  /** path (local coordinates, translated by x/y) */
  d?: string;
  /** text */
  text?: string;
  fontSize?: number;
  fontWeight?: number;
  fontFamily?: string;
  textAnchor?: TextAnchor;
  /** Paint: '#rrggbb', 'none', 'transparent' or a safe CSS colour. */
  fill?: string;
  stroke?: string;
  strokeWidth?: number;
  opacity?: number;
}

export interface DesignCanvas {
  width: number;
  height: number;
  /** null (default) = transparent background. */
  background: string | null;
}

export interface DesignProject {
  format: typeof DESIGN_FORMAT;
  version: typeof DESIGN_VERSION;
  title: string;
  canvas: DesignCanvas;
  elements: DesignElement[];
}

export type DesignParseResult =
  | { ok: true; project: DesignProject }
  | { ok: false; error: string };

const MAX_ELEMENTS = 500;
const MAX_COORD = 100_000;
const MAX_DIMENSION = 20_000;
const MAX_PATH_LENGTH = 40_000;
const MAX_TEXT_LENGTH = 1_000;

const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === 'object' && value !== null && !Array.isArray(value);

const finite = (value: unknown): number | null =>
  typeof value === 'number' && Number.isFinite(value) ? value : null;

function numberIn(value: unknown, min: number, max: number, fallback: number): number {
  const n = finite(value);
  if (n === null) return fallback;
  return Math.min(max, Math.max(min, n));
}

function round(value: number): number {
  return Math.round(value * 100) / 100;
}

/** Keep only colours that cannot break out of an SVG attribute. */
export function safeColor(value: unknown, fallback: string): string {
  if (typeof value !== 'string') return fallback;
  const color = value.trim();
  if (!color || color.length > 64) return fallback;
  if (/^(none|transparent|currentcolor)$/i.test(color)) return color.toLowerCase();
  if (/^#([0-9a-f]{3}|[0-9a-f]{4}|[0-9a-f]{6}|[0-9a-f]{8})$/i.test(color)) return color;
  if (/^(rgb|rgba|hsl|hsla)\(\s*[0-9.%\s,/+-]+\)$/i.test(color)) return color;
  if (/^[a-z]{3,20}$/i.test(color)) return color;
  return fallback;
}

/** XML attribute/text escaping for the SVG exporter. */
export function escapeXml(value: string): string {
  return value
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
    .replace(/'/g, '&apos;');
}

function safePathData(value: unknown): string {
  if (typeof value !== 'string') return '';
  const d = value.trim().slice(0, MAX_PATH_LENGTH);
  // Only path command letters, numbers and separators.
  if (!/^[MmLlHhVvCcSsQqTtAaZz0-9eE.,+\-\s]*$/.test(d)) return '';
  return d;
}

function safeFontFamily(value: unknown): string {
  if (typeof value !== 'string') return 'sans-serif';
  const family = value.trim().slice(0, 80);
  if (!family || !/^[A-Za-z0-9 ,\-_']+$/.test(family)) return 'sans-serif';
  return family;
}

function cleanId(value: unknown): string {
  if (typeof value !== 'string') return '';
  const id = value.trim().slice(0, 64);
  return /^[A-Za-z][A-Za-z0-9_-]*$/.test(id) ? id : '';
}

/** Normalise one element from untrusted JSON. Returns null for unknown types. */
function normalizeElement(raw: unknown, index: number, usedIds: Set<string>): DesignElement | null {
  if (!isRecord(raw)) return null;
  const type = raw.type;
  if (type !== 'rect' && type !== 'ellipse' && type !== 'path' && type !== 'text') return null;

  let id = cleanId(raw.id);
  if (!id || usedIds.has(id)) {
    let n = index + 1;
    while (usedIds.has(`el-${n}`)) n += 1;
    id = `el-${n}`;
  }
  usedIds.add(id);

  const element: DesignElement = {
    id,
    type,
    x: round(numberIn(raw.x, -MAX_COORD, MAX_COORD, 0)),
    y: round(numberIn(raw.y, -MAX_COORD, MAX_COORD, 0))
  };
  if (typeof raw.name === 'string' && raw.name.trim()) element.name = raw.name.trim().slice(0, 100);
  element.fill = safeColor(raw.fill, type === 'text' ? '#000000' : '#000000');
  if (raw.stroke !== undefined && raw.stroke !== null && raw.stroke !== '' && raw.stroke !== 'none') {
    element.stroke = safeColor(raw.stroke, 'none');
    element.strokeWidth = round(numberIn(raw.strokeWidth, 0, 200, 1));
  }
  if (finite(raw.opacity) !== null) element.opacity = round(numberIn(raw.opacity, 0, 1, 1));

  if (type === 'rect') {
    element.width = round(numberIn(raw.width, 0, MAX_DIMENSION, 100));
    element.height = round(numberIn(raw.height, 0, MAX_DIMENSION, 100));
  } else if (type === 'ellipse') {
    element.rx = round(numberIn(raw.rx, 0, MAX_DIMENSION, 50));
    element.ry = round(numberIn(raw.ry, 0, MAX_DIMENSION, 50));
  } else if (type === 'path') {
    const d = safePathData(raw.d);
    if (!d) return null;
    element.d = d;
  } else {
    element.text = typeof raw.text === 'string' ? raw.text.slice(0, MAX_TEXT_LENGTH) : '';
    element.fontSize = round(numberIn(raw.fontSize, 1, 1000, 24));
    element.fontWeight = Math.round(numberIn(raw.fontWeight, 100, 900, 400));
    element.fontFamily = safeFontFamily(raw.fontFamily);
    element.textAnchor = raw.textAnchor === 'middle' || raw.textAnchor === 'end' ? raw.textAnchor : 'start';
  }
  return element;
}

/**
 * Parse a design project from JSON text. Accepts the strict format; missing
 * ids and safe defaults are repaired so an LLM answer stays editable.
 */
export function parseDesign(code: string): DesignProject {
  const result = tryParseDesign(code);
  if (!result.ok) throw new Error(result.error);
  return result.project;
}

export function tryParseDesign(code: string): DesignParseResult {
  let raw: unknown;
  try {
    raw = JSON.parse(String(code ?? ''));
  } catch {
    return { ok: false, error: 'Design invalide : le texte n’est pas un JSON lisible.' };
  }
  if (!isRecord(raw)) return { ok: false, error: 'Design invalide : objet JSON attendu.' };
  if (raw.format !== undefined && raw.format !== DESIGN_FORMAT) {
    return { ok: false, error: 'Design invalide : format inconnu.' };
  }
  if (!Array.isArray(raw.elements)) {
    return { ok: false, error: 'Design invalide : la liste « elements » est manquante.' };
  }
  if (raw.elements.length > MAX_ELEMENTS) {
    return { ok: false, error: `Design trop complexe : ${MAX_ELEMENTS} éléments maximum.` };
  }
  const canvasRaw = isRecord(raw.canvas) ? raw.canvas : {};
  const width = Math.round(numberIn(canvasRaw.width, 1, MAX_DIMENSION, 512));
  const height = Math.round(numberIn(canvasRaw.height, 1, MAX_DIMENSION, 512));
  const background = canvasRaw.background === null || canvasRaw.background === undefined
    ? null
    : safeColor(canvasRaw.background, '#000000');
  const usedIds = new Set<string>();
  const elements: DesignElement[] = [];
  for (let i = 0; i < raw.elements.length; i += 1) {
    const element = normalizeElement(raw.elements[i], i, usedIds);
    if (element) elements.push(element);
  }
  if (!elements.length && raw.elements.length) {
    return { ok: false, error: 'Design invalide : aucun élément reconnu (rect, ellipse, path, text).' };
  }
  const title = typeof raw.title === 'string' && raw.title.trim()
    ? raw.title.trim().slice(0, 120)
    : 'Sans titre';
  return {
    ok: true,
    project: {
      format: DESIGN_FORMAT,
      version: DESIGN_VERSION,
      title,
      canvas: { width, height, background },
      elements
    }
  };
}

/** Stable JSON text stored in the message fence (2-space indent, readable). */
export function serializeDesign(project: DesignProject): string {
  return JSON.stringify(project, null, 2);
}

/** Readable title from a design JSON block ('' when unreadable). */
export function designTitle(code: string): string {
  const result = tryParseDesign(code);
  if (!result.ok) return '';
  return result.project.title === 'Sans titre' ? '' : result.project.title;
}

function paintAttributes(element: DesignElement): string {
  const parts: string[] = [];
  parts.push(`fill="${escapeXml(element.fill ?? '#000000')}"`);
  if (element.stroke && element.stroke !== 'none') {
    parts.push(`stroke="${escapeXml(element.stroke)}"`);
    parts.push(`stroke-width="${element.strokeWidth ?? 1}"`);
  }
  if (element.opacity !== undefined && element.opacity < 1) {
    parts.push(`opacity="${element.opacity}"`);
  }
  return parts.join(' ');
}

/** One SVG element for a design element, tagged with data-oh-el for selection. */
export function elementToSvg(element: DesignElement): string {
  const tag = `data-oh-el="${escapeXml(element.id)}"`;
  const paint = paintAttributes(element);
  if (element.type === 'rect') {
    return `<rect ${tag} x="${element.x}" y="${element.y}" width="${element.width ?? 0}" height="${element.height ?? 0}" ${paint} />`;
  }
  if (element.type === 'ellipse') {
    return `<ellipse ${tag} cx="${element.x}" cy="${element.y}" rx="${element.rx ?? 0}" ry="${element.ry ?? 0}" ${paint} />`;
  }
  if (element.type === 'path') {
    const transform = element.x || element.y ? ` transform="translate(${element.x} ${element.y})"` : '';
    return `<path ${tag} d="${escapeXml(element.d ?? '')}"${transform} ${paint} />`;
  }
  const weight = element.fontWeight ?? 400;
  const family = element.fontFamily ?? 'sans-serif';
  const anchor = element.textAnchor ?? 'start';
  return `<text ${tag} x="${element.x}" y="${element.y}" font-size="${element.fontSize ?? 24}" font-weight="${weight}" font-family="${escapeXml(family)}" text-anchor="${anchor}" ${paint}>${escapeXml(element.text ?? '')}</text>`;
}

/** Standalone SVG export (transparent unless the canvas has a background). */
export function designToSvg(project: DesignProject): string {
  const { width, height, background } = project.canvas;
  const lines: string[] = [];
  lines.push(`<svg xmlns="http://www.w3.org/2000/svg" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}">`);
  lines.push(`  <title>${escapeXml(project.title)}</title>`);
  if (background) {
    lines.push(`  <rect width="${width}" height="${height}" fill="${escapeXml(background)}" />`);
  }
  for (const element of project.elements) {
    lines.push(`  ${elementToSvg(element)}`);
  }
  lines.push('</svg>');
  return lines.join('\n');
}

/** Checkerboard page used by the inline preview and the editor canvas. */
export function designPreviewDocument(project: DesignProject): string {
  return '<!doctype html><html><head><meta charset="utf-8">'
    + '<style>html,body{margin:0;height:100%;display:grid;place-items:center;'
    + 'background:#fff;background-image:linear-gradient(45deg,#ececec 25%,transparent 25%),'
    + 'linear-gradient(-45deg,#ececec 25%,transparent 25%),linear-gradient(45deg,transparent 75%,#ececec 75%),'
    + 'linear-gradient(-45deg,transparent 75%,#ececec 75%);background-size:16px 16px;'
    + 'background-position:0 0,0 8px,8px -8px,-8px 0}'
    + 'svg{max-width:100%;max-height:100%;box-shadow:0 1px 8px #0002}</style></head><body>'
    + designToSvg(project)
    + '</body></html>';
}

/** File slug for exports: "logo-chaussettes.ohdesign.json", ".svg", ".png". */
export function designFileBase(title: string): string {
  const base = String(title ?? '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48);
  return base || 'design';
}

export function designFileName(project: Pick<DesignProject, 'title'>, ext: 'ohdesign.json' | 'svg' | 'png'): string {
  return `${designFileBase(project.title)}.${ext}`;
}

/* ── pure editing operations (used by the editor and covered by tests) ── */

export function updateElement(
  project: DesignProject,
  id: string,
  patch: Partial<DesignElement>
): DesignProject {
  return {
    ...project,
    elements: project.elements.map((element) =>
      element.id === id ? { ...element, ...patch, id: element.id } : element
    )
  };
}

export function moveElement(project: DesignProject, id: string, dx: number, dy: number): DesignProject {
  return {
    ...project,
    elements: project.elements.map((element) =>
      element.id === id ? { ...element, x: round(element.x + dx), y: round(element.y + dy) } : element
    )
  };
}

export function removeElement(project: DesignProject, id: string): DesignProject {
  return { ...project, elements: project.elements.filter((element) => element.id !== id) };
}

/** Human label for the layer list. */
export function elementLabel(element: DesignElement): string {
  if (element.name) return element.name;
  if (element.type === 'text') return `“${(element.text ?? '').slice(0, 24)}”`;
  return element.type;
}
