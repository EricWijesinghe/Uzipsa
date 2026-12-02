import type { RecordingQuery } from '../../../shared/recordings';
import type { AuthStore } from '../app/auth-store';
import type { EndedCall } from '../keyphone/keyphone-calls';
import type { Api } from '@desk/api';

export interface RecordingsState {
  // 이 PC 에서 찾은, 통화마다의 녹음 파일 이름. 내 키폰으로 받아 이 프로그램이 켜져 있는 동안 끝난 통화의 것이다.
  readonly files: ReadonlyMap<number, string>;
}

export interface RecordingsStore {
  readonly getState: () => RecordingsState;
  readonly subscribe: (listener: () => void) => () => void;
  // 내 키폰으로 받은 통화가 끝났다. 녹음 파일이 녹취 폴더에 놓이면 서버에 알린다.
  readonly track: (call: EndedCall) => void;
  readonly dispose: () => void;
}

export interface RecordingsStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  // 이 PC 의 녹취 폴더에서 그 통화의 녹음 파일을 찾는다. 아직 없으면 null.
  readonly locate: (query: RecordingQuery) => Promise<string | null>;
}

// 통화가 끝난 뒤 녹음 파일을 찾아보는 때. 파일은 통화가 끝나고 조금 뒤에 PC 로 들어온다.
// 마지막 간격으로 되풀이하다가 GIVE_UP 을 넘기면 그만 찾는다 — 서버도 그 무렵부터 "녹음 안 된 전화"로 센다.
export const LOCATE_DELAYS_MS = [5_000, 15_000, 30_000, 60_000] as const;
export const LOCATE_GIVE_UP_MS = 10 * 60_000;
// 찾은 파일을 서버에 못 알렸을 때 해 보는 횟수와 그 사이.
const REPORT_ATTEMPTS = 3;
const REPORT_RETRY_MS = 5_000;

// 내 키폰으로 받은 통화의 녹음 파일이 이 PC 의 녹취 폴더에 놓였는지 살피고, 놓였으면 서버에 그 이름을 남긴다.
// 파일은 올리지 않는다 — 서버에는 "녹음됨 · 파일 이름 · 어느 자리"만 남는다.
export function createRecordingsStore(options: RecordingsStoreOptions): RecordingsStore {
  const { api, auth } = options;
  const listeners = new Set<() => void>();
  const timers = new Set<ReturnType<typeof setTimeout>>();
  let state: RecordingsState = { files: new Map() };
  // 로그인한 사람이 바뀌면 는다. 앞사람의 통화를 뒤늦게 알리지 않는다.
  let session = 0;

  function later(run: () => void, ms: number): void {
    const timer = setTimeout(() => {
      timers.delete(timer);
      run();
    }, ms);
    timers.add(timer);
  }

  function found(callId: number, fileName: string): void {
    state = { files: new Map([...state.files, [callId, fileName]]) };
    for (const listener of listeners) {
      listener();
    }
  }

  // 찾고 있는 통화 하나. session 은 찾기 시작할 때의 로그인이다.
  interface Search {
    readonly session: number;
    readonly call: EndedCall;
    readonly callId: number;
  }

  function report(search: Search, fileName: string, left: number): void {
    const { call, callId } = search;
    api.calls.reportRecording(callId, { phoneId: call.phoneId, fileName }).catch(() => {
      if (left > 1 && search.session === session) {
        later(() => {
          report(search, fileName, left - 1);
        }, REPORT_RETRY_MS);
      }
    });
  }

  function look(search: Search, step: number, waited: number): void {
    const { call } = search;
    const delay = LOCATE_DELAYS_MS[Math.min(step, LOCATE_DELAYS_MS.length - 1)] ?? 0;
    if (waited + delay > LOCATE_GIVE_UP_MS) {
      return;
    }
    const again = (): void => {
      if (search.session === session) {
        look(search, step + 1, waited + delay);
      }
    };
    later(() => {
      const query = {
        exten: call.exten,
        callerNumber: call.callerNumber,
        answeredAt: call.answeredAt.getTime(),
        endedAt: call.endedAt.getTime(),
      };
      options.locate(query).then((fileName) => {
        if (fileName === null) {
          again();
        } else if (search.session === session) {
          found(search.callId, fileName);
          report(search, fileName, REPORT_ATTEMPTS);
        }
      }, again);
    }, delay);
  }

  function clear(): void {
    session += 1;
    for (const timer of timers) {
      clearTimeout(timer);
    }
    timers.clear();
  }

  const stopFollowing = auth.subscribe(() => {
    if (auth.getState().status !== 'signed-in' && (timers.size > 0 || state.files.size > 0)) {
      clear();
      state = { files: new Map() };
      for (const listener of listeners) {
        listener();
      }
    }
  });

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    track: (call) => {
      // 서버가 어느 통화인지 모르면 남길 곳이 없다.
      if (call.callId !== null) {
        look({ session, call, callId: call.callId }, 0, 0);
      }
    },
    dispose: () => {
      stopFollowing();
      clear();
    },
  };
}
