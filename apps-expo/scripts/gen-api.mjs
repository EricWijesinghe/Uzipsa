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
// From the lockfile (devDependency, pinned): 7.13.0 declares a TypeScript 5 peer, overridden to the SDK's TypeScript 6.
const cli = join(here, '..', 'node_modules', 'openapi-typescript', 'bin', 'cli.js');
execFileSync(process.execPath, [cli, spec, '--empty-objects-unknown', '-o', out], { stdio: 'inherit' });
if (check && readFileSync(out, 'utf8') !== readFileSync(target, 'utf8')) {
  console.error('openapi.d.ts is out of date: run npm run gen:api');
  process.exit(1);
}
// `--check` with $OPENAPI_REMOTE (the Java server's published /v1/openapi.json): the local copy must equal it, so the
// client cannot drift from the server it talks to.
const remote = process.env.OPENAPI_REMOTE;
if (check && remote) {
  const res = await fetch(remote, { signal: AbortSignal.timeout(20_000) });
  if (!res.ok) {
    console.error(`OPENAPI_REMOTE answered ${res.status}`);
    process.exit(1);
  }
  const sorted = (v) =>
    Array.isArray(v)
      ? v.map(sorted)
      : v && typeof v === 'object'
        ? Object.fromEntries(
            Object.keys(v)
              .sort()
              .map((k) => [k, sorted(v[k])]),
          )
        : v;
  const same =
    JSON.stringify(sorted(await res.json())) === JSON.stringify(sorted(JSON.parse(readFileSync(spec, 'utf8'))));
  if (!same) {
    console.error(`packages/api/openapi.json differs from ${remote}: copy the server's spec and run npm run gen:api`);
    process.exit(1);
  }
}
