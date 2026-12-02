// 우집사 서버는 시각을 RFC 3339(끝에 Z 나 +09:00)로 준다. 시간대 표시가 없으면 한국 시간으로 읽는다
// ("2026-11-10T14:05:07.123456") — 그대로 Date 에 넣으면 PC 의 시간대로 읽힌다. 한국은 서머타임이 없다.
const SERVER_DATE_TIME =
  /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(Z|[+-]\d{2}:\d{2})?$/;

export function parseServerDateTime(text: string): Date | null {
  const match = SERVER_DATE_TIME.exec(text);
  const minutes = match?.[1];
  if (minutes === undefined) {
    return null;
  }
  const seconds = match?.[2] ?? '00';
  // 서버는 마이크로초까지 주지만 Date 는 밀리초까지만 가진다.
  const millis = (match?.[3] ?? '').slice(0, 3).padEnd(3, '0');
  const offset = match?.[4] ?? '+09:00';
  const date = new Date(`${minutes}:${seconds}.${millis}${offset}`);
  return Number.isNaN(date.getTime()) ? null : date;
}

const KOREA_OFFSET_MS = 9 * 60 * 60 * 1000;
const DAY_MS = 24 * 60 * 60 * 1000;

// 그 순간이 서버 달력으로 며칠인지("2026-11-10"). 기간으로 거를 때 서버가 받는 모양이다.
// PC 의 시간대가 한국이 아니어도 서버와 같은 날을 가리킨다.
export function toServerDate(date: Date): string {
  return new Date(date.getTime() + KOREA_OFFSET_MS).toISOString().slice(0, 10);
}

// 서버 달력의 날이 바뀔 때까지 남은 시간(ms).
export function untilNextServerDay(date: Date): number {
  const local = date.getTime() + KOREA_OFFSET_MS;
  return (Math.floor(local / DAY_MS) + 1) * DAY_MS - local;
}
