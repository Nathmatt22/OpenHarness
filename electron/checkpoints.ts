import fs from 'node:fs';
import path from 'node:path';
import { randomUUID } from 'node:crypto';
import { diffStat, unifiedDiff } from './diff';

/**
 * Per-turn file checkpoints.
 *
 * Before the agent modifies a file, its previous content is copied into the
 * local SQLite database. The user can then restore the whole turn (all files
 * touched by one agent turn) from the chat. Binary or very large files are
 * recorded as non-restorable instead of being dropped silently.
 */

/** Files larger than this are not copied (the turn stays partially revertible). */
export const MAX_CHECKPOINT_BYTES = 1_500_000;
/** Upper bound of files snapshotted per turn. */
export const MAX_CHECKPOINT_FILES = 200;

type Db = any;

export function ensureCheckpointTables(db: Db): void {
  db.exec(`CREATE TABLE IF NOT EXISTS checkpoints(
      id TEXT PRIMARY KEY,
      conversation_id TEXT,
      label TEXT,
      created_at TEXT,
      reverted INTEGER DEFAULT 0
    );
    CREATE TABLE IF NOT EXISTS checkpoint_files(
      id TEXT PRIMARY KEY,
      checkpoint_id TEXT,
      path TEXT,
      relative TEXT,
      existed INTEGER,
      content TEXT,
      skipped INTEGER DEFAULT 0
    );`);
}

/** Start a checkpoint for one turn. Returns its id (or '' when disabled). */
export function createCheckpoint(db: Db, conversationId: string, label = ''): string {
  ensureCheckpointTables(db);
  const id = randomUUID();
  db.prepare('INSERT INTO checkpoints(id,conversation_id,label,created_at,reverted) VALUES(?,?,?,?,0)')
    .run(id, conversationId, label.slice(0, 200), new Date().toISOString());
  return id;
}

/**
 * Record one file before it is modified. Called with the absolute path; the
 * project root is only used to display a relative path in the UI.
 */
export function snapshotFile(db: Db, checkpointId: string, root: string, absolutePath: string): void {
  if (!checkpointId) return;
  ensureCheckpointTables(db);
  const existing = db.prepare('SELECT 1 AS found FROM checkpoint_files WHERE checkpoint_id=? AND path=? LIMIT 1').get(checkpointId, absolutePath);
  if (existing) return; // keep the first state of the turn, not an intermediate one
  const count = (db.prepare('SELECT COUNT(*) AS n FROM checkpoint_files WHERE checkpoint_id=?').get(checkpointId) as any)?.n ?? 0;
  if (count >= MAX_CHECKPOINT_FILES) return;
  const relative = path.relative(root, absolutePath) || path.basename(absolutePath);
  let existed = 0;
  let content: string | null = null;
  let skipped = 0;
  try {
    const stat = fs.statSync(absolutePath);
    if (stat.isFile() && stat.size <= MAX_CHECKPOINT_BYTES) {
      const buffer = fs.readFileSync(absolutePath);
      if (buffer.subarray(0, 8192).includes(0)) skipped = 1;
      else { existed = 1; content = buffer.toString('utf8'); }
    } else {
      skipped = 1;
      existed = 1;
    }
  } catch {
    existed = 0;
  }
  db.prepare('INSERT INTO checkpoint_files(id,checkpoint_id,path,relative,existed,content,skipped) VALUES(?,?,?,?,?,?,?)')
    .run(randomUUID(), checkpointId, absolutePath, relative.split(path.sep).join('/'), existed, content, skipped);
}

export interface CheckpointInfo {
  id: string;
  label: string;
  created_at: string;
  files: number;
  skipped: number;
  reverted: boolean;
}

export function checkpointDiffs(db: any, checkpointId: string) {
  const rows = db.prepare('SELECT relative,path,existed,content,skipped FROM checkpoint_files WHERE checkpoint_id=? ORDER BY relative').all(checkpointId) as any[];
  return rows.map((row) => {
    if (row.skipped) return { relative: row.relative, skipped: true, added: 0, removed: 0, diff: 'Fichier non restaurable (binaire ou trop gros).' };
    const before = typeof row.content === 'string' ? row.content : '';
    let after = '';
    try { after = fs.readFileSync(row.path, 'utf8'); } catch { after = ''; }
    const stat = diffStat(before, after);
    return { relative: row.relative, skipped: false, deleted: row.existed === 0, ...stat, diff: unifiedDiff(before, after, row.relative) };
  });
}

/** Restore one file from a checkpoint (or delete it if it did not exist). */
export function revertCheckpointFile(db: any, checkpointId: string, relative: string): string {
  const row = db.prepare('SELECT path,existed,content,skipped FROM checkpoint_files WHERE checkpoint_id=? AND relative=? ORDER BY rowid LIMIT 1').get(checkpointId, relative) as any;
  if (!row) throw new Error('Fichier absent de ce point de restauration.');
  if (row.skipped) throw new Error('Fichier non restaurable (binaire ou trop gros).');
  if (row.existed) fs.writeFileSync(row.path, row.content ?? '', 'utf8');
  else fs.rmSync(row.path, { force: true });
  return relative;
}

export function listCheckpoints(db: Db, conversationId: string, limit = 20): CheckpointInfo[] {
  ensureCheckpointTables(db);
  const rows = db.prepare(`SELECT c.id,c.label,c.created_at,c.reverted,
      (SELECT COUNT(*) FROM checkpoint_files f WHERE f.checkpoint_id=c.id) AS files,
      (SELECT COUNT(*) FROM checkpoint_files f WHERE f.checkpoint_id=c.id AND f.skipped=1) AS skipped
    FROM checkpoints c WHERE c.conversation_id=?
      AND EXISTS (SELECT 1 FROM checkpoint_files f WHERE f.checkpoint_id=c.id)
    ORDER BY c.created_at DESC LIMIT ?`)
    .all(conversationId, Math.max(1, Math.min(50, limit))) as any[];
  return rows.map((row) => ({
    id: row.id,
    label: row.label || '',
    created_at: row.created_at,
    files: row.files,
    skipped: row.skipped,
    reverted: !!row.reverted
  }));
}

/** Restore every restorable file of one checkpoint (first snapshot wins). */
export function revertCheckpoint(db: Db, checkpointId: string): { restored: number; deleted: number; skipped: number } {
  ensureCheckpointTables(db);
  const checkpoint = db.prepare('SELECT * FROM checkpoints WHERE id=?').get(checkpointId) as any;
  if (!checkpoint) throw new Error('Point de restauration introuvable.');
  if (checkpoint.reverted) throw new Error('Ce point de restauration a déjà été appliqué.');
  const files = db.prepare('SELECT * FROM checkpoint_files WHERE checkpoint_id=? ORDER BY rowid').all(checkpointId) as any[];
  let restored = 0;
  let deleted = 0;
  let skipped = 0;
  const seen = new Set<string>();
  for (const file of files) {
    if (seen.has(file.path)) continue; // older databases may hold duplicate rows
    seen.add(file.path);
    if (file.skipped) { skipped += 1; continue; }
    try {
      if (file.existed) {
        fs.mkdirSync(path.dirname(file.path), { recursive: true });
        fs.writeFileSync(file.path, file.content ?? '', 'utf8');
        restored += 1;
      } else {
        fs.rmSync(file.path, { force: true });
        deleted += 1;
      }
    } catch {
      skipped += 1;
    }
  }
  db.prepare('UPDATE checkpoints SET reverted=1 WHERE id=?').run(checkpointId);
  return { restored, deleted, skipped };
}
