// Regenerates packages/api/src/gen/openapi.d.ts from the server's OpenAPI document.
// Spec: $OPENAPI_SPEC, else packages/api/openapi.json: the contract this client is built against, copied from the server
// (the Rust server today, the Java server next). `--check` fails when the committed types differ from a fresh run.
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync, mkdtempSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const spec = resolve(process.env.OPENAPI_SPEC ?? join(here, '..', 'packages', 'api', 'openapi.json'));
const target = join(here, '..', 'packages', 'api', 'src', 'gen', 'openapi.d.ts');
const check = process.argv.includes('--check');
if (!existsSync(spec)) {
  console.error(`OpenAPI spec not found: ${spec} (set OPENAPI_SPEC)`);
  process.exit(1);
}
const out = check ? join(mkdtempSync(join(tmpdir(), 'uzipsa-api-')), 'openapi.d.ts') : target;
// Pinned and run through npx: 7.13.0 declares a TypeScript 5 peer while the apps use the SDK's TypeScript 6.
execFileSync('npx', ['--yes', 'openapi-typescript@7.13.0', spec, '--empty-objects-unknown', '-o', out], {
  stdio: 'inherit',
  shell: process.platform === 'win32',
});
if (check && readFileSync(out, 'utf8') !== readFileSync(target, 'utf8')) {
  console.error('openapi.d.ts is out of date: run npm run gen:api');
  process.exit(1);
}
