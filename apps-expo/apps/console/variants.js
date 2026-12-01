// The console's build variants (plan §5): one codebase, four builds. `web` (default) is the served admin console at
// /admin/ without the developer sections; `developer` is the served developer console at /dev/ with every section (the
// developer host only, M5.3); `staff` (iOS, Android) and `admin` (Android, Managed Google Play) are the store apps.
// Read by app.config.ts and metro.config.js, so the app config and the bundle always agree. CommonJS: Metro loads it.
const path = require('node:path');

const VARIANTS = ['web', 'developer', 'staff', 'admin'];

/** Folders under src/sections that a variant leaves out: each resolves to the same path under src/stubs. */
const STUBBED = { web: ['dev'], developer: [], staff: ['admin', 'dev'], admin: ['dev'] };

/** Browser-only modules (DOM file picker, download link) with a native stand-in under src/stubs/web. */
const WEB_ONLY = ['files'];

/** APP_VARIANT, `web` when unset; anything else is a build error, never a silent full build. */
function variantOf(env) {
  const v = (env.APP_VARIANT || '').trim() || 'web';
  if (!VARIANTS.includes(v)) throw new Error(`APP_VARIANT ${v} is not one of ${VARIANTS.join(', ')}`);
  return v;
}

const stubbedSections = (variant) => STUBBED[variant];

/**
 * Where a resolved file goes instead in this variant and platform, or null to keep it. `root` is the app folder. A
 * left-out section file without a stand-in fails the build: a new admin or developer file needs its stub first.
 */
function stubFor(filePath, variant, platform, root, exists) {
  const rel = path.relative(path.join(root, 'src'), filePath).split(path.sep).join('/');
  if (rel.startsWith('..')) return null;
  const m = /^sections\/([^/]+)\/(.+)$/.exec(rel);
  if (m && stubbedSections(variant).includes(m[1])) {
    const stub = path.join(root, 'src', 'stubs', m[1], m[2]);
    if (!exists(stub))
      throw new Error(
        `src/${rel} is left out of the ${variant} build but has no stand-in at src/stubs/${m[1]}/${m[2]}`,
      );
    return stub;
  }
  const base = rel.replace(/\.(tsx?|jsx?)$/, '');
  if (platform !== 'web' && WEB_ONLY.includes(base))
    return path.join(root, 'src', 'stubs', 'web', path.basename(filePath));
  return null;
}

module.exports = { VARIANTS, WEB_ONLY, variantOf, stubbedSections, stubFor };
