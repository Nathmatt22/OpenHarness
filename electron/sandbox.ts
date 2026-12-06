import fs from 'node:fs';

/**
 * Best-effort OS confinement for `run_command`.
 *
 * - Linux: bubblewrap (`--unshare-all --share-net`) with the project bind-mounted
 *   read/write and the rest of the filesystem read-only.
 * - macOS: `sandbox-exec` profile allowing writes only inside the project and
 *   the temp folders.
 * - Windows: no portable sandbox ships with the OS, so `auto` falls back to the
 *   normal shell and `strict` refuses to run.
 *
 * This is a practical confinement, not a hardened container: it constrains file
 * writes outside the project but keeps network access (builds need it).
 */

export type SandboxMode = 'off' | 'auto' | 'strict';

export interface RunPlan {
  file: string;
  args: string[];
  shell: boolean;
  sandboxed: boolean;
  note?: string;
}

const BWRAP_PATHS = ['/usr/bin/bwrap', '/bin/bwrap', '/usr/local/bin/bwrap'];
const SANDBOX_EXEC = '/usr/bin/sandbox-exec';

export function findBubblewrap(): string | undefined {
  return BWRAP_PATHS.find((candidate) => { try { return fs.existsSync(candidate); } catch { return false; } });
}

function bwrapPlan(command: string, root: string, cwd: string, bwrap: string): RunPlan {
  return {
    file: bwrap,
    args: [
      '--die-with-parent',
      '--unshare-all',
      '--share-net',
      '--new-session',
      '--ro-bind', '/', '/',
      '--dev', '/dev',
      '--proc', '/proc',
      '--tmpfs', '/tmp',
      '--bind', root, root,
      '--chdir', cwd,
      '/bin/sh', '-lc', command
    ],
    shell: false,
    sandboxed: true
  };
}

function macPlan(command: string, root: string, cwd: string): RunPlan {
  const profile = [
    '(version 1)',
    '(allow default)',
    '(deny file-write*)',
    `(allow file-write* (subpath ${JSON.stringify(root)}) (subpath "/private/tmp") (subpath "/private/var/folders") (subpath "/tmp"))`
  ].join('');
  return {
    file: SANDBOX_EXEC,
    args: ['-p', profile, '/bin/sh', '-lc', `cd ${JSON.stringify(cwd)} && ${command}`],
    shell: false,
    sandboxed: true
  };
}

/** Plan how to launch one command, confined according to `mode`. */
export function planRun(
  command: string,
  root: string,
  cwd: string,
  mode: SandboxMode,
  platform: NodeJS.Platform = process.platform,
  bwrap: string | undefined = findBubblewrap(),
  sandboxExec = fs.existsSync(SANDBOX_EXEC)
): RunPlan {
  if (mode === 'off') return { file: command, args: [], shell: true, sandboxed: false };
  if (platform === 'linux') {
    if (bwrap) return bwrapPlan(command, root, cwd, bwrap);
    if (mode === 'strict') {
      throw new Error('Bac à sable strict demandé mais bubblewrap est introuvable. Installez bwrap ou passez le réglage en « auto ».');
    }
    return { file: command, args: [], shell: true, sandboxed: false, note: 'bubblewrap absent : commande lancée sans confinement.' };
  }
  if (platform === 'darwin') {
    if (sandboxExec) return macPlan(command, root, cwd);
    if (mode === 'strict') throw new Error('sandbox-exec introuvable : impossible d’appliquer le bac à sable strict.');
    return { file: command, args: [], shell: true, sandboxed: false, note: 'sandbox-exec absent : commande lancée sans confinement.' };
  }
  if (mode === 'strict' && platform === 'win32') {
    throw new Error('Le bac à sable strict n’est pas disponible sous Windows. Utilisez « auto » ou « off ».');
  }
  return {
    file: command, args: [], shell: true, sandboxed: false,
    note: platform === 'win32' ? 'Windows : pas de bac à sable natif, commande lancée dans le shell.' : undefined
  };
}
