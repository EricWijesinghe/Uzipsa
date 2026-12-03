import { describe, expect, it } from '@jest/globals';

import { APP_IDS, buildConfig, workHost } from '../app.config';
import * as adminBuild from '../src/sections/admin/build';
import * as adminSection from '../src/sections/admin';
import * as devSection from '../src/sections/dev';
import * as devBuild from '../src/sections/dev/build';
import * as adminBuildStub from '../src/stubs/admin/build';
import * as adminStub from '../src/stubs/admin';
import * as devStub from '../src/stubs/dev';
import * as devBuildStub from '../src/stubs/dev/build';
import * as filesStub from '../src/stubs/web/files';
import { stubFor, variantOf } from '../variants';

// Node's own modules, typed here: the workspace has no Node typings (packages/offline/test/node-sql.ts does the same).
declare const __dirname: string;
// eslint-disable-next-line @typescript-eslint/no-require-imports
const { existsSync, readdirSync, readFileSync, statSync } = require('node:fs') as {
  existsSync(p: string): boolean;
  readdirSync(p: string): string[];
  readFileSync(p: string, enc: 'utf8'): string;
  statSync(p: string): { isDirectory(): boolean };
};
// eslint-disable-next-line @typescript-eslint/no-require-imports
const { join, relative } = require('node:path') as {
  join(...p: string[]): string;
  relative(a: string, b: string): string;
};

const ROOT = join(__dirname, '..');
const SRC = join(ROOT, 'src');
const BASE = { EXPO_PUBLIC_API_BASE: 'https://Work.Example.kr/' };

function* files(dir: string): Generator<string> {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) yield* files(path);
    else if (/\.tsx?$/.test(name)) yield path;
  }
}

describe('console build variants', () => {
  it('keeps the served web console as it was', () => {
    const cfg = buildConfig({});
    expect(cfg.platforms).toEqual(['web']);
    expect(cfg.experiments?.baseUrl).toBe('/admin');
    expect(buildConfig({ APP_VARIANT: ' web ' })).toBe(cfg);
    expect(() => variantOf({ APP_VARIANT: 'dev' })).toThrow('APP_VARIANT dev');
  });

  it('builds the developer console for the web under /dev', () => {
    const cfg = buildConfig({ APP_VARIANT: 'developer' });
    expect(cfg.platforms).toEqual(['web']);
    expect(cfg.experiments?.baseUrl).toBe('/dev');
    expect(cfg.userInterfaceStyle).toBe('light');
    expect(cfg.slug).not.toBe(buildConfig({}).slug);
  });

  it('builds the staff app for both stores with passkeys tied to the work host', () => {
    const cfg = buildConfig({ ...BASE, APP_VARIANT: 'staff' });
    expect(cfg.platforms).toEqual(['ios', 'android']);
    expect(cfg.ios?.bundleIdentifier).toBe(APP_IDS.staff);
    expect(cfg.android?.package).toBe(APP_IDS.staff);
    expect(cfg.ios?.associatedDomains).toEqual(['webcredentials:work.example.kr']);
    expect(cfg.android?.allowBackup).toBe(false);
    expect(cfg.userInterfaceStyle).toBe('light');
    expect(cfg.updates?.enabled).toBe(false);
    expect(cfg.plugins).toContainEqual(['expo-secure-store', { faceIDPermission: expect.stringContaining('Face ID') }]);
    expect(cfg.plugins).toContainEqual([
      'expo-local-authentication',
      { faceIDPermission: expect.stringContaining('Face ID') },
    ]);
    expect(cfg.extra?.appVariant).toBe('staff');
    const m = cfg.ios?.privacyManifests;
    expect(m?.NSPrivacyTracking).toBe(false);
    // the desk app's store answers (docs/store/console-desk-privacy.md): no photos, location or device id
    const types = (m?.NSPrivacyCollectedDataTypes ?? []).map((t) => t.NSPrivacyCollectedDataType);
    expect(types).toContain('NSPrivacyCollectedDataTypeEmailAddress');
    expect(types).not.toContain('NSPrivacyCollectedDataTypePhotosorVideos');
    expect(types).not.toContain('NSPrivacyCollectedDataTypePreciseLocation');
  });

  it('builds the admin app for Android only (Managed Google Play)', () => {
    const cfg = buildConfig({ ...BASE, APP_VARIANT: 'admin' });
    expect(cfg.platforms).toEqual(['android']);
    expect(cfg.android?.package).toBe('kr.co.uzipsa.admin');
    expect(cfg.slug).toBe('uzipsa-admin');
  });

  it('needs an https work host for the apps', () => {
    expect(workHost({ EXPO_PUBLIC_API_BASE: 'https://work.example.kr:8443' })).toBe('work.example.kr');
    expect(() => buildConfig({ APP_VARIANT: 'staff' })).toThrow('https');
    expect(() => buildConfig({ APP_VARIANT: 'staff', EXPO_PUBLIC_API_BASE: 'http://10.0.2.2:8080' })).toThrow('https');
    expect(() => workHost({ EXPO_PUBLIC_API_BASE: 'https://work.example.kr/api' })).toThrow('https');
  });
});

describe('Metro stand-ins', () => {
  const at = (rel: string) => join(SRC, rel);
  const yes = () => true;

  it('leaves developer sections out of every build but the developer console', () => {
    expect(stubFor(at('sections/admin/index.ts'), 'staff', 'ios', ROOT, yes)).toBe(at('stubs/admin/index.ts'));
    expect(stubFor(at('sections/dev/index.tsx'), 'staff', 'android', ROOT, yes)).toBe(at('stubs/dev/index.tsx'));
    expect(stubFor(at('sections/admin/index.ts'), 'admin', 'android', ROOT, yes)).toBeNull();
    expect(stubFor(at('sections/dev/index.tsx'), 'admin', 'android', ROOT, yes)).toBe(at('stubs/dev/index.tsx'));
    expect(stubFor(at('sections/dev/index.tsx'), 'web', 'web', ROOT, yes)).toBe(at('stubs/dev/index.tsx'));
    expect(stubFor(at('sections/dev/build.ts'), 'web', 'web', ROOT, yes)).toBe(at('stubs/dev/build.ts'));
    expect(stubFor(at('sections/dev/index.tsx'), 'developer', 'web', ROOT, yes)).toBeNull();
    expect(stubFor(at('sections/admin/index.ts'), 'developer', 'web', ROOT, yes)).toBeNull();
    expect(stubFor(at('nav.ts'), 'staff', 'ios', ROOT, yes)).toBeNull();
    expect(stubFor(join(ROOT, '..', '..', 'packages', 'ui', 'src', 'index.ts'), 'staff', 'ios', ROOT, yes)).toBeNull();
  });

  it('fails the build for a left-out file without a stand-in', () => {
    expect(() => stubFor(at('sections/admin/new.ts'), 'staff', 'ios', ROOT, () => false)).toThrow('no stand-in');
  });

  it('swaps browser-only modules on the phones only', () => {
    expect(stubFor(at('files.ts'), 'staff', 'android', ROOT, yes)).toBe(at('stubs/web/files.ts'));
    expect(stubFor(at('files.ts'), 'web', 'web', ROOT, yes)).toBeNull();
  });

  it('has a stand-in with the same exports for every section file the rest of the app imports', () => {
    // A section's other files are reached only through these entries, so a left-out entry leaves them out too.
    const entry = /from '(?:\.\.?\/)+sections\/(admin|dev)(?:\/([\w-]+))?'/g;
    const outside = [...files(SRC), ...files(join(ROOT, 'app'))].filter((p) => !p.startsWith(join(SRC, 'sections')));
    const used = outside.flatMap((p) =>
      [...readFileSync(p, 'utf8').matchAll(entry)].map((m) => `${m[1]}/${m[2] ?? 'index'}`),
    );
    expect(used.length).toBeGreaterThan(0);
    for (const rel of new Set(used)) {
      expect([`${rel}.ts`, `${rel}.tsx`].some((f) => existsSync(join(SRC, 'stubs', f)))).toBe(true);
    }
    expect(Object.keys(adminStub).sort()).toEqual(Object.keys(adminSection).sort());
    expect(Object.keys(adminBuildStub).sort()).toEqual(Object.keys(adminBuild).sort());
    expect(Object.keys(devStub).sort()).toEqual(Object.keys(devSection).sort());
    expect(Object.keys(devBuildStub).sort()).toEqual(Object.keys(devBuild).sort());
    expect(devBuildStub.DEV_BUILD).toBe(false);
    expect(devStub.DEV_SCREENS).toEqual({});
    expect(adminBuildStub.ADMIN_BUILD).toBe(false);
    expect(adminStub.ADMIN_SCREENS).toEqual({});
    expect(devStub.DeveloperGuardSection()).toBeNull();
    expect(devStub.TeamReviewCard()).toBeNull();
  });

  it('keeps the browser-only stand-ins failing loudly', async () => {
    await expect(filesStub.pickFile('image/png')).rejects.toMatchObject({ code: 'web_only' });
    expect(() => filesStub.saveBlob(new Blob(['x']), 'a.csv')).toThrow();
  });

  it('reaches developer screens only through the sections/dev entries', () => {
    const inner = /from '(?:\.\.?\/)+sections\/dev\/(server|setup|domains|jobs|devhost)'/;
    const outside = [...files(SRC), ...files(join(ROOT, 'app'))].filter(
      (p) => !p.startsWith(join(SRC, 'sections', 'dev')) && inner.test(readFileSync(p, 'utf8')),
    );
    expect(outside.map((p) => relative(ROOT, p))).toEqual([]);
  });

  it('reaches admin-only screens only through sections/admin', () => {
    // Every module the admin screen map imports, so a screen added there is covered without editing this test.
    const index = readFileSync(join(SRC, 'sections', 'admin', 'index.ts'), 'utf8');
    const names = [...index.matchAll(/from '\.\.\/\.\.\/screens\/([\w-]+)'/g)].map((m) => m[1]);
    expect(names).toEqual(expect.arrayContaining(['account', 'audit', 'banners', 'sms', 'staff', 'team-devices']));
    const adminOnly = new RegExp(`from '(\\.\\.?/)+(screens/)?(${names.join('|')})'`);
    const outside = [...files(SRC), ...files(join(ROOT, 'app'))].filter(
      // Developer sections ship only in the developer console, which carries every admin screen too.
      (p) =>
        !p.startsWith(join(SRC, 'sections', 'admin')) &&
        !p.startsWith(join(SRC, 'sections', 'dev')) &&
        adminOnly.test(readFileSync(p, 'utf8')),
    );
    expect(outside.map((p) => relative(ROOT, p))).toEqual([]);
  });
});
