// CI only (.github/workflows/app-update.yml): turns one platform of an `expo export` into the update bundle the
// server takes at POST /v1/admin/app-updates (AppUpdateBundle.java). The manifest and its rollBackToEmbedded directive
// are signed here with the install's code-signing key (expo-updates protocol v1, rsa-v1_5-sha256, keyid "main");
// the server stores and serves the signed text as it is. The key comes from the environment and is never written.
//
// Usage: node scripts/ota-bundle.mjs <dist> <expo-config.json> <platform> <runtime-version> <channel> <api-base> <out-dir>
//   env UPDATES_PRIVATE_KEY: the PEM private key of the certificate the store build carries (UPDATES_CERT).
import { createHash, createSign, randomUUID } from 'node:crypto';
import { copyFileSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

// Exactly what the server takes besides application/javascript and the octet-stream fallback (AppUpdateBundle
// CONTENT_TYPES). No svg: the server serves assets from the client domain, where an svg could run script.
const TYPES = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  gif: 'image/gif',
  webp: 'image/webp',
  ttf: 'font/ttf',
  otf: 'font/otf',
  json: 'application/json',
  mp3: 'audio/mpeg',
  wav: 'audio/wav',
  mp4: 'video/mp4',
};

/** base64url SHA-256, the protocol's asset `hash` (also the server's asset id). */
export const assetHash = (bytes) => createHash('sha256').update(bytes).digest('base64url');

/** expo-signature header value for `text`, signed with the PEM private key. */
export function sign(text, privateKey) {
  const sig = createSign('RSA-SHA256').update(text, 'utf8').sign(privateKey, 'base64');
  return `sig="${sig}", keyid="main"`;
}

function entry(file, ext, contentType, base) {
  const bytes = readFileSync(file);
  const hash = assetHash(bytes);
  return {
    file,
    json: {
      hash,
      key: createHash('md5').update(bytes).digest('hex'),
      fileExtension: `.${ext}`,
      contentType,
      url: `${base}/v1/app-updates/assets/${hash}`,
    },
  };
}

/**
 * Builds the update for `platform` from the export in `dist`: the files to ship and update.json's fields. `now` is
 * the update's createdAt; the rollback directive is 1 ms newer, so it outranks this update on the device.
 */
export function buildUpdate({
  dist,
  expoConfig,
  platform,
  runtimeVersion,
  channel,
  base,
  privateKey,
  now = new Date(),
}) {
  if (!['ios', 'android'].includes(platform)) throw new Error(`platform must be ios or android, not ${platform}`);
  if (!/^https:\/\/[^/]+$/.test(base)) throw new Error('api base must be https://host with no path');
  if (!runtimeVersion) throw new Error('runtime version is empty');
  const meta = JSON.parse(readFileSync(join(dist, 'metadata.json'), 'utf8')).fileMetadata?.[platform];
  if (!meta) throw new Error(`the export has no ${platform} bundle`);
  const launch = entry(join(dist, meta.bundle), 'bundle', 'application/javascript', base);
  const assets = meta.assets.map((a) =>
    entry(join(dist, a.path), a.ext, TYPES[a.ext.toLowerCase()] ?? 'application/octet-stream', base),
  );
  const manifest = JSON.stringify({
    id: randomUUID(),
    createdAt: now.toISOString(),
    runtimeVersion,
    launchAsset: launch.json,
    assets: assets.map((a) => a.json),
    metadata: {},
    extra: { expoClient: expoConfig },
  });
  const rollback = JSON.stringify({
    type: 'rollBackToEmbedded',
    parameters: { commitTime: new Date(now.getTime() + 1).toISOString() },
  });
  return {
    files: [launch, ...assets],
    update: {
      platform,
      channel,
      manifest,
      manifest_signature: sign(manifest, privateKey),
      rollback,
      rollback_signature: sign(rollback, privateKey),
    },
  };
}

/** Writes update.json and assets/<hash> into `out` (the workflow zips that folder). */
export function writeBundle(out, { files, update }) {
  mkdirSync(join(out, 'assets'), { recursive: true });
  for (const f of files) copyFileSync(f.file, join(out, 'assets', f.json.hash));
  writeFileSync(join(out, 'update.json'), JSON.stringify(update));
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const [dist, configFile, platform, runtimeVersion, channel, base, out] = process.argv.slice(2);
  const privateKey = process.env.UPDATES_PRIVATE_KEY;
  if (!out || !privateKey) {
    console.error(
      'usage: UPDATES_PRIVATE_KEY=... node scripts/ota-bundle.mjs <dist> <config> <platform> <runtime> <channel> <base> <out>',
    );
    process.exit(2);
  }
  const expoConfig = JSON.parse(readFileSync(configFile, 'utf8'));
  const built = buildUpdate({ dist, expoConfig, platform, runtimeVersion, channel, base, privateKey });
  writeBundle(out, built);
  console.log(`${platform}: ${JSON.parse(built.update.manifest).id} runtime ${runtimeVersion} channel ${channel}`);
}
