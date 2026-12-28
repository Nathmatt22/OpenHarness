import { describe, it, expect, beforeEach, afterEach } from 'vitest';
import Database from 'better-sqlite3';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createCheckpoint, snapshotFile, listCheckpoints, revertCheckpoint } from './checkpoints';

let db: any;
let root = '';

beforeEach(() => {
  db = new Database(':memory:');
  root = fs.mkdtempSync(path.join(os.tmpdir(), 'oh-checkpoint-'));
});

afterEach(() => {
  db.close();
  fs.rmSync(root, { recursive: true, force: true });
});

describe('per-turn checkpoints', () => {
  it('restores a modified file and deletes a created one', () => {
    const existing = path.join(root, 'a.txt');
    fs.writeFileSync(existing, 'avant');
    const created = path.join(root, 'b.txt');
    const id = createCheckpoint(db, 'conv-1', 'tour 1');
    snapshotFile(db, id, root, existing);
    snapshotFile(db, id, root, created);
    fs.writeFileSync(existing, 'après');
    fs.writeFileSync(created, 'nouveau');

    const result = revertCheckpoint(db, id);
    expect(result.restored).toBe(1);
    expect(result.deleted).toBe(1);
    expect(fs.readFileSync(existing, 'utf8')).toBe('avant');
    expect(fs.existsSync(created)).toBe(false);
  });

  it('lists checkpoints and refuses a second revert', () => {
    const file = path.join(root, 'a.txt');
    fs.writeFileSync(file, 'x');
    const id = createCheckpoint(db, 'conv-2', 'tour 2');
    snapshotFile(db, id, root, file);
    fs.writeFileSync(file, 'y');

    const list = listCheckpoints(db, 'conv-2');
    expect(list).toHaveLength(1);
    expect(list[0].files).toBe(1);
    expect(list[0].reverted).toBe(false);

    revertCheckpoint(db, id);
    expect(() => revertCheckpoint(db, id)).toThrow(/déjà/);
    expect(listCheckpoints(db, 'conv-2')[0].reverted).toBe(true);
  });

  it('keeps the first snapshot when a file is touched twice in one turn', () => {
    const file = path.join(root, 'twice.txt');
    fs.writeFileSync(file, 'avant');
    const id = createCheckpoint(db, 'conv-twice');
    snapshotFile(db, id, root, file);
    fs.writeFileSync(file, 'milieu');
    snapshotFile(db, id, root, file);
    fs.writeFileSync(file, 'apres');
    expect(listCheckpoints(db, 'conv-twice')[0].files).toBe(1);
    revertCheckpoint(db, id);
    expect(fs.readFileSync(file, 'utf8')).toBe('avant');
  });

  it('records large files as skipped instead of dropping them silently', () => {
    const file = path.join(root, 'big.bin');
    fs.writeFileSync(file, Buffer.alloc(2_000_000, 1));
    const id = createCheckpoint(db, 'conv-3');
    snapshotFile(db, id, root, file);
    const list = listCheckpoints(db, 'conv-3');
    expect(list[0].files).toBe(1);
    expect(list[0].skipped).toBe(1);
    expect(revertCheckpoint(db, id).skipped).toBe(1);
  });
});
