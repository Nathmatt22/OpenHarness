/** GitHub repository that publishes the desktop and Android releases. */
export const UPDATE_REPOSITORY = 'lucas76-max/OpenHarness';

/**
 * Pure update metadata for the desktop edition, mirroring the Android updater:
 * the latest GitHub release of this repository is compared with the running
 * version and the installer matching the platform and architecture is chosen.
 * No Electron import here so the rules are unit-tested directly.
 */
export interface ReleaseAsset {
  name?: string;
  browser_download_url?: string;
  size?: number;
}

export interface GithubRelease {
  tag_name?: string;
  body?: string;
  assets?: ReleaseAsset[];
}

export interface DesktopUpdateInfo {
  version: string;
  notes: string;
  asset: string;
  url: string;
  size: number;
}

/** Numeric dotted comparison: "0.10.0" > "0.9.4" > "0.9.0". */
export function releasesApiUrl(repository = UPDATE_REPOSITORY): string {
  return `https://api.github.com/repos/${repository}/releases/latest`;
}

export function compareVersions(left: string, right: string): number {
  const parts = (value: string) => value
    .replace(/^v/i, '')
    .split(/[.+-]/)
    .map((part) => Number.parseInt(part, 10) || 0);
  const a = parts(left);
  const b = parts(right);
  for (let index = 0; index < Math.max(a.length, b.length); index += 1) {
    const diff = (a[index] ?? 0) - (b[index] ?? 0);
    if (diff !== 0) return diff > 0 ? 1 : -1;
  }
  return 0;
}

/** Installer published for one platform, as named by the release workflows. */
export function installerName(platform: string, arch: string, version: string): string | null {
  if (platform === 'win32') return 'OpenHarness-Setup.exe';
  if (platform === 'linux') return 'OpenHarness.AppImage';
  if (platform === 'darwin') return `OpenHarness-${version}-${arch === 'arm64' ? 'arm64' : 'x64'}.dmg`;
  return null;
}

function findAsset(
  assets: ReleaseAsset[],
  expected: string,
  platform: string,
  arch: string
): ReleaseAsset | undefined {
  const exact = assets.find((asset) => asset.name === expected);
  if (exact) return exact;
  // Tolerate small artifact-name changes without failing the whole check.
  if (platform === 'win32') return assets.find((asset) => /setup.*\.exe$/i.test(asset.name ?? ''));
  if (platform === 'linux') return assets.find((asset) => /\.appimage$/i.test(asset.name ?? ''));
  if (platform === 'darwin') {
    return assets.find((asset) => asset.name?.endsWith(`-${arch === 'arm64' ? 'arm64' : 'x64'}.dmg`));
  }
  return undefined;
}

/**
 * Null when the running build is the newest one. Throws when the release has
 * no installer for this platform, so the UI can explain instead of offering a
 * download that does not exist.
 */
export function pickUpdate(
  currentVersion: string,
  platform: string,
  arch: string,
  release: GithubRelease
): DesktopUpdateInfo | null {
  const version = String(release?.tag_name ?? '').replace(/^v/i, '').trim();
  if (!version) throw new Error('Release GitHub sans numéro de version.');
  if (compareVersions(version, currentVersion) <= 0) return null;
  const expected = installerName(platform, arch, version);
  if (!expected) throw new Error(`Les mises à jour ne sont pas prises en charge sur ${platform}.`);
  const asset = findAsset(Array.isArray(release?.assets) ? release.assets : [], expected, platform, arch);
  if (!asset?.browser_download_url) {
    throw new Error(`La version ${version} n’a pas d’installeur pour cette plateforme.`);
  }
  if (!/^https:\/\//i.test(asset.browser_download_url)) {
    throw new Error('Lien de téléchargement invalide.');
  }
  return {
    version,
    notes: String(release?.body ?? '').trim(),
    asset: String(asset.name ?? expected),
    url: asset.browser_download_url,
    size: Number(asset.size) || 0
  };
}
