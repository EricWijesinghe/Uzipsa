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
  { name: 'old brand', pattern: /malkkeum|kr\.co\.dahae|다해|\bdahae\b/i, everywhere: true },
];

// The one place the old name may appear until the owner rewords it: the copyright notice naming the software's
// owner (open decision, see README), and the API document's title, which comes from the server.
const CHANNEL_ID = 'malkkeum_default';
const BRAND_EXEMPT = [/^\s*"legalCopyright": /, /^\s*"title": "Dahae API",$/];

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
    // Generated copy and the API contract hold server wording (error codes, field names): two-factor rules skip them.
    const generated = rel.includes('/locales/') || rel.endsWith('openapi.json') || rel.includes('/gen/');
    const lines = readFileSync(path, 'utf8').split('\n');
    lines.forEach((line, i) => {
      for (const r of rules) {
        if (!r.everywhere && generated) continue;
        if (r.name === 'old brand' && generated && BRAND_EXEMPT.some((x) => x.test(line))) continue;
        // The push channel id the 1.6.x app created stays (Android keeps user settings under it); it is never shown.
        const text = r.name === 'old brand' ? line.replaceAll(CHANNEL_ID, '') : line;
        if (r.pattern.test(text)) problems.push(`${rel}:${i + 1} ${r.name}`);
      }
    });
  }
}
if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
console.log('check:banned ok');
