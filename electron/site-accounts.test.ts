import { describe, expect, it } from 'vitest';
import { SiteAccountError, loginScript, normalizeLoginUrl, pickAccount, siteHost, siteMatchesHost } from './site-accounts';

describe('site accounts', () => {
  it('normalizes a site to its host', () => {
    expect(siteHost('https://www.Example.org/login?x=1')).toBe('example.org');
    expect(siteHost('example.org')).toBe('example.org');
    expect(() => siteHost('')).toThrow(SiteAccountError);
    expect(() => siteHost('ftp://example.org')).toThrow(SiteAccountError);
    expect(() => siteHost('https://user:pass@example.org')).toThrow(SiteAccountError);
  });

  it('confines credentials to the account site and its subdomains', () => {
    expect(siteMatchesHost('https://example.org/login', 'example.org')).toBe(true);
    expect(siteMatchesHost('https://auth.example.org/login', 'example.org')).toBe(true);
    expect(siteMatchesHost('https://evil-example.org/login', 'example.org')).toBe(false);
    expect(siteMatchesHost('https://example.org.evil.com/login', 'example.org')).toBe(false);
  });

  it('builds login URLs on the same site only', () => {
    expect(normalizeLoginUrl('', 'example.org')).toBe('https://example.org/');
    expect(normalizeLoginUrl('/login', 'example.org')).toBe('https://example.org/login');
    expect(normalizeLoginUrl('https://app.example.org/login', 'example.org')).toBe('https://app.example.org/login');
    expect(() => normalizeLoginUrl('https://evil.com/login', 'example.org')).toThrow(SiteAccountError);
  });

  it('finds an account by id, name, site or partial name', () => {
    const accounts = [
      { id: 'a1', name: 'Banque perso', site: 'banque.example', login_url: 'https://banque.example/', username: 'moi@example.org' },
      { id: 'a2', name: 'Boutique', site: 'shop.example', login_url: 'https://shop.example/login', username: 'moi' }
    ];
    expect(pickAccount(accounts, 'a2')?.name).toBe('Boutique');
    expect(pickAccount(accounts, 'banque perso')?.id).toBe('a1');
    expect(pickAccount(accounts, 'https://www.shop.example/login')?.id).toBe('a2');
    expect(pickAccount(accounts, 'bout')?.id).toBe('a2');
    expect(pickAccount(accounts, 'inconnu')).toBeUndefined();
  });

  it('escapes credentials inside the generated login script', () => {
    const script = loginScript('a"b\\c', 'p\\w"d');
    expect(script).toContain('const username = "a\\"b\\\\c"');
    expect(script).toContain('const password = "p\\\\w\\"d"');
    expect(script).toContain("status: 'no-fields'");
  });
});
