// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// The price grid on the home page: every catalogue service gets a name, art and the same "from" price the app shows.
// Run:  node --test website/tests/site.test.mjs   (no dependencies). Caddy answers /tests/* with 404, so nothing here is served.
import assert from 'node:assert/strict';
import { readFileSync, existsSync, readdirSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

const site = new URL('../', import.meta.url);
const repo = new URL('../../', import.meta.url);
const read = (base, path) => readFileSync(new URL(path, base), 'utf8');

// The launch catalogue as GET /v1/services sends it (backend/crates/domain/src/catalog.rs default_catalog).
const unit = (price) => ({ label_key: 'x', minutes: 60, price });
const counts = (prices) => ({ type: 'counts', units: prices.map(unit), max_each: null, multi_discount_bps: 1000 });
const CATALOG = [
  { code: 'studio', pricing: { type: 'fixed', price: 45000, minutes: 120 } },
  { code: 'kitchen', pricing: { type: 'fixed', price: 45000, minutes: 120 } },
  { code: 'bathroom', pricing: { type: 'unit', units: [39000, 52000, 69000, 84000].map(unit) } },
  { code: 'mattress', pricing: counts([59000]) },
  { code: 'aircon', pricing: counts([79000, 119000, 179000, 139000]) },
  { code: 'sofa', pricing: counts([59000, 79000, 99000, 119000]) },
  { code: 'move_out', pricing: { type: 'quote' } },
  { code: 'move_in', pricing: { type: 'quote' } },
  { code: 'whole_home', pricing: { type: 'quote' } },
  { code: 'window', pricing: counts([9000, 15000]) },
  { code: 'disinfection', pricing: counts([80000, 90000, 100000, 300000]) },
];
// Card texts as the console holds them (content.name / content.desc), from the migrations that moved them out of the website.
const TEXTS = Object.fromEntries(['9913_service_texts', '9928_quote_service_texts'].flatMap((m) => [...read(repo, `backend/migrations/${m}.sql`).matchAll(/\('([a-z_]+)', '(\{[^']*\})', '(\{[^']*\})'\)/g)])
  .map(([, code, name, desc]) => [code, { name: JSON.parse(name), desc: JSON.parse(desc) }]));
for (const s of CATALOG) if (TEXTS[s.code]) s.content = TEXTS[s.code];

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

function loadSite(lang, browser = 'en-US') {
  const grid = fakeElement();
  const document = {
    documentElement: { dataset: {}, lang: 'ko' },
    querySelector: () => null, querySelectorAll: () => [], addEventListener() {},
    getElementById: (id) => (id === 'services-grid' ? grid : null),
    createElement: () => fakeElement(),
  };
  const ctx = vm.createContext({
    document, location: { hostname: 'shop.example' }, navigator: { language: browser },
    localStorage: { getItem: (k) => (k === 'site.lang' ? lang : null), setItem() {} }, matchMedia: () => ({ matches: true }),
    fetch: () => Promise.reject(new Error('offline')), Intl, URL, URLSearchParams,
  });
  vm.runInContext(read(site, 'assets/site.js'), ctx);
  return { grid, ctx, run: (code) => vm.runInContext(code, ctx) };
}

test('fromPrice matches the app: fixed price, cheapest unit or counts option, none for a quote', () => {
  const { ctx, run } = loadSite('ko');
  ctx.catalog = CATALOG;
  const prices = Object.fromEntries(run('catalog.map((s) => [s.code, fromPrice(s)])'));
  assert.deepEqual(prices, {
    studio: 45000, kitchen: 45000, bathroom: 39000, mattress: 59000, aircon: 79000, sofa: 59000,
    move_out: null, move_in: null, whole_home: null, window: 9000, disinfection: 80000,
  });
  assert.equal(run("fromPrice({ code: 'x', pricing: { type: 'counts', units: [] } })"), null);
  assert.equal(run("fromPrice({ code: 'x' })"), null);
});

test('opens in Korean on an English browser until the visitor picks a language, then keeps it', () => {
  assert.equal(loadSite(null, 'en-US').run('lang'), 'ko');
  assert.equal(loadSite(null, 'ja-JP').run('lang'), 'ko');
  assert.equal(loadSite('en', 'ko-KR').run('lang'), 'en');
  assert.equal(loadSite('ko', 'en-US').run('lang'), 'ko');
  assert.equal(loadSite('fr').run('lang'), 'en', 'a language archived after it was picked reads English');
});

test('the header picker switches the page to English, sets <html lang> and remembers the choice', () => {
  const { ctx, run } = loadSite(null);
  const kept = {};
  ctx.localStorage = { getItem: (k) => kept[k] ?? null, setItem: (k, v) => { kept[k] = v; } };
  let onChange;
  const sel = { value: '', append() {}, addEventListener: (ev, fn) => { if (ev === 'change') onChange = fn; } };
  ctx.document.getElementById = (id) => (id === 'lang' ? sel : null);
  run('langPicker()');
  assert.equal(sel.value, 'ko');
  sel.value = 'en';
  onChange();
  assert.equal(run('lang'), 'en');
  assert.equal(kept['site.lang'], 'en');
  assert.equal(ctx.document.documentElement.lang, 'en');
  assert.equal(run('pickLang()'), 'en', 'the next visit opens in English');
});

test('every Korean line on the site has an English one, written in English', () => {
  const { run } = loadSite('ko');
  // Price card names and descriptions come from the console with their own Korean and English fields.
  const copy = JSON.parse(run('JSON.stringify(COPY)'));
  const flat = (o, pre = '') =>
    Object.entries(o).flatMap(([k, v]) => (typeof v === 'object' ? flat(v, `${pre}${k}.`) : [[`${pre}${k}`, v]]));
  for (const [name, table] of Object.entries({ copy, web_copy: JSON.parse(read(site, 'assets/web_copy.json')) })) {
    const en = Object.fromEntries(flat(table.en));
    const missing = flat(table.ko).filter(([k, v]) => String(v).trim() && (!String(en[k] ?? '').trim() || /[가-힣]/.test(en[k])));
    assert.deepEqual(missing.map(([k]) => k), [], `${name}: Korean lines with no English`);
  }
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
    assert.equal(grid.children.length, CATALOG.length);
    grid.children.forEach((card, i) => {
      const { code } = CATALOG[i];
      const name = card.querySelector('h3').textContent;
      assert.ok(name && name !== code, `${code}: shows "${name}"`);
      assert.ok(TEXTS[code], `${code}: no card text in a migration`);
      assert.ok(card.querySelector('.price').textContent, `${code}: no price line`);
      assert.ok(!card.children.some((c) => c.className === 'no-extra'), `${code}: no charge note`);
      const src = card.querySelector('img').attrs.src;
      assert.equal(src, run(`art(${JSON.stringify(CATALOG[i])})`));
      if (code !== 'whole_home') assert.notEqual(src, '/assets/icons3d/svc_whole_home.webp', `${code}: generic art`);
      assert.ok(existsSync(new URL(`.${src}`, site)), `${code}: ${src} missing`);
    });
  });
}

test('a service without a console name gets a plain label and the generic art, never its code', () => {
  const { grid, ctx, run } = loadSite('ko');
  ctx.catalog = [{ code: 'balcony_x', pricing: counts([12000]) }];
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
  assert.equal(grid.children[0].querySelector('.price').textContent, '₩30,000 ');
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

test('the page carries the server-rendered cards, and both servers draw them with the same tints, art and price wording', () => {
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
    assert.ok(src.includes('<small>부터</small>') && src.includes('"방문 견적"') && src.includes('"청소 서비스"'), `${path}: from, quote or generic name`);
    assert.ok(!src.includes('<p class=\\"no-extra\\">') && !src.includes('결제 후 추가 금액'), `${path}: no charge note`);
    for (const cls of ['card reveal in', 'shine', 'glyph', 'icon3d', 'price']) assert.ok(src.includes(cls), `${path}: ${cls}`);
  }
});

test('an icon the office uploaded in the console shows on the service card; other links are ignored', () => {
  const { grid, ctx, run } = loadSite('ko');
  const icon = 'https://api.test/v1/files/0123456789abcdef0123456789abcdef.png';
  ctx.catalog = [{ code: 'kitchen', pricing: counts([12000]), content: { icon } }];
  run('services = catalog; renderServices()');
  assert.equal(grid.children[0].querySelector('img').attrs.src, icon);
  assert.equal(run(`art(${JSON.stringify({ code: 'kitchen', content: { icon } })})`), icon);
  assert.equal(run("art({ code: 'kitchen', content: { icon: 'javascript:alert(1)' } })"), '/assets/icons3d/svc_kitchen.webp');
  assert.equal(run("art({ code: 'kitchen', content: { icon: 'svc_move' } })"), '/assets/icons3d/svc_move.webp', 'a bundled picture the site has');
  assert.equal(run("art({ code: 'kitchen', content: { icon: 'scope_dishes' } })"), '/assets/icons3d/svc_kitchen.webp', 'one the site lacks');
  assert.equal(run("art({ code: 'kitchen', content: { icon: '../x' } })"), '/assets/icons3d/svc_kitchen.webp');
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

test('the home page names what people search for, links every service page and points to its English twin', () => {
  const page = read(site, 'index.html');
  const title = page.match(/<title>([^<]*)<\/title>/)[1];
  for (const word of ['입주청소', '이사청소', '아파트 청소', '홈클리닝']) assert.ok(title.includes(word), `title lacks ${word}`);
  const words = ['아파트 청소', '원룸 청소', '입주청소', '이사청소', '거주청소', '에어컨 청소', '매트리스 청소', '소파 청소', '방역', '청소업체', '홈클리닝',
    '입주청소 가격', '이사청소 비용', '에어컨 청소 비용', '아파트 입주청소', '집청소 업체', '청소대행'];
  const intro = page.match(/<p data-t="kw_intro">([^<]*)<\/p>/)[1];
  for (const word of words) assert.ok(intro.includes(word), `intro lacks ${word}`);
  // Natural text, not a keyword list: no phrase more than twice, and sentences rather than commas.
  for (const word of ['입주청소 가격', '이사청소 비용', '청소대행', '집청소 업체']) assert.ok(intro.split(word).length - 1 <= 2, `${word} repeated`);
  const enIntro = loadSite('en').run('COPY.en.kw_intro');
  for (const word of ['Apartment cleaning in Korea', 'move-in cleaning', 'aircon cleaning']) assert.ok(enIntro.includes(word), `English intro lacks ${word}`);
  assert.match(page, /<ul class="kw-links">\{\{httpInclude "\/v1\/public\/seller-info\?field=seo_links"\}\}<\/ul>/);
  for (const [lang, path] of [['ko', '/'], ['en', '/en/'], ['x-default', '/']]) {
    assert.ok(page.includes(`<link rel="alternate" hreflang="${lang}" href="{{httpInclude "/v1/public/seller-info?field=base_url"}}${path}">`), lang);
  }
  // The consultation flow: no Toss-era promise of a final price or a one-minute booking, in the page or its copy.
  for (const text of [page, read(site, 'assets/site.js')]) {
    for (const bad of ['1분', '추가 금액이 발생하지 않', 'book in a minute', 'One minute to book']) assert.ok(!text.includes(bad), bad);
  }
  const { run } = loadSite('ko');
  assert.equal(run('COPY.ko.kw_intro'), intro, 'the Korean copy table carries the same intro');
});

test('every page that takes the 대표색 also takes the 버튼 채움 and its label, and buttons paint with them', () => {
  const pages = readdirSync(site).filter((f) => f.endsWith('.html'));
  let checked = 0;
  for (const page of pages) {
    const html = read(site, page);
    if (!html.includes('field=primary_color')) continue;
    assert.match(html, /--fill: \{\{httpInclude "\/v1\/public\/seller-info\?field=fill_color"\}\};/, page);
    assert.match(html, /--on-fill: \{\{httpInclude "\/v1\/public\/seller-info\?field=fill_label"\}\};/, page);
    checked += 1;
  }
  assert.ok(checked >= 9, `pages checked: ${checked}`);
  const css = read(site, 'assets/site.css');
  assert.match(css, /--fill: var\(--brand\);/);
  assert.match(css, /\.btn-primary \{ background: linear-gradient\(135deg, var\(--fill\), var\(--fill-deep\)\); color: var\(--on-fill\);/);
  assert.match(read(site, 'assets/intake.css'), /\.primary \{ width: 100%; background: var\(--fill\); color: var\(--on-fill\);/);
});
