/**
 * Minimal, dependency-free, injection-safe markdown renderer for chat bubbles.
 *
 * Why not a library: OpenHarness renders *model output* inside an Electron
 * renderer. An off-the-shelf renderer plus sanitizer would add a dependency and
 * a review surface; this module covers the subset the models actually produce
 * (headings, bold/italic, inline code, fenced code, lists, links, blockquotes)
 * and never emits a tag or URL that could execute script:
 *   - every generated tag is from a fixed whitelist with hardcoded attributes;
 *   - link targets must be http(s), mailto, site-relative or an anchor;
 *   - the source is escaped BEFORE any marker parsing, so raw HTML in the
 *     message is shown as text, never interpreted.
 * (See src/ui/markdown.test.ts.)
 */

/** One rendering block. */
interface Block { type: string; lines: string[]; }

// Built by code points so the entities can never be mangled by tooling.
const AMP = String.fromCharCode(38); // &
const LT = String.fromCharCode(60); // <
const GT = String.fromCharCode(62); // >
const QUOT = String.fromCharCode(34); // "
const APOS = String.fromCharCode(39); // '

/** Escape HTML special characters. */
function escapeHtml(text: string): string {
  return text
    .split(AMP).join(AMP + 'amp;')
    .split(LT).join(AMP + 'lt;')
    .split(GT).join(AMP + 'gt;')
    .split(QUOT).join(AMP + 'quot;')
    .split(APOS).join(AMP + '#39;');
}

/** Strip <> decorations and one trailing parenthesis when unbalanced. */
function cleanUrl(url: string): string {
  let trimmed = url.trim().replace(/^<+/, '').replace(/>+$/, '');
  if (trimmed.endsWith(')') && !trimmed.includes('(')) trimmed = trimmed.slice(0, -1);
  return trimmed;
}

/** Whether the URL is safe to click in a chat bubble (http/https/mailto/relative/anchor). */
export function isSafeUrl(url: string): boolean {
  const trimmed = String(url ?? '').trim();
  if (!trimmed) return false;
  if (/^<|>$/.test(trimmed)) return false;
  if (/^(https?:\/\/|mailto:)/i.test(trimmed)) return true;
  if (/^\/[^/]/.test(trimmed)) return true; // site-relative
  if (/^#[\w-]*$/.test(trimmed)) return true; // anchor
  return false;
}

/** Turn inline markdown into escaped HTML: `code`, **bold**, *italic*, [text](url), bare URLs. */
export function inline(text: string): string {
  // 1. Escape first, so the rest operates on inert text only. Every captured
  //    group from here on is ALREADY escaped: it can be placed as-is into
  //    element content or a double-quoted attribute (quotes become ").
  let out = escapeHtml(text);
  const codes: string[] = [];
  // 2. Protect inline code.
  out = out.replace(/`([^`\n]+)`/g, (_, code: string) => {
    codes.push(code);
    return `\u0000${codes.length - 1}\u0000`;
  });
  // 3. Markdown links before emphasis, so the ]( … ) tail never becomes bold/italic.
  out = out.replace(/\[([^\]\n]+)\]\(([^)\s]+)(?:\s+"[^)]*")?\)/g, (match, label: string, url: string) => {
    const target = cleanUrl(url);
    if (!isSafeUrl(target)) return match;
    return `<a href="${target}" target="_blank" rel="noopener noreferrer">${label}</a>`;
  });
  // 4. Bare URLs (autolink); trailing punctuation is kept outside the anchor.
  out = out.replace(/(^|[\s(])(https?:\/\/[^\s<>"']+?)([),.;:!?']?)(?=\s|$)/g,
    (match, prefix: string, url: string, tail: string) => {
      const target = cleanUrl(url);
      if (!isSafeUrl(target)) return match;
      return `${prefix}<a href="${target}" target="_blank" rel="noopener noreferrer">${target}</a>${tail}`;
    });
  // 5. Emphasis: bold then italic, single-line, conservative.
  out = out.replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>');
  out = out.replace(/(^|[^*\w])\*([^*\n]+)\*(?!\*)/g, '$1<em>$2</em>');
  // 6. Restore inline code.
  out = out.replace(/\u0000(\d+)\u0000/g, (_, index: string) => `<code>${codes[Number(index)]}</code>`);
  return out;
}

/** Parse a markdown document into blocks (headings, code, lists, quotes, paragraphs). */
export function blocks(text: string): Block[] {
  const source = String(text ?? '').replace(/\r\n?/g, '\n');
  const out: Block[] = [];
  const lines = source.split('\n');
  let i = 0;
  while (i < lines.length) {
    const line = lines[i];
    // Fenced code block: ``` … ```
    if (/^\s*```/.test(line)) {
      const lang = line.replace(/^\s*```/, '').trim();
      const body: string[] = [];
      i += 1;
      while (i < lines.length && !/^\s*```\s*$/.test(lines[i])) { body.push(lines[i]); i += 1; }
      i += 1; // closing fence (or EOF)
      out.push({ type: 'code', lines: [lang, body.join('\n')] });
      continue;
    }
    if (/^\s*$/.test(line)) { i += 1; continue; }
    const heading = /^(#{1,6})\s+(.*)$/.exec(line);
    if (heading) {
      const level = Math.min(heading[1].length, 4);
      out.push({ type: ['h1', 'h2', 'h3', 'h4'][level - 1], lines: [heading[2]] });
      i += 1;
      continue;
    }
    if (/^\s*(?:-{3,}|\*{3,}|_{3,})\s*$/.test(line)) { out.push({ type: 'hr', lines: [] }); i += 1; continue; }
    if (/^\s*>\s?/.test(line)) {
      const body: string[] = [];
      while (i < lines.length && /^\s*>\s?/.test(lines[i])) {
        body.push(lines[i].replace(/^\s*>\s?/, ''));
        i += 1;
      }
      out.push({ type: 'quote', lines: body });
      continue;
    }
    if (/^\s*[-*+]\s+/.test(line)) {
      const items: string[] = [];
      while (i < lines.length && /^\s*[-*+]\s+/.test(lines[i])) {
        items.push(lines[i].replace(/^\s*[-*+]\s+/, ''));
        i += 1;
      }
      out.push({ type: 'ul', lines: items });
      continue;
    }
    if (/^\s*\d+[.)]\s+/.test(line)) {
      const items: string[] = [];
      while (i < lines.length && /^\s*\d+[.)]\s+/.test(lines[i])) {
        items.push(lines[i].replace(/^\s*\d+[.)]\s+/, ''));
        i += 1;
        if (i < lines.length && /^\s*$/.test(lines[i]) && i + 1 < lines.length && /^\s*\d+[.)]\s/.test(lines[i + 1])) i += 1;
      }
      out.push({ type: 'ol', lines: items });
      continue;
    }
    // Paragraph: gather until a blank line or the start of another block.
    const paragraph: string[] = [];
    while (i < lines.length && !/^\s*$/.test(lines[i]) && !/^\s*```/.test(lines[i]) && !/^#{1,6}\s/.test(lines[i])
      && !/^\s*[-*+]\s/.test(lines[i]) && !/^\s*\d+[.)]\s/.test(lines[i]) && !/^\s*>\s?/.test(lines[i])) {
      paragraph.push(lines[i]);
      i += 1;
    }
    out.push({ type: 'p', lines: paragraph });
  }
  return out;
}

/** Render a markdown string to a safe HTML string. */
export function renderMarkdown(source: string): string {
  const out: string[] = [];
  for (const block of blocks(source)) {
    switch (block.type) {
      case 'code': {
        const [lang, body] = block.lines;
        const langAttr = lang ? ` data-lang="${escapeHtml(lang)}"` : '';
        out.push(`<pre${langAttr}><code>${escapeHtml(body)}</code></pre>`);
        break;
      }
      case 'quote':
        out.push(`<blockquote>${block.lines.map((l) => inline(l)).join('<br/>')}</blockquote>`);
        break;
      case 'ul':
        out.push(`<ul>${block.lines.map((item) => `<li>${inline(item)}</li>`).join('')}</ul>`);
        break;
      case 'ol':
        out.push(`<ol>${block.lines.map((item) => `<li>${inline(item)}</li>`).join('')}</ol>`);
        break;
      case 'hr':
        out.push('<hr/>');
        break;
      case 'h1': case 'h2': case 'h3': case 'h4':
        out.push(`<${block.type}>${inline(block.lines[0])}</${block.type}>`);
        break;
      default:
        out.push(`<p>${block.lines.map((l) => inline(l)).join('<br/>')}</p>`);
    }
  }
  return out.join('');
}
