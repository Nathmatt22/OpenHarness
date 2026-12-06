import { describe, it, expect } from 'vitest';
import { planRun } from './sandbox';

describe('run_command sandbox plan', () => {
  it('runs normally when the sandbox is off', () => {
    const plan = planRun('npm test', '/work/app', '/work/app', 'off', 'linux', '/usr/bin/bwrap');
    expect(plan).toMatchObject({ file: 'npm test', shell: true, sandboxed: false });
  });

  it('confines writes to the project with bubblewrap on Linux', () => {
    const plan = planRun('rm -rf build', '/work/app', '/work/app/src', 'auto', 'linux', '/usr/bin/bwrap');
    expect(plan.sandboxed).toBe(true);
    expect(plan.file).toBe('/usr/bin/bwrap');
    expect(plan.args).toContain('--bind');
    expect(plan.args).toContain('/work/app');
    expect(plan.args.slice(-3)).toEqual(['/bin/sh', '-lc', 'rm -rf build']);
    expect(plan.args).toContain('--share-net');
  });

  it('falls back with a note in auto mode and refuses in strict mode', () => {
    // Empty path = bubblewrap forcibly absent, so the fallback is exercised even
    // on machines that ship /usr/bin/bwrap (GitHub's Linux runners do).
    const fallback = planRun('npm test', '/work/app', '/work/app', 'auto', 'linux', '');
    expect(fallback.sandboxed).toBe(false);
    expect(fallback.note).toMatch(/bubblewrap absent/i);
    expect(() => planRun('npm test', '/work/app', '/work/app', 'strict', 'linux', '')).toThrow(/strict/i);
  });

  it('refuses strict mode on Windows and uses a profile on macOS', () => {
    expect(() => planRun('dir', 'C:\\app', 'C:\\app', 'strict', 'win32')).toThrow(/Windows/i);
    const mac = planRun('npm test', '/work/app', '/work/app', 'auto', 'darwin', undefined, true);
    expect(mac.sandboxed).toBe(true);
    expect(mac.args[0]).toBe('-p');
    expect(mac.args[1]).toContain('/work/app');
  });
});
