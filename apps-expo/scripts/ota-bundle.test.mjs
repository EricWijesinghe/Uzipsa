// node --test scripts/ota-bundle.test.mjs (java-expo workflow, expo job)
import assert from 'node:assert/strict';
import { Buffer } from 'node:buffer';
import { createVerify, generateKeyPairSync } from 'node:crypto';
import { mkdirSync, mkdtempSync, readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { assetHash, buildUpdate, writeBundle } from './ota-bundle.mjs';

const { privateKey, publicKey } = generateKeyPairSync('rsa', {
  modulusLength: 2048,
  privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  publicKeyEncoding: { type: 'spki', format: 'pem' },
});

function exportDir() {
  const dist = mkdtempSync(join(tmpdir(), 'ota-'));
  mkdirSync(join(dist, 'assets'));
  writeFileSync(join(dist, 'android.hbc'), 'bundle');
  writeFileSync(join(dist, 'assets', 'a1'), 'png bytes');
  writeFileSync(
    join(dist, 'metadata.json'),
    JSON.stringify({
      fileMetadata: { android: { bundle: 'android.hbc', assets: [{ path: 'assets/a1', ext: 'PNG' }] } },
    }),
  );
  return dist;
}

const verified = (text, header) => {
  const sig = /^sig="([^"]+)", keyid="main"$/.exec(header)[1];
  return createVerify('RSA-SHA256').update(text, 'utf8').verify(publicKey, sig, 'base64');
};

test('signs the manifest and a rollback directive newer than it, with asset urls on the install', () => {
  const now = new Date('2026-12-01T00:00:00.000Z');
  const args = {
    dist: exportDir(),
    expoConfig: { name: 'x' },
    platform: 'android',
    runtimeVersion: 'rv1',
    channel: 'default',
  };
  const { files, update } = buildUpdate({ ...args, base: 'https://api.example.com', privateKey, now });
  const m = JSON.parse(update.manifest);
  assert.ok(verified(update.manifest, update.manifest_signature));
  assert.ok(verified(update.rollback, update.rollback_signature));
  assert.equal(m.createdAt, now.toISOString());
  assert.equal(m.runtimeVersion, 'rv1');
  assert.deepEqual(m.extra, { expoClient: { name: 'x' } });
  assert.equal(m.launchAsset.hash, assetHash(Buffer.from('bundle')));
  assert.equal(m.launchAsset.url, `https://api.example.com/v1/app-updates/assets/${m.launchAsset.hash}`);
  assert.equal(m.assets[0].contentType, 'image/png');
  assert.equal(m.assets[0].fileExtension, '.PNG');
  const r = JSON.parse(update.rollback);
  assert.equal(r.type, 'rollBackToEmbedded');
  assert.equal(r.parameters.commitTime, '2026-12-01T00:00:00.001Z');
  assert.equal(files.length, 2);

  const out = mkdtempSync(join(tmpdir(), 'ota-out-'));
  writeBundle(out, { files, update });
  assert.deepEqual(readdirSync(join(out, 'assets')).sort(), [m.assets[0].hash, m.launchAsset.hash].sort());
  assert.equal(JSON.parse(readFileSync(join(out, 'update.json'), 'utf8')).manifest, update.manifest);
});

test('refuses a bad platform, a base with a path or plain http, an empty runtime and a missing platform export', () => {
  const ok = { dist: exportDir(), expoConfig: {}, platform: 'android', runtimeVersion: 'rv', channel: 'default' };
  const base = 'https://api.example.com';
  assert.throws(() => buildUpdate({ ...ok, platform: 'web', base, privateKey }), /platform/);
  assert.throws(() => buildUpdate({ ...ok, base: 'http://api.example.com', privateKey }), /https/);
  assert.throws(() => buildUpdate({ ...ok, base: `${base}/x`, privateKey }), /https/);
  assert.throws(() => buildUpdate({ ...ok, runtimeVersion: '', base, privateKey }), /runtime/);
  assert.throws(() => buildUpdate({ ...ok, platform: 'ios', base, privateKey }), /no ios bundle/);
});
