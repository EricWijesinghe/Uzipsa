// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// The price grid on the home page: every fixed-price service gets a name, art and its fixed prices; quote services are not shown.
// Run:  node --test website/tests/site.test.mjs   (no dependencies). Caddy answers /tests/* with 404, so nothing here is served.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync } from 'node:fs';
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
// Card texts as the console holds them (content.name / content.desc), from the migration that moved them out of the website.
const TEXTS = Object.fromEntries([...read(repo, 'backend/migrations/9913_service_texts.sql').matchAll(/\('([a-z_]+)', '(\{[^']*\})', '(\{[^']*\})'\)/g)]
  .map(([, code, name, desc]) => [code, { name: JSON.parse(name), desc: JSON.parse(desc) }]));
for (const s of CATALOG) if (TEXTS[s.code]) s.content = TEXTS[s.code];
const SOLD = CATALOG.filter((s) => s.pricing.type !== 'quote');
const NO_EXTRA = { ko: '결제 후 추가 금액이 발생하지 않습니다.', en: 'No additional charges after payment.' };

// Just enough DOM for site.js to load and draw the grid.
function fakeElement() {
  const parts = {};
  return {
    children: [], style: { setProperty() {} }, textContent: '', innerHTML: '', className: '', attrs: {},
    append(...c) { this.children.push(...c); },
    setAttribute(k, v) { this.attrs[k] = v; },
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
      const note = card.children.find((c) => c.className === 'no-extra');
      assert.equal(note?.textContent, NO_EXTRA[lang], `${code}: no charge note`);
      const src = card.querySelector('img').attrs.src;
      assert.equal(src, run(`art(${JSON.stringify(SOLD[i])})`));
      assert.notEqual(src, '/assets/icons3d/svc_whole_home.webp', `${code}: generic art`);
      assert.ok(existsSync(new URL(`.${src}`, site)), `${code}: ${src} missing`);
    });
  });
}

test('a service without a console name gets a plain label and the generic art, never its code', () => {
  const { grid, ctx, run } = loadSite('ko');
  ctx.catalog = [{ code: 'balcony_x', pricing: counts([['x', 12000]]) }];
  run('services = catalog; renderServices()');
  assert.equal(grid.children[0].querySelector('h3').textContent, '청소 서비스');
  assert.equal(run("art({ code: 'balcony_x' })"), '/assets/icons3d/svc_whole_home.webp');
});

test('the cards follow the console: its order, a new service with its own texts, an archived one gone', () => {
  const { grid, ctx, run } = loadSite('en');
  ctx.catalog = [
    { code: 'balcony', pricing: { type: 'fixed', price: 30000, minutes: 60 }, content: { name: { ko: '베란다', en: 'Balcony' }, desc: '바닥과 창틀', icon: 'svc_window' } },
    { ...CATALOG[0], content: { name: '원룸 특가' } },
  ];
  run('services = catalog; renderServices()');
  assert.deepEqual(grid.children.map((c) => c.querySelector('h3').textContent), ['Balcony', '원룸 특가']);
  assert.equal(grid.children[0].querySelector('p').textContent, '바닥과 창틀');
  assert.equal(grid.children[0].querySelector('.price').textContent, '₩30,000');
  assert.equal(grid.children[0].querySelector('img').attrs.src, '/assets/icons3d/svc_window.webp');
});

test('until the API answers, the cards the server rendered into the page stay', () => {
  const { grid, run } = loadSite('ko');
  grid.innerHTML = '<article class="card">server</article>';
  run('services = []; renderServices()');
  assert.equal(grid.innerHTML, '<article class="card">server</article>');
});

test('a console icon is a bundled key or uploaded art, never a script or another site without https', () => {
  const { run } = loadSite('ko');
  const art = (icon, code = 'x') => run(`art(${JSON.stringify({ code, content: { icon } })})`);
  assert.equal(art('svc_sofa'), '/assets/icons3d/svc_sofa.webp');
  assert.equal(art('aircon'), '/assets/icons3d/svc_aircon.webp');
  assert.equal(art('/files/ab.png'), '/v1/files/ab.png');
  assert.equal(art({ url: 'https://cdn.example/a.webp' }), 'https://cdn.example/a.webp');
  assert.equal(art({ key: 'svc_move' }), '/assets/icons3d/svc_move.webp');
  assert.equal(art('javascript:alert(1)', 'window'), '/assets/icons3d/svc_window.webp');
  assert.equal(art('//evil.example/a.png'), '/assets/icons3d/svc_whole_home.webp');
  assert.equal(run("art({ code: 'x', icon: 'svc_kitchen', content: { icon: 'svc_sofa' } })"), '/assets/icons3d/svc_kitchen.webp');
});

test('the page carries the server-rendered cards, and both servers draw them with the same tints, art and note', () => {
  const grid = read(site, 'index.html').split('id="services-grid"')[1].split('</div>')[0];
  assert.match(grid, /\{\{httpInclude "\/v1\/public\/seller-info\?field=price_grid"\}\}/);
  const js = read(site, 'assets/site.js');
  const hues = Object.entries(JSON.parse(js.match(/const HUES = (\{[^}]*\})/)[1].replace(/'/g, '"').replace(/(\w+):/g, '"$1":')));
  const icons = [...js.match(/const ICONS = new Set\(\[([^\]]*)\]/)[1].matchAll(/'(\w+)'/g)].map((m) => m[1]);
  const files = readdirSync(new URL('assets/icons3d/', site)).filter((f) => f.startsWith('svc_')).map((f) => f.replace('.webp', ''));
  assert.deepEqual([...icons].sort(), files.sort());
  for (const path of ['backend-java/api/src/main/java/malkkeum/api/routes/PriceGrid.java', 'backend/crates/api/src/routes/seller/price_grid.rs']) {
    const src = read(repo, path);
    for (const [code, hue] of hues) assert.match(src, new RegExp(`"${code}", "${hue}"`), `${path}: ${code} tint`);
    for (const icon of icons) assert.ok(src.includes(`"${icon}"`), `${path}: ${icon}`);
    assert.ok(src.includes(NO_EXTRA.ko) && src.includes('"청소 서비스"'), `${path}: note or generic name`);
    for (const cls of ['card reveal in', 'shine', 'glyph', 'icon3d', 'price', 'price-list', 'no-extra']) assert.ok(src.includes(cls), `${path}: ${cls}`);
  }
});

test('an icon the office uploaded in the console shows on the service card; other links are ignored', () => {
  const { grid, ctx, run } = loadSite('ko');
  const icon = 'https://api.test/v1/files/0123456789abcdef0123456789abcdef.png';
  ctx.catalog = [{ code: 'kitchen', pricing: counts([['x', 12000]]), content: { icon } }];
  run('services = catalog; renderServices()');
  assert.equal(grid.children[0].querySelector('img').attrs.src, icon);
  assert.equal(run(`art(${JSON.stringify({ code: 'kitchen', content: { icon } })})`), icon);
  assert.equal(run("art({ code: 'kitchen', content: { icon: 'javascript:alert(1)' } })"), '/assets/icons3d/svc_kitchen.webp');
  assert.equal(run("art({ code: 'kitchen', content: { icon: 'svc_move' } })"), '/assets/icons3d/svc_move.webp', 'a bundled picture the site has');
  assert.equal(run("art({ code: 'kitchen', content: { icon: 'scope_dishes' } })"), '/assets/icons3d/svc_kitchen.webp', 'one the site lacks');
  assert.equal(run("art({ code: 'kitchen', content: { icon: '../x' } })"), '/assets/icons3d/svc_kitchen.webp');
});

test('the services section says once, under its subtitle, that nothing more is charged after payment', () => {
  const head = read(site, 'index.html').split('id="services"')[1].split('id="services-grid"')[0];
  assert.equal(head.split(NO_EXTRA.ko).length - 1, 1);
  assert.ok(head.indexOf('data-t="svc_sub"') < head.indexOf(NO_EXTRA.ko));
});

// Toss merchant review: the pay button is large, high-contrast and fixed to the bottom, with the note right above it.
test('pay pages keep a large, high-contrast pay button fixed to the bottom with the charge note above it', () => {
  const css = read(site, 'pay/pay.css');
  const rule = (sel) => css.split(`
${sel} {`)[1].split('}')[0];
  assert.match(rule('.paybar'), /position: fixed;[^]*bottom: 0;[^]*safe-area-inset-bottom/);
  assert.match(rule('.pay'), /width: 100%; min-height: 56px;/);
  assert.match(rule('.pay'), /font-size: 18px; font-weight: 800/);
  const pay = css.match(/--pay: (#[0-9A-F]{6})/)[1];
  assert.match(rule('.pay'), /background: var\(--pay\); color: #FFFFFF/);
  const lum = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255)
    .map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4))
    .reduce((sum, c, i) => sum + c * [0.2126, 0.7152, 0.0722][i], 0);
  assert.ok(1.05 / (lum(pay) + 0.05) >= 4.5, `white on ${pay} is under WCAG AA`);
  for (const page of ['pay/deposit.html', 'pay/toss.html', 'pay/toss-billing.html']) {
    const html = read(site, page);
    assert.ok(html.includes('href="/pay/pay.css"'), `${page}: no pay.css`);
    assert.match(html, /<div class="paybar"[^>]*>[^]*class="pay" id="pay"/, `${page}: no fixed pay button`);
    assert.ok(!html.includes('class="primary"'), `${page}: light cyan primary button`);
  }
  for (const page of ['pay/deposit.html', 'pay/toss.html']) {
    assert.match(read(site, page), new RegExp(`<p class="no-extra">${NO_EXTRA.ko}</p>\\s*<button type="button" class="pay"`), page);
  }
});

// M14.4 before/after slider: real photos from GET /v1/public/showcase once the console shows a pair, the drawn
// placeholder until then. The slider is a native range input (role slider, aria-valuenow, arrow keys and touch drag).
function fakeNode(tag = 'div') {
  const kids = [];
  const attrs = {};
  const listeners = {};
  const classes = new Set();
  const props = {};
  return {
    tag, kids, attrs, listeners, props, hidden: true, textContent: '',
    style: { setProperty(k, v) { props[k] = v; } },
    classList: { add: (c) => classes.add(c), contains: (c) => classes.has(c) },
    prepend(c) { kids.unshift(c); },
    addEventListener(type, fn) { listeners[type] = fn; },
    querySelector(sel) { return sel === 'img' ? kids.find((k) => k.tag === 'img') || null : null; },
  };
}

function loadSlider(lang) {
  const before = fakeNode();
  const after = fakeNode();
  const input = fakeNode('input');
  input.value = '50';
  const ba = fakeNode();
  ba.querySelector = (sel) => ({ '.layer.before': before, '.layer.after': after, input }[sel] || null);
  const caption = fakeNode('p');
  const document = {
    documentElement: { dataset: {}, lang: 'ko' },
    querySelector: (sel) => (sel === '.ba' ? ba : null), querySelectorAll: () => [], addEventListener() {},
    getElementById: (id) => (id === 'ba-caption' ? caption : null),
    createElement: (tag) => fakeNode(tag),
  };
  const ctx = vm.createContext({
    document, location: { hostname: 'shop.example' }, navigator: { language: lang },
    localStorage: { getItem: () => null, setItem() {} }, matchMedia: () => ({ matches: true }),
    fetch: () => Promise.reject(new Error('offline')), Intl, URL, URLSearchParams,
  });
  vm.runInContext(read(site, 'assets/site.js'), ctx);
  return { ba, before, after, input, caption, run: (code) => vm.runInContext(code, ctx) };
}

const PAIR = {
  pairs: [{ id: 'p1', before_image: `/v1/files/${'a'.repeat(32)}.jpg`, after_image: `/v1/files/${'b'.repeat(32)}.webp`, width: 1600, height: 900,
    caption: { ko: '거실 청소 전후', en: 'Living room' } }],
};

test('the slider markup is a labelled native range over the two layers, with tags that survive a language change', () => {
  const html = read(site, 'index.html');
  const ba = /<div class="ba reveal">([\s\S]*?)<\/div>\s*<p class="ba-caption" id="ba-caption" hidden><\/p>/.exec(html);
  assert.ok(ba, 'slider block and its caption line');
  assert.match(ba[1], /<div class="layer before"><span class="tag" data-t="ba_before">청소 전<\/span><\/div>/);
  assert.match(ba[1], /<div class="layer after"><span class="tag" data-t="ba_after">청소 후<\/span><\/div>/);
  assert.match(ba[1], /<input type="range" min="0" max="100" value="50" step="1" aria-label="[^"]+">/);
  assert.match(read(site, 'assets/site.css'), /\.ba:focus-within \{ outline:/, 'the hidden range input still shows keyboard focus');
});

test('moving the slider (drag, touch or arrow keys) moves the split', () => {
  const s = loadSlider('ko');
  s.run('beforeAfter()');
  assert.equal(s.ba.props['--split'], '50%');
  s.input.value = '30';
  s.input.listeners.input();
  assert.equal(s.ba.props['--split'], '30%');
});

test('a shown pair puts both real photos in, lazy loaded, with alt texts and the caption', () => {
  const s = loadSlider('ko');
  s.run(`showcase = pickShowcase(${JSON.stringify(PAIR)}); renderShowcase()`);
  const [b] = s.before.kids;
  const [a] = s.after.kids;
  assert.equal(b.src, PAIR.pairs[0].before_image);
  assert.equal(a.src, PAIR.pairs[0].after_image);
  for (const img of [a, b]) {
    assert.equal(img.loading, 'lazy');
    assert.equal(img.width, 1600);
    assert.equal(img.height, 900);
  }
  assert.equal(b.alt, '거실 청소 전후 · 청소 전');
  assert.equal(a.alt, '거실 청소 전후 · 청소 후');
  assert.ok(s.ba.classList.contains('photos'));
  assert.equal(s.caption.textContent, '거실 청소 전후');
  assert.equal(s.caption.hidden, false);
  s.run('lang = "en"; renderShowcase()');
  assert.equal(s.before.kids.length, 1, 'a language change keeps the same photo');
  assert.equal(b.alt, 'Living room · Before');
});

test('with no pair (or a path that is not one of our files) the drawn placeholder stays', () => {
  const s = loadSlider('ko');
  s.run('showcase = pickShowcase({ pairs: [] }); renderShowcase()');
  assert.equal(s.before.kids.length, 0);
  assert.equal(s.ba.classList.contains('photos'), false);
  const odd = { pairs: [{ ...PAIR.pairs[0], before_image: 'https://elsewhere.example/x.jpg' }] };
  assert.equal(s.run(`pickShowcase(${JSON.stringify(odd)})`), null);
  assert.equal(s.run('pickShowcase(null)'), null);
});
