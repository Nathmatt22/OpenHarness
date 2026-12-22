import { BrowserWindow, app, session, shell } from 'electron';
import path from 'node:path';
import fs from 'node:fs';
import { randomUUID } from 'node:crypto';
import {
  BrowserPolicyError, detectChallenge, formatSnapshot, hostAllowed, normalizeBrowserUrl,
  type BrowserStatus, type SnapshotData
} from './browser-utils';
import { loginScript } from './site-accounts';

/**
 * A real Chromium browser driven by the agent.
 *
 * It runs in its own persistent session (`persist:agent-browser`), never gets
 * Node access, only navigates to http(s), denies permissions and downloads, and
 * can be shown to the user at any time. When a captcha/anti-bot page is
 * detected the window is brought forward and a handoff event asks the user to
 * complete the challenge; the agent then resumes with a new snapshot.
 */

let browser: BrowserWindow | undefined;
let hooks: { onHandoff?: (info: { reason: string; url: string }) => void } = {};

const PARTITION = 'persist:agent-browser';
const MAX_SETTLE_MS = 1200;

export function configureBrowser(next: typeof hooks): void {
  hooks = next;
}

function allowedUrl(raw: string): boolean {
  try {
    const url = new URL(raw);
    return url.protocol === 'http:' || url.protocol === 'https:';
  } catch { return false; }
}

/** Create (or return) the browser window. */
function ensureBrowser(): BrowserWindow {
  if (browser && !browser.isDestroyed()) return browser;
  const partition = session.fromPartition(PARTITION);
  partition.setPermissionRequestHandler((_contents, _permission, callback) => callback(false));
  partition.on('will-download', (event) => {
    // Downloads are disabled: the agent reads pages, it does not save files.
    event.preventDefault();
  });
  browser = new BrowserWindow({
    width: 1280,
    height: 880,
    minWidth: 720,
    minHeight: 520,
    show: false,
    title: 'OpenHarness — Navigateur',
    backgroundColor: '#101318',
    autoHideMenuBar: true,
    // Hidden windows still paint, so screenshots work with the headed option off.
    paintWhenInitiallyHidden: true,
    webPreferences: {
      session: partition,
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webviewTag: false
    }
  });
  browser.webContents.setWindowOpenHandler(({ url }) => {
    if (allowedUrl(url)) void browser?.loadURL(url).catch(() => undefined);
    return { action: 'deny' };
  });
  browser.webContents.on('will-navigate', (event, url) => {
    if (!allowedUrl(url)) event.preventDefault();
  });
  browser.on('closed', () => { browser = undefined; });
  void browser.loadURL('about:blank').catch(() => undefined);
  return browser;
}

export function showBrowser(): BrowserStatus {
  const win = ensureBrowser();
  if (!win.isVisible()) win.show();
  win.focus();
  return browserStatus();
}

export function hideBrowser(): void {
  if (browser && !browser.isDestroyed()) browser.hide();
}

export function closeBrowser(): void {
  if (browser && !browser.isDestroyed()) browser.destroy();
  browser = undefined;
}

export function browserStatus(): BrowserStatus {
  if (!browser || browser.isDestroyed()) {
    return { open: false, visible: false, url: '', title: '' };
  }
  const web = browser.webContents;
  const title = (() => { try { return web.getTitle(); } catch { return ''; } })();
  return { open: true, visible: browser.isVisible(), url: web.getURL(), title };
}

const sleep = (ms: number) => new Promise((resolve) => setTimeout(resolve, ms));

async function settle(win: BrowserWindow, extra = 350): Promise<void> {
  try { await win.webContents.executeJavaScript('document.readyState'); } catch { /* navigating */ }
  await sleep(extra);
}

/** Resolve on the next main-frame load, or after a bounded timeout. */
function waitForLoad(win: BrowserWindow, timeout = 3500): Promise<void> {
  return new Promise((resolve) => {
    let done = false;
    const finish = () => {
      if (done) return;
      done = true;
      clearTimeout(timer);
      win.webContents.removeListener('did-finish-load', finish);
      resolve();
    };
    const timer = setTimeout(finish, timeout);
    win.webContents.once('did-finish-load', finish);
  });
}

/** Run a page script, treating a navigation that destroys the context as success. */
async function runPageScript(win: BrowserWindow, script: string): Promise<{ ok: boolean; value?: unknown; navigated: boolean }> {
  try {
    return { ok: true, value: await win.webContents.executeJavaScript(script, true), navigated: false };
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    if (/destroyed|navigat|execution context|script failed/i.test(message)) {
      return { ok: false, navigated: true };
    }
    throw error;
  }
}

async function pageData(win: BrowserWindow): Promise<SnapshotData & { html: string }> {
  const script = `(() => {
    const clean = (value) => String(value || '').replace(/\\s+/g, ' ').trim();
    const visible = (el) => {
      const rect = el.getBoundingClientRect();
      if (rect.width < 2 || rect.height < 2) return false;
      const style = getComputedStyle(el);
      return style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0';
    };
    document.querySelectorAll('[data-oh-ref]').forEach((el) => el.removeAttribute('data-oh-ref'));
    const selector = 'a[href],button,input,textarea,select,summary,[role="button"],[role="link"],[role="textbox"],[role="checkbox"],[contenteditable="true"]';
    const interactive = [];
    let index = 0;
    for (const el of document.querySelectorAll(selector)) {
      if (index >= 120) break;
      if (!visible(el)) continue;
      index += 1;
      const ref = 'e' + index;
      el.setAttribute('data-oh-ref', ref);
      const tag = el.tagName.toLowerCase();
      const role = el.getAttribute('role') || (tag === 'a' ? 'link' : tag === 'button' ? 'button' : tag === 'input' ? (el.type || 'input') : tag);
      // Never read the value of a password field into the snapshot sent to the model.
      const value = el.type === 'password' ? '' : el.value;
      const label = clean(el.innerText || value || el.getAttribute('aria-label') || el.getAttribute('placeholder') || el.getAttribute('title') || el.getAttribute('href') || '');
      const href = el.getAttribute('href') || '';
      interactive.push('[' + ref + '] ' + role + ' "' + label.slice(0, 160) + '"' + (href ? ' -> ' + href.slice(0, 200) : ''));
    }
    const body = document.body;
    return {
      url: location.href,
      title: document.title,
      text: body ? body.innerText.replace(/\\n{3,}/g, '\\n\\n').slice(0, 16000) : '',
      interactive,
      html: document.documentElement ? document.documentElement.innerHTML.slice(0, 30000) : ''
    };
  })()`;
  try {
    return (await win.webContents.executeJavaScript(script, true)) as SnapshotData & { html: string };
  } catch {
    // The page can be mid-navigation or blocked: return what we know.
    const web = win.webContents;
    let url = '';
    let title = '';
    try { url = web.getURL(); title = web.getTitle(); } catch { /* window gone */ }
    return { url, title, text: '', interactive: [], html: '' };
  }
}

async function handoffIfNeeded(win: BrowserWindow, data: SnapshotData & { html: string }): Promise<string> {
  const challenge = detectChallenge(data.text, data.html);
  if (!challenge) return '';
  showBrowser();
  hooks.onHandoff?.({ reason: challenge, url: data.url });
  return `⚠ Cette page demande une vérification humaine (${challenge}). La fenêtre du navigateur est affichée : demande à l’utilisateur de résoudre la vérification, puis reprends avec browser_snapshot.`;
}

/** Navigate and return a fresh snapshot. */
export async function browserNavigate(rawUrl: string, options?: { show?: boolean; domains?: string[] }): Promise<string> {
  const target = normalizeBrowserUrl(rawUrl);
  if (!hostAllowed(target, options?.domains ?? [])) {
    throw new BrowserPolicyError(`Domaine non autorisé : ${new URL(target).hostname}. Liste autorisée : ${(options?.domains ?? []).join(', ')}.`);
  }
  const win = ensureBrowser();
  if (options?.show) showBrowser();
  let loadError = '';
  try {
    await win.loadURL(target);
  } catch (error) {
    loadError = error instanceof Error ? error.message : String(error);
  }
  await settle(win);
  const data = await pageData(win);
  const challenge = await handoffIfNeeded(win, data);
  return [
    loadError && !data.text ? `Navigation incomplète : ${loadError}` : '',
    challenge,
    formatSnapshot(data)
  ].filter(Boolean).join('\n\n');
}

/** Fresh snapshot of the current page (also refreshes element refs). */
export async function browserSnapshot(): Promise<string> {
  const win = ensureBrowser();
  await settle(win, 150);
  const data = await pageData(win);
  const challenge = await handoffIfNeeded(win, data);
  return [challenge, formatSnapshot(data)].filter(Boolean).join('\n\n');
}

function cleanRef(ref: string): string {
  const value = String(ref ?? '').trim();
  if (!/^[a-zA-Z0-9_-]{1,16}$/.test(value)) throw new BrowserPolicyError('Référence d’élément invalide (ex. e12).');
  return value;
}

/** Click one interactive element from the latest snapshot. */
export async function browserClick(ref: string): Promise<string> {
  const target = cleanRef(ref);
  const win = ensureBrowser();
  const script = `(() => {
    const el = document.querySelector('[data-oh-ref="${target}"]');
    if (!el) return 'introuvable';
    el.scrollIntoView({ block: 'center', inline: 'center' });
    el.click();
    return 'ok';
  })()`;
  // Register before clicking: a link can navigate before executeJavaScript resolves.
  const loaded = waitForLoad(win);
  const outcome = await runPageScript(win, script);
  if (!outcome.navigated && outcome.value !== 'ok') {
    return `Élément [${target}] introuvable. Prends un nouveau browser_snapshot : les références changent à chaque snapshot.`;
  }
  await loaded;
  await settle(win, outcome.navigated ? 300 : 450);
  const data = await pageData(win);
  const challenge = await handoffIfNeeded(win, data);
  return [
    outcome.navigated ? `Clic sur [${target}] : navigation déclenchée.` : `Clic sur [${target}] effectué.`,
    challenge,
    `Page : ${data.title || data.url}\nURL : ${data.url}`
  ].filter(Boolean).join('\n');
}

/** Type into an input/textarea/contenteditable from the latest snapshot. */
export async function browserType(ref: string, text: string, submit = false): Promise<string> {
  const target = cleanRef(ref);
  const win = ensureBrowser();
  const payload = JSON.stringify(String(text ?? '').slice(0, 4000));
  const script = `(() => {
    const el = document.querySelector('[data-oh-ref="${target}"]');
    if (!el) return 'introuvable';
    el.scrollIntoView({ block: 'center' });
    el.focus();
    const value = ${payload};
    if (el.isContentEditable) {
      el.textContent = value;
    } else if (el.tagName === 'SELECT') {
      el.value = value;
    } else {
      const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(proto, 'value');
      if (setter && setter.set) setter.set.call(el, value); else el.value = value;
    }
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    ${submit ? `
    const submit = () => {
      if (el.form && typeof el.form.requestSubmit === 'function') el.form.requestSubmit();
      else el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, bubbles: true }));
    };
    submit();` : ''}
    return 'ok';
  })()`;
  const loaded = submit ? waitForLoad(win) : Promise.resolve();
  const outcome = await runPageScript(win, script);
  if (!outcome.navigated && outcome.value !== 'ok') return `Élément [${target}] introuvable. Prends un nouveau browser_snapshot.`;
  await loaded;
  await settle(win, outcome.navigated ? 350 : (submit ? 800 : 250));
  const data = await pageData(win);
  const challenge = await handoffIfNeeded(win, data);
  return [
    `Saisie dans [${target}]${submit ? ' puis soumission' : ''}.`,
    challenge,
    `Page : ${data.title || data.url}\nURL : ${data.url}`
  ].filter(Boolean).join('\n');
}

/**
 * Open a site's login page, fill the saved username/password and submit.
 * The caller checks that the account belongs to this host before calling.
 * Script errors are swallowed on purpose: the script contains the password.
 */
export async function browserSiteLogin(
  loginUrl: string,
  username: string,
  password: string,
  options?: { show?: boolean; domains?: string[] }
): Promise<string> {
  const target = normalizeBrowserUrl(loginUrl);
  if (!hostAllowed(target, options?.domains ?? [])) {
    throw new BrowserPolicyError(`Domaine non autorisé : ${new URL(target).hostname}. Liste autorisée : ${(options?.domains ?? []).join(', ')}.`);
  }
  const win = ensureBrowser();
  if (options?.show) showBrowser();
  try { await win.loadURL(target); } catch { /* page may still render */ }
  await settle(win);
  let status = 'no-fields';
  for (let attempt = 0; attempt < 2; attempt += 1) {
    const loaded = waitForLoad(win);
    let outcome: { ok: boolean; value?: unknown; navigated: boolean };
    try {
      outcome = await runPageScript(win, loginScript(username, password));
    } catch {
      throw new BrowserPolicyError('La saisie automatique du formulaire de connexion a échoué.');
    }
    await loaded;
    await settle(win, outcome.navigated ? 500 : 900);
    status = outcome.navigated ? 'submitted' : String((outcome.value as { status?: string } | undefined)?.status || 'no-fields');
    if (status !== 'username-only') break;
  }
  const data = await pageData(win);
  const challenge = await handoffIfNeeded(win, data);
  if (status === 'no-fields') {
    showBrowser();
    return [
      'Aucun champ de connexion (mot de passe) détecté sur cette page.',
      `Page : ${data.title || data.url}\nURL : ${data.url}`,
      'Ouvre la page de connexion du site avec browser_open, puis rappelle site_login avec son url. Si la page demande une vérification ou un code, utilise browser_request_user.'
    ].join('\n');
  }
  return [
    status === 'username-only'
      ? 'Identifiant saisi et validé (étape suivante du formulaire).'
      : 'Identifiant et mot de passe saisis, formulaire envoyé.',
    challenge,
    formatSnapshot(data)
  ].filter(Boolean).join('\n');
}

/** Press a navigation key in the real page. */
export async function browserPress(key: string): Promise<string> {
  const win = ensureBrowser();
  const allowed = new Set(['Enter', 'Tab', 'Escape', 'Backspace', 'ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End']);
  if (!allowed.has(key)) throw new BrowserPolicyError(`Touche non autorisée : ${key}.`);
  win.webContents.sendInputEvent({ type: 'keyDown', keyCode: key });
  win.webContents.sendInputEvent({ type: 'keyUp', keyCode: key });
  await settle(win, 400);
  return `Touche ${key} envoyée. Utilise browser_snapshot pour voir le résultat.`;
}

/** Scroll the page. */
export async function browserScroll(amount: number): Promise<string> {
  const win = ensureBrowser();
  const pixels = Math.max(-5000, Math.min(5000, Math.round(Number(amount) || 700)));
  await win.webContents.executeJavaScript(`window.scrollBy({ top: ${pixels}, behavior: 'instant' });`, true);
  await settle(win, 250);
  return `Défilement de ${pixels} px. Utilise browser_snapshot pour lire la nouvelle zone.`;
}

export async function browserForward(): Promise<string> {
  const win = ensureBrowser();
  if (win.webContents.canGoForward()) {
    win.webContents.goForward();
    await waitForLoad(win, 3000);
    await settle(win, 300);
  }
  const data = await pageData(win);
  return [await handoffIfNeeded(win, data), formatSnapshot(data)].filter(Boolean).join('\n\n');
}

/** Find text in the rendered page (like Ctrl+F) and report the match count. */
export async function browserFind(text: string): Promise<string> {
  const needle = String(text ?? '').trim().slice(0, 200);
  if (!needle) throw new BrowserPolicyError('Texte de recherche vide.');
  const win = ensureBrowser();
  const found = await new Promise<number>((resolve) => {
    let settled = false;
    const finish = (count: number) => { if (!settled) { settled = true; resolve(count); } };
    win.webContents.once('found-in-page', (_event, result) => finish(result.matches));
    setTimeout(() => finish(0), 2500);
    win.webContents.findInPage(needle, { findNext: false });
  });
  win.webContents.stopFindInPage('clearSelection');
  return found > 0
    ? `« ${needle} » trouvé ${found} fois dans la page.`
    : `« ${needle} » est absent de la page (ou pas encore chargé : essaie browser_wait).`;
}

/** Readable article extraction (reader mode): title, headings, paragraphs, links. */
export async function browserReader(): Promise<string> {
  const win = ensureBrowser();
  await settle(win, 150);
  const script = `(() => {
    const clean = (value) => String(value || '').replace(/\s+/g, ' ').trim();
    const candidates = [...document.querySelectorAll('article, main, [role="main"], .post, .article, #content, #main')];
    let best = null;
    let bestLength = 0;
    for (const el of candidates) {
      const length = clean(el.innerText).length;
      if (length > bestLength) { best = el; bestLength = length; }
    }
    if (!best && document.body) { best = document.body; }
    if (!best) return { title: document.title, url: location.href, blocks: [] };
    const blocks = [];
    for (const el of best.querySelectorAll('h1,h2,h3,p,li,blockquote,pre,td')) {
      const text = clean(el.innerText);
      if (!text || text.length < 2) continue;
      const tag = el.tagName.toLowerCase();
      blocks.push((tag === 'h1' || tag === 'h2' || tag === 'h3' ? '#'.repeat(Number(tag[1])) + ' ' : tag === 'li' ? '- ' : '') + text);
      if (blocks.join('\n').length > 14000) break;
    }
    const links = [...best.querySelectorAll('a[href]')].slice(0, 40)
      .map((a) => clean(a.innerText).slice(0, 80) + ' -> ' + a.href);
    return { title: document.title, url: location.href, blocks, links };
  })()`;
  try {
    const data = await win.webContents.executeJavaScript(script, true) as {
      title: string; url: string; blocks: string[]; links?: string[]
    };
    const body = data.blocks.join('\n').slice(0, 14000);
    return [
      `Mode lecture — ${data.title || '(sans titre)'}`,
      `URL : ${data.url}`,
      body || '(aucun contenu lisible extrait)',
      data.links?.length ? `Liens :\n${data.links.join('\n')}` : ''
    ].filter(Boolean).join('\n\n');
  } catch {
    return 'Extraction impossible : la page navigue encore. Réessaie avec browser_wait.';
  }
}

/** Choose an option in a <select> by value or visible label. */
export async function browserSelect(ref: string, value: string): Promise<string> {
  const target = cleanRef(ref);
  const win = ensureBrowser();
  const payload = JSON.stringify(String(value ?? ''));
  const script = `(() => {
    const el = document.querySelector('[data-oh-ref="${target}"]');
    if (!el || el.tagName !== 'SELECT') return 'introuvable';
    const wanted = ${payload};
    const option = [...el.options].find((o) => o.value === wanted || o.text.trim() === wanted);
    if (!option) return 'option';
    el.value = option.value;
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return 'ok';
  })()`;
  const outcome = await runPageScript(win, script);
  if (!outcome.navigated && outcome.value === 'option') {
    return `Option « ${value} » absente de [${target}]. Prends un browser_snapshot pour voir les choix.`;
  }
  if (!outcome.navigated && outcome.value !== 'ok') return `Élément [${target}] introuvable ou ce n’est pas une liste déroulante.`;
  await settle(win, 200);
  return `Option « ${value} » sélectionnée dans [${target}].`;
}

/** Wait until a selector appears or a text is visible (bounded). */
export async function browserWaitFor(target: string, timeoutMs = 8000): Promise<string> {
  const win = ensureBrowser();
  const spec = String(target ?? '').trim();
  if (!spec) throw new BrowserPolicyError('Cible de wait_for vide.');
  const isSelector = spec.startsWith('css:');
  const needle = isSelector ? spec.slice(4) : spec;
  const timeout = Math.max(500, Math.min(30_000, Number(timeoutMs) || 8000));
  const deadline = Date.now() + timeout;
  const script = isSelector
    ? `!!document.querySelector(${JSON.stringify(needle)})`
    : `(document.body ? document.body.innerText : '').includes(${JSON.stringify(needle)})`;
  while (Date.now() < deadline) {
    try { if (await win.webContents.executeJavaScript(script, true)) return `Trouvé : ${spec}.`; } catch { /* navigating */ }
    await sleep(250);
  }
  return `Introuvable après ${timeout} ms : ${spec}. La page a peut-être changé — prends un browser_snapshot.`;
}

export async function browserBack(): Promise<string> {
  const win = ensureBrowser();
  if (win.webContents.canGoBack()) {
    win.webContents.goBack();
    await settle(win, 600);
  }
  const data = await pageData(win);
  return formatSnapshot(data);
}

/** Capture the visible page as JPEG (for the model's vision, bounded). */
export async function browserScreenshot(options: { show?: boolean } = {}): Promise<{ path: string; base64: string; mime: string; width: number }> {
  const win = ensureBrowser();
  if (options.show !== false) showBrowser();
  await settle(win, 200);
  const image = await win.webContents.capturePage();
  if (image.isEmpty()) throw new BrowserPolicyError('Capture impossible : la page n’est pas encore rendue. Réessaie avec browser_wait.');
  const size = image.getSize();
  const resized = size.width > 1280 ? image.resize({ width: 1280 }) : image;
  const jpeg = resized.toJPEG(72);
  const directory = path.join(app.getPath('userData'), 'browser-shots');
  fs.mkdirSync(directory, { recursive: true });
  const file = path.join(directory, `shot-${Date.now()}-${randomUUID().slice(0, 6)}.jpg`);
  fs.writeFileSync(file, jpeg);
  return { path: file, base64: jpeg.toString('base64'), mime: 'image/jpeg', width: resized.getSize().width };
}

/** Bring the window forward and ask the user to act (captcha, login, 2FA…). */
export function browserRequestUser(reason: string): string {
  const win = ensureBrowser();
  showBrowser();
  const url = win.webContents.getURL();
  hooks.onHandoff?.({ reason: String(reason || 'vérification').slice(0, 300), url });
  return `La fenêtre du navigateur est affichée (${url}). Demande à l’utilisateur de ${reason || 'terminer l’action'} puis, quand il confirme, reprends avec browser_snapshot. N’essaie pas de contourner une vérification.`;
}

export async function browserWait(ms: number): Promise<string> {
  const delay = Math.max(100, Math.min(30_000, Math.round(Number(ms) || 1500)));
  await sleep(delay);
  return `Attente de ${delay} ms terminée. Utilise browser_snapshot pour voir la page.`;
}

/** Open the current page in the user's real browser (read-only escape hatch). */
export async function browserOpenExternal(): Promise<string> {
  const win = ensureBrowser();
  const url = win.webContents.getURL();
  if (!/^https?:/i.test(url)) throw new BrowserPolicyError('Aucune page http(s) à ouvrir.');
  await shell.openExternal(url);
  return `Page ouverte dans le navigateur du système : ${url}`;
}

export const BROWSER_TOOL_NAMES = [
  'browser_open', 'browser_snapshot', 'browser_click', 'browser_type', 'browser_press',
  'browser_scroll', 'browser_back', 'browser_forward', 'browser_find', 'browser_reader',
  'browser_select', 'browser_wait_for', 'browser_screenshot', 'browser_wait',
  'browser_request_user', 'browser_close'
] as const;

export type BrowserToolName = typeof BROWSER_TOOL_NAMES[number];

export function isBrowserTool(name: string): name is BrowserToolName {
  return (BROWSER_TOOL_NAMES as readonly string[]).includes(name);
}
