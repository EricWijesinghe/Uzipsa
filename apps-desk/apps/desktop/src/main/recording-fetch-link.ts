import type { KeyphoneCommand, KeyphoneEvent } from '../shared/keyphone';
import type { RecordingFetch } from './recording-fetch-types';

export interface RecordingFetchLink {
  // 상담 창이 키폰 보조 프로그램에 시킨 것.
  readonly onCommand: (command: KeyphoneCommand) => void;
  // 보조 프로그램이 알린 것.
  readonly onEvent: (event: KeyphoneEvent) => void;
  // 로그아웃했다.
  readonly signedOut: () => void;
}

// 녹음 파일 받기를 키폰 연결에 잇는다: 키폰에 로그인되면 같은 번호 · 비밀번호로 받기 시작하고,
// 받은 통화가 끝나면 곧 받아 본다. 로그인 정보를 따로 묻지 않는다 — 상담 창이 키폰에 넘긴 것을 지나가는 길에 본다.
export function linkRecordingFetch(
  fetch: Pick<RecordingFetch, 'start' | 'stop' | 'fetchSoon'>,
  log: (text: string) => void,
): RecordingFetchLink {
  let login: { readonly id: string; readonly password: string } | null = null;

  return {
    onCommand: (command) => {
      if (command.type === 'login') {
        login = { id: command.id, password: command.password };
      }
    },
    onEvent: (event) => {
      if (event.type === 'login' && event.ok && login !== null) {
        if (event.exten === null) {
          log('키폰이 내선을 알려 주지 않아 녹음 파일을 받지 못함');
        } else {
          fetch.start({ ...login, exten: event.exten });
        }
      } else if (event.type === 'ended' && event.answered) {
        fetch.fetchSoon();
      }
    },
    signedOut: () => {
      login = null;
      fetch.stop();
    },
  };
}
