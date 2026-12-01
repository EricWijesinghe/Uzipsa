// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// The price grid on the home page: every fixed-price service gets a name, art and its fixed prices; quote services are not shown.
// Run:  node --test website/tests/site.test.mjs   (no dependencies). Caddy answers /tests/* with 404, so nothing here is served.
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

const site = new URL('../', import.meta.url);
const repo = new URL('../../', import.meta.url);
const read = (base, path) => readFileSync(new URL(path, base), 'utf8');

// The launch catalogue as GET /v1/services sends it (backend/crates/domain/src/catalog.rs default_catalog).
const unit = ([label_key, price]) => ({ label_key, minutes: 60, price });
const counts = (units) => ({ type: 'counts', units: units.map(unit), max_each: null, multi_discount_bps: 1000 });
const CATALOG = [
  { code: 'studio', pricing: { type: 'fixed', price: 45000, minutes: 120 } },
  { code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 } },
  { code: 'bathroom', pricing: { type: 'unit', units: [['count_1', 39000], ['count_2', 52000], ['count_3', 69000], ['count_4', 84000]].map(unit) } },
  { code: 'mattress', pricing: counts([['mattress', 59000]]) },
  { code: 'aircon', pricing: counts([['wall', 79000], ['stand', 119000], ['two_in_one', 179000], ['ceiling', 139000]]) },
  { code: 'sofa', pricing: counts([['seat_1_2', 59000], ['seat_3', 79000], ['seat_4_plus', 99000], ['l_shape', 119000]]) },
  { code: 'move_out', pricing: { type: 'quote' } },
  { code: 'move_in', pricing: { type: 'quote' } },
  { code: 'whole_home', pricing: { type: 'quote' } },
  { code: 'window', pricing: counts([['window_small', 9000], ['window_large', 15000]]) },
  { code: 'disinfection', pricing: counts([['pest', 80000], ['mite_bedbug', 90000], ['sanitize', 100000], ['sick_house', 300000]]) },
];
const SOLD = CATALOG.filter((s) => s.pricing.type !== 'quote');

// Just enough DOM for site.js to load and draw the grid.
function fakeElement() {
  const parts = {};
  return {
    children: [], style: { setProperty() {} }, textContent: '', innerHTML: '', className: '',
    append(...c) { this.children.push(...c); },
    addEventListener() {},
    querySelector(sel) { parts[sel] ??= fakeElement(); return parts[sel]; },
  };
}

function loadSite(lang) {
  const grid = fakeElement();
  const document = {
    documentElement: { dataset: {}, lang: 'ko' },
    querySelector: () => null, querySelectorAll: () => [], addEventListener() {},
    getElementById: (id) => (id === 'services-grid' ? grid : null),
    createElement: () => fakeElement(),
  };
  const ctx = vm.createContext({
    document, location: { hostname: 'shop.example' }, navigator: { language: lang },
    localStorage: { getItem: () => null, setItem() {} }, matchMedia: () => ({ matches: true }),
    fetch: () => Promise.reject(new Error('offline')), Intl, URL, URLSearchParams,
  });
  vm.runInContext(read(site, 'assets/site.js'), ctx);
  ctx.names = JSON.parse(read(site, 'assets/services.json'));
  return { grid, ctx, run: (code) => vm.runInContext(code, ctx) };
}

test('every option is listed at its fixed price, never a "from" price, and a quote service gets none', () => {
  const { ctx, run } = loadSite('ko');
  ctx.catalog = CATALOG;
  const rows = Object.fromEntries(JSON.parse(run('JSON.stringify(catalog.map((s) => [s.code, priceRows(s)]))')));
  assert.deepEqual(rows.studio, [['', '₩45,000']]);
  assert.deepEqual(rows.bathroom, [['1곳', '₩39,000'], ['2곳', '₩52,000'], ['3곳', '₩69,000'], ['4곳', '₩84,000']]);
  assert.deepEqual(rows.aircon, [['벽걸이', '₩79,000'], ['스탠드', '₩119,000'], ['2in1', '₩179,000'], ['천장형', '₩139,000']]);
  for (const code of ['move_out', 'move_in', 'whole_home']) assert.deepEqual(rows[code], []);
  for (const { code } of SOLD) for (const [label] of rows[code]) assert.ok(code === 'studio' || code === 'kitchen' || label, `${code}: unlabelled option`);
  assert.equal(run("priceRows({ code: 'x', pricing: { type: 'counts', units: [] } }).length"), 0);
  assert.equal(run("priceRows({ code: 'x' }).length"), 0);
});

test('the default catalogue is exactly the list the test prices', () => {
  const codes = [...read(repo, 'backend/crates/domain/src/catalog.rs').split('pub fn default_catalog')[1]
    .split('#[cfg(test)]')[0].matchAll(/service\(\s*"([a-z_]+)"/g)].map((m) => m[1]);
  assert.deepEqual(codes, CATALOG.map((s) => s.code));
});

for (const lang of ['ko', 'en']) {
  test(`every service card has a ${lang} name, its own art and a price line`, () => {
    const { grid, ctx, run } = loadSite(lang);
    ctx.catalog = CATALOG;
    run('services = catalog; renderServices()');
    assert.equal(grid.children.length, SOLD.length);
    grid.children.forEach((card, i) => {
      const { code } = SOLD[i];
      const name = card.querySelector('h3').textContent;
      assert.ok(name && name !== code, `${code}: shows "${name}"`);
      const price = card.querySelector('.price');
      assert.ok(price.textContent || price.children.length, `${code}: no price line`);
      const src = run(`art(${JSON.stringify(code)})`);
      assert.notEqual(src, '/assets/icons3d/svc_whole_home.webp', `${code}: generic art`);
      assert.ok(existsSync(new URL(`.${src}`, site)), `${code}: ${src} missing`);
    });
  });
}

test('a service the site does not know yet gets a plain label and the generic art, never its code', () => {
  const { grid, ctx, run } = loadSite('ko');
  ctx.catalog = [{ code: 'balcony_x', pricing: counts([['x', 12000]]) }];
  run('services = catalog; renderServices()');
  assert.equal(grid.children[0].querySelector('h3').textContent, '청소 서비스');
  assert.equal(run("art('balcony_x')"), '/assets/icons3d/svc_whole_home.webp');
});
