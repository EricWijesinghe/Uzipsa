// x05 오픈소스 라이선스: builds the console's list (apps/console/src/licenses.json) from every table in
// THIRD_PARTY_NOTICES.md at the repository root, so the page never drifts from the notices file. The console build
// runs it first; `--check` only reports a stale list (exit 1) without writing.
import { readFileSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
export const NOTICES = resolve(here, '../../THIRD_PARTY_NOTICES.md');
export const OUT = resolve(here, '../apps/console/src/licenses.json');

const OLD_BRAND = /\bdahae\b/i;

const cells = (line) =>
  line
    .trim()
    .slice(1, -1)
    .split('|')
    .map((c) =>
      c
        .trim()
        .replace(/\[([^\]]*)\]\([^)]*\)/g, '$1')
        .replace(/`/g, ''),
    );

/** Every table row that has a License column, as [name, license]; a Version column joins the name. */
export function parse(md) {
  const out = [];
  let head = null;
  for (const line of md.split(/\r?\n/)) {
    if (!line.trim().startsWith('|')) {
      head = null;
      continue;
    }
    const row = cells(line);
    if (head === null) head = row;
    else if (!row.every((c) => /^:?-+:?$/.test(c))) {
      const license = row[head.indexOf('License')];
      const version = head.indexOf('Version');
      // The old-brand font rows (Flutter app and website only) stay off the console page, as check-banned asks.
      if (license !== undefined && row[0] && !OLD_BRAND.test(row[0]))
        out.push([version > 0 ? `${row[0]} ${row[version]}` : row[0], license]);
    }
  }
  return out;
}

export const render = (md) => `${JSON.stringify(parse(md), null, 1)}\n`;

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  const want = render(readFileSync(NOTICES, 'utf8'));
  if (want === '[]\n') throw new Error(`no license rows in ${NOTICES}`);
  if (process.argv.includes('--check')) {
    let have = '';
    try {
      have = readFileSync(OUT, 'utf8');
    } catch {
      // A missing list is stale too.
    }
    if (have !== want) {
      console.error('licenses.json is stale: run node apps-expo/scripts/licenses-from-notices.mjs');
      process.exit(1);
    }
  } else writeFileSync(OUT, want);
}
