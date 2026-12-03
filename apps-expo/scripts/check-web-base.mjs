// After `npm run build:customer`, `build:console` and `build:console:dev`: each web export must load its bundle from the
// path the server serves it under (customer /app/, console /admin/, developer console /dev/; update-path §7.1). A bundle loaded from the site root is a 404
// there, and the router would not see its routes (the Toss return /app/pay-return would land on not-found).
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
// Usage: node scripts/check-web-base.mjs [app...]  (no names: all; deploy/web.Dockerfile builds all three)
const only = process.argv.slice(2);
const apps = [
  ['customer', '/app', 'customer', 'dist'],
  ['console', '/admin', 'console', 'dist'],
  ['console-dev', '/dev', 'console', 'dist-dev'],
].filter(([name]) => only.length === 0 || only.includes(name));
const problems = [];
for (const [app, base, folder, dist] of apps) {
  const file = join(root, 'apps', folder, dist, 'index.html');
  if (!existsSync(file)) {
    problems.push(`${app}: ${file} is missing (run npm run build:${app})`);
    continue;
  }
  const html = readFileSync(file, 'utf8');
  const scripts = [...html.matchAll(/<script[^>]+src="([^"]+)"/g)].map((m) => m[1]);
  if (scripts.length === 0) problems.push(`${app}: no script in index.html`);
  for (const src of scripts) {
    if (!src.startsWith(`${base}/_expo/`)) problems.push(`${app}: script ${src} is not under ${base}/_expo/`);
  }
  // The developer's check before feature.customer_web_expo goes on reads this page (backend CustomerWebRoutes).
  if (app === 'customer' && !existsSync(join(root, 'apps', folder, dist, 'health.json'))) {
    problems.push('customer: health.json is missing from the export (apps/customer/public/health.json)');
  }
}
if (problems.length > 0) {
  console.error(problems.join('\n'));
  process.exit(1);
}
console.log('web base paths: ok');
