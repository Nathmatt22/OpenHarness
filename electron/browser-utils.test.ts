import { describe, it, expect } from 'vitest';
import { normalizeBrowserUrl, detectChallenge, formatSnapshot, hostAllowed, BrowserPolicyError } from './browser-utils';

describe('browser URL policy', () => {
  it('adds https:// when the scheme is missing', () => {
    expect(normalizeBrowserUrl('example.org/page')).toBe('https://example.org/page');
    expect(normalizeBrowserUrl('http://example.org')).toBe('http://example.org/');
  });

  it('refuses non-http schemes and embedded credentials', () => {
    expect(() => normalizeBrowserUrl('file:///etc/passwd')).toThrow(BrowserPolicyError);
    expect(() => normalizeBrowserUrl('javascript:alert(1)')).toThrow(BrowserPolicyError);
    expect(() => normalizeBrowserUrl('https://user:pass@example.org')).toThrow(/identifiants/i);
    expect(() => normalizeBrowserUrl('   ')).toThrow(/vide/i);
  });
});

describe('host allowlist', () => {
  it('allows every host when the list is empty', () => {
    expect(hostAllowed('https://example.org', [])).toBe(true);
  });

  it('matches exact hosts and subdomains', () => {
    expect(hostAllowed('https://docs.example.org/a', ['example.org'])).toBe(true);
    expect(hostAllowed('https://example.org', ['example.org'])).toBe(true);
    expect(hostAllowed('https://evil-example.org', ['example.org'])).toBe(false);
    expect(hostAllowed('https://other.net', ['example.org'])).toBe(false);
  });
});

describe('human challenge detection', () => {
  it('recognizes captcha and anti-bot pages', () => {
    expect(detectChallenge('Please complete the reCAPTCHA')).toBe('captcha');
    expect(detectChallenge('Checking your browser before accessing')).toMatch(/Cloudflare/i);
    expect(detectChallenge('Verify that you are human')).toMatch(/anti-robot/i);
    expect(detectChallenge('We detected unusual traffic from your network')).toMatch(/anti-bot/i);
  });

  it('ignores captcha words hidden in scripts and normal pages', () => {
    expect(detectChallenge('Bienvenue sur notre boutique')).toBe('');
    expect(detectChallenge('Article', '<script>var recaptchaSiteKey = "x";</script>')).toBe('');
    expect(detectChallenge('', '<iframe src="https://www.google.com/recaptcha/api2/anchor"></iframe>')).toBe('captcha');
  });

  it('does not treat a plain mention of 2FA as a challenge', () => {
    expect(detectChallenge('Activez la 2FA dans vos paramètres de sécurité')).toBe('');
    expect(detectChallenge('Nous recommandons la 2FA')).toBe('');
    expect(detectChallenge('Enter your 2FA code')).toMatch(/deux étapes/i);
  });
});

describe('snapshot rendering', () => {
  it('includes the title, URL, refs and page text', () => {
    const text = formatSnapshot({
      url: 'https://example.org/login',
      title: 'Connexion',
      text: 'Mot de passe oublié ?',
      interactive: ['[e1] text "Courriel"', '[e2] button "Se connecter"']
    });
    expect(text).toContain('Connexion');
    expect(text).toContain('https://example.org/login');
    expect(text).toContain('[e1]');
    expect(text).toContain('[e2] button "Se connecter"');
    expect(text).toContain('Mot de passe oublié ?');
  });

  it('warns about a human verification prominently', () => {
    const text = formatSnapshot({
      url: 'https://example.org', title: 'Just a moment', text: '',
      interactive: [], challenge: 'vérification Cloudflare'
    });
    expect(text).toContain('INTERVENTION HUMAINE');
    expect(text).toContain('browser_request_user');
  });
});
