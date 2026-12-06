import fs from 'node:fs';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { shell } from 'electron';
import { pickUpdate, type DesktopUpdateInfo, type GithubRelease } from './update-core';

/** Latest published release of this repository (same source as Android). */
export const RELEASES_URL = 'https://api.github.com/repos/Nathmatt22/OpenHarness/releases/latest';
const DOWNLOAD_URL = /^https:\/\/(github\.com|objects\.githubusercontent\.com)\//i;

/** Ask GitHub for the newest release; null when the running build is current. */
export async function fetchLatest(currentVersion: string): Promise<DesktopUpdateInfo | null> {
  const response = await fetch(RELEASES_URL, {
    headers: { Accept: 'application/vnd.github+json', 'User-Agent': 'OpenHarness' }
  });
  if (!response.ok) throw new Error(`GitHub a répondu ${response.status}.`);
  const release = (await response.json()) as GithubRelease;
  return pickUpdate(currentVersion, process.platform, process.arch, release);
}

/**
 * Stream the installer into `directory` and report whole-percent progress.
 * The partial file stays a `.part` until it is complete, so an interrupted
 * download never looks installable.
 */
export async function downloadInstaller(
  info: DesktopUpdateInfo,
  directory: string,
  onProgress: (percent: number) => void
): Promise<string> {
  if (!DOWNLOAD_URL.test(info.url)) throw new Error('Lien de téléchargement invalide.');
  fs.mkdirSync(directory, { recursive: true });
  const target = path.join(directory, path.basename(info.asset || 'openharness-update'));
  const temporary = `${target}.part`;

  const response = await fetch(info.url);
  if (!response.ok || !response.body) throw new Error(`Téléchargement refusé (${response.status}).`);
  const total = Number(response.headers.get('content-length')) || info.size;
  const stream = fs.createWriteStream(temporary);
  let received = 0;
  let lastPercent = -1;
  try {
    for await (const chunk of response.body as unknown as AsyncIterable<Uint8Array>) {
      const bytes = Buffer.from(chunk);
      received += bytes.length;
      if (!stream.write(bytes)) {
        await new Promise<void>((resolve) => stream.once('drain', () => resolve()));
      }
      if (total > 0) {
        const percent = Math.min(100, Math.round((received / total) * 100));
        if (percent !== lastPercent) {
          lastPercent = percent;
          onProgress(percent);
        }
      }
    }
  } finally {
    await new Promise<void>((resolve, reject) => {
      stream.once('error', reject);
      stream.end(() => resolve());
    });
  }
  if (!fs.existsSync(temporary) || fs.statSync(temporary).size === 0) {
    fs.rmSync(temporary, { force: true });
    throw new Error('Téléchargement vide.');
  }
  fs.rmSync(target, { force: true });
  fs.renameSync(temporary, target);
  onProgress(100);
  return target;
}

export type InstallResult = 'installer' | 'appimage' | 'dmg' | 'folder';

/**
 * Hand the downloaded file to the platform:
 * - Windows: run the NSIS installer (the caller then quits so it can replace files).
 * - Linux AppImage: swap the running image, relaunch it, then quit.
 * - macOS: open the dmg so the app can be dragged into Applications.
 * - Anything else: reveal the file instead of guessing.
 */
export async function installUpdate(file: string): Promise<InstallResult> {
  if (!fs.existsSync(file)) throw new Error('Aucun installateur téléchargé.');

  if (process.platform === 'darwin') {
    const error = await shell.openPath(file);
    if (error) throw new Error(error);
    return 'dmg';
  }

  if (process.platform === 'win32') {
    spawn(file, [], { detached: true, stdio: 'ignore' }).unref();
    return 'installer';
  }

  if (process.platform === 'linux') {
    const running = process.env.APPIMAGE;
    if (running && fs.existsSync(running)) {
      // Replace the image on disk while the old inode keeps running, then
      // relaunch the new one. The backup is restored if the copy fails.
      const backup = `${running}.old`;
      fs.rmSync(backup, { force: true });
      fs.renameSync(running, backup);
      try {
        fs.copyFileSync(file, running);
        fs.chmodSync(running, 0o755);
      } catch (error) {
        fs.rmSync(running, { force: true });
        fs.renameSync(backup, running);
        throw error;
      }
      fs.rmSync(backup, { force: true });
      spawn(running, [], { detached: true, stdio: 'ignore' }).unref();
      return 'appimage';
    }
  }

  shell.showItemInFolder(file);
  return 'folder';
}
