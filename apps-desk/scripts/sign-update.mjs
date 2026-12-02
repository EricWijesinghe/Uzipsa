#!/usr/bin/env node
// Owner tool for the desk's signed update feed. Runs on the owner's PC with plain Node; the private key never leaves it.
//
//   node sign-update.mjs keygen <folder>
//       Makes an Ed25519 key pair: <folder>/desk-update.key (private, keep offline) and prints the public key.
//       Put the public key in the repository variable DESK_UPDATE_PUBLIC_KEY (the desk build embeds it).
//   node sign-update.mjs sign <desk-update.key> <uzipsa-desk-setup-x.y.z.exe> <version> <https installer url>
//       Prints the JSON body for PUT /v1/admin/desk/update (developer, step-up).
//
// The signed text must match apps/desktop/src/main/update-signature.ts (signedMessage).
import { createHash, createPrivateKey, generateKeyPairSync, sign } from 'node:crypto';
import { createReadStream, existsSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const CONTEXT = 'uzipsa-desk-update/v1';

function fail(message) {
  console.error(message);
  process.exit(1);
}

async function sha512(file) {
  const hash = createHash('sha512');
  for await (const chunk of createReadStream(file)) hash.update(chunk);
  return hash.digest('base64');
}

const [command, ...args] = process.argv.slice(2);
if (command === 'keygen') {
  const [folder] = args;
  if (!folder) fail('usage: keygen <folder>');
  const file = join(folder, 'desk-update.key');
  if (existsSync(file)) fail(`${file} exists; refusing to overwrite a signing key`);
  const pair = generateKeyPairSync('ed25519');
  writeFileSync(file, pair.privateKey.export({ format: 'pem', type: 'pkcs8' }), { mode: 0o600 });
  console.log(`private key: ${file} (keep it offline and backed up)`);
  console.log(
    `DESK_UPDATE_PUBLIC_KEY=${pair.publicKey.export({ format: 'der', type: 'spki' }).toString('base64')}`,
  );
} else if (command === 'sign') {
  const [keyFile, installer, version, url] = args;
  if (!keyFile || !installer || !version || !url)
    fail('usage: sign <key> <installer.exe> <version> <https url>');
  if (!/^\d{1,4}\.\d{1,4}\.\d{1,6}$/u.test(version)) fail('version must be x.y.z');
  if (!url.startsWith('https://')) fail('the installer url must be https');
  const key = createPrivateKey(readFileSync(keyFile));
  const digest = await sha512(installer);
  const signature = sign(
    null,
    Buffer.from(`${CONTEXT}\n${version}\n${digest}\n`, 'utf8'),
    key,
  ).toString('base64');
  const size = statSync(installer).size;
  console.log(JSON.stringify({ version, url, sha512: digest, size, signature }, null, 2));
} else {
  fail('commands: keygen <folder> | sign <key> <installer.exe> <version> <https url>');
}
