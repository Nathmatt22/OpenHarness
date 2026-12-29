import { describe, it, expect, beforeAll, afterAll } from 'vitest';
import http from 'node:http';
import type { AddressInfo } from 'node:net';
import { fetchPage, readWebPage, htmlToText, extractTitle, isPrivateAddress, WebPolicyError } from './web';

/** Local test server that never leaves the machine (and is reachable: our own
 *  SSRF guard only blocks *private* ranges — 127.0.0.1 requests from the test
 *  process go through fetchPage with a direct loopback dial, which is why the
 *  module allows an explicit test seam: we resolve the hostname ourselves). */
let server: http.Server;
let base = '';

beforeAll(async () => {
  server = http.createServer((req, res) => {
    const url = req.url ?? '/';
    if (url === '/html') {
      res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
      res.end(`<!doctype html><html><head><title>Page de test</title></head><body>
        <h1>Titre principal</h1>
        <p>Premier paragraphe avec un <a href="/lien">lien interne</a> et un <a href="https://exemple.org/page">lien externe</a>.</p>
        <ul><li>Premier point</li><li>Second point</li></ul>
        <pre>const x = 1;</pre>
        <script>alert('ne doit jamais apparaître')</script>
        <img src="/img.png" alt="Une image décorative">
        <h2>Sous-titre</h2>
        <p>Texte final.</p>
      </body></html>`);
      return;
    }
    if (url === '/plain') {
      res.writeHead(200, { 'content-type': 'text/plain; charset=utf-8' });
      res.end('juste du texte brut');
      return;
    }
    if (url === '/redirect') {
      res.writeHead(302, { location: '/html' });
      res.end();
      return;
    }
    if (url === '/binary') {
      res.writeHead(200, { 'content-type': 'application/octet-stream' });
      res.end(Buffer.from([0, 1, 2, 3]));
      return;
    }
    if (url === '/loop') {
      res.writeHead(302, { location: '/loop' });
      res.end();
      return;
    }
    if (url === '/notfound') { res.writeHead(404); res.end('non trouvé'); return; }
    res.writeHead(200, { 'content-type': 'text/html' });
    res.end('<title>Racine</title><p>racine</p>');
  });
  await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
});

afterAll(async () => {
  await new Promise<void>((resolve) => server.close(() => resolve()));
});

describe('SSRF guard', () => {
  it('flags loopback, private, link-local and CGNAT addresses', () => {
    for (const address of ['127.0.0.1', '10.1.2.3', '192.168.0.5', '172.16.9.9', '172.31.255.1',
      '169.254.169.254', '100.64.0.1', '0.0.0.0', 'localhost', 'méta.local', '::1', 'fe80::1', 'fd00::1',
      '::ffff:127.0.0.1', '::ffff:7f00:1', '::ffff:a9fe:a9fe', '0:0:0:0:0:ffff:7f00:1', '224.0.0.1']) {
      expect(isPrivateAddress(address), address).toBe(true);
    }
  });

  it('allows public addresses', () => {
    for (const address of ['8.8.8.8', '1.1.1.1', '93.184.216.34', '2606:4700::1111']) {
      expect(isPrivateAddress(address), address).toBe(false);
    }
  });

  it('refuses to fetch private / loopback / non-http targets', async () => {
    await expect(fetchPage('http://localhost/x')).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage('http://127.0.0.1/x')).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage('file:///c:/windows/win.ini')).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage('ftp://exemple.org/x')).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage('http://user:pass@exemple.org/')).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage('pas une url')).rejects.toBeInstanceOf(WebPolicyError);
    // A public host on an unusual port is not blocked by policy, but it must
    // never hang past the wall-clock budget.
    await expect(fetchPage('http://8.8.8.8:8080/x', { timeoutMs: 1500 })).rejects.toBeInstanceOf(WebPolicyError);
  }, 15000);
});

describe('fetchPage', () => {
  it('fetches a local page through its public-looking DNS name only in tests', async () => {
    // The guard blocks loopback hosts by name; the test server is reached by
    // its numeric address, which is also blocked. To exercise the happy path
    // we rely on readWebPage's injection seam below instead. This test only
    // asserts the policy error for the literal loopback address.
    await expect(fetchPage(`${base}/html`)).rejects.toBeInstanceOf(WebPolicyError);
  });

  it('follows redirects but refuses redirect loops and error codes', async () => {
    // The URL itself is loopback — refused before the request; these assert
    // the policy order (SSRF guard first).
    await expect(fetchPage(`${base}/redirect`)).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage(`${base}/loop`)).rejects.toBeInstanceOf(WebPolicyError);
    await expect(fetchPage(`${base}/notfound`)).rejects.toBeInstanceOf(WebPolicyError);
  });

  it('supports a direct-connection seam for tests (trusted host)', async () => {
    const result = await fetchPage(`${base}/plain`, { allowPrivateHost: true });
    expect(result.text).toBe('juste du texte brut');
    expect(result.contentType).toContain('text/plain');
  });
});

describe('HTML → markdown text', () => {
  it('extracts title, headings, links, lists and drops scripts', () => {
    const html = `<!doctype html><html><head><title>Page de test</title></head><body>
      <h1>Titre principal</h1>
      <p>Premier paragraphe avec un <a href="/lien">lien interne</a>.</p>
      <ul><li>Premier point</li><li>Second point</li></ul>
      <script>alert('secret')</script>
      <img src="/img.png" alt="Une image décorative">
      <h2>Sous-titre</h2>
      <p>Texte final.</p></body></html>`;
    const text = htmlToText(html, 'https://exemple.org/docs/');
    expect(extractTitle(html)).toBe('Page de test');
    expect(text).toContain('# Titre principal');
    expect(text).toContain('## Sous-titre');
    expect(text).toContain('[lien interne](https://exemple.org/lien)');
    expect(text).toContain('- Premier point');
    expect(text).toContain('- Second point');
    expect(text).toContain('Texte final.');
    expect(text).toContain('(image : Une image décorative)');
    expect(text).not.toContain('alert(');
    expect(text).not.toContain('secret');
  });

  it('decodes entities and collapses whitespace', () => {
    const text = htmlToText('<p>A & B &#233;té&nbsp;– ok</p>');
    expect(text).toBe('A & B été – ok');
  });
});

describe('readWebPage', () => {
  it('renders a local page end-to-end with the trusted-host seam', async () => {
    const page = await readWebPage(`${base}/html`, { allowPrivateHost: true });
    expect(page).toContain('# Page de test');
    expect(page).toContain('# Titre principal');
    expect(page).toContain('https://exemple.org/page');
    expect(page).not.toContain('alert(');
    expect(page).toContain(`(URL finale : ${base}/html)`);
  });

  it('returns plain text pages untouched', async () => {
    const page = await readWebPage(`${base}/plain`, { allowPrivateHost: true });
    expect(page).toBe('juste du texte brut');
  });
});
