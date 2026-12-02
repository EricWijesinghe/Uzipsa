// 녹음 파일 가져오기. 녹음은 센트릭스가 하고 파일도 센트릭스에 쌓인다. 프로그램이 내 키폰 번호로 센트릭스 웹 관리 화면에
// 로그인해 녹취 목록의 파일을 이 PC 의 녹취 폴더로 내려받는다. 로그인한 뒤 사람이 보안문자를 한 번 넣어야 한다.

export const RECORDING_FETCH_FAILURES = ['rejected', 'unreachable', 'unreadable'] as const;
// rejected 는 센트릭스가 로그인을 받지 않은 것이다. 같은 값으로 다시 해 봐도 같고, 잇달아 틀리면 번호가 잠길 수 있어 다시 하지 않는다.
// unreachable 은 센트릭스에 닿지 못한 것이라 스스로 다시 해 본다. unreadable 은 화면이 알던 모양이 아닌 것이다.
export type RecordingFetchFailure = (typeof RECORDING_FETCH_FAILURES)[number];

export type RecordingFetchState =
  // 받고 있지 않다(키폰에 붙기 전이거나 로그아웃했다).
  | { readonly phase: 'idle' }
  | { readonly phase: 'signingIn' }
  // 사람이 보안문자를 넣어야 한다.
  | { readonly phase: 'needsCaptcha' }
  | { readonly phase: 'ready' }
  | { readonly phase: 'failed'; readonly reason: RecordingFetchFailure };

export const NO_RECORDING_FETCH: RecordingFetchState = { phase: 'idle' };

const PLAIN_PHASES = ['idle', 'signingIn', 'needsCaptcha', 'ready'] as const;

export function isRecordingFetchState(value: unknown): value is RecordingFetchState {
  if (typeof value !== 'object' || value === null || !('phase' in value)) {
    return false;
  }
  if (PLAIN_PHASES.some((phase) => phase === value.phase)) {
    return true;
  }
  return (
    value.phase === 'failed' &&
    'reason' in value &&
    RECORDING_FETCH_FAILURES.some((reason) => reason === value.reason)
  );
}

export function sameRecordingFetchState(
  one: RecordingFetchState,
  other: RecordingFetchState,
): boolean {
  if (one.phase !== other.phase) {
    return false;
  }
  return one.phase !== 'failed' || other.phase !== 'failed' || one.reason === other.reason;
}
