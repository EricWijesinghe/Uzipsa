import { net } from 'electron';

import { autoUpdater } from 'electron-updater';

import { checkDownloaded } from './update-signature';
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

async function fetchSignedRelease(serverUrl: string): Promise<unknown> {
  const response = await net.fetch(`${serverUrl}${UPDATE_FEED_PATH}/manifest`, {
    cache: 'no-store',
  });
  return response.ok ? response.json() : null;
}

// 업데이트 도구를 우리가 쓰는 모양으로 잇는다. 새 버전은 우집사 서버의 업데이트 정보에서 뒤에서 받아 둔다.
// 받은 파일은 서명을 확인한 뒤에야 "다시 시작"과 끌 때 설치가 켜진다. 확인 전에는 끄더라도 깔리지 않는다.
export function connectSignedUpdater(options: SignedUpdaterOptions): UpdateSource {
  const { serverUrl, publicKey, log } = options;
  autoUpdater.autoDownload = true;
  autoUpdater.autoInstallOnAppQuit = false;
  // 조각 받기는 서버 밖(blockmap)을 더 부른다. 늘 파일 하나를 통째로 받아 해시를 맞춘다.
  autoUpdater.disableDifferentialDownload = true;
  autoUpdater.setFeedURL({ provider: 'generic', url: `${serverUrl}${UPDATE_FEED_PATH}` });
  let verified: string | null = null;
  const errorListeners: (() => void)[] = [];
  return {
    check: async () => {
      await autoUpdater.checkForUpdates();
    },
    // 묻는 화면 없이 깔고, 깐 뒤에 프로그램을 다시 띄운다. 서명을 확인한 버전만.
    install: () => {
      if (verified !== null) {
        autoUpdater.quitAndInstall(true, true);
      }
    },
    onAvailable: (listener) => {
      autoUpdater.on('update-available', (info) => {
        listener(info.version);
      });
    },
    onDownloaded: (listener) => {
      autoUpdater.on('update-downloaded', (info) => {
        void (async () => {
          const check = await checkDownloaded({
            publicKey,
            manifest: await fetchSignedRelease(serverUrl).catch(() => null),
            version: info.version,
            file: info.downloadedFile,
          });
          if (!check.ok) {
            log.write('update', `서명이 맞지 않아 깔지 않음 ${info.version} ${check.reason}`);
            for (const failed of errorListeners) {
              failed();
            }
            return;
          }
          verified = info.version;
          autoUpdater.autoInstallOnAppQuit = true;
          listener(info.version);
        })();
      });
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
