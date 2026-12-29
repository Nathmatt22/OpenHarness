import { describe, expect, it } from 'vitest';
import fs from 'node:fs';
import path from 'node:path';

const root = process.cwd();
const workflow = (name: string) => fs.readFileSync(path.join(root, '.github/workflows', name), 'utf8').replace(/\r\n/g, '\n');

describe('release and build workflows', () => {
  it('release.yml runs the Android unit tests before building the APK', () => {
    const release = workflow('release.yml');
    const tests = release.indexOf('testDebugUnitTest');
    const build = release.indexOf('assembleRelease');
    expect(tests).toBeGreaterThanOrEqual(0);
    expect(build).toBeGreaterThan(tests);
  });

  it('build.yml runs the Android unit tests before the android build command', () => {
    const build = workflow('build.yml');
    const tests = build.indexOf('testDebugUnitTest');
    const command = build.indexOf('npm run ${{ matrix.command }}');
    expect(tests).toBeGreaterThanOrEqual(0);
    expect(command).toBeGreaterThan(tests);
  });

  it('release workflows refuse to publish without the release keystore', () => {
    for (const name of ['release.yml', 'android.yml', 'build.yml']) {
      const text = workflow(name);
      expect(text).toContain('openharness-release.jks');
      const check = text.indexOf('openharness-release.jks');
      const build = Math.max(text.indexOf('assembleRelease'), text.indexOf('matrix.command'));
      expect(build).toBeGreaterThan(check);
    }
  });

  it('android.yml no longer publishes a duplicate tag release', () => {
    const android = workflow('android.yml');
    expect(android).not.toContain('softprops/action-gh-release');
    expect(android).not.toContain('Publish release APK on GitHub release');
  });
});

describe('release automation safety', () => {
  it('auto-release compares package.json against the pushed range, not only HEAD^', () => {
    const auto = workflow('auto-release.yml');
    expect(auto).toContain('github.event.before');
    expect(auto).toContain('git diff "$BEFORE" HEAD -- package.json');
  });

  it('desktop-installers checkouts never persist GitHub credentials', () => {
    const installers = workflow('desktop-installers.yml');
    const checkouts = installers.match(/uses: actions\/checkout@v4/g) || [];
    const safe = installers.match(/uses: actions\/checkout@v4\n\s+with:\n\s+persist-credentials: false/g) || [];
    expect(checkouts.length).toBeGreaterThan(0);
    expect(safe.length).toBe(checkouts.length);
  });

  it('Android release builds never fall back to debug signing', () => {
    const gradle = fs.readFileSync(path.join(root, 'mobile/app/build.gradle.kts'), 'utf8');
    expect(gradle).not.toContain('signingConfigs.getByName("debug")');
  });
});
