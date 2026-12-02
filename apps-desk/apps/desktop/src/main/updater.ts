import { NO_UPDATE } from '../shared/update';

import type { UpdateState } from '../shared/update';

// 업데이트 도구 가운데 여기서 쓰는 것만 추린 모양.
export interface UpdateSource {
  // 새 버전이 있는지 묻는다. 있으면 받기 시작한다.
  readonly check: () => Promise<void>;
  // 받아 둔 새 버전을 깔고 프로그램을 다시 띄운다.
  readonly install: () => void;
  readonly onAvailable: (listener: (version: string) => void) => void;
  readonly onDownloaded: (listener: (version: string) => void) => void;
  readonly onError: (listener: () => void) => void;
}

export interface UpdaterOptions {
  // 설치본이고 받아 올 주소가 적혀 있을 때만 켠다. 꺼져 있으면 업데이트 도구를 건드리지 않는다.
  readonly enabled: boolean;
  // 켜져 있을 때 한 번 부른다.
  readonly connect: () => UpdateSource;
  readonly onState: (state: UpdateState) => void;
}

export interface Updater {
  readonly start: () => void;
  readonly getState: () => UpdateState;
  // "다시 시작" 단추. 다 받았을 때만 듣는다.
  readonly install: () => void;
}

// 우집사 서버의 업데이트 정보 자리: latest.yml(업데이트 도구가 읽는다)과 manifest(서명).
export const UPDATE_FEED_PATH = '/v1/desk/update';

// 새 버전이 있는지 묻는 간격. 프로그램은 알림 영역에 남아 며칠씩 켜져 있다.
export const CHECK_EVERY_MS = 4 * 60 * 60 * 1000;

// 새 버전을 뒤에서 받아 둔다. 적용은 상담사가 "다시 시작"을 누르거나 프로그램을 끌 때 한다 —
// 통화 중에 프로그램이 저절로 다시 뜨면 안 된다.
export function createUpdater(options: UpdaterOptions): Updater {
  let source: UpdateSource | null = null;
  let state: UpdateState = NO_UPDATE;

  function set(next: UpdateState): void {
    state = next;
    options.onState(next);
  }

  function check(): void {
    // 서버에 닿지 못해도 넘어간다. 다음 차례에 다시 묻는다.
    void source?.check().catch(() => undefined);
  }

  return {
    getState: () => state,
    start: () => {
      if (!options.enabled) {
        return;
      }
      const connected = options.connect();
      source = connected;
      connected.onAvailable((version) => {
        // 이미 다 받아 둔 것이 있으면 그 표시를 지우지 않는다.
        if (state.phase !== 'ready') {
          set({ phase: 'downloading', version });
        }
      });
      connected.onDownloaded((version) => {
        set({ phase: 'ready', version });
      });
      connected.onError(() => {
        // 받다가 끊겼다. 다음 차례에 다시 받는다.
        if (state.phase === 'downloading') {
          set(NO_UPDATE);
        }
      });
      check();
      setInterval(check, CHECK_EVERY_MS);
    },
    install: () => {
      if (state.phase === 'ready') {
        source?.install();
      }
    },
  };
}
