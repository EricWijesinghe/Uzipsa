// 키폰 연결. 상담 창이 main 을 거쳐 키폰 보조 프로그램(내 키폰에 붙는 작은 Windows 프로그램)과 주고받는 것.
// 보조 프로그램과는 한 줄에 JSON 하나씩 주고받는다. 여기에는 상담 창이 쓰는 것만 추려 둔다.

// 센트릭스의 070 번호와 비밀번호는 이보다 길 수 없다. 터무니없는 값이 보조 프로그램까지 가지 않게 한다.
const ID_MAX_LENGTH = 32;
const PASSWORD_MAX_LENGTH = 128;
const CALLER_NUMBER_MAX_LENGTH = 32;
const EXTEN_MAX_LENGTH = 16;

// 상담 창 → 보조 프로그램.
export type KeyphoneCommand =
  // 비밀번호는 서버에서 받은 것을 그대로 넘긴다. 어디에도 적어 두지 않는다.
  | { readonly type: 'login'; readonly id: string; readonly password: string }
  // 지금 하고 있는 통화의 녹음을 시작한다. 통화가 끝나면 녹음도 끝난다.
  | { readonly type: 'startRecord' };

export const KEYPHONE_LOGIN_FAILURES = ['notFound', 'wrongPassword', 'inUse', 'failed'] as const;
// notFound · wrongPassword 는 다시 해 봐도 같다. inUse 는 다른 프로그램이 그 번호로 먼저 로그인해 있는 것이라
// 그 프로그램이 나가면 된다. failed 는 그 밖의 실패다.
export type KeyphoneLoginFailure = (typeof KEYPHONE_LOGIN_FAILURES)[number];

export const KEYPHONE_UNAVAILABLE_REASONS = ['notInstalled', 'failed'] as const;
// notInstalled 는 이 PC 에 키폰 연결 부품이 등록돼 있지 않은 것, failed 는 있는데 올리지 못한 것이다.
export type KeyphoneUnavailable = (typeof KEYPHONE_UNAVAILABLE_REASONS)[number];

// 보조 프로그램 → 상담 창.
export type KeyphoneEvent =
  // 보조 프로그램이 떴다. available 이 거짓이면 키폰 연결 부품을 쓸 수 없다.
  | { readonly type: 'ready'; readonly available: true }
  | { readonly type: 'ready'; readonly available: false; readonly reason: KeyphoneUnavailable }
  // exten 은 내 키폰의 내선. 녹음 파일의 이름이 이것으로 시작한다. 모르면 null.
  | { readonly type: 'login'; readonly ok: true; readonly exten: string | null }
  | { readonly type: 'login'; readonly ok: false; readonly reason: KeyphoneLoginFailure }
  // 내 키폰이 걸려 온 전화를 받았다. 상대 번호를 모르면 null.
  | { readonly type: 'answered'; readonly callerNumber: string | null }
  // 걸려 온 전화가 끝났다. answered 가 거짓이면 받지 않은 채 끝났다.
  | { readonly type: 'ended'; readonly answered: boolean }
  // 녹음을 시작하라고 시킨 결과.
  | { readonly type: 'record'; readonly ok: boolean }
  // 키폰과의 연결이 끊겼다.
  | { readonly type: 'disconnected' }
  // 시킨 일을 하다 보조 프로그램 안에서 문제가 났다.
  | { readonly type: 'error' }
  // 아래 셋은 main 이 만든다: 이 PC 에 보조 프로그램이 없다 / 있는데 Windows 가 띄워 주지 않았다 / 보조 프로그램이 꺼졌다.
  | { readonly type: 'missing' }
  | { readonly type: 'blocked' }
  | { readonly type: 'exited' };

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isText(value: unknown, maxLength: number): value is string {
  return typeof value === 'string' && value !== '' && value.length <= maxLength;
}

function isLoginFailure(value: unknown): value is KeyphoneLoginFailure {
  return KEYPHONE_LOGIN_FAILURES.some((reason) => reason === value);
}

export function isKeyphoneCommand(value: unknown): value is KeyphoneCommand {
  if (!isRecord(value)) {
    return false;
  }
  if (value['type'] === 'startRecord') {
    return true;
  }
  return (
    value['type'] === 'login' &&
    isText(value['id'], ID_MAX_LENGTH) &&
    isText(value['password'], PASSWORD_MAX_LENGTH)
  );
}

function loginEvent(value: Record<string, unknown>): KeyphoneEvent {
  if (value['ok'] === true) {
    const exten = value['exten'];
    return { type: 'login', ok: true, exten: isText(exten, EXTEN_MAX_LENGTH) ? exten : null };
  }
  const reason = value['reason'];
  return { type: 'login', ok: false, reason: isLoginFailure(reason) ? reason : 'failed' };
}

function readyEvent(value: Record<string, unknown>): KeyphoneEvent {
  if (value['available'] === true) {
    return { type: 'ready', available: true };
  }
  // 까닭을 모르면 올리지 못한 것으로 본다 — "부품이 없다"고 잘못 알리면 있는 부품을 다시 깔게 된다.
  const reason = value['reason'] === 'notInstalled' ? 'notInstalled' : 'failed';
  return { type: 'ready', available: false, reason };
}

// 보조 프로그램이 보낸 것에서 상담 창이 쓰는 것만 골라 정해 둔 모양으로 옮긴다. 쓰지 않는 알림(벨 · 명령의 답 등)과
// 모양이 다른 것은 null 이다. 받은 값을 그대로 넘기지 않는다 — 화면까지 가는 것은 여기서 만든 값뿐이다.
export function toKeyphoneEvent(value: unknown): KeyphoneEvent | null {
  if (!isRecord(value)) {
    return null;
  }
  switch (value['type']) {
    case 'ready':
      return readyEvent(value);
    case 'login':
      return loginEvent(value);
    case 'answered': {
      const callerNumber = value['callerNumber'];
      return {
        type: 'answered',
        callerNumber: isText(callerNumber, CALLER_NUMBER_MAX_LENGTH) ? callerNumber : null,
      };
    }
    case 'ended':
      return { type: 'ended', answered: value['answered'] === true };
    case 'record':
      // 끝낸 결과(stop)는 쓰지 않는다.
      return value['action'] === 'stop' ? null : { type: 'record', ok: value['ok'] === true };
    case 'disconnected':
      return { type: 'disconnected' };
    case 'error':
      return { type: 'error' };
    case 'missing':
      return { type: 'missing' };
    case 'blocked':
      return { type: 'blocked' };
    case 'exited':
      return { type: 'exited' };
    default:
      return null;
  }
}

// 보조 프로그램이 표준 출력에 쓴 한 줄을 읽는다.
export function parseHelperLine(line: string): KeyphoneEvent | null {
  let value: unknown;
  try {
    value = JSON.parse(line);
  } catch {
    return null;
  }
  const event = toKeyphoneEvent(value);
  // missing · blocked · exited 는 main 이 만드는 것이다. 보조 프로그램이 보냈으면 받지 않는다.
  const fromMain = ['missing', 'blocked', 'exited'];
  return event === null || fromMain.includes(event.type) ? null : event;
}
