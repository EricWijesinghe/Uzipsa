import { isRejection } from '@desk/api';

import { describeError } from '../app/connection-log';

import { createCallReporter } from './keyphone-calls';
import { createReconnectPace, occupiedRetryDelay } from './keyphone-pace';
import { recallPcSeat } from './pc-seat';

import type { KeyphoneEvent } from '../../../shared/keyphone';
import type { KeyphoneLink, KeyphoneState, KeyphoneStop } from './keyphone-state';
import type { KeyphoneStore, KeyphoneStoreOptions } from './keyphone-store-types';

// 붙어 있는 동안 서버에 알리는 간격. 서버는 이 소식이 3분 넘게 끊기면 꺼진 것으로 본다.
export const HEARTBEAT_MS = 60_000;
// 한 번 붙어 보는 데 주는 시간. 보조 프로그램이 뜨고 로그인까지 이 안에 못 끝내면 다시 해 본다.
export const ATTEMPT_TIMEOUT_MS = 15_000;
// 이만큼 못 붙으면 "끊김"으로 보이고 단추를 낸다. 서버 연결과 같은 기준이다.
export const GIVE_UP_MS = 30_000;

// 로그인해 있는 동안 내 키폰에 붙어 있는다: 보조 프로그램을 띄우고, 서버에서 받은 로그인 정보로 키폰에 로그인한다.
// 끊기면 스스로 다시 붙는다. 붙어 있는 동안의 받음 · 끝 · 녹음은 통화 알림이(keyphone-calls)가 맡는다.
export function createKeyphoneStore(options: KeyphoneStoreOptions): KeyphoneStore {
  const { api, auth, live, bridge, seats } = options;
  const listeners = new Set<() => void>();
  let state: KeyphoneState = { link: 'none', recording: 'idle', mySeat: null, pcSeat: null };
  // 지금 붙어 있으려는 키폰.
  let phoneId: number | null = null;
  // 내 키폰의 내선. 로그인 결과로 안다.
  let exten: string | null = null;
  // 붙어 보기를 새로 시작하거나 그만둘 때마다 는다. 앞선 시도가 늦게 돌려준 답을 버리는 데 쓴다.
  let attempt = 0;
  // 붙어 보는 중이거나 붙어 있다. 거짓이면 다음 시도를 기다리는 중이다 — 그때 온 문제는 이미 셈한 것이다.
  let engaged = false;
  const pace = createReconnectPace();
  // 다른 프로그램이 쓰고 있다고 거절된 것이 잇달아 몇 번째인가.
  let occupiedTries = 0;
  let attemptTimer: ReturnType<typeof setTimeout> | undefined;
  let retryTimer: ReturnType<typeof setTimeout> | undefined;
  let giveUpTimer: ReturnType<typeof setTimeout> | undefined;
  let heartbeatTimer: ReturnType<typeof setInterval> | undefined;

  function change(next: KeyphoneState): void {
    state = next;
    for (const listener of listeners) {
      listener();
    }
  }

  function set(link: KeyphoneLink): void {
    if (link !== state.link) {
      change({ ...state, link });
    }
  }

  const calls = createCallReporter({
    api,
    send: bridge.send,
    onRecording: (recording) => {
      change({ ...state, recording });
    },
    onCallEnded: (call) => {
      options.onCallEnded?.(call);
    },
  });

  function clearTimers(): void {
    clearTimeout(attemptTimer);
    clearTimeout(retryTimer);
    clearTimeout(giveUpTimer);
    clearInterval(heartbeatTimer);
    // 여기를 거치면 붙어 보기를 그만두거나 처음부터 다시 한다. 세던 것도 버린다.
    pace.reset();
    occupiedTries = 0;
  }

  function connect(): void {
    clearTimeout(retryTimer);
    clearTimeout(attemptTimer);
    attempt += 1;
    engaged = true;
    attemptTimer = setTimeout(() => {
      options.log?.('시한 안에 붙지 못함');
      fail();
    }, ATTEMPT_TIMEOUT_MS);
    bridge.start();
  }

  function giveUpLater(): void {
    clearTimeout(giveUpTimer);
    giveUpTimer = setTimeout(() => {
      if (state.link === 'connecting') {
        set('off');
      }
    }, GIVE_UP_MS);
  }

  // 붙지 못했거나 붙어 있다가 끊겼다. 조금 뒤에 다시 붙어 본다.
  function fail(): void {
    const id = phoneId;
    // 한 번의 시도는 한 번만 실패로 친다. 로그인 실패 · 끊김 · 꺼짐이 잇달아 와도 기다리는 시간은 한 번만 는다.
    if (id === null || !engaged) {
      return;
    }
    engaged = false;
    attempt += 1;
    clearTimeout(attemptTimer);
    // 이 시도의 보조 프로그램은 끈다. 살려 두면 시한을 넘겨 온 로그인 성공이 붙은 것으로 잡히고,
    // 걸어 둔 다음 시도가 그 연결을 다시 끊는다.
    bridge.stop();
    calls.linkLost();
    if (state.link === 'on') {
      clearInterval(heartbeatTimer);
      // 못 알려도 서버가 소식이 끊긴 것으로 알아챈다.
      void api.phones.programDisconnected(id).catch(() => undefined);
      if (pace.dropped()) {
        options.log?.('붙자마자 끊기기를 되풀이해 다시 붙지 않음');
        // 보조 프로그램은 위에서 껐다. 다음 시도를 걸지 않는다.
        clearTimers();
        set('unstable');
        return;
      }
      set('connecting');
      giveUpLater();
    } else if (state.link === 'occupied') {
      // 이번에는 다른 까닭으로 못 붙었다. 다른 프로그램이 쓰고 있다는 말을 그대로 두지 않는다.
      occupiedTries = 0;
      set('connecting');
      giveUpLater();
    }
    clearTimeout(retryTimer);
    retryTimer = setTimeout(connect, pace.nextDelay());
  }

  // 다른 프로그램이 이 키폰에 먼저 로그인해 있다. 그 프로그램이 나가면 붙을 수 있으니 천천히 다시 붙어 본다.
  // 다시 붙어 보는 동안에도 화면의 말은 그대로 둔다 — 같은 까닭으로 또 거절될 것이 거의 틀림없다.
  function waitForOther(): void {
    engaged = false;
    attempt += 1;
    clearTimeout(attemptTimer);
    clearTimeout(giveUpTimer);
    clearTimeout(retryTimer);
    bridge.stop();
    if (state.link !== 'occupied') {
      options.log?.('다른 프로그램이 이 키폰에 로그인해 있음. 천천히 다시 붙어 봄');
    }
    set('occupied');
    retryTimer = setTimeout(connect, occupiedRetryDelay(occupiedTries));
    occupiedTries += 1;
  }

  // 스스로 다시 붙지 않는 끝. 보조 프로그램도 꺼 둔다.
  function settle(link: KeyphoneStop): void {
    clearTimers();
    engaged = false;
    bridge.stop();
    set(link);
  }

  function begin(): void {
    clearTimers();
    set('connecting');
    giveUpLater();
    connect();
  }

  function logIn(id: number): void {
    const mine = attempt;
    const current = (): boolean => mine === attempt && phoneId === id;
    api.phones.centrexLogin(id).then(
      (login) => {
        if (current()) {
          bridge.send({ type: 'login', id: login.number070, password: login.password });
        }
      },
      (error: unknown) => {
        if (current()) {
          options.log?.(`키폰 로그인 정보를 받지 못함 ${describeError(error)}`);
          recheckIfRejected(error);
          fail();
        }
      },
    );
  }

  // 서버가 이 키폰을 내 것으로 보지 않는다(관리자가 배정을 풀었거나 바꿨다). 내 정보를 다시 받아 맞는 키폰으로 옮겨 간다.
  function recheckIfRejected(error: unknown): void {
    if (isRejection(error)) {
      void auth.refreshProfile();
    }
  }

  function connected(id: number): void {
    if (state.link === 'on') {
      return;
    }
    clearTimeout(attemptTimer);
    clearTimeout(retryTimer);
    clearTimeout(giveUpTimer);
    pace.connected();
    set('on');
    const beat = (): void => {
      // 한 번 못 알려도 다음 차례에 다시 알린다.
      api.phones.programConnected(id).catch(recheckIfRejected);
    };
    beat();
    heartbeatTimer = setInterval(beat, HEARTBEAT_MS);
  }

  function onReady(id: number, event: Extract<KeyphoneEvent, { type: 'ready' }>): void {
    if (event.available) {
      logIn(id);
    } else {
      settle(event.reason === 'notInstalled' ? 'missing' : 'broken');
    }
  }

  function onLogin(id: number, event: Extract<KeyphoneEvent, { type: 'login' }>): void {
    if (event.ok) {
      exten = event.exten;
      connected(id);
    } else if (event.reason === 'failed') {
      fail();
    } else if (event.reason === 'inUse') {
      waitForOther();
    } else {
      settle(event.reason === 'notFound' ? 'unknown' : 'rejected');
    }
  }

  // 내 키폰의 받음 · 끝. 붙어 있다고 확인된 동안의 것만 서버에 알린다.
  function onCall(id: number, event: Extract<KeyphoneEvent, { type: 'answered' | 'ended' }>): void {
    if (state.link !== 'on') {
      return;
    }
    if (event.type === 'answered') {
      calls.answered(id, event.callerNumber);
    } else {
      calls.ended(id, event.answered, exten);
    }
  }

  function onEvent(event: KeyphoneEvent): void {
    const id = phoneId;
    // 다음 시도를 기다리는 동안 온 것은 이미 끈 보조 프로그램의 것이다.
    if (id === null || !engaged) {
      return;
    }
    switch (event.type) {
      case 'ready':
        onReady(id, event);
        break;
      case 'missing':
      case 'blocked':
        settle(event.type === 'missing' ? 'absent' : 'blocked');
        break;
      case 'login':
        onLogin(id, event);
        break;
      case 'answered':
      case 'ended':
        onCall(id, event);
        break;
      case 'record':
        calls.recordResult(event.ok);
        break;
      case 'error':
        // 붙어 있는 동안의 문제는 연결이 끊긴 것이 아니다. 붙는 중이었으면 이번 시도가 틀어진 것이다.
        if (state.link !== 'on') {
          fail();
        }
        break;
      case 'disconnected':
      case 'exited':
        fail();
        break;
    }
  }

  function follow(): void {
    const current = auth.getState();
    const phone = current.status === 'signed-in' ? (current.profile.phones[0] ?? null) : null;
    const next = phone?.id ?? null;
    if (next === phoneId) {
      return;
    }
    if (phoneId !== null) {
      clearTimers();
      engaged = false;
      bridge.stop();
    }
    phoneId = next;
    // 앞사람의 시도가 늦게 돌려주는 답을 버린다.
    attempt += 1;
    exten = null;
    calls.reset();
    if (phone === null) {
      change({ ...state, link: 'none', mySeat: null, pcSeat: null });
    } else {
      const mySeat = { label: phone.label, number070: phone.number070 };
      change({ ...state, mySeat, pcSeat: recallPcSeat(seats, mySeat) });
      begin();
    }
  }

  // 통화 중에 키폰과 끊기면 그 통화의 끝 알림은 오지 않는다. 서버가 끝났다고 알리면(내 자리 카드) 그때 마무리한다.
  function followLive(): void {
    const callId = calls.orphanCallId();
    const ended = live
      .getState()
      .cards.some((each) => each.card.callId === callId && each.card.status !== 'RINGING');
    if (ended) {
      calls.orphanEnded(exten);
    }
  }

  const stopListening = bridge.onEvent(onEvent);
  const stopFollowing = auth.subscribe(follow);
  const stopWatching = live.subscribe(followLive);
  follow();

  return {
    getState: () => state,
    subscribe: (listener) => {
      listeners.add(listener);
      return () => {
        listeners.delete(listener);
      };
    },
    retry: () => {
      if (phoneId !== null && state.link !== 'on') {
        begin();
      }
    },
    adoptSeat: () => {
      const { mySeat } = state;
      if (mySeat !== null) {
        seats.store(mySeat);
        change({ ...state, pcSeat: mySeat });
      }
    },
    dispose: () => {
      stopListening();
      stopFollowing();
      stopWatching();
      clearTimers();
      calls.reset();
      phoneId = null;
      attempt += 1;
    },
  };
}
