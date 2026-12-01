// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// The 기재사항 page (M2.2): bundle separation (it loads its own script only and talks to nothing but the public intake
// routes, so no staff or console code can ride along) and the pure parts of intake.js.
// Run:  node --test website/tests/intake.test.mjs   (no dependencies; CI runs it in java-expo.yml).
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

const site = new URL('../', import.meta.url);
const read = (path) => readFileSync(new URL(path, site), 'utf8');
const html = read('intake.html');
const js = read('assets/intake.js');

function load() {
  const ctx = vm.createContext({ Date, JSON, Number, String, isNaN });
  vm.runInContext(js, ctx);
  return ctx.IntakePage;
}

test('the page loads only its own script and stylesheet, with no inline script', () => {
  const scripts = [...html.matchAll(/<script\b([^>]*)>/g)].map((m) => m[1]);
  assert.deepEqual(scripts.map((a) => (a.match(/src="([^"]+)"/) || [])[1]), ['assets/intake.js']);
  const sheets = [...html.matchAll(/<link\b[^>]*rel="stylesheet"[^>]*href="([^"]+)"/g)].map((m) => m[1]);
  assert.deepEqual(sheets, ['assets/intake.css']);
  assert.doesNotMatch(html, /\/admin|_expo|site\.js|\/v1\/(admin|staff|dev|team|member|partner|auth)\b/);
});

test('the script calls only the public intake routes and carries no staff code', () => {
  const banned = [
    /\/v1\/(admin|staff|dev|team|member|partner|auth|me|bookings)\b/,
    /__ADMIN_ONLY__|__DEV_ONLY__/,
    /\bimport\s*[({'"a-zA-Z]|\brequire\s*\(/,
    /localStorage|sessionStorage|document\.cookie|indexedDB/,
    /innerHTML|outerHTML|insertAdjacentHTML|document\.write|\beval\s*\(|new Function/,
    /\/admin\b|_expo/,
  ];
  for (const re of banned) assert.doesNotMatch(js, re, String(re));
  const v1 = [...js.matchAll(/['"`](\/v1\/[^'"`]*)['"`]/g)].map((m) => m[1]);
  assert.deepEqual(v1, ['/v1/public/intake'], 'one API base, every call under it');
  const paths = [...js.matchAll(/post\('([^']*)'/g)].map((m) => m[1]);
  assert.deepEqual([...new Set(paths)].sort(), ['', '/address-search', '/submit']);
});

test('the token is taken from the fragment only when it has the server shape', () => {
  const p = load();
  const t = 'A'.repeat(43);
  assert.equal(p.tokenFrom('#' + t), t);
  assert.equal(p.tokenFrom(t), t);
  for (const bad of ['', '#', '#' + 'A'.repeat(42), '#' + 'A'.repeat(44), '#' + 'A'.repeat(42) + '/', undefined]) {
    assert.equal(p.tokenFrom(bad), null, String(bad));
  }
});

test('summary and the Korean today', () => {
  const p = load();
  assert.equal(p.summary({ number: 'A1', visit_date: '2026-12-04', start_hour: 10 }), '예약번호 A1 · 12월 4일 (금) 오전 10시');
  assert.equal(p.summary({ number: 'A1', visit_date: '2026-12-04', start_hour: 12 }), '예약번호 A1 · 12월 4일 (금) 오후 12시');
  assert.equal(p.summary({ number: 'A1', visit_date: '2026-12-04', start_hour: 15 }), '예약번호 A1 · 12월 4일 (금) 오후 3시');
  assert.equal(p.summary({ number: 'A1', visit_date: 'x' }), '예약번호 A1');
  assert.equal(p.todayKst(Date.UTC(2026, 11, 1, 15, 30)), '2026-12-02', '00:30 KST is already the next day');
  assert.equal(p.errorText('nope'), p.errorText('default'));
});

test('payload: juso codes only for the picked road, door code only when typed or cleared, contract only when shown', () => {
  const p = load();
  const picked = { road_address: '서울 강남구 테헤란로 152', zip_code: '06236', district_code: '11680', legal_dong_code: '1168010100' };
  const base = { picked, road_address: picked.road_address, area_pyeong: ' 33.5 ', entry_code: '', entry_clear: false, pipa_agreed: true };
  const view = { pipa_version: '2026-12-01', contract: null };
  let b = p.payload('T', base, view);
  assert.equal(b.zip_code, '06236');
  assert.equal(b.legal_dong_code, '1168010100');
  assert.equal(b.area_pyeong, 33.5);
  assert.equal(b.entry_code, null, 'blank keeps the stored code');
  assert.equal(b.contract_id, null);
  assert.equal(b.contract_agreed, null);
  assert.equal(b.pipa_version, '2026-12-01');
  b = p.payload('T', { ...base, road_address: '직접 적은 주소', area_pyeong: '' }, view);
  assert.equal(b.zip_code, null, 'a hand-edited road sends no juso codes');
  assert.equal(b.district_code, null);
  assert.equal(b.area_pyeong, null);
  assert.equal(p.payload('T', { ...base, entry_clear: true }, view).entry_code, '');
  assert.equal(p.payload('T', { ...base, entry_code: '1234#', entry_clear: true }, view).entry_code, '1234#');
  b = p.payload('T', { ...base, contract_agreed: true }, { ...view, contract: { id: 7 } });
  assert.equal(b.contract_id, 7);
  assert.equal(b.contract_agreed, true);
});
