// Mixed-load generator for the memory soak (00-plan.md §9.3) and the Rust vs Java performance check. Node 22+, no deps.
//
//   node load.mjs setup <base> <state.json>      sign up CUSTOMERS customers by OTP (needs DEV_MODE=1), one address and
//                                                one chat thread each; writes their ids for the run
//   node load.mjs run   <base> <state.json> <out-prefix>
//
// run env: DURATION_S (600), RATE (open loop, requests/s, 50) or CONC (closed loop: that many workers back to back),
// WS (idle sockets, 1000), EXPORT_EVERY_S (60), JWT_SECRET, STAFF_ADMIN / STAFF_DESK (staff ids seeded by run.sh).
// Writes <out-prefix>.timeline.jsonl (one line a minute) and <out-prefix>.summary.json (latency per class, errors).
import { createHmac, createHash, randomUUID } from 'node:crypto';
import { readFileSync, writeFileSync, appendFileSync } from 'node:fs';

const [mode, base, statePath, outPrefix] = process.argv.slice(2);
const env = (k, d) => process.env[k] ?? d;
const secret = Buffer.from(env('JWT_SECRET', ''));
if (!mode || !base || !statePath || !secret.length) throw new Error('usage: load.mjs setup|run <base> <state.json> [out] (JWT_SECRET set)');

const b64 = (s) => Buffer.from(s).toString('base64url');
const kid = createHash('sha256').update(secret).digest('hex').slice(0, 16);
function sign(claims) { // auth::issue_access_epoch / issue_stepup, as contract/Common.java signs
  const msg = b64(JSON.stringify({ typ: 'JWT', alg: 'HS256', kid })) + '.' + b64(JSON.stringify(claims));
  return msg + '.' + createHmac('sha256', secret).update(msg).digest('base64url');
}
const tokens = new Map();
function token(sub, role, ep = 0) { // cached 5 min of the 15 min lifetime
  const now = Math.floor(Date.now() / 1000), k = sub + role, t = tokens.get(k);
  if (t && t.at > now - 300) return t.v;
  const v = sign({ sub, role, exp: now + 900, iat: now, iss: 'malkkeum-api', aud: 'malkkeum-api', ep });
  tokens.set(k, { v, at: now });
  return v;
}
const stepup = (sub) => { const now = Math.floor(Date.now() / 1000); return sign({ sub, exp: now + 300, iat: now, iss: 'malkkeum-api', aud: 'malkkeum-stepup', ep: 0, jti: randomUUID() }); }; // jti: owner step-ups are single-use (stepup_burned)

// Production runs behind Caddy with TRUSTED_PROXY=1: one client address per request from a pool (the rate limiter
// buckets per address and caps each address at 24 requests in progress), the webhooks from a few provider addresses.
const clientAddr = () => `10.77.${Math.floor(Math.random() * 8)}.${Math.floor(Math.random() * 250) + 1}`;

async function call(method, path, { auth, body, headers = {}, drain = false } = {}) {
  const h = { 'x-forwarded-for': clientAddr(), ...headers };
  if (auth) h.authorization = 'Bearer ' + auth;
  if (body !== undefined) h['content-type'] = 'application/json';
  const r = await fetch(base + path, { method, headers: h, body: body === undefined ? undefined : JSON.stringify(body), signal: AbortSignal.timeout(60_000) });
  const what = method + ' ' + path.replace(/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}/g, '{id}').replace(/\?.*/, '');
  if (drain) { let n = 0; for await (const c of r.body) n += c.length; return { status: r.status, bytes: n, what }; }
  const text = await r.text();
  let json = null; try { json = JSON.parse(text); } catch { /* CSV, empty */ }
  return { status: r.status, json, bytes: text.length, what };
}

const kstDate = (days) => { const d = new Date(Date.now() + 9 * 3600e3 + days * 86400e3); while ([0, 6].includes(d.getUTCDay())) d.setUTCDate(d.getUTCDate() + 1); return d.toISOString().slice(0, 10); };

// ---------------------------------------------------------------- setup
if (mode === 'setup') {
  const n = Number(env('CUSTOMERS', 200)), customers = [];
  for (let i = 0; i < n; i++) {
    const phone = '0107' + String(3000000 + i).padStart(7, '0');
    const otp = await call('POST', '/v1/auth/otp', { body: { phone } });
    if (otp.status !== 200) throw new Error('otp ' + phone + ': ' + JSON.stringify(otp));
    const consents = ['terms', 'privacy', 'overseas_transfer'].map((kind) => ({ kind, granted: true, version: env('CONSENT_VERSION', '2026-01-01') }));
    const v = await call('POST', '/v1/auth/verify', { body: { phone, code: otp.json.dev_code, audience: 'customer', consents } });
    if (v.status !== 200) throw new Error('verify ' + phone + ': ' + JSON.stringify(v));
    const claims = JSON.parse(Buffer.from(v.json.access_token.split('.')[1], 'base64url'));
    const auth = v.json.access_token;
    const addr = await call('POST', '/v1/me/addresses', { auth, body: { kind: 'home', label: '집', road_address: '서울특별시 강남구 테헤란로 1', detail: '', district_code: '11680', size_pyeong: 8 } });
    if (addr.status !== 200) throw new Error('address: ' + JSON.stringify(addr));
    const th = await call('POST', '/v1/chat/threads', { auth, body: { topic: 'soak ' + i } });
    if (th.status !== 200) throw new Error('thread: ' + JSON.stringify(th));
    customers.push({ id: claims.sub, role: claims.role, ep: claims.ep ?? 0, address: addr.json.id, thread: th.json.id ?? th.json.thread?.id });
  }
  writeFileSync(statePath, JSON.stringify({ customers }, null, 1));
  console.log('setup: ' + customers.length + ' customers');
  process.exit(0);
}

// ---------------------------------------------------------------- run
const { customers } = JSON.parse(readFileSync(statePath, 'utf8'));
const ADMIN = env('STAFF_ADMIN'), DESK = env('STAFF_DESK');
const pick = (a) => a[Math.floor(Math.random() * a.length)];
const cust = () => pick(customers);
const ctok = (c) => token(c.id, c.role, c.ep);
const desk = () => token(DESK, 'staff_consultant');
const admin = () => token(ADMIN, 'staff_admin');
const bad = {}; // 'METHOD path status code' -> count, for the summary
function ok(r) {
  if (r.status >= 200 && r.status < 300) return true;
  const k = `${r.what} ${r.status} ${r.json?.error?.code ?? ''}`.trim();
  bad[k] = (bad[k] ?? 0) + 1;
  return false;
}

const PUBLIC = ['/health', '/v1/config', '/v1/services', '/v1/public/reviews', '/v1/public/offers', '/c/studio/11680'];
const CUSTOMER_READS = ['/v1/me', '/v1/bookings', '/v1/chat/threads', '/v1/me/notifications', '/v1/me/points', '/v1/me/addresses'];
const flows = new Map(); // customer id -> open booking id (consult-first: request -> maybe priced -> cancelled)

const tossIp = () => ({ 'x-forwarded-for': '13.124.18.' + (10 + Math.floor(Math.random() * 8)) });
const ops = [ // [class, weight, fn -> boolean ok]
  ['public_read', 34, async () => ok(await call('GET', Math.random() < 0.2 ? '/v1/slots?date=' + kstDate(5) : pick(PUBLIC)))],
  ['customer_read', 24, async () => ok(await call('GET', pick(CUSTOMER_READS), { auth: ctok(cust()) }))],
  ['staff_read', 8, async () => ok(await call('GET', pick(['/v1/admin/bookings', '/v1/admin/dashboard', '/v1/admin/threads']), { auth: desk(), headers: { 'x-step-up': stepup(DESK) } }))],
  ['chat_send', 12, async () => {
    const c = cust();
    if (!ok(await call('POST', `/v1/chat/threads/${c.thread}/messages`, { auth: ctok(c), body: { kind: 'text', text: 'soak ' + randomUUID() } }))) return false;
    if (Math.random() < 0.3) return ok(await call('POST', `/v1/chat/threads/${c.thread}/messages`, { auth: desk(), body: { kind: 'text', text: '답변 ' + Date.now() } }));
    return ok(await call('GET', `/v1/chat/threads/${c.thread}/messages`, { auth: ctok(c) }));
  }],
  ['booking', 10, async () => {
    const c = cust(), open = flows.get(c.id);
    if (open?.busy) return ok(await call('GET', '/v1/bookings', { auth: ctok(c) })); // one step at a time per customer
    if (!open) {
      flows.set(c.id, { busy: true });
      const r = await call('POST', '/v1/bookings', { auth: ctok(c), body: { service_code: 'studio', address_id: c.address, visit_date: kstDate(5), start_hour: 9, visit_notes: {} } });
      if (ok(r)) flows.set(c.id, { id: r.json.id, priced: false }); else flows.delete(c.id);
      return r.status < 300;
    }
    if (!open.priced && Math.random() < 0.5) {
      flows.set(c.id, { busy: true });
      const q = await call('POST', `/v1/admin/bookings/${open.id}/send-quote`, { auth: desk(), body: { final_price: 45000, visit_date: kstDate(8), start_hour: 10 }, headers: { 'x-step-up': stepup(DESK) } });
      flows.set(c.id, { id: open.id, priced: true });
      return ok(q);
    }
    flows.set(c.id, { busy: true });
    try {
      if (!ok(await call('GET', `/v1/bookings/${open.id}`, { auth: ctok(c) }))) return false;
      return ok(await call('POST', `/v1/bookings/${open.id}/cancel`, { auth: ctok(c), body: {} }));
    } finally { flows.delete(c.id); }
  }],
  ['webhook', 6, async () => Math.random() < 0.8
    ? ok(await call('POST', '/v1/webhooks/tosspayments', { body: { eventType: 'PAYMENT_STATUS_CHANGED', data: { orderId: 'soak-' + randomUUID(), status: 'DONE' } }, headers: tossIp() }))
    : ok(await call('POST', '/v1/webhooks/toss', { body: { eventType: 'payout.changed', data: {} }, headers: tossIp() }))],
  ['realtime_ticket', 6, async () => ok(await call('POST', '/v1/realtime/ticket', { auth: ctok(cust()) }))],
];
const totalWeight = ops.reduce((s, o) => s + o[1], 0);
function pickOp() { let r = Math.random() * totalWeight; for (const o of ops) if ((r -= o[1]) < 0) return o; return ops[0]; }

const stats = new Map(); // class -> { lat: [], err, errs: {} }
const minute = { n: 0, err: 0, lat: [] };
function record(cls, ms, good, why) {
  let s = stats.get(cls);
  if (!s) stats.set(cls, s = { lat: [], err: 0, errs: {} });
  s.lat.push(ms); minute.n++; minute.lat.push(ms);
  if (!good) { s.err++; minute.err++; s.errs[why] = (s.errs[why] ?? 0) + 1; }
}
async function run(cls, fn) {
  const t0 = performance.now();
  try { const good = await fn(); record(cls, performance.now() - t0, good, 'status'); }
  catch (e) { record(cls, performance.now() - t0, false, String(e.cause?.code ?? e.name)); }
}

// Idle sockets: one ticket each; a dropped socket is counted and reopened after 5 s.
const ws = { open: 0, opened: 0, closes: {}, failed: 0, events: 0 };
let stopping = false;
async function socket(i) {
  if (stopping) return;
  const c = i % 10 === 0 ? { id: DESK, role: 'staff_consultant', ep: 0 } : customers[i % customers.length];
  try {
    const t = await call('POST', '/v1/realtime/ticket', { auth: token(c.id, c.role, c.ep) });
    if (!ok(t)) throw new Error('ticket ' + t.status);
    // The socket comes through Caddy too: without the header all 1,000 upgrades share the Docker gateway's address
    // and the in-flight cap refuses part of the opening burst (429 before the upgrade, 1006 here).
    const s = new WebSocket(base.replace(/^http/, 'ws') + '/v1/ws?ticket=' + t.json.ticket, { headers: { 'x-forwarded-for': clientAddr() } });
    let opened = false;
    s.onopen = () => { opened = true; ws.open++; ws.opened++; };
    s.onmessage = () => { ws.events++; };
    s.onclose = (e) => { if (opened) ws.open--; ws.closes[e.code] = (ws.closes[e.code] ?? 0) + 1; setTimeout(() => socket(i), 5000); };
    s.onerror = () => { };
    sockets.push(s);
  } catch { ws.failed++; setTimeout(() => socket(i), 5000); }
}
const sockets = [];

async function exportOnce() {
  const to = kstDate(0), from = new Date(Date.parse(to) - 365 * 86400e3).toISOString().slice(0, 10);
  const which = Math.random() < 0.7 ? 'ledger' : 'settlements';
  await run('csv_export', async () => ok(await call('GET', `/v1/admin/finance/export/${which}?period=custom&from=${from}&to=${to}`, { auth: admin(), headers: { 'x-step-up': stepup(ADMIN) }, drain: true })));
}

const pct = (a, p) => { if (!a.length) return null; const s = Float64Array.from(a).sort(); return +s[Math.min(s.length - 1, Math.floor(p / 100 * s.length))].toFixed(2); };
const duration = Number(env('DURATION_S', 600)) * 1000, rate = Number(env('RATE', 50)), conc = Number(env('CONC', 0));
const started = Date.now();
const wsCount = Number(env('WS', 1000));
for (let i = 0; i < wsCount; i++) { socket(i); if (i % 50 === 49) await new Promise((r) => setTimeout(r, 200)); }

let inflight = 0, dropped = 0;
const timers = [];
timers.push(setInterval(() => {
  const line = { t: Math.round((Date.now() - started) / 1000), rps: +(minute.n / 60).toFixed(1), err: minute.err, p50: pct(minute.lat, 50), p99: pct(minute.lat, 99), inflight, dropped, ws_open: ws.open, ws_closes: ws.closes, ws_events: ws.events };
  appendFileSync(outPrefix + '.timeline.jsonl', JSON.stringify(line) + '\n');
  minute.n = 0; minute.err = 0; minute.lat = [];
}, 60_000));
timers.push(setInterval(exportOnce, Number(env('EXPORT_EVERY_S', 60)) * 1000));
const loadStart = Date.now();
if (conc > 0) {
  await Promise.all(Array.from({ length: conc }, async () => { while (Date.now() - loadStart < duration) { const [c, , f] = pickOp(); await run(c, f); } }));
} else {
  let sent = 0;
  await new Promise((done) => {
    const tick = setInterval(() => { // open loop: keep the schedule whatever the latency; cap in-flight so a stall cannot snowball
      const el = Date.now() - loadStart;
      if (el >= duration) { clearInterval(tick); done(); return; }
      for (; sent < (el / 1000) * rate; sent++) {
        if (inflight >= 500) { dropped++; continue; }
        const [c, , f] = pickOp();
        inflight++; run(c, f).finally(() => inflight--);
      }
    }, 5);
  });
  while (inflight > 0) await new Promise((r) => setTimeout(r, 100));
}
stopping = true;
timers.forEach(clearInterval);
const elapsed = (Date.now() - loadStart) / 1000;
const classes = {};
let all = [], n = 0, errs = 0;
for (const [k, s] of [...stats].sort()) {
  classes[k] = { n: s.lat.length, err: s.err, errs: s.errs, p50: pct(s.lat, 50), p95: pct(s.lat, 95), p99: pct(s.lat, 99), max: pct(s.lat, 100) };
  n += s.lat.length; errs += s.err; all = all.concat(s.lat);
}
const summary = { base, mode: conc > 0 ? `closed-loop ${conc} workers` : `open-loop ${rate}/s`, seconds: Math.round(elapsed), requests: n, throughput: +(n / elapsed).toFixed(1), errors: errs, dropped,
  p50: pct(all, 50), p95: pct(all, 95), p99: pct(all, 99), max: pct(all, 100), classes, non_2xx: bad, ws: { target: wsCount, open_at_end: ws.open, opened: ws.opened, closes: ws.closes, ticket_failures: ws.failed, events: ws.events } };
writeFileSync(outPrefix + '.summary.json', JSON.stringify(summary, null, 1));
console.log(JSON.stringify({ ...summary, classes: undefined }));
sockets.forEach((s) => { try { s.close(); } catch { /* closed */ } });
process.exit(0);
