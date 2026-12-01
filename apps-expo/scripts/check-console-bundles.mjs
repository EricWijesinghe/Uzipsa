// After `expo export` of a console variant: the bundle holds exactly the sections the variant may ship (plan §7.8).
// developer: admin and developer code (both markers, which proves the markers survive minifying); web and admin: no
// developer code; staff: neither. Usage: node scripts/check-console-bundles.mjs <variant> <export dir>...
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ADMIN = '__ADMIN_ONLY__';
const DEV = '__DEV_ONLY__';
const WANT = {
  developer: { [ADMIN]: true, [DEV]: true },
  web: { [ADMIN]: true, [DEV]: false },
  admin: { [ADMIN]: true, [DEV]: false },
  staff: { [ADMIN]: false, [DEV]: false },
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
