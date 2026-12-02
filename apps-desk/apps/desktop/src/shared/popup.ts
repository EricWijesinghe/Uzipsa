// 울림 알림창(화면 오른쪽 아래의 작은 창)과 주고받는 값.
// 울림 카드는 상담 창이 서버에서 받아 쥐고 있다. 알림창은 서버를 부르지 않고, 상담 창이 main 을 거쳐 넘겨준 것만 그린다.

export const POPUP_CALL_STATUSES = [
  'RINGING',
  'PASSED',
  'TALKING',
  'TAKEN',
  'ANSWERED',
  'MISSED',
  'UNKNOWN',
] as const;
// PASSED · TALKING · TAKEN 은 서버의 상태가 아니다. 아직 끝나지 않은 통화를 내 자리에서 본 모습이다:
// 다른 자리로 넘어갔다 · 내가 받아 통화 중이다 · 다른 자리가 당겨받았다.
export type PopupCallStatus = (typeof POPUP_CALL_STATUSES)[number];

// 같은 번호로 마지막에 온 통화. 알림창에는 한 건만 보인다.
export interface PopupLastCall {
  readonly startedAt: number;
  readonly status: PopupCallStatus;
  readonly answeredByName: string | null;
  readonly memo: string | null;
}

// 알림창 카드 한 장. 창 사이를 건너가므로 시각은 숫자(1970년부터의 ms)로 적는다.
export interface PopupCard {
  readonly callId: number;
  readonly status: PopupCallStatus;
  // 상태 옆에 붙는 말: 넘어갔거나 다른 자리가 받았으면 그 자리, 끝난 통화면 받은 사람. 없으면 null.
  readonly statusDetail: string | null;
  // 울리기 시작한 때(서버 시각). 몇 초째 울리는지 세는 데 쓴다.
  readonly ringingSince: number;
  // 받은 때(서버 시각). 통화 중일 때 몇 초째 통화하는지 세는 데 쓴다. 받기 전이면 null.
  readonly talkingSince: number | null;
  // 울린 적 없는 자리에서 받았다(당겨받음).
  readonly pickedUp: boolean;
  // 내 자리의 이름("자리 2").
  readonly seat: string | null;
  readonly brandName: string | null;
  readonly regionName: string | null;
  readonly district: string | null;
  readonly inflowSourceName: string | null;
  readonly virtualNumber: string | null;
  // null 이면 번호를 숨긴 전화다. 그때는 이전 통화를 알 수 없다.
  readonly callerNumber: string | null;
  readonly previousCallCount: number;
  readonly lastCall: PopupLastCall | null;
}

// 상담 창이 보내는 것: 지금 보일 카드(오래된 것부터)와, 서버 시각이 PC 시각보다 얼마나 앞서는지(ms).
export interface PopupFeed {
  readonly cards: readonly PopupCard[];
  readonly clockOffsetMs: number;
}

// 알림창이 받는 것. offline 은 main 이 정한다 — 상담 창이 숨어 있는 동안 서버 연결이 끊겼는가.
export interface PopupState extends PopupFeed {
  readonly offline: boolean;
}

export const EMPTY_POPUP_FEED: PopupFeed = { cards: [], clockOffsetMs: 0 };

// 알림창에서 한 일을 상담 창에 알린다.
// open: 카드를 눌렀다(callId 가 null 이면 "전화 N통 더"). close: 카드를 닫았다. retry: "다시 연결"을 눌렀다.
export type PopupAction =
  | { readonly type: 'open'; readonly callId: number | null }
  | { readonly type: 'close'; readonly callId: number }
  | { readonly type: 'retry' };

// 알림창에서 닫을 수 있는 것: 통화 카드(통화 번호)와 연결 끊김 한 줄.
export const CONNECTION_CARD = 'connection';
export type PopupDismissTarget = number | typeof CONNECTION_CARD;

// 한 번에 넘길 수 있는 카드 수. 내 자리에서 울린 통화가 이만큼 쌓일 일은 없다 — 터무니없는 값을 막는 선이다.
const MAX_CARDS = 200;
const MAX_TEXT = 6000;

type Shape = Readonly<Record<string, unknown>>;

function isShape(value: unknown): value is Shape {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isText(value: unknown): value is string | null {
  return value === null || (typeof value === 'string' && value.length <= MAX_TEXT);
}

function isTime(value: unknown): value is number {
  return typeof value === 'number' && Number.isFinite(value);
}

export function isCallId(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value > 0;
}

function isStatus(value: unknown): value is PopupCallStatus {
  return POPUP_CALL_STATUSES.some((status) => status === value);
}

function isLastCall(value: unknown): value is PopupLastCall | null {
  if (value === null) {
    return true;
  }
  return (
    isShape(value) &&
    isTime(value['startedAt']) &&
    isStatus(value['status']) &&
    isText(value['answeredByName']) &&
    isText(value['memo'])
  );
}

const CARD_TEXTS = [
  'statusDetail',
  'seat',
  'brandName',
  'regionName',
  'district',
  'inflowSourceName',
  'virtualNumber',
  'callerNumber',
] as const;

function isCard(value: unknown): value is PopupCard {
  return (
    isShape(value) &&
    isCallId(value['callId']) &&
    isStatus(value['status']) &&
    isTime(value['ringingSince']) &&
    (value['talkingSince'] === null || isTime(value['talkingSince'])) &&
    typeof value['pickedUp'] === 'boolean' &&
    CARD_TEXTS.every((field) => isText(value[field])) &&
    typeof value['previousCallCount'] === 'number' &&
    Number.isSafeInteger(value['previousCallCount']) &&
    value['previousCallCount'] >= 0 &&
    isLastCall(value['lastCall'])
  );
}

// 다른 창이 보낸 값은 믿지 않고 모양을 본다.
export function isPopupFeed(value: unknown): value is PopupFeed {
  return (
    isShape(value) &&
    Array.isArray(value['cards']) &&
    value['cards'].length <= MAX_CARDS &&
    value['cards'].every(isCard) &&
    isTime(value['clockOffsetMs'])
  );
}

export function isPopupState(value: unknown): value is PopupState {
  return isPopupFeed(value) && 'offline' in value && typeof value.offline === 'boolean';
}

export function isPopupAction(value: unknown): value is PopupAction {
  if (!isShape(value)) {
    return false;
  }
  if (value['type'] === 'open') {
    return value['callId'] === null || isCallId(value['callId']);
  }
  if (value['type'] === 'close') {
    return isCallId(value['callId']);
  }
  return value['type'] === 'retry';
}

export function isPopupDismissTarget(value: unknown): value is PopupDismissTarget {
  return value === CONNECTION_CARD || isCallId(value);
}

// 알림창 화면이 window.popup 으로 쓸 수 있는 것 전부다.
export interface PopupBridge {
  // 지금 보일 것을 한 번 받는다. 그 뒤로 바뀌는 것은 onState 로 온다.
  readonly getState: () => Promise<PopupState>;
  readonly onState: (listener: (state: PopupState) => void) => () => void;
  // 카드를 눌렀다. 상담 창이 앞으로 와서 그 통화의 탭이 열린다. null 이면 상담 창만 앞으로 가져온다.
  readonly open: (callId: number | null) => void;
  readonly dismiss: (target: PopupDismissTarget) => void;
  readonly retry: () => void;
  // 그려 보니 카드 묶음의 높이가 이만큼이다. 0 이면 보일 것이 없다 — 창을 숨긴다.
  readonly resize: (height: number) => void;
  // 마우스가 카드 위에 있는가. 카드 밖의 빈 자리는 누른 것이 아래 창으로 지나가게 한다.
  readonly setHover: (inside: boolean) => void;
}
