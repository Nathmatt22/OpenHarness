import { describe, it, expect } from 'vitest';
import { renderMarkdown, inline, isSafeUrl, blocks } from './markdown';

// Built by code points: raw escaped entities in literals get mangled by tooling.
const ESC = String.fromCharCode(38); // &
const escScript = `${ESC}lt;script${ESC}gt;`;
const escImg = `${ESC}lt;img`;

describe('injection safety', () => {
  it('never interprets raw HTML from the model', () => {
    const html = renderMarkdown('<script>alert(1)</script> et <img src=x onerror=alert(2)>');
    expect(html).not.toMatch(/<script|<img/i); // no real tag in the output
    expect(html).toContain(escScript);        // shown as inert text
    expect(html).toContain(escImg);
  });

  it('refuses dangerous URL schemes in links and autolinks', () => {
    expect(isSafeUrl('javascript:alert(1)')).toBe(false);
    expect(isSafeUrl('data:text/html;base64,AAAA')).toBe(false);
    expect(isSafeUrl('vbscript:x')).toBe(false);
    expect(isSafeUrl('file:///c:/windows')).toBe(false);
    expect(isSafeUrl('https://exemple.org')).toBe(true);
    expect(isSafeUrl('mailto:contact@exemple.org')).toBe(true);
    expect(isSafeUrl('/relatif')).toBe(true);
    expect(isSafeUrl('#ancre')).toBe(true);
    const rendered = renderMarkdown('[clique](javascript:alert(1))');
    expect(rendered).not.toContain('<a ');
    expect(rendered).toContain('javascript:alert(1)'); // shown as text
    const autolinked = renderMarkdown('va sur javascript:alert(1) maintenant');
    expect(autolinked).not.toContain('<a ');
  });

  it('escapes attribute-breaking quotes in URLs', () => {
    const html = renderMarkdown(`[x](https://exemple.org/?a="${escScript})`);
    expect(html).not.toMatch(/<script/i);
    expect(html).toContain(`${ESC}quot;`); // the quote is escaped in the href
  });
});

describe('markdown rendering', () => {
  it('renders headings, lists, bold/italic and inline code', () => {
    const html = renderMarkdown(
      '# Titre\n\nUn **gras** et un *italique* avec du `code`.\n\n- point un\n- point deux\n\n1. premier\n2. second\n'
    );
    expect(html).toContain('<h1>Titre</h1>');
    expect(html).toContain('<strong>gras</strong>');
    expect(html).toContain('<em>italique</em>');
    expect(html).toContain('<code>code</code>');
    expect(html).toContain('<ul><li>point un</li><li>point deux</li></ul>');
    expect(html).toContain('<ol><li>premier</li><li>second</li></ol>');
  });

  it('renders fenced code blocks with a language tag and escaped body', () => {
    const html = renderMarkdown('Avant.\n\n```python\nprint("<script>")\n```\n\nAprès.');
    expect(html).toContain('data-lang="python"');
    expect(html).toContain(`print(${ESC}quot;${escScript}${ESC}quot;)`); // escaped inside <code>
    expect(html).not.toMatch(/<script/i);
    expect(blocks('Avant.\n\n```python\nx=1\n```\n')[0].type).toBe('p');
  });

  it('renders markdown links with noopener and autolinks bare URLs', () => {
    const html = renderMarkdown('[doc](https://exemple.org/a) et https://exemple.org/b.');
    expect(html).toContain('<a href="https://exemple.org/a" target="_blank" rel="noopener noreferrer">doc</a>');
    expect(html).toContain('<a href="https://exemple.org/b"');
    expect(html.endsWith('.</a>')).toBe(false); // trailing dot stays outside the anchor
  });

  it('escapes the URL once (no double-escaping in hrefs)', () => {
    const html = renderMarkdown('[q](https://exemple.org/?a=1&b=2)');
    expect(html).toContain(`href="https://exemple.org/?a=1${ESC}amp;b=2"`); // & escaped exactly once
    expect(html).not.toContain("&amp;&amp;"); // never double-escaped
  });

  it('renders blockquotes and horizontal rules', () => {
    const html = renderMarkdown('> citation\n\n---\n');
    expect(html).toContain('<blockquote>');
    expect(html).toContain('<hr/>');
  });

  it('keeps accentuated characters and apostrophes intact', () => {
    expect(inline('L’été où ça va')).toContain('L’été où ça va');
  });
});
