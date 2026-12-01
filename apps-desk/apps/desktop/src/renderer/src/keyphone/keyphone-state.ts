import type { RecordingState } from './keyphone-calls';
import type { PcSeat } from './pc-seat';

// 스스로 다시 붙어 보지 않는 끝. 사람이 손을 쓴 뒤(부품 등록 · 비밀번호 고침) "다시 연결"로 다시 해 본다.
export type KeyphoneStop =
  // 이 PC 에 키폰 보조 프로그램이 없다(설치가 깨졌거나 지워졌다).
  | 'absent'
  // 보조 프로그램은 있는데 Windows 가 띄워 주지 않았다(백신 · Windows 보안이 막았을 수 있다).
  | 'blocked'
  // 이 PC 에 키폰 연결 부품이 등록돼 있지 않다.
  | 'missing'
  // 부품은 있는데 올리지 못했다.
  | 'broken'
  // 센트릭스가 비밀번호를 받아 주지 않았다. 틀린 비밀번호를 되풀이해 넣으면 안 된다.
  | 'rejected'
  // 센트릭스에 없는 번호다.
  | 'unknown'
  // 붙자마자 끊기기를 되풀이했다. 같은 키폰에 다른 프로그램이 붙어 서로 밀어내는 것일 수 있다.
  | 'unstable';

// 이 PC 가 내 키폰에 붙어 있는가. 붙어 있어야 받는 순간을 서버가 알고(통화 중 표시) 녹음할 수 있다.
export type KeyphoneLink =
  // 내게 배정된 키폰이 없다. 붙을 곳이 없으니 화면에 아무것도 보이지 않는다.
  | 'none'
  | 'connecting'
  | 'on'
  // 끊긴 뒤 한참 못 붙었다. 뒤에서는 계속 다시 붙어 본다.
  | 'off'
  // 다른 프로그램이 이 키폰에 먼저 로그인해 있어 거절됐다(한 번호에는 한 프로그램만 붙는다).
  // 그 프로그램이 나가면 붙을 수 있어 뒤에서 천천히 다시 붙어 본다.
  | 'occupied'
  | KeyphoneStop;

export interface KeyphoneState {
  readonly link: KeyphoneLink;
  // 지금 내 키폰으로 하고 있는 통화의 녹음.
  readonly recording: RecordingState;
  // 내게 배정된 번호와, 이 PC 의 키폰으로 기억해 둔 번호. 배정된 키폰이 없으면 둘 다 null.
  readonly mySeat: PcSeat | null;
  readonly pcSeat: PcSeat | null;
}

// 이 PC 의 키폰과 내게 배정된 번호가 다른가. 다르면 눈앞의 전화가 울려도 내 화면에는 뜨지 않는다.
export function seatMismatch(state: KeyphoneState): boolean {
  return (
    state.mySeat !== null &&
    state.pcSeat !== null &&
    state.mySeat.number070 !== state.pcSeat.number070
  );
}
