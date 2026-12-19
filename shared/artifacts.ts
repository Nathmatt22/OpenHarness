/**
 * Artifacts — pure parsing shared by the renderer and the Electron main process.
 *
 * A fenced ```html / ```svg block in an assistant answer becomes a card in the
 * message; opening it renders the document in a sandboxed iframe (see
 * src/ui/ArtifactPanel.tsx). The answer stays plain Markdown in SQLite, so an
 * edited artifact is persisted by rewriting that one fence (replaceArtifactCode).
 */

import { designFileBase, designPreviewDocument, designTitle, tryParseDesign } from './design';

export type ArtifactLanguage = 'html' | 'svg' | 'design';

/** Plain Markdown between two artifacts, rendered as usual. */
export interface MessageTextPart { type: 'text'; value: string; }

export interface MessageArtifactPart {
  type: 'artifact';
  /** Stable per message: `${messageId}:${index}`. */
  id: string;
  /** 1-based rank of the artifact block inside its message (for edits). */
  index: number;
  lang: ArtifactLanguage;
  /** Title found in the document, or '' when it has none. */
  title: string;
  code: string;
  /** Still streaming (unterminated fence): the card is shown, preview disabled. */
  open: boolean;
}

export type MessagePart = MessageTextPart | MessageArtifactPart;

const ARTIFACT_LANGS = new Set(['html', 'htm', 'svg', 'ohdesign']);

function artifactLang(lang: string): ArtifactLanguage {
  if (lang === 'svg') return 'svg';
  if (lang === 'ohdesign') return 'design';
  return 'html';
}

/** Language of a fence line, '' for a bare ``` fence, null when it is not one. */
function fenceLang(line: string): string | null {
  const match = /^\s*```([^\s`]*)\s*$/.exec(line);
  return match ? match[1].toLowerCase() : null;
}

/** Readable title from the document: `<!-- title: … -->`, <title> or first <h1>. */
export function artifactTitle(code: string): string {
  const strip = (value: string) => value
    .replace(/<[^>]*>/g, ' ')
    .replace(/&[a-z#0-9]+;/gi, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .slice(0, 80);
  const comment = /<!--\s*(?:title|titre)\s*:\s*([\s\S]*?)\s*-->/i.exec(code);
  if (comment) return strip(comment[1]);
  const title = /<title[^>]*>([\s\S]*?)<\/title>/i.exec(code);
  if (title) return strip(title[1]);
  const heading = /<h1[^>]*>([\s\S]*?)<\/h1>/i.exec(code);
  if (heading) return strip(heading[1]);
  return '';
}

/**
 * Split an answer into text and artifact parts. Everything outside artifact
 * fences is returned verbatim so the Markdown renderer behaves as before;
 * regular ```js / ```python code blocks keep their usual code-block rendering.
 */
export function extractArtifacts(source: string, idPrefix = 'artifact'): MessagePart[] {
  const text = String(source ?? '').replace(/\r\n?/g, '\n');
  const lines = text.split('\n');
  const parts: MessagePart[] = [];
  let buffer: string[] = [];
  let count = 0;

  const flush = () => {
    if (!buffer.length) return;
    const value = buffer.join('\n').replace(/^\n+|\n+$/g, '');
    buffer = [];
    if (value.trim()) parts.push({ type: 'text', value });
  };

  let index = 0;
  while (index < lines.length) {
    const lang = fenceLang(lines[index]);
    if (lang === null) {
      buffer.push(lines[index]);
      index += 1;
      continue;
    }
    // Find the closing fence; a streamed answer may not have written it yet.
    let end = index + 1;
    while (end < lines.length && !/^\s*```\s*$/.test(lines[end])) end += 1;
    const closed = end < lines.length;
    const body = lines.slice(index + 1, end).join('\n');

    if (ARTIFACT_LANGS.has(lang)) {
      flush();
      count += 1;
      parts.push({
        type: 'artifact',
        id: `${idPrefix}:${count}`,
        index: count,
        lang: artifactLang(lang),
        title: lang === 'ohdesign' ? designTitle(body) : artifactTitle(body),
        code: body,
        open: !closed
      });
      index = closed ? end + 1 : end;
      continue;
    }

    // Not an artifact: keep the whole fence (markers included) as text.
    for (let cursor = index; cursor <= (closed ? end : lines.length - 1); cursor += 1) {
      buffer.push(lines[cursor]);
    }
    index = closed ? end + 1 : end;
  }
  flush();
  return parts;
}

/** Languages of the artifact fences in an answer, in reading order. */
export function artifactLanguages(source: string): ArtifactLanguage[] {
  return extractArtifacts(source)
    .filter((part): part is MessageArtifactPart => part.type === 'artifact')
    .map((part) => part.lang);
}

/** True when an answer for a design request contains an HTML/SVG artifact but no design. */
export function needsDesignCorrection(source: string): boolean {
  const langs = artifactLanguages(source);
  return langs.length > 0 && !langs.includes('design');
}

/**
 * Replace the body of the `index`-th artifact fence (1-based). Returns null
 * when the message holds no such artifact, so the main process can refuse.
 */
export function replaceArtifactCode(source: string, index: number, code: string): string | null {
  if (!Number.isInteger(index) || index < 1) return null;
  const lines = String(source ?? '').replace(/\r\n?/g, '\n').split('\n');
  let count = 0;
  let cursor = 0;
  while (cursor < lines.length) {
    const lang = fenceLang(lines[cursor]);
    if (lang === null) { cursor += 1; continue; }
    let end = cursor + 1;
    while (end < lines.length && !/^\s*```\s*$/.test(lines[end])) end += 1;
    const closed = end < lines.length;
    if (ARTIFACT_LANGS.has(lang)) {
      count += 1;
      if (count === index) {
        const before = lines.slice(0, cursor + 1);
        const after = closed
          ? [lines[end], ...lines.slice(end + 1)]
          : ['```', ...lines.slice(end)];
        return [...before, code, ...after].join('\n');
      }
    }
    cursor = closed ? end + 1 : end;
  }
  return null;
}

/** Document handed to the sandboxed iframe (SVG gets a minimal centred host page). */
export function artifactDocument(part: Pick<MessageArtifactPart, 'lang' | 'code'>): string {
  if (part.lang === 'html') return part.code;
  if (part.lang === 'design') {
    const parsed = tryParseDesign(part.code);
    if (parsed.ok) return designPreviewDocument(parsed.project);
    return '<!doctype html><html><head><meta charset="utf-8"><style>'
      + 'html,body{margin:0;height:100%;display:grid;place-items:center;background:#fff;'
      + 'font:13px sans-serif;color:#555;padding:16px;text-align:center}</style></head><body>'
      + escapePreviewError(parsed.error) + '</body></html>';
  }
  return '<!doctype html><html><head><meta charset="utf-8">'
    + '<style>html,body{margin:0;height:100%;display:grid;place-items:center;background:#fff}'
    + 'svg{max-width:100%;max-height:100%}</style></head><body>'
    + part.code
    + '</body></html>';
}

/** File name for the download and "open in browser" actions. */
export function artifactFileName(part: Pick<MessageArtifactPart, 'lang' | 'title'>): string {
  if (part.lang === 'design') return `${designFileBase(part.title)}.ohdesign.json`;
  const base = part.title
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, '-')
    .replace(/^-+|-+$/g, '')
    .slice(0, 48);
  return `${base || 'artifact'}.${part.lang === 'svg' ? 'svg' : 'html'}`;
}

function escapePreviewError(text: string): string {
  return text.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}
