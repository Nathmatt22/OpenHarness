import { describe, expect, it } from 'vitest';
import { compareVersions, installerName, pickUpdate, UPDATE_REPOSITORY } from './update-core';

describe('update source', () => {
  it('checks releases of this fork, where the installers are published', () => {
    expect(UPDATE_REPOSITORY).toBe('lucas76-max/OpenHarness');
  });
});

const asset = (name: string, size = 10) => ({
  name,
  size,
  browser_download_url: `https://github.com/Nathmatt22/OpenHarness/releases/download/v0.9.5/${name}`
});

describe('version comparison', () => {
  it('compares numerically, not lexically', () => {
    expect(compareVersions('0.10.0', '0.9.9')).toBe(1);
    expect(compareVersions('0.9.4', '0.9.4')).toBe(0);
    expect(compareVersions('v0.8.10', '0.8.9')).toBe(1);
    expect(compareVersions('0.9.0', '0.9.1')).toBe(-1);
  });
});

describe('installer selection', () => {
  it('names the artifact published per platform', () => {
    expect(installerName('win32', 'x64', '0.9.5')).toBe('OpenHarness-Setup.exe');
    expect(installerName('linux', 'x64', '0.9.5')).toBe('OpenHarness.AppImage');
    expect(installerName('darwin', 'arm64', '0.9.5')).toBe('OpenHarness-0.9.5-arm64.dmg');
    expect(installerName('darwin', 'x64', '0.9.5')).toBe('OpenHarness-0.9.5-x64.dmg');
    expect(installerName('freebsd', 'x64', '0.9.5')).toBeNull();
  });

  it('picks the macOS disk image matching the running architecture', () => {
    const release = {
      tag_name: 'v0.9.5',
      body: 'Nouveautés',
      assets: [asset('OpenHarness-0.9.5-x64.dmg', 20), asset('OpenHarness-0.9.5-arm64.dmg', 30)]
    };
    const update = pickUpdate('0.9.4', 'darwin', 'arm64', release);
    expect(update?.asset).toBe('OpenHarness-0.9.5-arm64.dmg');
    expect(update?.size).toBe(30);
    expect(pickUpdate('0.9.4', 'darwin', 'x64', release)?.asset).toBe('OpenHarness-0.9.5-x64.dmg');
  });

  it('returns null when the running build is current', () => {
    expect(pickUpdate('0.9.5', 'win32', 'x64', { tag_name: 'v0.9.5', assets: [asset('OpenHarness-Setup.exe')] })).toBeNull();
    expect(pickUpdate('0.9.6', 'linux', 'x64', { tag_name: 'v0.9.5' })).toBeNull();
  });

  it('explains a release that has no installer for this platform', () => {
    expect(() => pickUpdate('0.9.4', 'linux', 'x64', { tag_name: 'v0.9.5', assets: [] }))
      .toThrow(/installeur/);
    expect(() => pickUpdate('0.9.4', 'freebsd', 'x64', { tag_name: 'v0.9.5' }))
      .toThrow(/prises en charge/);
  });

  it('rejects a non-https download link', () => {
    expect(() => pickUpdate('0.9.4', 'win32', 'x64', {
      tag_name: 'v0.9.5',
      assets: [{ name: 'OpenHarness-Setup.exe', browser_download_url: 'http://example.com/setup.exe' }]
    })).toThrow(/invalide/);
  });
});
