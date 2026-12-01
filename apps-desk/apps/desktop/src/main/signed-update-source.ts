import { net } from 'electron';

import { autoUpdater } from 'electron-updater';

import { checkDownloaded, fileSha512 } from './update-signature';
import { UPDATE_FEED_PATH } from './updater';

import type { ConnectionLog } from './connection-log';
import type { UpdateSource } from './updater';

export interface SignedUpdaterOptions {
  // 우집사 서버 주소. 업데이트 정보는 그 서버의 /v1/desk/update 에 있다.
  readonly serverUrl: string;
  // 빌드할 때 넣은 서명 공개 키(Ed25519 SPKI, base64).
  readonly publicKey: string;
  readonly log: ConnectionLog;
}

// 서명을 확인한 받은 파일. 깔기 직전에 같은 파일을 다시 해시해 이 값과 맞춘다.
interface Verified {
  readonly version: string;
  readonly file: string;
  readonly sha512: string;
}

async function fetchSignedRelease(serverUrl: string): Promise<unknown> {
  const response = await net.fetch(`${serverUrl}${UPDATE_FEED_PATH}/manifest`, {
    cache: 'no-store',
  });
  return response.ok ? response.json() : null;
}

// 업데이트 도구를 우리가 쓰는 모양으로 잇는다. 새 버전은 우집사 서버의 업데이트 정보에서 뒤에서 받아 둔다.
// 받은 파일은 서명을 확인한 뒤에야 "다시 시작"과 끌 때 설치가 켜진다. 확인 전에는 끄더라도 깔리지 않는다.
// 새 버전을 받기 시작하거나 다 받으면 그때마다 확인을 지운다: 뒤에 받은 파일이 확인한 파일을 덮어쓸 수 있다.
export function connectSignedUpdater(options: SignedUpdaterOptions): UpdateSource {
  const { serverUrl, publicKey, log } = options;
  autoUpdater.autoDownload = true;
  autoUpdater.autoInstallOnAppQuit = false;
  // 조각 받기는 서버 밖(blockmap)을 더 부른다. 늘 파일 하나를 통째로 받아 해시를 맞춘다.
  autoUpdater.disableDifferentialDownload = true;
  autoUpdater.setFeedURL({ provider: 'generic', url: `${serverUrl}${UPDATE_FEED_PATH}` });
  let verified: Verified | null = null;
  // 받을 때마다 하나씩 는다. 늦게 끝난 앞선 확인이 새 파일을 확인한 것으로 적지 못하게 한다.
  let downloads = 0;
  const downloadedListeners: ((version: string) => void)[] = [];
  const errorListeners: (() => void)[] = [];
  const revoke = (): void => {
    verified = null;
    autoUpdater.autoInstallOnAppQuit = false;
  };
  const fail = (): void => {
    for (const failed of errorListeners) {
      failed();
    }
  };
  autoUpdater.on('update-available', revoke);
  autoUpdater.on('update-downloaded', (info) => {
    revoke();
    downloads += 1;
    const download = downloads;
    void (async () => {
      const check = await checkDownloaded({
        publicKey,
        manifest: await fetchSignedRelease(serverUrl).catch(() => null),
        version: info.version,
        file: info.downloadedFile,
      }).catch(() => ({ ok: false, reason: 'other-file' }) as const);
      if (download !== downloads) {
        return;
      }
      if (!check.ok) {
        log.write('update', `서명이 맞지 않아 깔지 않음 ${info.version} ${check.reason}`);
        fail();
        return;
      }
      verified = { version: info.version, file: info.downloadedFile, sha512: check.sha512 };
      autoUpdater.autoInstallOnAppQuit = true;
      for (const listener of downloadedListeners) {
        listener(info.version);
      }
    })();
  });
  const installVerified = async (): Promise<void> => {
    const target = verified;
    if (target === null) {
      return;
    }
    const actual = await fileSha512(target.file).catch(() => null);
    if (verified !== target || actual !== target.sha512) {
      log.write('update', `받아 둔 파일이 바뀌어 깔지 않음 ${target.version}`);
      revoke();
      fail();
      return;
    }
    autoUpdater.quitAndInstall(true, true);
  };
  return {
    check: async () => {
      await autoUpdater.checkForUpdates();
    },
    // 묻는 화면 없이 깔고, 깐 뒤에 프로그램을 다시 띄운다. 서명을 확인한 그 파일이 그대로일 때만.
    install: () => {
      void installVerified();
    },
    onAvailable: (listener) => {
      autoUpdater.on('update-available', (info) => {
        listener(info.version);
      });
    },
    onDownloaded: (listener) => {
      downloadedListeners.push(listener);
    },
    onError: (listener) => {
      errorListeners.push(listener);
      autoUpdater.on('error', (error) => {
        log.write('update', `새 버전을 받지 못함 ${error.message}`);
        listener();
      });
    },
  };
}
