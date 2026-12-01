// 연결 기록. 서버 · 키폰과 붙지 못한 까닭을 이 PC 의 파일에 남긴다 — 자리에서 생긴 문제를 나중에 따져 보는 데 쓴다.
// 통화에 관한 것(누가 걸었는지 · 메모)과 비밀번호 · 토큰은 남기지 않는다.

export const LOG_AREAS = ['server', 'keyphone', 'update', 'recording'] as const;
export type LogArea = (typeof LOG_AREAS)[number];

// 한 줄은 이보다 길 수 없다. 넘는 것은 잘라 적는다.
export const LOG_TEXT_MAX_LENGTH = 500;
// 화면이 한 번에 넘길 수 있는 길이. 이보다 길면 받지 않는다.
const ENTRY_TEXT_MAX_LENGTH = 2_000;

export interface LogEntry {
  readonly area: LogArea;
  readonly text: string;
}

export function isLogEntry(value: unknown): value is LogEntry {
  if (typeof value !== 'object' || value === null || !('area' in value) || !('text' in value)) {
    return false;
  }
  const { area, text } = value;
  return (
    LOG_AREAS.some((each) => each === area) &&
    typeof text === 'string' &&
    text !== '' &&
    text.length <= ENTRY_TEXT_MAX_LENGTH
  );
}

// 0 으로 시작하는 9 ~ 11자리 수. 앞뒤가 숫자 · 점이면(채널 이름 · 통화 식별자의 일부) 전화번호가 아니다.
const PHONE = /(?<![\d.])0\d{8,10}(?![\d.])/gu;
const KEPT_DIGITS = 7;

// 전화번호의 가운데 자리를 가린다. 앞 세 자리와 끝 네 자리는 남겨 같은 번호끼리는 알아볼 수 있게 한다.
export function maskPhones(text: string): string {
  return text.replace(
    PHONE,
    (number) =>
      `${number.slice(0, 3)}${'*'.repeat(number.length - KEPT_DIGITS)}${number.slice(-4)}`,
  );
}

const SPACE = 0x20;
const DELETE = 0x7f;
const LINE_SEPARATORS = new Set([' ', ' ']);

// 파일에 한 줄로 적을 수 있게 다듬는다: 줄바꿈 같은 제어 글자를 빈칸으로 바꾸고, 전화번호를 가리고, 길면 자른다.
export function toLogLine(text: string): string {
  const flat = Array.from(text, (char) => {
    const code = char.codePointAt(0) ?? SPACE;
    return code < SPACE || code === DELETE || LINE_SEPARATORS.has(char) ? ' ' : char;
  }).join('');
  return maskPhones(flat).slice(0, LOG_TEXT_MAX_LENGTH);
}

// 주소에서 기록에 남길 부분만 남긴다. 물음표 뒤에는 찾는 글자 · 전화번호가 들어 있을 수 있다.
export function withoutQuery(url: string): string {
  const end = url.search(/[?#]/u);
  return end === -1 ? url : url.slice(0, end);
}
