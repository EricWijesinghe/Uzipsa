// Copyright (c) 2026 Eric Wijesinghe. All rights reserved.
// SPDX-License-Identifier: LicenseRef-Proprietary

// The public consult form's body, estimate line and error texts (assets/lead.js).
// Run:  node --test website/tests/lead.test.mjs   (no dependencies). Caddy answers /tests/* with 404.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';
import vm from 'node:vm';

const source = readFileSync(new URL('../assets/lead.js', import.meta.url), 'utf8');
const sandbox = { module: { exports: {} }, URLSearchParams };
vm.runInNewContext(source, sandbox);
const { leadBody, estimateLine, errorText } = sandbox.module.exports;
const q = (s) => new URLSearchParams(s);

test('the body keeps only filled fields, a whole size and the utm source', () => {
  const body = leadBody(
    { kind: 'blind', phone: ' 010-1234-5678 ', name: '', address: ' 광주 ', area_pyeong: '24', preferred_date: '', message: '거실', consent: true, third_party_consent: true },
    q('utm_source=naver&region=Gwangju'),
  );
  assert.deepEqual(JSON.parse(JSON.stringify(body)), {
    kind: 'blind', phone: '010-1234-5678', consent: true, third_party_consent: true, address: '광주', message: '거실', area_pyeong: 24,
    source: 'naver', region_code: 'gwangju',
  });
});

test('only partner hand-off kinds carry the third-party consent, an unticked box goes as false', () => {
  assert.equal('third_party_consent' in leadBody({ kind: 'callback', phone: '01012345678', consent: true, third_party_consent: true }, q('')), false);
  assert.equal(leadBody({ kind: 'internet', phone: '01012345678', consent: true, third_party_consent: false }, q('')).third_party_consent, false);
  assert.equal(leadBody({ kind: 'blind', phone: '01012345678', consent: true }, q('')).third_party_consent, false);
});

test('an unknown kind falls back to a call-back and a blank size is left out', () => {
  const body = leadBody({ kind: 'survey', phone: '01012345678', area_pyeong: '', consent: false }, q(''));
  assert.equal(body.kind, 'callback');
  assert.equal(body.consent, false);
  assert.equal('area_pyeong' in body, false);
  assert.equal('source' in body, false);
});

test('the estimate reads as a won range, nothing without one', () => {
  assert.match(estimateLine({ total: 242520, low: 230394, high: 261922 }), /230,394원 ~ 261,922원/);
  assert.equal(estimateLine(null), '');
});

test('a switched-off form, a busy address and a bad phone each get their own text', () => {
  assert.match(errorText(404, 'not_found'), /받지 않아요/);
  assert.match(errorText(429, 'rate_limited'), /잠시 뒤/);
  assert.match(errorText(400, 'invalid_phone'), /휴대폰/);
  assert.match(errorText(400, 'third_party_consent_required'), /협력 업체/);
  assert.match(errorText(500, 'internal'), /보내지 못했어요/);
});
