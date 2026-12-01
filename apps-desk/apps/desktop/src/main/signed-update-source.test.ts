import { createHash, generateKeyPairSync, sign } from 'node:crypto';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

import { autoUpdater } from 'electron-updater';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { connectSignedUpdater } from './signed-update-source';
import { signedMessage } from './update-signature';

import type { EventEmitter } from 'node:events';

const fake = vi.hoisted((): { manifest: unknown } => ({ manifest: null }));

vi.mock('electron', () => ({
  net: {
    fetch: async () =>
      Promise.resolve({ ok: true, json: async () => Promise.resolve(fake.manifest) }),
  },
}));

vi.mock('electron-updater', async () => {
  const { EventEmitter: Emitter } = await import('node:events');
  const updater = Object.assign(new Emitter(), {
    autoDownload: false,
    autoInstallOnAppQuit: false,
    disableDifferentialDownload: false,
    setFeedURL: (): void => undefined,
    checkForUpdates: async (): Promise<void> => Promise.resolve(),
    quitAndInstall: (): void => undefined,
  });
  return { autoUpdater: updater };
});

const updater = autoUpdater as unknown as EventEmitter & {
  autoInstallOnAppQuit: boolean;
  quitAndInstall: (silent: boolean, run: boolean) => void;
};

const pair = generateKeyPairSync('ed25519');
const PUBLIC_KEY = pair.publicKey.export({ format: 'der', type: 'spki' }).toString('base64');
const folder = mkdtempSync(join(tmpdir(), 'desk-signed-'));
// 업데이트 도구는 받은 파일을 늘 같은 자리에 둔다.
const CACHED = join(folder, 'setup.exe');

function download(content: string): string {
  writeFileSync(CACHED, content);
  return createHash('sha512').update(content).digest('base64');
}

function signedManifest(version: string, sha512: string): object {
  const signature = sign(null, signedMessage(version, sha512), pair.privateKey).toString('base64');
  return { version, sha512, signature };
}

async function settle(): Promise<void> {
  await new Promise((resolve) => {
    setTimeout(resolve, 50);
  });
}

function connect(): { install: () => void; downloaded: string[]; errors: number[] } {
  const downloaded: string[] = [];
  const errors: number[] = [];
  const source = connectSignedUpdater({
    serverUrl: 'https://work.test',
    publicKey: PUBLIC_KEY,
    log: { write: () => undefined, ensureFolder: () => folder },
  });
  source.onDownloaded((version) => {
    downloaded.push(version);
  });
  source.onError(() => {
    errors.push(1);
  });
  return { install: source.install, downloaded, errors };
}

const quit = vi.fn<(silent: boolean, run: boolean) => void>();

describe('signed update source', () => {
  beforeEach(() => {
    updater.removeAllListeners();
    updater.autoInstallOnAppQuit = false;
    updater.quitAndInstall = quit;
    quit.mockClear();
  });

  it('installs a signed download', async () => {
    const source = connect();
    fake.manifest = signedManifest('1.1.0', download('good'));
    updater.emit('update-downloaded', { version: '1.1.0', downloadedFile: CACHED });
    await settle();
    expect(source.downloaded).toStrictEqual(['1.1.0']);
    expect(updater.autoInstallOnAppQuit).toBe(true);
    source.install();
    await settle();
    expect(quit).toHaveBeenCalledWith(true, true);
  });

  it('forgets an earlier verified download once an unsigned one replaces it', async () => {
    const source = connect();
    fake.manifest = signedManifest('1.1.0', download('good'));
    updater.emit('update-downloaded', { version: '1.1.0', downloadedFile: CACHED });
    await settle();
    updater.emit('update-available', { version: '1.2.0' });
    expect(updater.autoInstallOnAppQuit).toBe(false);
    download('evil');
    updater.emit('update-downloaded', { version: '1.2.0', downloadedFile: CACHED });
    await settle();
    expect(updater.autoInstallOnAppQuit).toBe(false);
    expect(source.errors).toHaveLength(1);
    source.install();
    await settle();
    expect(quit).not.toHaveBeenCalled();
  });

  it('refuses to install when the verified file changed on disk', async () => {
    const source = connect();
    fake.manifest = signedManifest('1.1.0', download('good'));
    updater.emit('update-downloaded', { version: '1.1.0', downloadedFile: CACHED });
    await settle();
    download('swapped');
    source.install();
    await settle();
    expect(quit).not.toHaveBeenCalled();
    expect(updater.autoInstallOnAppQuit).toBe(false);
  });
});
