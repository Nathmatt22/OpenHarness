/**
 * Site accounts: user-owned logins the agent may use in its browser.
 *
 * Pure helpers (no Electron import so they stay unit testable): site/URL
 * normalization, host confinement (credentials are only ever typed on their
 * own site) and account lookup.
 */

export class SiteAccountError extends Error {}

/** Normalized host of a site or URL (`https://www.Example.org/login` → `example.org`). */
export function siteHost(raw: string): string {
  let value = String(raw ?? '').trim();
  if (!value) throw new SiteAccountError('Adresse du site requise.');
  if (!/^[a-z][a-z0-9+.-]*:/i.test(value)) value = `https://${value}`;
  let url: URL;
  try { url = new URL(value); } catch { throw new SiteAccountError(`Adresse de site invalide : ${raw}`); }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    throw new SiteAccountError('Seules les adresses http(s) sont autorisées.');
  }
  if (url.username || url.password) {
    throw new SiteAccountError('Les identifiants dans l’adresse sont refusés.');
  }
  return url.hostname.toLowerCase().replace(/^www\./, '');
}

/** True when the URL belongs to the account's site (the host or one of its subdomains). */
export function siteMatchesHost(url: string, site: string): boolean {
  let host = '';
  try { host = new URL(url).hostname.toLowerCase(); } catch { return false; }
  const base = String(site ?? '').trim().toLowerCase().replace(/^www\./, '');
  if (!base) return false;
  return host === base || host.endsWith(`.${base}`);
}

/** Login page URL for an account: default site root, relative path, or a full same-site URL. */
export function normalizeLoginUrl(raw: string, site: string): string {
  const base = String(site ?? '').trim().toLowerCase().replace(/^www\./, '');
  if (!base) throw new SiteAccountError('Adresse du site requise.');
  let value = String(raw ?? '').trim();
  if (!value) return `https://${base}/`;
  if (value.startsWith('/')) value = `https://${base}${value}`;
  if (!/^[a-z][a-z0-9+.-]*:/i.test(value)) value = `https://${value}`;
  let url: URL;
  try { url = new URL(value); } catch { throw new SiteAccountError(`Adresse de connexion invalide : ${raw}`); }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    throw new SiteAccountError('Seules les adresses http(s) sont autorisées.');
  }
  if (!siteMatchesHost(url.toString(), base)) {
    throw new SiteAccountError(`La page de connexion doit appartenir au site ${base}.`);
  }
  return url.toString();
}

export interface AccountRef {
  id: string;
  name: string;
  site: string;
  login_url: string;
  username: string;
}

/** Find one saved account by id, exact name, exact site or partial name/site. */
export function pickAccount<T extends AccountRef>(accounts: T[], query: string): T | undefined {
  const raw = String(query ?? '').trim();
  if (!raw) return undefined;
  const lower = raw.toLowerCase();
  const host = (() => {
    try { return siteHost(raw); } catch { return ''; }
  })();
  return accounts.find((account) => account.id === raw)
    ?? accounts.find((account) => account.name.toLowerCase() === lower)
    ?? accounts.find((account) => account.site.toLowerCase() === lower || (host && account.site.toLowerCase() === host))
    ?? accounts.find((account) => account.name.toLowerCase().includes(lower) || account.site.toLowerCase().includes(lower))
    ?? undefined;
}

/** Public view of a stored account: never includes the password. */
export interface SiteAccountPublic {
  id: string;
  name: string;
  site: string;
  login_url: string;
  username: string;
  notes: string;
  hasPassword: boolean;
  created_at: string;
}

/**
 * Page script that fills the login form (username + password) and submits it.
 * Returns `{ status: 'submitted' | 'username-only' | 'no-fields' }`.
 */
export function loginScript(username: string, password: string): string {
  return `(() => {
    const username = ${JSON.stringify(String(username ?? ''))};
    const password = ${JSON.stringify(String(password ?? ''))};
    const visible = (el) => {
      const rect = el.getBoundingClientRect();
      if (rect.width < 2 || rect.height < 2) return false;
      const style = getComputedStyle(el);
      return style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0';
    };
    const setValue = (el, value) => {
      el.focus();
      const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(proto, 'value');
      if (setter && setter.set) setter.set.call(el, value); else el.value = value;
      el.dispatchEvent(new Event('input', { bubbles: true }));
      el.dispatchEvent(new Event('change', { bubbles: true }));
    };
    const submit = (field) => {
      const form = field && field.form;
      if (form) {
        if (typeof form.requestSubmit === 'function') { form.requestSubmit(); return true; }
        form.submit();
        return true;
      }
      const button = [...document.querySelectorAll('button,input[type="submit"]')].find((el) => {
        if (!visible(el)) return false;
        if (el.tagName === 'BUTTON' && (el.getAttribute('type') || 'submit').toLowerCase() !== 'submit') return false;
        return true;
      });
      if (button) { button.click(); return true; }
      if (field) field.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, bubbles: true }));
      return false;
    };
    const inputs = [...document.querySelectorAll('input')].filter((el) => {
      if (!visible(el) || el.disabled || el.readOnly) return false;
      const type = (el.getAttribute('type') || 'text').toLowerCase();
      return !['hidden', 'checkbox', 'radio', 'submit', 'button', 'file', 'image', 'search'].includes(type);
    });
    const passwordField = inputs.find((el) => el.type === 'password') || null;
    const textFields = inputs.filter((el) => el.type !== 'password');
    const score = (el) => {
      const hint = [el.name, el.id, el.autocomplete, el.placeholder, el.getAttribute('aria-label'), el.getAttribute('title')].join(' ').toLowerCase();
      if (/username|user|email|e-mail|login|identifiant|courriel|account/.test(hint)) return 2;
      return 1;
    };
    const before = passwordField
      ? textFields.filter((el) => el.compareDocumentPosition(passwordField) & Node.DOCUMENT_POSITION_FOLLOWING)
      : textFields;
    const candidates = before.length ? before : textFields;
    const usernameField = candidates.slice().sort((a, b) => score(b) - score(a))[0] || null;
    if (!passwordField && !usernameField) return { status: 'no-fields' };
    if (usernameField) setValue(usernameField, username);
    if (!passwordField) {
      submit(usernameField);
      return { status: 'username-only' };
    }
    setValue(passwordField, password);
    submit(passwordField);
    return { status: 'submitted' };
  })()`;
}
