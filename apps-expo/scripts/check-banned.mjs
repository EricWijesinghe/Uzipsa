// Fails on wording Version 1 must not ship: automated-reply / assistant mentions anywhere in the apps, packages and
// generated copy, old brand values in code, and live glass (expo-blur, expo-glass-effect) outside the glass kit.
import { readdirSync, readFileSync, statSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { Buffer } from 'node:buffer';
import { gzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
// Tests name the banned words to assert they are absent; arb holds the unfiltered sources.
const SKIP_DIRS = new Set(['node_modules', 'dist', '.expo', 'coverage', 'arb', 'assets', 'test']);
const TEXT = /\.(ts|tsx|js|mjs|json)$/;

const rules = [
  { name: 'assistant wording', pattern: /\bAI\b/, everywhere: true },
  {
    // Staff sign-in has second factors again (M1.2, console only); the customer app still has none.
    name: 'two-factor wording',
    pattern: /\bmfa|\btotp|recovery.?code|authenticator|2단계|인증 앱/i,
    everywhere: false,
    only: 'apps/customer/',
  },
  { name: 'old brand', pattern: /malkkeum|kr\.co\.dahae|다해|\bdahae\b/i, everywhere: true },
];

// Live glass (BlurView, GlassView) only inside the kit, which picks the tier and keeps the layer budget (plan §11).
// Any import form: `from`, side-effect `import '…'`, `import('…')`, `require('…')`, `jest.mock('…')`.
const LIVE_GLASS = /['"](expo-blur|expo-glass-effect)['"]/;
const IMPORTING = /\b(import|require|mock)\b/;
const GLASS_KIT = 'packages/ui/src/glass/';
// Its size budget, 30 KB min+gz; measured on the unminified source, which is larger, so the bundle stays under it.
const GLASS_BUDGET = 30 * 1024;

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
        if (r.only && !rel.startsWith(r.only)) continue;
        if (r.name === 'old brand' && generated && BRAND_EXEMPT.some((x) => x.test(line))) continue;
        // The push channel id the 1.6.x app created stays (Android keeps user settings under it); it is never shown.
        const text = r.name === 'old brand' ? line.replaceAll(CHANNEL_ID, '') : line;
        if (r.pattern.test(text)) problems.push(`${rel}:${i + 1} ${r.name}`);
      }
      if (LIVE_GLASS.test(line) && IMPORTING.test(line) && !rel.startsWith(GLASS_KIT))
        problems.push(`${rel}:${i + 1} live glass outside the kit`);
    });
  }
}
// Copy the apps show: a locale value whose key is written as a string literal in the app code. The customer app pays
// through Toss only, so no copy in use may name another gateway, and copy the customer app or the shared packages use
// may not name a deposit. The staff console may (owner decision: 예약금 by Toss payment link for phone orders, M2.4).
const GATEWAY = /PortOne|포트원/i;
const DEPOSIT = /예약금/;
const CONSOLE = 'apps/console/';
let source = '';
let consoleSource = '';
for (const top of ['apps', 'packages']) {
  for (const path of files(join(root, top))) {
    const rel = relative(root, path).replace(/\\/g, '/');
    if (!/\.tsx?$/.test(path) || rel.includes('/locales/') || rel.includes('/gen/')) continue;
    if (rel.startsWith(CONSOLE)) consoleSource += readFileSync(path, 'utf8');
    else source += readFileSync(path, 'utf8');
  }
}
const usedIn = (text, key) => text.includes(`'${key}'`) || text.includes(`"${key}"`);
for (const lang of ['ko', 'en']) {
  const copy = JSON.parse(readFileSync(join(root, 'packages', 'i18n', 'src', 'locales', `${lang}.json`), 'utf8'));
  for (const [key, value] of Object.entries(copy)) {
    const outside = usedIn(source, key);
    const used = outside || usedIn(consoleSource, key);
    if ((used && GATEWAY.test(value)) || (outside && DEPOSIT.test(value)))
      problems.push(`locales/${lang}.json ${key}: out-of-scope payment wording`);
  }
}

const kit = gzipSync(Buffer.concat([...files(join(root, GLASS_KIT))].map((p) => readFileSync(p)))).length;
if (kit > GLASS_BUDGET) problems.push(`${GLASS_KIT}: ${kit} bytes gzip, over the ${GLASS_BUDGET} budget`);

if (problems.length) {
  console.error(problems.join('\n'));
  process.exit(1);
}
console.log('check:banned ok');
