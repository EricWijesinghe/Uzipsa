// Fails on wording Version 1 must not ship: automated-reply / assistant mentions anywhere in the apps, packages and
// generated copy, and old brand values in code.
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
// Tests name the banned words to assert they are absent; arb holds the unfiltered sources.
const SKIP_DIRS = new Set(['node_modules', 'dist', '.expo', 'coverage', 'arb', 'assets', 'test']);
const TEXT = /\.(ts|tsx|js|mjs|json)$/;

const rules = [
  { name: 'assistant wording', pattern: /\bAI\b/, everywhere: true },
  {
    name: 'two-factor wording',
    pattern: /\bmfa|\btotp|recovery.?code|authenticator|2단계|인증 앱/i,
    everywhere: false,
  },
  { name: 'old brand', pattern: /malkkeum|kr\.co\.dahae|다해/i, everywhere: false },
];

function* files(dir) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    if (statSync(path).isDirectory()) {
      if (!SKIP_DIRS.has(name)) yield* files(path);
    } else if (TEXT.test(name)) yield path;
  }
}

const problems = [];
for (const top of ['apps', 'packages']) {
  for (const path of files(join(root, top))) {
    const rel = relative(root, path).replace(/\\/g, '/');
    // Generated copy and the API contract are checked for wording only: legal text names the software's owner.
    const generated = rel.includes('/locales/') || rel.endsWith('openapi.json') || rel.includes('/gen/');
    const lines = readFileSync(path, 'utf8').split('\n');
    lines.forEach((line, i) => {
      for (const r of rules) {
        if ((r.everywhere || !generated) && r.pattern.test(line)) problems.push(`${rel}:${i + 1} ${r.name}`);
      }
    });
  }
}
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
console.log('check:banned ok');
