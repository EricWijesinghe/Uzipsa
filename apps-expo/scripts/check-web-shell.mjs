// After `expo export`: the web shell must keep every Caddy httpInclude line of apps/<app>/public/index.html (business
// name, title and icons filled in per request, update-path §7.1). Same check as the 1.6.x web.Dockerfile.
// Usage: node scripts/check-web-shell.mjs <app>[:<export dir>]...  (default dir: dist)
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');

/** The httpInclude template calls a page carries, in order. */
const includes = (html) => html.match(/\{\{\s*httpInclude [^}]*\}\}/g) ?? [];

let failed = false;
for (const arg of process.argv.slice(2)) {
  const [app, dist = 'dist'] = arg.split(':');
  const shell = includes(readFileSync(join(root, 'apps', app, 'public', 'index.html'), 'utf8'));
  const built = includes(readFileSync(join(root, 'apps', app, dist, 'index.html'), 'utf8'));
  const missing = shell.filter((line) => !built.includes(line));
  if (shell.length === 0 || missing.length > 0) {
    console.error(
      `apps/${app}/${dist}/index.html dropped the httpInclude lines: ${missing.join(', ') || 'none in the shell'}`,
    );
    failed = true;
  }
}
if (failed) process.exit(1);
console.log('web shell ok');
