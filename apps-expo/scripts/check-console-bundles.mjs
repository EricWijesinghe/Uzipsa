// After `expo export` of a console variant: the bundle holds exactly the sections the variant may ship (plan §7.8).
// developer: admin and developer code (both markers and the developer-only routes of
// packages/api/src/developer.ts, which proves they survive minifying); web (/admin/) and admin: no developer code;
// staff: neither. The staff routes live under /v1/admin/ too, so that prefix cannot be banned.
// Usage: node scripts/check-console-bundles.mjs <variant> <export dir>...
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ADMIN = '__ADMIN_ONLY__';
const DEV = '__DEV_ONLY__';
/** Developer-only route strings (packages/api/src/developer.ts, imported by src/sections/dev alone). */
export const DEV_ROUTES = ['/v1/admin/features/', '/v1/admin/setup/team-review', '/v1/admin/console-app-keys'];
const dev = (must) => Object.fromEntries([DEV, ...DEV_ROUTES].map((s) => [s, must]));
const WANT = {
  developer: { [ADMIN]: true, ...dev(true) },
  web: { [ADMIN]: true, ...dev(false) },
  admin: { [ADMIN]: true, ...dev(false) },
  staff: { [ADMIN]: false, ...dev(false) },
};

/** What is wrong with a variant's bundle text: a marker it must not carry, or one it must. */
export function problems(variant, text) {
  const want = WANT[variant];
  if (!want) return [`unknown variant ${variant}`];
  if (!text) return ['no bundle found'];
  return Object.entries(want)
    .filter(([mark, must]) => text.includes(mark) !== must)
    .map(([mark, must]) => `${variant}: ${must ? 'missing' : 'carries'} ${mark}`);
}

function* bundles(dir) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) yield* bundles(path);
    else if (/\.(js|hbc)$/.test(name)) yield path;
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [variant, ...dirs] = process.argv.slice(2);
  // latin1: Hermes bytecode keeps ASCII strings as plain bytes, so the markers read the same either way.
  const out = dirs.flatMap((d) => {
    const text = [...bundles(d)].map((p) => readFileSync(p, 'latin1')).join('\n');
    return problems(variant, text).map((p) => `${d}: ${p}`);
  });
  if (out.length) {
    console.error(out.join('\n'));
    process.exit(1);
  }
  console.log(`console ${variant} bundles ok`);
}
