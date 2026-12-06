import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import {
  clearDebugLog, configureDebugLog, debugLogInfo, logError, logEvent,
  readDebugLogTail, sanitizeLogValue, setDebugLogEnabled, withLogSuppression
} from './debug-log';

let directory = '';

beforeEach(() => {
  directory = fs.mkdtempSync(path.join(os.tmpdir(), 'openharness-log-'));
  configureDebugLog({ directory, enabled: false });
});

afterEach(() => {
  configureDebugLog({ directory: '', enabled: false });
  fs.rmSync(directory, { recursive: true, force: true });
});

describe('optional debug journal', () => {
  it('writes nothing while disabled', () => {
    logEvent('model', 'request', { hello: 'world' });
    expect(debugLogInfo().exists).toBe(false);
  });

  it('logs full events and redacts secrets and binary payloads', () => {
    setDebugLogEnabled(true);
    logEvent('model', 'request', {
      apiKey: 'super-secret',
      authorization: 'Bearer abcdefghijklmnop',
      message: 'Bonjour',
      attachment: { name: 'photo.png', data: 'A'.repeat(30_000) },
      url: 'https://example.test/page?token=abc123&q=ok'
    });
    logError('web', 'fetch.failed', new Error('HTTP 500'), { url: 'https://example.test' });

    const text = readDebugLogTail();
    expect(text).toContain('model:request');
    expect(text).toContain('Bonjour');
    expect(text).toContain('[masqué]');
    expect(text).not.toContain('super-secret');
    expect(text).not.toContain('Bearer abcdefghijklmnop');
    expect(text).not.toContain('A'.repeat(1000));
    expect(text).toContain('[donnée binaire');
    expect(text).toContain('web:fetch.failed');
    expect(text).toContain('HTTP 500');
    expect(text).toContain('debug-log.test.ts');
  });

  it('never journals an incognito turn', () => {
    setDebugLogEnabled(true);
    withLogSuppression(true, () => {
      logEvent('chat', 'send', { content: 'secret incognito' });
      logError('model', 'http.failed', new Error('boom'), { content: 'secret incognito' });
    });
    logEvent('chat', 'send', { content: 'visible' });

    const text = readDebugLogTail();
    expect(text).not.toContain('secret incognito');
    expect(text).toContain('visible');
  });

  it('tails and clears the journal', () => {
    setDebugLogEnabled(true);
    logEvent('agent', 'turn.start', { conversationId: 'c1' });
    expect(readDebugLogTail()).toContain('turn.start');
    clearDebugLog();
    expect(debugLogInfo().exists).toBe(false);
    expect(readDebugLogTail()).toBe('');
  });

  it('keeps the sanitizer conservative', () => {
    expect(sanitizeLogValue('sk-abcdefghijklmnopqrstuvwxyz', 'message')).toBe('[clé masquée]');
    expect(sanitizeLogValue({ token: 'abc', nested: { password: 'p' } }))
      .toEqual({ token: '[masqué]', nested: { password: '[masqué]' } });
  });
});
