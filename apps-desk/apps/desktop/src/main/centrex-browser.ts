import { BrowserWindow, session } from 'electron';

import { t } from '@desk/ui/i18n';

import { isCentrexUrl } from './centrex-pages';

import type { CentrexBrowser } from './recording-fetch-types';
import type { DownloadItem, Event, WebContents } from 'electron';

export interface CentrexBrowserOptions {
  // 인증 창의 제목.
  readonly title: string;
  readonly userAgent: string;
  // 프로그램을 끄는 중인가. 아니면 닫기는 창을 감추기만 한다.
  readonly isQuitting: () => boolean;
}

// 다른 창과 쿠키를 나누지 않는다. 디스크에 남기지도 않는다 — 프로그램을 끄면 로그인도 사라진다.
const PARTITION = 'centrex';
const WIDTH = 620;
const HEIGHT = 580;
// 화면이 다 뜬 뒤 이만큼 더 조용하면 가라앉은 것으로 본다. 다 뜨자마자 스크립트로 한 번 더 옮겨 가는 화면이 있다.
const SETTLE_MS = 1_200;
const LOAD_TIMEOUT_MS = 30_000;
// 받기를 시키고 이 안에 시작되지 않으면 못 받은 것으로 본다. 시작된 뒤에는 다 받을 때까지 이만큼 준다.
const DOWNLOAD_START_MS = 30_000;
const DOWNLOAD_TIMEOUT_MS = 5 * 60 * 1000;
// 주소를 여는 도중에 페이지가 스스로 다른 곳으로 옮겨 가면 이 오류가 온다. 못 연 것이 아니다.
const ABORTED = 'ERR_ABORTED';

interface PendingDownload {
  readonly file: string;
  // 받기가 시작됐다.
  readonly begun: () => void;
  readonly settle: (error: Error | null) => void;
  started: boolean;
}

// 센트릭스 웹 관리 화면을 여는 창. 로그인 · 목록 읽기는 감춘 채로 하고, 보안문자를 넣을 때만 사람에게 보인다.
// 남의 페이지를 여는 창이라 우리 화면과 섞이지 않게 한다: 따로 둔 세션, 통로(preload) 없음, 센트릭스 밖으로는 못 감,
// 새 창 · 권한 요청 · 알림 대화상자는 모두 막는다.
export function createCentrexBrowser(options: CentrexBrowserOptions): CentrexBrowser {
  let window: BrowserWindow | null = null;
  // 우리가 화면을 넘기는 중이다. 이때 화면이 바뀌는 것은 사람이 한 일이 아니다.
  let driving = 0;
  let movedTimer: ReturnType<typeof setTimeout> | undefined;
  let pending: PendingDownload | null = null;
  // 세션은 창을 새로 만들어도 같은 것이다. 받기 · 권한을 다루는 것은 한 번만 건다.
  let prepared = false;
  const movedListeners = new Set<() => void>();

  function onDownload(event: Event, item: DownloadItem): void {
    const current = pending;
    if (current === null || current.started) {
      // 우리가 시킨 것이 아니다(사람이 창에서 누른 받기 등). 저장할 곳을 묻는 창을 띄우지 않는다.
      event.preventDefault();
      return;
    }
    current.started = true;
    current.begun();
    item.setSavePath(current.file);
    item.once('done', (_done, state) => {
      current.settle(state === 'completed' ? null : new Error(`받다가 끊김 ${state}`));
    });
  }

  function keepInside(details: Event & { readonly url: string }): void {
    if (!isCentrexUrl(details.url)) {
      details.preventDefault();
    }
  }

  function create(): BrowserWindow {
    const created = new BrowserWindow({
      width: WIDTH,
      height: HEIGHT,
      show: false,
      title: t(options.title),
      autoHideMenuBar: true,
      minimizable: false,
      maximizable: false,
      fullscreenable: false,
      webPreferences: {
        partition: PARTITION,
        sandbox: true,
        contextIsolation: true,
        nodeIntegration: false,
        // 페이지의 알림 대화상자(alert)는 감춘 창에서도 화면 한가운데에 뜬다. 모두 끈다.
        disableDialogs: true,
        // 감춘 채로 화면을 넘기고 읽는다.
        backgroundThrottling: false,
      },
    });
    const contents = created.webContents;
    contents.setUserAgent(options.userAgent);
    contents.setWindowOpenHandler(() => ({ action: 'deny' }));
    contents.on('will-navigate', keepInside);
    contents.on('will-redirect', keepInside);
    if (!prepared) {
      prepared = true;
      contents.session.setPermissionRequestHandler((_contents, _permission, answer) => {
        answer(false);
      });
      contents.session.on('will-download', onDownload);
    }
    contents.on('did-stop-loading', () => {
      if (driving === 0) {
        clearTimeout(movedTimer);
        movedTimer = setTimeout(tellMoved, SETTLE_MS);
      }
    });
    // 제목은 페이지가 아니라 우리가 정한 것으로 둔다.
    created.on('page-title-updated', (event) => {
      event.preventDefault();
    });
    created.on('close', (event) => {
      if (!options.isQuitting()) {
        event.preventDefault();
        created.hide();
      }
    });
    created.on('closed', () => {
      if (window === created) {
        window = null;
      }
    });
    return created;
  }

  function tellMoved(): void {
    if (driving === 0) {
      for (const listener of movedListeners) {
        listener();
      }
    }
  }

  function ensure(): BrowserWindow {
    window ??= create();
    return window;
  }

  // 화면이 다 뜨고 더 옮겨 가지 않을 때까지 기다린다. 한참 걸리면 그만 기다린다(그때의 화면을 읽게 된다).
  async function settled(contents: WebContents): Promise<void> {
    return new Promise((resolve) => {
      let quiet: ReturnType<typeof setTimeout> | undefined;
      const onStop = (): void => {
        clearTimeout(quiet);
        quiet = setTimeout(done, SETTLE_MS);
      };
      const onStart = (): void => {
        clearTimeout(quiet);
      };
      const limit = setTimeout(done, LOAD_TIMEOUT_MS);
      function done(): void {
        clearTimeout(quiet);
        clearTimeout(limit);
        if (!contents.isDestroyed()) {
          contents.off('did-stop-loading', onStop);
          contents.off('did-start-loading', onStart);
          contents.off('destroyed', done);
        }
        resolve();
      }
      contents.on('did-stop-loading', onStop);
      contents.on('did-start-loading', onStart);
      contents.once('destroyed', done);
      if (!contents.isLoading()) {
        onStop();
      }
    });
  }

  async function drive<Value>(action: (contents: WebContents) => Promise<Value>): Promise<Value> {
    const contents = ensure().webContents;
    driving += 1;
    clearTimeout(movedTimer);
    try {
      const value = await action(contents);
      await settled(contents);
      return value;
    } finally {
      driving -= 1;
    }
  }

  return {
    open: async (url) =>
      drive(async (contents) => {
        try {
          await contents.loadURL(url);
        } catch (error) {
          if (!(error instanceof Error) || !error.message.includes(ABORTED)) {
            throw error;
          }
        }
      }),
    run: async (script) =>
      drive(async (contents): Promise<unknown> => contents.executeJavaScript(script, true)),
    page: async () => {
      const contents = ensure().webContents;
      const html: unknown = await contents.executeJavaScript(
        'document.documentElement ? document.documentElement.outerHTML : ""',
        true,
      );
      return { url: contents.getURL(), html: typeof html === 'string' ? html : '' };
    },
    download: async (url, file) =>
      new Promise((resolve, reject) => {
        let limit: ReturnType<typeof setTimeout> | undefined;
        const current: PendingDownload = {
          file,
          started: false,
          begun: () => {
            clearTimeout(limit);
            limit = setTimeout(() => {
              current.settle(new Error('다 받지 못함'));
            }, DOWNLOAD_TIMEOUT_MS);
          },
          settle: (error) => {
            clearTimeout(limit);
            if (pending === current) {
              pending = null;
            }
            if (error === null) {
              resolve();
            } else {
              reject(error);
            }
          },
        };
        limit = setTimeout(() => {
          current.settle(new Error('받기가 시작되지 않음'));
        }, DOWNLOAD_START_MS);
        pending = current;
        ensure().webContents.downloadURL(url);
      }),
    show: () => {
      const target = ensure();
      target.show();
      target.focus();
    },
    hide: () => {
      window?.hide();
    },
    onMoved: (listener) => {
      movedListeners.add(listener);
    },
    forget: () => {
      clearTimeout(movedTimer);
      pending?.settle(new Error('그만둠'));
      const closing = window;
      window = null;
      closing?.destroy();
      void session.fromPartition(PARTITION).clearStorageData();
    },
  };
}
