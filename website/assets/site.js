// Website behaviour: language, theme, store links + prices from the API, card tilt,
// before/after slider, scroll reveal. No framework, no build step.
const API = location.hostname === 'localhost' || location.hostname === '127.0.0.1' ? 'http://127.0.0.1:8080' : '';

// i18n-archive: extra languages archived in archive/i18n-extra-languages (see README to restore)
const LANGS = { ko: '한국어', en: 'English' };

const COPY = {
  ko: {
    proof_title: '{brand} 이야기', proof_homes: '이번 달 {n}집을 청소했어요', proof_rating: '평균 평점 {r}점 · 후기 {n}개',
    nav_services: '서비스', nav_how: '이용 방법', nav_faq: '자주 묻는 질문', nav_partner: '파트너 지원',
    eyebrow: '오늘 예약하면 내일 방문', h1a: '집안일은 맡기고,', h1b: '반짝이는 하루를.',
    lead: '검증된 청소 전문가가 아파트 청소부터 입주청소·이사청소까지. 상담으로 집 상태를 확인하고 금액과 방문 일정을 안내해 드려요.',
    kw_title: '아파트 청소부터 입주청소·이사청소까지',
    kw_intro: '아파트 청소, 원룸 청소, 입주청소, 이사청소, 거주청소, 에어컨 청소, 매트리스 청소, 소파 청소, 방역까지 집 청소가 필요할 때 상담으로 시작하세요. 담당자가 집 상태를 확인하고 금액과 방문 일정을 안내해 드려요. 믿을 수 있는 청소업체를 찾는다면 홈클리닝 상담 예약으로 간편하게 맡기세요. 입주청소 가격이나 이사청소 비용, 에어컨 청소 비용이 궁금하면 아래 서비스 페이지에서 시작 가격을 먼저 보고, 상담에서 우리 집에 맞는 금액을 안내받으세요. 아파트 입주청소부터 원룸 청소, 매트리스·소파 청소까지 집청소 업체를 따로 찾지 않아도 한 곳에서 청소대행을 맡길 수 있어요.',
    cta_book: '앱으로 예약하기', cta_prices: '가격 보기', chip_a: '✨ 검증된 전문가', chip_b: '💳 간편 결제',
    svc_title: '필요한 청소만, 투명한 가격으로', svc_sub: '아래 가격은 실시간으로 반영돼요.', from: '부터', quote: '방문 견적',
    how_title: '상담으로 시작하는 예약', how_1t: '상담 요청', how_1: '필요한 청소와 원하는 날짜를 골라 상담을 요청해요.',
    how_2t: '집 상태 확인', how_2: '담당자가 채팅이나 전화로 집 크기와 상태, 일정을 확인해요.', how_3t: '금액 안내 · 결제', how_3: '금액과 방문 시간을 안내받고 결제하면 예약이 확정돼요.',
    how_4t: '방문 · 완료', how_4: '전문가가 방문해 청소하고, 전후 사진으로 확인해요.',
    ba_title: '차이를 직접 밀어서 확인하세요', ba_before: '청소 전', ba_after: '청소 후',
    trust_title: '믿고 맡길 수 있는 이유', t1t: '신원 확인된 전문가', t1: '모든 파트너는 본인 인증과 심사를 거쳐요.',
    t2t: '방문 2일 전까지 무료 취소', t2: '일정이 바뀌어도 부담 없이.', t3t: '전후 사진 리포트', t3: '작업이 끝나면 사진으로 꼼꼼히 확인해요.',
    faq_title: '자주 묻는 질문',
    q1: '취소는 언제까지 무료인가요?', a1: '방문 2일 전까지는 전액 환불돼요.',
    q2: '어떤 결제 수단을 쓸 수 있나요?', a2: '신용·체크카드, 카카오페이, 네이버페이, 토스페이, 페이코, 삼성페이, 애플페이, 계좌이체, 가상계좌, 휴대폰 결제를 지원해요.',
    q3: '이사 청소 견적은 어떻게 받나요?', a3: '앱에서 집 정보를 입력하면 전문가 견적을 받아보고 마음에 드는 견적을 선택할 수 있어요.',
    q4: '청소 도구는 따로 준비해야 하나요?', a4: '전문가가 전용 장비와 세제를 가져와요.',
    band_title: '지금 앱을 내려받고 첫 예약 쿠폰을 받으세요', band_sub: '가입하면 바로 쓸 수 있는 쿠폰을 드려요.',
    partner_title: '청소 전문가로 함께해요', partner_sub: '원하는 지역과 시간에 일하고, 매주 수요일 정산받으세요.',
    f_privacy: '개인정보처리방침', f_terms: '이용약관', f_delete: '계정 삭제 안내', f_support: '고객센터', c_bizcheck: '사업자정보확인',
    dl_eyebrow: '첫 예약 혜택', dl_web: '앱 없이 웹에서 바로 예약', dl_qr: '휴대폰 카메라로 스캔하면 앱을 받을 수 있어요',
    dl_ticket_k: 'WELCOME', dl_ticket: '첫 예약 쿠폰', as_small: '다운로드하기', as_label: 'App Store에서 다운로드',
    gp_small: '다운로드하기', gp_label: 'Google Play에서 받기', svc_generic: '청소 서비스',
    nf_title: '페이지를 찾을 수 없어요', nf_body: '주소가 바뀌었거나 없어진 페이지예요. 홈에서 원하는 서비스를 찾아보세요.', nf_home: '홈으로 가기',
  },
  en: {
    proof_title: '{brand} in numbers', proof_homes: '{n} homes cleaned this month', proof_rating: 'Average {r} stars · {n} reviews',
    nav_services: 'Services', nav_how: 'How it works', nav_faq: 'FAQ', nav_partner: 'Become a pro',
    eyebrow: 'Book today, cleaned tomorrow', h1a: 'Hand over the chores,', h1b: 'keep the sparkle.',
    lead: 'Verified cleaning pros for apartment cleaning, move-in and move-out cleaning. We check your home in a consultation, then confirm the price and visit time.',
    kw_title: 'From apartment cleaning to move-in and move-out cleaning',
    kw_intro: 'Apartment cleaning, studio cleaning, move-in and move-out cleaning, regular home cleaning, air conditioner, mattress and sofa cleaning, and disinfection: start with a consultation. We check your home and tell you the price and visit time. Looking for a cleaning company you can trust? Book a home cleaning consultation. Wondering about move-in cleaning prices or aircon cleaning costs? Open a service below to see its starting price, then get the price for your home in the consultation. Apartment cleaning in Korea, from move-in cleaning to studio, mattress and sofa cleaning, all in one place.',
    cta_book: 'Book in the app', cta_prices: 'See prices', chip_a: '✨ Verified pros', chip_b: '💳 Easy payment',
    svc_title: 'Only the cleaning you need, clear prices', svc_sub: 'Prices below are live.', from: 'from', quote: 'On-site quote',
    how_title: 'Booking starts with a consultation', how_1t: 'Ask for a consultation', how_1: 'Pick the cleaning you need and a date.',
    how_2t: 'We check your home', how_2: 'By chat or phone we confirm the size, state and schedule.', how_3t: 'Price and payment', how_3: 'You get the price and visit time; paying confirms the booking.',
    how_4t: 'Visit & done', how_4: 'A pro cleans and you check the before/after photos.',
    ba_title: 'Slide to see the difference', ba_before: 'Before', ba_after: 'After',
    trust_title: 'Why people trust us', t1t: 'ID-verified pros', t1: 'Every partner passes identity checks and review.',
    t2t: 'Free cancellation up to 2 days before', t2: 'Plans change. No stress.', t3t: 'Before & after report', t3: 'Photos of every finished job.',
    faq_title: 'Frequently asked questions',
    q1: 'Until when can I cancel for free?', a1: 'Full refund up to 2 days before the visit.',
    q2: 'How can I pay?', a2: 'Credit/debit card, KakaoPay, Naver Pay, Toss Pay, PAYCO, Samsung Pay, Apple Pay, bank transfer, virtual account and phone billing.',
    q3: 'How do move-in quotes work?', a3: 'Describe your home in the app, receive quotes from pros and pick the one you like.',
    q4: 'Do I need to prepare supplies?', a4: 'No. Pros bring their own equipment and detergents.',
    band_title: 'Get the app and your first-booking coupons', band_sub: 'Coupons are ready the moment you sign up.',
    partner_title: 'Work with us as a cleaning pro', partner_sub: 'Choose your areas and hours; get paid every Wednesday.',
    f_privacy: 'Privacy policy', f_terms: 'Terms of service', f_delete: 'Delete your account', f_support: 'Support', c_bizcheck: 'Verify business registration',
    dl_eyebrow: 'First-booking perk', dl_web: 'Book on the web, no app needed', dl_qr: 'Scan with your phone camera to get the app',
    dl_ticket_k: 'WELCOME', dl_ticket: 'First-booking coupon', as_small: 'Download on the', as_label: 'Download on the App Store',
    gp_small: 'GET IT ON', gp_label: 'Get it on Google Play', svc_generic: 'Cleaning service',
    nf_title: 'Page not found', nf_body: 'This page has moved or no longer exists. Find the service you need from the home page.', nf_home: 'Go to home',
  },
};

// The price cards come from the console: which services, their order, title, description, icon and prices. The server
// renders the same cards into the page (PriceGrid.java, price_grid.rs) for visitors without JavaScript and for crawlers;
// this redraws them in the visitor's language. Tile tints per service (recognition); the 3D art itself is palette-coloured.
const HUES = { studio: '#1E9EBA', kitchen: '#FF7A59', bathroom: '#19C39A', mattress: '#8B5CF6', aircon: '#0EA5E9', sofa: '#E11D74', move_out: '#F59E0B', move_in: '#10B981', whole_home: '#3B82F6', window: '#06B6D4', disinfection: '#65A30D' };
// Services that share one art (else svc_<code>).
const ART = { move_in: 'svc_move', move_out: 'svc_move' };
// Art that ships in /assets/icons3d/ (ids follow the app's Icon3D ids).
const ICONS = new Set(['svc_aircon', 'svc_bathroom', 'svc_disinfection', 'svc_kitchen', 'svc_mattress', 'svc_move', 'svc_sofa', 'svc_studio', 'svc_whole_home', 'svc_window']);
// The console's icon: uploaded art (an https or same-origin address; a stored /files/ path is served under /v1) or a
// bundled key with or without its svc_ prefix, given as a string or as {url} / {key}. Else the service's own art, else the house.
function art(s) {
  const raw = s.icon || s.content?.icon;
  const v = raw && typeof raw === 'object' ? (raw.url ?? raw.key) : raw;
  if (typeof v === 'string' && v.trim()) {
    const t = v.trim();
    if (t.startsWith('/files/')) return `/v1${t}`;
    if (t.startsWith('https://') || (t.startsWith('/') && !t.startsWith('//'))) return t;
    if (/^[a-z][a-z0-9_]{1,39}$/.test(t)) {
      if (ICONS.has(t)) return `/assets/icons3d/${t}.webp`;
      if (ICONS.has(`svc_${t}`)) return `/assets/icons3d/svc_${t}.webp`;
    }
  }
  return `/assets/icons3d/${ART[s.code] || (ICONS.has(`svc_${s.code}`) ? `svc_${s.code}` : 'svc_whole_home')}.webp`;
}
// A console text: a plain string or {ko, en}; the visitor's language first, then Korean.
function localized(v) {
  if (typeof v === 'string') return v.trim();
  if (v && typeof v === 'object') for (const k of [lang, 'ko', 'en']) if (typeof v[k] === 'string') return v[k].trim();
  return '';
}

const store = { get(k) { try { return localStorage.getItem(k); } catch { return null; } }, set(k, v) { try { localStorage.setItem(k, v); } catch { /* private mode */ } } };

// Korean until the visitor picks English in the header (whatever the browser language is); the choice is remembered.
function pickLang(saved = store.get('site.lang')) {
  if (saved) return LANGS[saved] ? saved : 'en';
  return 'ko';
}

let lang = pickLang();
let services = [];
let webCopy = {};
function applyWebCopy() {
  const per = webCopy[lang] || webCopy.en || {};
  document.querySelectorAll("[data-web-t]").forEach((el) => { if (per[el.dataset.webT]) el.textContent = per[el.dataset.webT]; });
}
fetch("/assets/web_copy.json").then((r) => r.json()).then((j) => { webCopy = j; applyWebCopy(); }).catch(() => {});
const text = (k) => (COPY[lang] && COPY[lang][k]) || COPY.en[k] || COPY.ko[k] || '';
// The server writes the business name into the page (Caddy include); English uses name_en once /v1/brand answers.
const serverName = (document.querySelector('[data-brand-name]')?.textContent || '').trim();
let profile = null;
const brandName = () => (lang === 'en' && profile?.name_en) || profile?.name || serverName;
const won = (n) => new Intl.NumberFormat(lang === 'ko' ? 'ko-KR' : lang, { style: 'currency', currency: 'KRW', maximumFractionDigits: 0 }).format(n);

function applyCopy() {
  document.documentElement.lang = lang;
  document.querySelectorAll('[data-t]').forEach((el) => { el.textContent = text(el.dataset.t).replace('{brand}', brandName()); });
  document.querySelectorAll('[data-brand-name]').forEach((el) => { el.textContent = brandName(); });
  document.querySelectorAll('[data-t-label]').forEach((el) => { el.setAttribute('aria-label', text(el.dataset.tLabel)); });
  document.querySelectorAll('img[data-lang-src]').forEach((el) => { el.src = el.dataset.langSrc.replace('{lang}', lang); });
  renderServices();
  renderProof();
  renderShowcase();
  applyWebCopy();
  setTheme('light'); // DODA: white theme only
}

// Real numbers from /v1/public/proof. The API nulls any count that is too small to persuade; a null hides its line.
let proof = null;
function renderProof() {
  const section = document.getElementById('proof');
  if (!section || !proof) return;
  const { homes_this_month: homes, rating, review_count: count, reviews = [] } = proof;
  if (homes == null && rating == null && reviews.length === 0) return;
  document.getElementById('proof-homes').textContent = homes == null ? '' : text('proof_homes').replace('{n}', homes);
  document.getElementById('proof-rating').textContent = rating == null || count == null ? '' : text('proof_rating').replace('{r}', rating.toFixed(1)).replace('{n}', count);
  const list = document.getElementById('proof-reviews');
  list.replaceChildren(...reviews.map((r) => { const li = document.createElement('li'); li.textContent = `★${r.rating} ${r.body} — ${r.name}`; return li; }));
  section.hidden = false;
}

// The app's "from" price (Service.fromPrice in app/packages/core/lib/src/models.dart): a fixed price, or the cheapest option of a unit or counts service.
function fromPrice(s) {
  const p = s.pricing || {};
  if (p.type === 'fixed') return p.price ?? null;
  if ((p.type === 'unit' || p.type === 'counts') && p.units && p.units.length) return Math.min(...p.units.map((u) => u.price));
  return null;
}

function renderServices() {
  const grid = document.getElementById('services-grid');
  if (!grid) return;
  // Until /v1/services answers, the server's cards stay as they are.
  if (!services.length) return;
  grid.innerHTML = '';
  for (const s of services) {
    const c = s.content || {};
    const price = fromPrice(s);
    const card = document.createElement('article');
    card.className = 'card reveal in';
    card.style.setProperty('--hue', HUES[s.code] || 'var(--brand)');
    card.innerHTML = `<div class="shine"></div>
      <div class="glyph" aria-hidden="true"><img class="icon3d" src="" alt="" width="72" height="72" loading="lazy" decoding="async"></div>
      <h3></h3><p></p><div class="price"></div>`;
    card.querySelector('img').setAttribute('src', art(s));
    card.querySelector('h3').textContent = localized(c.name) || text('svc_generic');
    card.querySelector('p').textContent = localized(c.desc ?? c.description);
    const priceEl = card.querySelector('.price');
    if (price != null) {
      priceEl.textContent = won(price) + ' ';
      const small = document.createElement('small');
      small.textContent = text('from');
      priceEl.append(small);
    } else if (s.pricing && s.pricing.type) {
      priceEl.textContent = text('quote');
    }
    tilt(card);
    grid.append(card);
  }
}

function tilt(el) {
  if (matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  el.addEventListener('pointermove', (e) => {
    const r = el.getBoundingClientRect();
    const x = (e.clientX - r.left) / r.width, y = (e.clientY - r.top) / r.height;
    el.style.transform = `perspective(900px) rotateX(${(0.5 - y) * 12}deg) rotateY(${(x - 0.5) * 14}deg) translateZ(6px)`;
    el.style.setProperty('--mx', `${x * 100}%`);
    el.style.setProperty('--my', `${y * 100}%`);
  });
  el.addEventListener('pointerleave', () => { el.style.transform = ''; });
}

function setTheme(t) {
  document.documentElement.dataset.theme = t;
  store.set('site.theme', t);
  const b = document.getElementById('theme');
  if (!b) return;
  // The emoji is decoration; the accessible name follows the page language (the button's lang is not English).
  const ko = (document.documentElement.lang || 'ko').startsWith('ko');
  const next = t === 'light' ? (ko ? '어두운 화면으로 보기' : 'Switch to dark theme') : (ko ? '밝은 화면으로 보기' : 'Switch to light theme');
  b.innerHTML = `<span aria-hidden="true">${t === 'light' ? '🌙' : '☀️'}</span>`;
  b.setAttribute('aria-label', next);
  b.title = next;
}

async function getJson(path) {
  const r = await fetch(API + path, { headers: { Accept: 'application/json' } });
  if (!r.ok) throw new Error(String(r.status));
  return r.json();
}

// Name, colour and logo are already in the served HTML; only links and the English name come from here.
function applyBrand(b) {
  if (!b) return;
  profile = b;
  // A store badge shows only once the console has its link (https only, as the server pages take it).
  const stores = ['app_store_url', 'play_store_url'].filter((key) => String(b[key] || '').startsWith('https://'));
  for (const key of stores) document.querySelectorAll(`[data-link="${key}"]`).forEach((a) => { a.href = b[key]; a.hidden = false; });
  if (stores.length) storesShown(b);
  // Chat buttons (Kakao channel, Naver Talk Talk) appear only once the owner has configured them.
  for (const key of ['kakao_channel_url', 'naver_talk_url']) {
    if (b[key]) document.querySelectorAll(`[data-link="${key}"]`).forEach((a) => { a.href = b[key]; a.hidden = false; });
  }
}

// The scan code on wide screens points to /?download; a phone that lands there goes straight to its store.
function storesShown(b) {
  document.querySelector('.dl')?.classList.add('has-store');
  if (new URLSearchParams(location.search).has('download')) {
    const ua = navigator.userAgent || '';
    const to = /iPhone|iPad|iPod/.test(ua) ? b.app_store_url : /Android/.test(ua) ? b.play_store_url : '';
    if (String(to || '').startsWith('https://')) location.replace(to);
    else document.getElementById('download')?.scrollIntoView();
  }
  const box = document.getElementById('dl-qr');
  if (!box || !matchMedia('(min-width: 900px)').matches) return;
  import('./qr.js').then(({ qrSvg }) => { box.innerHTML = qrSvg(`${location.origin}/?download`); }).catch(() => { /* the badges are enough */ });
}

// Real photos of one home, dusty and clean, from the console (GET /v1/public/showcase); several shown pairs = one per
// visit. Until one is shown the drawn placeholder stays (and crawlers without scripts always see it).
let showcase = null;
const SHOWCASE_PATH = /^\/v1\/files\/[0-9a-f]{32}\.(jpg|png|webp)$/;
function pickShowcase(body) {
  const pairs = (Array.isArray(body?.pairs) ? body.pairs : []).filter((p) => SHOWCASE_PATH.test(p.before_image) && SHOWCASE_PATH.test(p.after_image));
  return pairs.length ? pairs[Math.floor(Math.random() * pairs.length)] : null;
}
function renderShowcase() {
  const ba = document.querySelector('.ba');
  if (!ba || !showcase) return;
  const cap = showcase.caption?.[lang] || showcase.caption?.ko || '';
  for (const side of ['before', 'after']) {
    const layer = ba.querySelector(`.layer.${side}`);
    let img = layer.querySelector('img');
    if (!img) {
      img = document.createElement('img');
      img.loading = 'lazy';
      img.decoding = 'async';
      img.width = showcase.width;
      img.height = showcase.height;
      img.src = API + showcase[`${side}_image`];
      layer.prepend(img);
    }
    img.alt = cap ? `${cap} · ${text(`ba_${side}`)}` : text(`ba_${side}`);
  }
  ba.classList.add('photos');
  const caption = document.getElementById('ba-caption');
  if (caption) { caption.textContent = cap; caption.hidden = !cap; }
}

function beforeAfter() {
  const ba = document.querySelector('.ba');
  if (!ba) return;
  const input = ba.querySelector('input');
  const set = () => ba.style.setProperty('--split', `${input.value}%`);
  input.addEventListener('input', set);
  set();
}

function reveal() {
  const io = new IntersectionObserver((es) => es.forEach((e) => { if (e.isIntersecting) { e.target.classList.add('in'); io.unobserve(e.target); } }), { threshold: 0.12 });
  document.querySelectorAll('.reveal').forEach((el) => io.observe(el));
}

function langPicker() {
  const sel = document.getElementById('lang');
  if (!sel) return;
  for (const [code, label] of Object.entries(LANGS)) {
    const o = document.createElement('option');
    o.value = code; o.textContent = label;
    sel.append(o);
  }
  sel.value = lang;
  sel.addEventListener('change', () => { lang = sel.value; store.set('site.lang', lang); applyCopy(); });
}

// The 3D hero (three.js) loads only where it is cheap enough and motion is welcome; everywhere else the CSS illustration stays.
// It starts after the page has loaded and the browser is idle, so it never delays first paint or the price grid.
function loadHeroIfCapable() {
  if (!document.getElementById('hero-3d') || matchMedia('(prefers-reduced-motion: reduce)').matches) return;
  if ((navigator.hardwareConcurrency || 4) < 4 || (navigator.deviceMemory || 4) < 4 || navigator.connection?.saveData) return;
  const go = () => import('./hero3d.js').catch(() => { /* CSS illustration remains */ });
  const idle = () => (window.requestIdleCallback ? requestIdleCallback(go, { timeout: 3000 }) : setTimeout(go, 1));
  if (document.readyState === 'complete') idle(); else addEventListener('load', idle, { once: true });
}

// First-touch campaign params, kept for this tab only (sessionStorage: no cookie, nothing shared).
// Appended to /app/ links so the booking app can read them on signup.
const ATTR_KEYS = ['utm_source', 'utm_medium', 'utm_campaign', 'utm_content', 'utm_term', 'ref'];
function captureAttribution() {
  try {
    const saved = JSON.parse(sessionStorage.getItem('mk.attr') || 'null');
    if (saved) return saved;
    const q = new URLSearchParams(location.search);
    const found = Object.fromEntries(ATTR_KEYS.filter((k) => q.get(k)).map((k) => [k, q.get(k).slice(0, 80)]));
    if (!Object.keys(found).length) return null;
    sessionStorage.setItem('mk.attr', JSON.stringify(found));
    return found;
  } catch { return null; }
}
function decorateAppLinks(attr) {
  if (!attr) return;
  document.querySelectorAll('a[href^="/app/"]').forEach((a) => {
    const u = new URL(a.getAttribute('href'), location.href);
    for (const [k, v] of Object.entries(attr)) if (!u.searchParams.has(k)) u.searchParams.set(k, v);
    a.setAttribute('href', u.pathname + u.search + u.hash);
  });
}

document.addEventListener('DOMContentLoaded', async () => {
  setTheme('light'); // DODA: white theme only (design v1.9)
  loadHeroIfCapable();
  decorateAppLinks(captureAttribution());
  langPicker();
  beforeAfter();
  reveal();
  const year = document.getElementById('year');
  if (year) year.textContent = String(new Date().getFullYear());
  const [svc, brand, shots] = await Promise.allSettled([getJson('/v1/services'), getJson('/v1/brand'), getJson('/v1/public/showcase')]);
  if (svc.status === 'fulfilled' && Array.isArray(svc.value)) services = svc.value;
  if (brand.status === 'fulfilled') applyBrand(brand.value);
  if (shots.status === 'fulfilled') showcase = pickShowcase(shots.value);
  applyCopy();
  try { proof = await getJson('/v1/public/proof'); renderProof(); } catch { /* optional section stays hidden */ }
});
