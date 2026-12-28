import http from 'node:http';
import https from 'node:https';
import net from 'node:net';
import dns from 'node:dns';
import { URL } from 'node:url';
import { logEvent, logError } from './debug-log';
import { searchWithProvider, type SearchProvider } from './search-api';

/**
 * Constrained web access for solo (and team) conversations.
 *
 * Agents fetch a page with a full-line `WEB_READ: <url>` marker; the main
 * process performs the request itself — the model never issues network calls —
 * and returns plain text extracted from the HTML (the harness converts to
 * markdown-ish text: headings, paragraphs, links, code blocks).
 *
 * Policy (see electron/web.test.ts):
 *   - only `http:` / `https:` URLs (no file:, data:, ftp:, javascript:);
 *   - DNS resolved *before* connecting and checked against private ranges
 *     (SSRF guard: localhost, link-local, 10/8, 172.16/12, 192.168/16…);
 *   - response body capped (256 KB), total wall time capped (20 s), 3 redirects max;
 *   - only text-ish content types are decoded; binary payloads are refused.
 */

/** Largest decoded page handed to the model. */
export const MAX_PAGE_BYTES = 256 * 1024;
/** Whole-fetch wall clock budget (redirects included). */
export const WEB_TIMEOUT_MS = 20_000;
/** Redirect hops allowed. */
const MAX_REDIRECTS = 3;
/** Largest pre-decode body kept in memory. */
const MAX_RAW_BYTES = 4 * 1024 * 1024;
/** User agent announced to the sites. */
const USER_AGENT = 'OpenHarness/0.6 (+https://github.com/Nathmatt22/OpenHarness)';

export class WebPolicyError extends Error {}

function fail(message: string): never { throw new WebPolicyError(message); }

/** Whether a host address is private / link-local / loopback (SSRF guard). */
export function isPrivateAddress(address: string): boolean {
  const value = address.trim().replace(/^\[|\]$/g, '').toLowerCase();
  if (value === 'localhost' || value.endsWith('.localhost') || value.endsWith('.local')) return true;
  if (net.isIPv4(value)) {
    const parts = value.split('.').map((n) => Number(n));
    if (parts.some((n) => Number.isNaN(n))) return true;
    const [a, b] = parts;
    if (a === 0 || a === 10 || a === 127) return true;               // this-network, private, loopback
    if (a === 169 && b === 254) return true;                          // link-local (cloud metadata included)
    if (a === 172 && b >= 16 && b <= 31) return true;                 // private
    if (a === 192 && b === 168) return true;                          // private
    if (a === 100 && b >= 64 && b <= 127) return true;                // carrier-grade NAT
    if (a === 198 && (b === 18 || b === 19)) return true;             // benchmarking
    if (a === 198 && b === 51 && parts[2] === 100) return true;       // test-net-2
    if (a === 203 && b === 0 && parts[2] === 113) return true;        // test-net-3
    if (a >= 224) return true;                                        // multicast + reserved
    return false;
  }
  if (net.isIPv6(value)) {
    const normalised = value.replace(/%.*$/, '');
    if (normalised === '::' || normalised === '::1') return true;
    if (/^f[cd]/.test(normalised)) return true;                        // unique local
    if (/^fe[89ab]/i.test(normalised)) return true;                    // link-local fe80::/10
    if (/^(?:::ffff:|0:0:0:0:0:ffff:)/.test(normalised)) {              // IPv4-mapped (dotted or hex)
      let tail = normalised.startsWith('::ffff:') ? normalised.slice(7) : normalised.split(':').slice(6).join(':');
      if (!net.isIPv4(tail)) {
        const groups = tail.split(':');
        if (groups.length === 2 && groups.every((group) => /^[0-9a-f]{1,4}$/i.test(group))) {
          const high = Number.parseInt(groups[0], 16);
          const low = Number.parseInt(groups[1], 16);
          tail = [high >> 8, high & 255, low >> 8, low & 255].join('.');
        }
      }
      return net.isIPv4(tail) ? isPrivateAddress(tail) : true; // unknown mapped form: fail closed
    }
    if (/^ff/i.test(normalised)) return true;                          // multicast
    return false;
  }
  // Not an IP literal: host names that smell local are refused without DNS.
  return /^(localhost|.*\.local|.*\.internal|.*\.lan|.*\.home|metadata.*)$/.test(value);
}

/** Test-only escape hatch (vitest fixtures bind on 127.0.0.1): when this env
 *  var is set the loopback range is treated as reachable. Production builds
 *  never set it, so localhost stays blocked for real users. */
const LOOPBACK_ALLOWED = process.env.OPENHARNESS_TEST_ALLOW_LOOPBACK === '1';

function isBlockedAddress(address: string): boolean {
  if (LOOPBACK_ALLOWED && (address === '127.0.0.1' || address === '::1' || address === 'localhost')) return false;
  return isPrivateAddress(address);
}

/** Resolve a host and refuse any address that points at a private network. */
async function resolveAddresses(host: string, trusted?: boolean): Promise<string[]> {
  let records: { address: string }[];
  try { records = await dns.promises.lookup(host, { all: true, verbatim: true }) as { address: string }[]; }
  catch (error) {
    fail(`Résolution DNS impossible pour « ${host} » : ${error instanceof Error ? error.message : String(error)}.`);
  }
  if (!records.length) fail(`Aucune adresse pour « ${host} ».`);
  if (trusted) return records.map((r) => r.address);
  const publicOnes = records.map((r) => r.address).filter((address) => !isBlockedAddress(address));
  if (!publicOnes.length) fail(`« ${host} » pointe vers un réseau privé (accès refusé).`);
  return publicOnes;
}

/** Whether a raw host name is blocked before any DNS lookup (smell test). */
export function isBlockedHost(host: string): boolean {
  const value = String(host ?? '').trim().toLowerCase();
  if (!value) return true;
  if (net.isIP(value)) return isBlockedAddress(value);
  return /^(localhost|.*\.local|.*\.internal|.*\.lan|.*\.home|metadata.*)$/.test(value);
}

/** Content types we are willing to decode as text. */
function isTextual(contentType: string): boolean {
  return /text\/|json|xml|javascript|csv|xhtml|markdown/.test(contentType.toLowerCase());
}

interface FetchResult { text: string; contentType: string; finalUrl: string; }

/** One constrained HTTP(S) GET, redirects followed, caps enforced.
 *  `options.allowPrivateHost` is a test seam (loopback fixtures) and is never
 *  set in production code paths. */
export function fetchPage(rawUrl: string, options?: { timeoutMs?: number; maxBytes?: number; allowPrivateHost?: boolean }): Promise<FetchResult> {
  const timeoutMs = options?.timeoutMs ?? WEB_TIMEOUT_MS;
  const maxBytes = options?.maxBytes ?? MAX_PAGE_BYTES;
  const requestedUrl = String(rawUrl);
  logEvent('web', 'fetch.request', { url: requestedUrl, timeoutMs, maxBytes });
  const rejectWith = (error: Error): Promise<FetchResult> => {
    logError('web', 'fetch.failed', error, { url: requestedUrl });
    return Promise.reject(error);
  };

  let parsed: URL;
  try { parsed = new URL(String(rawUrl).trim()); }
  catch { return rejectWith(new WebPolicyError('URL invalide.')); }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return rejectWith(new WebPolicyError('Seuls http et https sont autorisés.'));
  }
  if (!options?.allowPrivateHost && isBlockedHost(parsed.hostname)) {
    return rejectWith(new WebPolicyError(`« ${parsed.hostname} » pointe vers un réseau privé (accès refusé).`));
  }
  if (parsed.username || parsed.password) {
    return rejectWith(new WebPolicyError('URL avec identifiants refusée.'));
  }

  const started = Date.now();
  const task = new Promise<FetchResult>((resolve, reject) => {
    const attempt = (target: URL, redirectsLeft: number) => {
      const budget = timeoutMs - (Date.now() - started);
      if (budget <= 0) { reject(new WebPolicyError('Délai dépassé.')); return; }
      resolveAddresses(target.hostname, options?.allowPrivateHost).then((addresses) => {
        if (Date.now() - started > timeoutMs) { reject(new WebPolicyError('Délai dépassé.')); return; }
        const address = addresses[0];
        logEvent('web', 'fetch.dns', { url: target.toString(), host: target.hostname, addresses });
        const module = target.protocol === 'https:' ? https : http;
        const request = module.request({
          hostname: address,
          servername: target.hostname,
          port: Number(target.port) || (target.protocol === 'https:' ? 443 : 80),
          path: `${target.pathname}${target.search}`,
          method: 'GET',
          headers: {
            'user-agent': USER_AGENT,
            accept: 'text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5',
            'accept-language': 'fr,en;q=0.5',
            host: target.host
          },
          timeout: Math.min(budget, timeoutMs)
        }, (response) => {
          const status = response.statusCode ?? 0;
          const location = response.headers.location;
          if ([301, 302, 303, 307, 308].includes(status) && location) {
            response.resume();
            if (redirectsLeft <= 0) { reject(new WebPolicyError('Trop de redirections.')); return; }
            let next: URL;
            try { next = new URL(location, target); }
            catch { reject(new WebPolicyError('Redirection invalide.')); return; }
            if (next.protocol !== 'http:' && next.protocol !== 'https:') { reject(new WebPolicyError('Redirection vers un schéma interdit.')); return; }
            logEvent('web', 'fetch.redirect', { status, from: target.toString(), to: next.toString() });
            attempt(next, redirectsLeft - 1);
            return;
          }
          if (status !== 200) {
            response.resume();
            reject(new WebPolicyError(`HTTP ${status}`));
            return;
          }
          const contentType = String(response.headers['content-type'] ?? 'text/html');
          if (!isTextual(contentType)) {
            response.resume();
            reject(new WebPolicyError(`Contenu non textuel refusé (${contentType.split(';')[0]}).`));
            return;
          }
          const chunks: Buffer[] = [];
          let total = 0;
          response.on('data', (chunk: Buffer) => {
            total += chunk.length;
            if (total > MAX_RAW_BYTES) { request.destroy(); reject(new WebPolicyError('Page trop volumineuse.')); return; }
            chunks.push(chunk);
          });
          response.on('end', () => {
            const charset = /charset=([\w-]+)/i.exec(contentType)?.[1]?.toLowerCase() ?? 'utf8';
            let body: string;
            try {
              const encoding = charset.startsWith('iso-') || charset === 'latin1' ? 'latin1' : 'utf8';
              body = Buffer.concat(chunks).toString(encoding);
            } catch { body = Buffer.concat(chunks).toString('utf8'); }
            resolve({ text: body.slice(0, maxBytes), contentType, finalUrl: target.toString() });
          });
        });
        request.on('timeout', () => { request.destroy(); reject(new WebPolicyError('Délai dépassé.')); });
        request.on('error', (e) => reject(new WebPolicyError(`Requête impossible : ${e.message}`)));
        request.end();
      }, reject);
    };
    attempt(parsed, MAX_REDIRECTS);
  });
  return task.then(
    (result) => {
      logEvent('web', 'fetch.response', {
        url: requestedUrl, finalUrl: result.finalUrl, contentType: result.contentType,
        characters: result.text.length, bytes: Buffer.byteLength(result.text), durationMs: Date.now() - started,
        content: result.text
      });
      return result;
    },
    (error) => {
      logError('web', 'fetch.failed', error, { url: requestedUrl, durationMs: Date.now() - started });
      throw error;
    }
  );
}

/* ─────────────────────── HTML → markdown-ish text ─────────────────────── */

/** Decode the HTML entities that matter for prose. */
export function decodeEntities(text: string): string {
  return text
    .replace(/</g, '<').replace(/>/g, '>').replace(/"/g, '"')
    .replace(/&#0?39;|&#x27;/gi, "'").replace(/&nbsp;/g, ' ')
    .replace(/&#(\d+);/g, (_, code) => String.fromCodePoint(Number(code)))
    .replace(/&#x([0-9a-f]+);/gi, (_, code) => String.fromCodePoint(parseInt(code, 16)))
    .replace(/&/g, '&');
}

/** Strip script/style/noscript blocks and tags, keep links and structure. */
export function htmlToText(rawHtml: string, baseUrl?: string): string {
  const html = String(rawHtml ?? '')
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/<(script|style|noscript|svg|iframe|template)[\s\S]*?<\/\1\s*>/gi, ' ');

  const absolute = (href: string) => {
    try { return baseUrl ? new URL(decodeEntities(href), baseUrl).toString() : decodeEntities(href); }
    catch { return ''; }
  };

  // Block-level elements become newlines; structural elements get markdown shapes.
  let text = html
    .replace(/<a\s+[^>]*href=["']([^"']+)["'][^>]*>([\s\S]*?)<\/a\s*>/gi, (_m, href: string, label: string) => {
      const clean = label.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim();
      const url = absolute(href);
      return clean ? (url ? `[${clean}](${url})` : clean) : '';
    })
    .replace(/<img\s+[^>]*alt=["']([^"']*)["'][^>]*>/gi, (_m, alt: string) => (alt.trim() ? ` (image : ${decodeEntities(alt).trim()}) ` : ' '))
    .replace(/<h([1-6])[^>]*>([\s\S]*?)<\/h\1\s*>/gi, (_m, level: string, content: string) => {
      const hashes = '#'.repeat(Number(level));
      return `\n\n${hashes} ${content.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim()}\n\n`;
    })
    .replace(/<li[^>]*>([\s\S]*?)<\/li\s*>/gi, (_m, content: string) => `\n- ${content.replace(/<[^>]+>/g, '').replace(/\s+/g, ' ').trim()}`)
    .replace(/<\/(p|div|section|article|header|footer|nav|aside|blockquote|tr|table|ul|ol|dl|form|fieldset|main|h[1-6])\s*>/gi, '\n')
    .replace(/<br\s*\/?\s*>/gi, '\n')
    .replace(/<[^>]+>/g, ' ');

  text = decodeEntities(text)
    .replace(/[ \t]+/g, ' ')
    .replace(/ *\n */g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
  return text;
}

/** Extract a readable title from an HTML document. */
export function extractTitle(rawHtml: string): string {
  const match = /<title[^>]*>([\s\S]*?)<\/title\s*>/i.exec(String(rawHtml ?? ''));
  return match ? decodeEntities(match[1]).replace(/\s+/g, ' ').trim() : '';
}

/** Parse a Wikipedia opensearch response into a compact result list. */
async function wikipediaSearch(query: string): Promise<string> {
  const url = `https://fr.wikipedia.org/w/api.php?action=opensearch&format=json&limit=8&search=${encodeURIComponent(query)}`;
  const { text } = await fetchPage(url);
  const data = JSON.parse(text) as [string, string[], string[], string[]];
  const titles = Array.isArray(data[1]) ? data[1] : [];
  const snippets = Array.isArray(data[2]) ? data[2] : [];
  const links = Array.isArray(data[3]) ? data[3] : [];
  return titles.map((title, i) => `- [${title}](${links[i] ?? ''})${snippets[i] ? ` — ${snippets[i]}` : ''}`).join('\n');
}

/**
 * Real web search for the `WEB_SEARCH: query` marker. Results come back as the
 * same markdown-ish text as a page (titles, snippets, links) so the agent can
 * read the useful pages with WEB_READ. DuckDuckGo first, Wikipedia as fallback.
 */
export async function searchWeb(
  rawQuery: string,
  api?: { provider: SearchProvider; key: string }
): Promise<string> {
  const query = String(rawQuery ?? '').trim();
  if (!query) throw new WebPolicyError('Requête de recherche vide.');
  // A configured search API is preferred; the free fallback stays available
  // when the provider is missing, rate-limited or the key is rejected.
  if (api?.provider && api.key) {
    try {
      const results = await searchWithProvider(api.provider, api.key, query);
      logEvent('web', 'search.response', { query, source: api.provider, characters: results.length, content: results });
      return results;
    } catch (error) {
      logError('web', 'search.api.failed', error, { provider: api.provider, query });
    }
  }
  const endpoints = [
    `https://html.duckduckgo.com/html/?q=${encodeURIComponent(query)}`,
    `https://lite.duckduckgo.com/lite/?q=${encodeURIComponent(query)}`
  ];
  logEvent('web', 'search.request', { query, endpoints });
  let lastError: unknown;
  for (const url of endpoints) {
    try {
      const page = await readWebPage(url);
      if (page.replace(/\s+/g, '').length > 120) {
        logEvent('web', 'search.response', { query, source: url, characters: page.length, content: page });
        return page;
      }
      lastError = new WebPolicyError('Aucun résultat retourné.');
    } catch (e) { lastError = e; }
  }
  try {
    const wiki = await wikipediaSearch(query);
    if (wiki) {
      logEvent('web', 'search.response', { query, source: 'wikipedia', characters: wiki.length, content: wiki });
      return wiki;
    }
  } catch (e) { lastError = e; }
  const error = lastError instanceof Error ? lastError : new WebPolicyError('Aucun résultat de recherche.');
  logError('web', 'search.failed', error, { query, endpoints });
  throw error;
}

/** Fetch a page and return a markdown-ish rendering for the model.
 *  `options.allowPrivateHost` is a test seam, never set in production. */
export async function readWebPage(rawUrl: string, options?: { timeoutMs?: number; maxBytes?: number; allowPrivateHost?: boolean }): Promise<string> {
  const { text, contentType, finalUrl } = await fetchPage(rawUrl, options);
  const isHtml = /html|xml/.test(contentType);
  if (!isHtml) {
    const content = text.slice(0, 12_000);
    logEvent('web', 'read.response', { url: rawUrl, finalUrl, contentType, characters: content.length, content });
    return content;
  }
  const html = text;
  const title = extractTitle(html);
  const body = htmlToText(html, finalUrl);
  const content = body.slice(0, 12_000);
  const head = title ? `# ${title}\n\n` : '';
  const rendered = `${head}${content || '(page vide)'}\n\n(URL finale : ${finalUrl})`;
  logEvent('web', 'read.response', { url: rawUrl, finalUrl, contentType, title, characters: rendered.length, content: rendered });
  return rendered;
}
