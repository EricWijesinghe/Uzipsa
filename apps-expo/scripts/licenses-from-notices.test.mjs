import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import { NOTICES, OUT, parse, render } from './licenses-from-notices.mjs';

test('every table row with a License column becomes a row; links, code marks, separators and the old brand drop out', () => {
  const md = [
    '| Component | Where | License |',
    '|---|---|---|',
    '| Caddy 2.11.9 | [deploy/web.Dockerfile](deploy/web.Dockerfile) | Apache-2.0 |',
    '| Debian `trixie-slim` | base | Each package |',
    '| Dahae Sans (Regular) | fonts | SIL Open Font License 1.1 |',
    '',
    'Some prose | with a bar.',
    '',
    '| Crate | Version | License | Source |',
    '|---|---|---|---|',
    '| base64 | 0.22.1 | MIT OR Apache-2.0 | https://crates.io |',
    '',
    '| Feature | Note |',
    '|---|---|',
    '| no license column | skipped |',
  ].join('\n');
  assert.deepEqual(parse(md), [
    ['Caddy 2.11.9', 'Apache-2.0'],
    ['Debian trixie-slim', 'Each package'],
    ['base64 0.22.1', 'MIT OR Apache-2.0'],
  ]);
});

test('the committed console list matches THIRD_PARTY_NOTICES.md', () => {
  const md = readFileSync(NOTICES, 'utf8');
  assert.equal(readFileSync(OUT, 'utf8'), render(md), 'run node apps-expo/scripts/licenses-from-notices.mjs');
  const rows = parse(md);
  assert.ok(rows.length > 100);
  assert.ok(rows.some(([name, license]) => name.startsWith('Uzipsa Sans') && license.includes('SIL Open Font')));
});
