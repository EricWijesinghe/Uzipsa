// node --test scripts/ota-preflight.test.mjs (java-expo workflow, expo job). Throwaway pairs from openssl, never kept.
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { preflight } from './ota-preflight.mjs';

function pair() {
  const dir = mkdtempSync(join(tmpdir(), 'ota-pre-'));
  const [key, cert] = [join(dir, 'k.pem'), join(dir, 'c.pem')];
  execFileSync(
    'openssl',
    ['req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', key, '-out', cert, '-days', '1', '-subj', '/CN=test'],
    { stdio: 'ignore', env: { ...process.env, MSYS_NO_PATHCONV: '1' } },
  ); // Git Bash's openssl would read /CN as a path
  return { key: readFileSync(key, 'utf8'), cert: readFileSync(cert, 'utf8') };
}
const a = pair();
const b = pair();
const ok = {
  CHANNEL: 'default',
  RUNTIME: 'abc123',
  API_BASE: 'https://uzipsa.co.kr/',
  CERT: a.cert,
  UPDATES_PRIVATE_KEY: a.key,
};

test('a matching pair passes, with the certificate in LF and its fingerprint', () => {
  const r = preflight({ ...ok, CERT: a.cert.replace(/\n/g, '\r\n') });
  assert.deepEqual(r.problems, []);
  assert.ok(!r.certPem.includes('\r'));
  assert.match(r.fingerprint, /^([0-9A-F]{2}:){31}[0-9A-F]{2}$/);
});

test('names each missing store value and where it goes', () => {
  const { problems } = preflight({ CHANNEL: 'default', RUNTIME: 'abc' });
  assert.equal(problems.length, 3);
  assert.match(problems[0], /API_BASE is empty: add the Environment variable/);
  assert.match(problems[1], /UPDATES_CERT_PEM is empty: add the Environment variable/);
  assert.match(problems[2], /UPDATES_PRIVATE_KEY is empty: add the Environment secret/);
});

test('refuses a key of another certificate, junk values, plain http and bad inputs', () => {
  assert.match(preflight({ ...ok, UPDATES_PRIVATE_KEY: b.key }).problems.join(), /not the key of UPDATES_CERT_PEM/);
  assert.match(preflight({ ...ok, CERT: 'x' }).problems.join(), /not a PEM certificate/);
  assert.match(preflight({ ...ok, UPDATES_PRIVATE_KEY: 'x' }).problems.join(), /not an unencrypted PEM private key/);
  assert.match(preflight({ ...ok, API_BASE: 'http://uzipsa.co.kr' }).problems.join(), /https:\/\/host/);
  assert.match(preflight({ ...ok, API_BASE: 'https://uzipsa.co.kr/api' }).problems.join(), /https:\/\/host/);
  assert.match(preflight({ ...ok, API_BASE: 'https://uzipsa.co.kr//' }).problems.join(), /https:\/\/host/);
  assert.match(preflight({ ...ok, API_BASE: 'https://uzipsa.co.kr \n' }).problems.join(), /https:\/\/host/);
  assert.match(preflight({ ...ok, CHANNEL: 'Main' }).problems.join(), /channel/);
  assert.match(preflight({ ...ok, RUNTIME: 'a b' }).problems.join(), /runtime_version/);
});

test('a private key saved as a plain variable stops the run', () => {
  assert.match(preflight({ ...ok, KEY_AS_VARIABLE: 'true' }).problems.join(), /saved as a variable/);
});
