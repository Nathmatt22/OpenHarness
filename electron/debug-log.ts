import fs from 'node:fs';
import path from 'node:path';
import { AsyncLocalStorage } from 'node:async_hooks';

/**
 * Optional, local-only debug journal.
 *
 * Everything is written to `<userData>/logs/openharness-debug.log` as readable
 * blocks (one header + pretty JSON per event). The journal is disabled by
 * default; the settings toggle calls `setDebugLogEnabled`. Nothing ever leaves
 * the machine.
 *
 * Privacy/robustness rules:
 *   - API keys, tokens, cookies and passwords are redacted, both by key name
 *     and by common token shapes;
 *   - binary attachments (base64 images/PDFs) are replaced by a size marker;
 *   - individual strings are capped so one huge page cannot exhaust memory;
 *   - the file rotates at 25 MiB (previous file kept as `.1`).
 */

const FILE_NAME = 'openharness-debug.log';
const MAX_FILE_BYTES = 25 * 1024 * 1024;
const MAX_STRING_CHARS = 400_000;
const MAX_DEPTH = 8;

const SECRET_KEY = /^(authorization|proxy-authorization|x-api-key|api[-_]?key|apikey|token|access[-_]?token|refresh[-_]?token|secret|client[-_]?secret|password|passwd|cookie|set-cookie|credential|credentials)$/i;

let directory = '';
let enabled = false;
let fileBytes = 0;
let directoryReady = false;
/** Incognito turns run inside this context: nothing about them is journaled. */
const suppressed = new AsyncLocalStorage<boolean>();

/** Run `fn` with journaling disabled (used for incognito conversations). */
export function withLogSuppression<T>(enabled: boolean, fn: () => T): T {
  return enabled ? suppressed.run(true, fn) : fn();
}

/** Absolute path of the journal (empty until `configureDebugLog` runs). */
export function debugLogPath(): string {
  return directory ? path.join(directory, FILE_NAME) : '';
}

export function isDebugLogEnabled(): boolean {
  return enabled;
}

export function configureDebugLog(options: { directory: string; enabled: boolean }): void {
  directory = options.directory;
  enabled = options.enabled;
  directoryReady = false;
  fileBytes = 0;
  ensureDirectory();
  try {
    const stat = fs.statSync(debugLogPath());
    fileBytes = stat.size;
  } catch { /* first run */ }
}

export function setDebugLogEnabled(value: boolean): void {
  enabled = value;
  if (value) ensureDirectory();
}

function ensureDirectory(): void {
  if (!directory || directoryReady) return;
  try {
    fs.mkdirSync(directory, { recursive: true, mode: 0o700 });
    directoryReady = true;
  } catch { /* a failed log directory must never break the app */ }
}

function scrubText(value: string): string {
  return value
    .replace(/\b(sk-[A-Za-z0-9_-]{16,})\b/g, '[clé masquée]')
    .replace(/\b(Bearer\s+)[A-Za-z0-9._~+/-]{12,}/gi, '$1[masqué]')
    .replace(/\b(gh[pousr]_[A-Za-z0-9]{20,})\b/g, '[jeton masqué]');
}

function scrubUrl(value: string): string {
  try {
    const url = new URL(value);
    if (url.username || url.password) { url.username = ''; url.password = ''; }
    for (const key of [...url.searchParams.keys()]) {
      if (/token|key|secret|password|passwd|auth|signature/i.test(key)) {
        url.searchParams.set(key, '[masqué]');
      }
    }
    return url.toString();
  } catch {
    return value;
  }
}

function cleanString(value: string, key: string): string {
  if (key && SECRET_KEY.test(key)) return '[masqué]';
  if (/^data:[^,]*,/i.test(value) && value.length > 256) {
    return `[donnée binaire ${value.length} caractères]`;
  }
  if (key === 'data' && value.length > 20_000) {
    return `[donnée binaire ${value.length} caractères]`;
  }
  let text = scrubText(value);
  if (/^https?:\/\//i.test(text)) text = scrubUrl(text);
  if (text.length > MAX_STRING_CHARS) {
    return `${text.slice(0, MAX_STRING_CHARS)}\n…[tronqué : ${text.length - MAX_STRING_CHARS} caractères de plus]`;
  }
  return text;
}

/** Copy a value for the journal, redacting secrets and capping huge payloads. */
export function sanitizeLogValue(value: unknown, key = '', depth = 0): unknown {
  if (depth > MAX_DEPTH) return '[profondeur maximale]';
  if (value === null || value === undefined) return value;
  if (typeof value === 'string') return cleanString(value, key);
  if (typeof value === 'number' || typeof value === 'boolean' || typeof value === 'bigint') return value;
  if (value instanceof Error) {
    return {
      name: value.name,
      message: cleanString(value.message, 'message'),
      stack: value.stack ? cleanString(value.stack, 'stack') : undefined
    };
  }
  if (Buffer.isBuffer(value)) return `[Buffer ${value.length} octets]`;
  if (Array.isArray(value)) return value.map((item) => sanitizeLogValue(item, key, depth + 1));
  if (typeof value === 'object') {
    const out: Record<string, unknown> = {};
    for (const [entryKey, entryValue] of Object.entries(value as Record<string, unknown>)) {
      out[entryKey] = SECRET_KEY.test(entryKey)
        ? '[masqué]'
        : sanitizeLogValue(entryValue, entryKey, depth + 1);
    }
    return out;
  }
  return String(value);
}

function rotateIfNeeded(): void {
  if (fileBytes <= MAX_FILE_BYTES) return;
  try {
    const file = debugLogPath();
    const previous = `${file}.1`;
    try { fs.rmSync(previous, { force: true }); } catch { /* ignore */ }
    fs.renameSync(file, previous);
    fileBytes = 0;
  } catch { /* keep appending rather than lose the event */ }
}

function writeEntry(level: 'INFO' | 'ERROR', scope: string, event: string, data?: unknown, error?: unknown): void {
  if (!enabled || !directory || suppressed.getStore()) return;
  try {
    ensureDirectory();
    const time = new Date().toISOString();
    const payload = {
      ...(data === undefined ? {} : { data: sanitizeLogValue(data) }),
      ...(error === undefined ? {} : { error: sanitizeLogValue(error) })
    };
    const hasPayload = Object.keys(payload).length > 0;
    const block = `[${time}] [${level}] ${scope}:${event}${hasPayload ? `\n${JSON.stringify(payload, null, 2)}` : ''}\n`;
    rotateIfNeeded();
    fs.appendFileSync(debugLogPath(), `${block}\n`, { encoding: 'utf8', mode: 0o600 });
    fileBytes += Buffer.byteLength(block) + 1;
  } catch { /* logging is best-effort: it must never break the app */ }
}

export function logEvent(scope: string, event: string, data?: unknown): void {
  writeEntry('INFO', scope, event, data);
}

export function logError(scope: string, event: string, error: unknown, data?: unknown): void {
  writeEntry('ERROR', scope, event, data, error);
}

/** Last part of the journal, for the settings preview. */
export function readDebugLogTail(maxBytes = 220_000): string {
  const file = debugLogPath();
  if (!file) return '';
  try {
    const stat = fs.statSync(file);
    const start = Math.max(0, stat.size - maxBytes);
    const length = stat.size - start;
    const buffer = Buffer.alloc(length);
    const fd = fs.openSync(file, 'r');
    try { fs.readSync(fd, buffer, 0, length, start); }
    finally { fs.closeSync(fd); }
    const text = buffer.toString('utf8');
    const prefix = start > 0 ? `…[${start} octets précédents non affichés]\n` : '';
    return `${prefix}${text}`;
  } catch {
    return '';
  }
}

export function debugLogInfo(): { enabled: boolean; path: string; exists: boolean; size: number } {
  const file = debugLogPath();
  try {
    const stat = fs.statSync(file);
    return { enabled, path: file, exists: true, size: stat.size };
  } catch {
    return { enabled, path: file, exists: false, size: 0 };
  }
}

export function clearDebugLog(): void {
  const file = debugLogPath();
  if (!file) return;
  try { fs.rmSync(file, { force: true }); } catch { /* ignore */ }
  fileBytes = 0;
}
