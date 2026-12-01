import type { KeyphoneCommand, KeyphoneEvent } from '../../../shared/keyphone';
import type { AuthStore } from '../app/auth-store';
import type { LiveStore } from '../live/live-store';
import type { EndedCall } from './keyphone-calls';
import type { KeyphoneState } from './keyphone-state';
import type { PcSeatMemory } from './pc-seat';
import type { Api } from '@desk/api';

// main 을 거쳐 키폰 보조 프로그램을 부린다.
export interface KeyphoneBridge {
  readonly start: () => void;
  readonly stop: () => void;
  readonly send: (command: KeyphoneCommand) => void;
  readonly onEvent: (listener: (event: KeyphoneEvent) => void) => () => void;
}

export interface KeyphoneStore {
  readonly getState: () => KeyphoneState;
  readonly subscribe: (listener: () => void) => () => void;
  // "다시 연결" 단추.
  readonly retry: () => void;
  // 이 PC 의 키폰을 내게 배정된 번호로 바꿔 기억한다(자리를 정말 옮겼을 때).
  readonly adoptSeat: () => void;
  // 그만 붙어 있는다. 걸어 둔 타이머를 모두 푼다.
  readonly dispose: () => void;
}

export interface KeyphoneStoreOptions {
  readonly api: Api;
  readonly auth: AuthStore;
  // 내 자리 카드. 끊긴 사이에 끝을 놓친 통화가 끝났는지를 여기서 안다.
  readonly live: Pick<LiveStore, 'getState' | 'subscribe'>;
  readonly bridge: KeyphoneBridge;
  readonly seats: PcSeatMemory;
  // 내 키폰으로 받은 통화가 끝났다. 서버에 받음 · 끝을 알린 뒤에 부른다.
  readonly onCallEnded?: (call: EndedCall) => void;
  // 붙지 못한 까닭 가운데 여기서만 아는 것을 연결 기록에 남긴다. 보조 프로그램이 알린 것은 main 이 남긴다.
  readonly log?: ((text: string) => void) | undefined;
}
