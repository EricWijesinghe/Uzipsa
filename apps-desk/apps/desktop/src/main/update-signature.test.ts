import { createHash, generateKeyPairSync, sign } from 'node:crypto';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { describe, expect, it } from 'vitest';

import {
  canUpdate,
  checkDownloaded,
  fileSha512,
  parseSignedRelease,
  signedMessage,
  verifyRelease,
} from './update-signature';

function keyPair(): { readonly publicKey: string; readonly sign: (message: Buffer) => string } {
  const pair = generateKeyPairSync('ed25519');
  return {
    publicKey: pair.publicKey.export({ format: 'der', type: 'spki' }).toString('base64'),
    sign: (message) => sign(null, message, pair.privateKey).toString('base64'),
  };
}

function installer(content: string): { readonly file: string; readonly sha512: string } {
  const file = join(mkdtempSync(join(tmpdir(), 'desk-update-')), 'setup.exe');
  writeFileSync(file, content);
  return { file, sha512: createHash('sha512').update(content).digest('base64') };
}

function release(owner: ReturnType<typeof keyPair>, version: string, sha512: string): object {
  return {
    version,
    sha512,
    signature: owner.sign(signedMessage(version, sha512)),
    url: 'https://x/y.exe',
  };
}

describe('signed desk updates', () => {
  it('installs a download whose version and hash the owner signed', async () => {
    const owner = keyPair();
    const setup = installer('new build');
    const check = await checkDownloaded({
      publicKey: owner.publicKey,
      manifest: release(owner, '1.2.0', setup.sha512),
      version: '1.2.0',
      file: setup.file,
    });
    expect(check).toStrictEqual({ ok: true, sha512: setup.sha512 });
  });

  it('refuses everything when the build carries no public key (unsigned CI builds)', async () => {
    const owner = keyPair();
    const setup = installer('x');
    const check = await checkDownloaded({
      publicKey: '',
      manifest: release(owner, '1.0.1', setup.sha512),
      version: '1.0.1',
      file: setup.file,
    });
    expect(check).toStrictEqual({ ok: false, reason: 'no-key' });
  });

  it('refuses a manifest signed by another key', async () => {
    const owner = keyPair();
    const attacker = keyPair();
    const setup = installer('evil');
    const check = await checkDownloaded({
      publicKey: owner.publicKey,
      manifest: release(attacker, '9.9.9', setup.sha512),
      version: '9.9.9',
      file: setup.file,
    });
    expect(check).toStrictEqual({ ok: false, reason: 'bad-signature' });
  });

  it('refuses a downloaded file that is not the signed one', async () => {
    const owner = keyPair();
    const signed = installer('real');
    const swapped = installer('swapped');
    const check = await checkDownloaded({
      publicKey: owner.publicKey,
      manifest: release(owner, '1.3.0', signed.sha512),
      version: '1.3.0',
      file: swapped.file,
    });
    expect(check).toStrictEqual({ ok: false, reason: 'other-file' });
  });

  it('refuses a signed release of another version than the one downloaded', async () => {
    const owner = keyPair();
    const setup = installer('old');
    const check = await checkDownloaded({
      publicKey: owner.publicKey,
      manifest: release(owner, '1.0.0', setup.sha512),
      version: '1.4.0',
      file: setup.file,
      hashFile: async () => Promise.resolve(setup.sha512),
    });
    expect(check).toStrictEqual({ ok: false, reason: 'other-version' });
  });

  it('refuses a tampered version even with the original signature', () => {
    const owner = keyPair();
    const sha512 = createHash('sha512').update('a').digest('base64');
    const signed = {
      version: '1.0.0',
      sha512,
      signature: owner.sign(signedMessage('1.0.0', sha512)),
    };

    expect(parseSignedRelease({ ...signed, url: 'https://x' })).toStrictEqual(signed);
    expect(verifyRelease(signed, owner.publicKey)).toBe(true);
    expect(verifyRelease({ ...signed, version: '1.0.1' }, owner.publicKey)).toBe(false);
    expect(verifyRelease(signed, 'not a key')).toBe(false);
  });

  it.each([null, 'x', {}, { version: '1.0', sha512: 'a', signature: 'b' }])(
    'rejects a malformed manifest: %j',
    async (manifest) => {
      const check = await checkDownloaded({
        publicKey: keyPair().publicKey,
        manifest,
        version: '1.0.0',
        file: 'unused',
      });
      expect(check).toStrictEqual({ ok: false, reason: 'no-manifest' });
    },
  );

  it('hashes files as the update tool writes sha512 (base64)', async () => {
    const setup = installer('hash me');
    await expect(fileSha512(setup.file)).resolves.toBe(setup.sha512);
  });
});

describe('when the desk looks for updates', () => {
  it('only an installed build that carries the public key does', () => {
    expect(canUpdate(true, 'key')).toBe(true);
    expect(canUpdate(true, '')).toBe(false);
    expect(canUpdate(false, 'key')).toBe(false);
  });
});
